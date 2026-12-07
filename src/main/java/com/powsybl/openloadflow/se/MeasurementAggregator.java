/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.iidm.network.AcDcConverter;
import com.powsybl.iidm.network.BoundaryLine;
import com.powsybl.iidm.network.Branch;
import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.BusbarSection;
import com.powsybl.iidm.network.Connectable;
import com.powsybl.iidm.network.Ground;
import com.powsybl.iidm.network.Injection;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ShuntCompensator;
import com.powsybl.iidm.network.Terminal;
import com.powsybl.iidm.network.ThreeSides;
import com.powsybl.iidm.network.ThreeWindingsTransformer;
import com.powsybl.iidm.network.TieLine;
import com.powsybl.iidm.network.TwoSides;
import com.powsybl.iidm.network.extensions.Measurement;
import com.powsybl.iidm.network.extensions.Measurements;
import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfElement;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.impl.LfLegBranch;
import com.powsybl.openloadflow.network.impl.LfStarBus;
import com.powsybl.openloadflow.network.impl.Networks;
import com.powsybl.openloadflow.se.util.StateEstimationReports;
import com.powsybl.openloadflow.util.PerUnit;
import com.powsybl.stateestimation.StateEstimationParameters.BusInjectionPolicy;
import com.powsybl.stateestimation.StateEstimationParameters.ZeroInjectionMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Converts the IIDM measurements of a network into the {@link LfMeasurement}s the estimator uses:
 * voltage magnitudes and power injections at buses, power flows and current magnitudes at branch
 * sides.
 *
 * <p>Measurements are taken in the IIDM terminal convention, positive meaning power flowing from
 * the bus into the equipment, which is what {@code Terminal.getP()} means. A bus injection is
 * generation-positive, so forming one negates the sum. A meter in a generator bay commonly
 * reports generation as positive instead, so whether a source follows the terminal convention
 * is the first thing to confirm about a new feed.</p>
 *
 * <p>Equipment is sorted by how {@code LfNetwork} carries it, which is not always how IIDM
 * classes it. Loads, generators, batteries, converter stations, AC/DC converters and static var
 * compensators are devices, and their measurements sum into the bus injection. Of an AC/DC converter
 * only the AC side is read, and nothing behind it is estimated. A shunt compensator is part of the
 * network admittance, so the injection equation already holds its term and its measurement is left
 * out. A boundary line is an injection in IIDM and a branch in {@code LfNetwork}, so its
 * measurement is a branch flow.</p>
 *
 * <p>Everything leaves per unit on the {@code LfNetwork}'s own base: power on
 * {@link PerUnit#SB}, voltage on the bus nominal voltage, current on the base current of the
 * nominal voltage at the measured side.</p>
 *
 * <p>Terminals are resolved in the bus view, so the {@code LfNetwork} must be loaded in the bus
 * view as well.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public class MeasurementAggregator {

    private static final Logger LOGGER = LoggerFactory.getLogger(MeasurementAggregator.class);

    /** Merged measurements further apart than this, in standard deviations, are reported. */
    private static final double INCONSISTENT_MERGE_THRESHOLD = 3;

    private final LfNetwork lfNetwork;

    private final Map<Skipped, Integer> skipped = new EnumMap<>(Skipped.class);

    private int summedIntoInjections;

    private int zeroInjectionsAdded;

    private final MeasurementAggregationParameters parameters;

    public MeasurementAggregator(LfNetwork lfNetwork, MeasurementAggregationParameters parameters) {
        this.lfNetwork = Objects.requireNonNull(lfNetwork);
        this.parameters = Objects.requireNonNull(parameters);
    }

    /**
     * Converts every valid IIDM measurement of the network into the bus and branch quantities
     * they amount to.
     *
     * @param network the network, in its working variant
     * @return the aggregated measurements, in no guaranteed order
     */
    public List<LfMeasurement> aggregate(Network network) {
        Objects.requireNonNull(network);

        List<LfMeasurement> aggregated = new ArrayList<>();
        Map<InjectionKey, InjectionBucket> injections = new LinkedHashMap<>();

        skipped.clear();
        summedIntoInjections = 0;
        zeroInjectionsAdded = 0;
        int iidmMeasurementCount = 0;
        for (Connectable<?> connectable : network.getConnectables()) {
            for (Measurement measurement : measurementsOf(connectable)) {
                iidmMeasurementCount++;
                if (!isUsable(connectable, measurement)) {
                    continue;
                }
                if (isInjectionPower(connectable, measurement)) {
                    addToBusInjection(connectable, measurement, injections);
                } else {
                    toLfMeasurement(connectable, measurement).ifPresent(aggregated::add);
                }
            }
        }

        injections.forEach((key, bucket) -> toBusInjectionLfMeasurement(key, bucket).ifPresent(aggregated::add));
        aggregated.addAll(zeroInjectionLfMeasurements(network));
        List<LfMeasurement> resolved = resolveDuplicates(aggregated);
        logSummary(iidmMeasurementCount, resolved.size(), aggregated.size() - resolved.size());
        reportSummary(iidmMeasurementCount, resolved.size(), aggregated.size() - resolved.size());
        return resolved;
    }

    /**
     * The measurements attached to this equipment, empty when it carries none. Looked up by name
     * because {@code Measurements} is generic in its own equipment type, which a wildcard
     * {@code Connectable} cannot satisfy.
     */
    private static Collection<Measurement> measurementsOf(Connectable<?> connectable) {
        Measurements<?> extension = (Measurements<?>) connectable.getExtensionByName(Measurements.NAME);
        return extension == null ? List.of() : extension.getMeasurements();
    }

    /** Checks the validity flag, the value and the standard deviation. A measurement that fails is counted as skipped. */
    private boolean isUsable(Connectable<?> connectable, Measurement measurement) {
        if (!measurement.isValid()) {
            skip(Skipped.INVALID);
            return false;
        }
        if (!Double.isFinite(measurement.getValue())) {
            LOGGER.warn("Ignored measurement {} on {}: value is {}",
                    measurement.getId(), connectable.getId(), measurement.getValue());
            skip(Skipped.NOT_FINITE);
            return false;
        }
        double sigma = measurement.getStandardDeviation();
        if (!Double.isFinite(sigma) || sigma <= 0) {
            LOGGER.warn("Ignored measurement {} on {}: standard deviation is {}",
                    measurement.getId(), connectable.getId(), sigma);
            skip(Skipped.BAD_STANDARD_DEVIATION);
            return false;
        }
        return true;
    }

    /**
     * A power measurement on equipment that is not a branch has no {@code LfMeasurement} of its
     * own. It is summed with the other devices of its bus into one bus injection.
     */
    private static boolean isInjectionPower(Connectable<?> connectable, Measurement measurement) {
        Measurement.Type type = measurement.getType();
        return (type == Measurement.Type.ACTIVE_POWER || type == Measurement.Type.REACTIVE_POWER)
                && !isCarriedAsBranch(connectable);
    }

    /**
     * Converts a voltage measurement, or a flow or current measurement on a branch. A power
     * measurement on other equipment must go to {@link #addToBusInjection} instead.
     */
    private Optional<LfMeasurement> toLfMeasurement(Connectable<?> connectable, Measurement measurement) {
        return switch (measurement.getType()) {
            case VOLTAGE -> toVoltageLfMeasurement(connectable, measurement);
            case ACTIVE_POWER -> toBranchLfMeasurement(connectable, measurement, AcEquationType::branchTargetP);
            case REACTIVE_POWER -> toBranchLfMeasurement(connectable, measurement, AcEquationType::branchTargetQ);
            case CURRENT -> toCurrentLfMeasurement(connectable, measurement);
            default -> {
                LOGGER.debug("Ignored measurement {} on {}: type {} is not estimated",
                        measurement.getId(), connectable.getId(), measurement.getType());
                skip(Skipped.UNSUPPORTED_TYPE);
                yield Optional.empty();
            }
        };
    }

    private Optional<LfMeasurement> toVoltageLfMeasurement(Connectable<?> connectable, Measurement measurement) {
        Terminal terminal = terminalOf(connectable, measurement.getSide());
        if (terminal == null) {
            LOGGER.warn("Ignored measurement {} on branch {}: no side given",
                    measurement.getId(), connectable.getId());
            skip(Skipped.NO_SIDE);
            return Optional.empty();
        }
        Optional<LfBus> lfBus = findBus(terminal);
        if (lfBus.isEmpty()) {
            skip(Skipped.OUTSIDE_NETWORK);
            return Optional.empty();
        }
        double nominalV = terminal.getVoltageLevel().getNominalV();
        return Optional.of(new LfMeasurement(AcEquationType.BUS_TARGET_V, lfBus.get(),
                measurement.getValue() / nominalV,
                floored(measurement.getStandardDeviation() / nominalV, measurement.getValue() / nominalV),
                idsOf(measurement)));
    }

    private Optional<LfMeasurement> toCurrentLfMeasurement(Connectable<?> connectable, Measurement measurement) {
        if (!isCarriedAsBranch(connectable)) {
            LOGGER.debug("Ignored current measurement {} on injection {}: not a branch quantity",
                    measurement.getId(), connectable.getId());
            skip(Skipped.UNSUPPORTED_TYPE);
            return Optional.empty();
        }
        return toBranchLfMeasurement(connectable, measurement, AcEquationType::branchTargetI);
    }

    /** The per unit base follows the quantity: power on {@link PerUnit#SB}, current on the side's. */
    private Optional<LfMeasurement> toBranchLfMeasurement(Connectable<?> connectable,
                                                          Measurement measurement,
                                                          Function<TwoSides, AcEquationType> typeAtSide) {
        Terminal terminal = terminalOf(connectable, measurement.getSide());
        if (terminal == null) {
            LOGGER.warn("Ignored measurement {} on branch {}: no side given",
                    measurement.getId(), connectable.getId());
            skip(Skipped.NO_SIDE);
            return Optional.empty();
        }
        return branchOf(connectable, terminal).map(resolved -> {
            AcEquationType type = typeAtSide.apply(resolved.side());
            double base = measurement.getType() == Measurement.Type.CURRENT
                    ? PerUnit.ib(terminal.getVoltageLevel().getNominalV())
                    : PerUnit.SB;
            double valuePu = measurement.getValue() / base;
            return new LfMeasurement(type, resolved.branch(),
                    valuePu, floored(measurement.getStandardDeviation() / base, valuePu), idsOf(measurement));
        });
    }

    private void addToBusInjection(Connectable<?> connectable,
                                   Measurement measurement,
                                   Map<InjectionKey, InjectionBucket> injections) {
        if (connectable instanceof ShuntCompensator) {
            LOGGER.debug("Ignored measurement {} on {}: shunts are carried in the network admittance",
                    measurement.getId(), connectable.getId());
            skip(Skipped.MODELLED_AS_SHUNT);
            return;
        }
        if (!isDevice(connectable)) {
            LOGGER.debug("Ignored measurement {} on {}: the equipment carries no power",
                    measurement.getId(), connectable.getId());
            skip(Skipped.UNSUPPORTED_TYPE);
            return;
        }
        Terminal terminal = terminalOf(connectable, measurement.getSide());
        if (terminal == null) {
            LOGGER.warn("Ignored measurement {} on {}: no terminal at side {}",
                    measurement.getId(), connectable.getId(), measurement.getSide());
            skip(Skipped.NO_SIDE);
            return;
        }
        Optional<LfBus> lfBus = findBus(terminal);
        if (lfBus.isEmpty()) {
            skip(Skipped.OUTSIDE_NETWORK);
            return;
        }
        boolean active = measurement.getType() == Measurement.Type.ACTIVE_POWER;
        injections.computeIfAbsent(new InjectionKey(lfBus.get().getId(), active),
                        key -> new InjectionBucket(lfBus.get(), busOf(terminal)))
                .add(connectable.getId(), measurement.getId(), measurement.getValue(), measurement.getStandardDeviation());
    }

    private Optional<LfMeasurement> toBusInjectionLfMeasurement(InjectionKey key, InjectionBucket bucket) {
        if (parameters.getBusInjectionPolicy() == BusInjectionPolicy.REQUIRE_ALL_METERED
                && !bucket.coversEveryDevice()) {
            LOGGER.debug("No {} injection formed at bus {}: {} of {} devices are metered",
                    key.active() ? "active" : "reactive", key.busId(),
                    bucket.meteredDeviceCount(), bucket.deviceCount());
            skip(Skipped.INCOMPLETE_INJECTION, bucket.measurementCount());
            return Optional.empty();
        }
        bucket.measurementsByDevice().forEach((deviceId, measurement) ->
                warnIfInconsistent(measurement, key.active() ? "active power" : "reactive power", deviceId));
        summedIntoInjections += bucket.measurementCount() - 1;
        // the terminal convention points into the equipment, a bus injection points out of it
        double valuePu = -bucket.sum() / PerUnit.SB;
        double sigmaPu = bucket.standardDeviation() / PerUnit.SB;
        return Optional.of(new LfMeasurement(injectionType(key.active()), bucket.lfBus(), valuePu,
                floored(sigmaPu, valuePu), bucket.sourceMeasurementIds()));
    }

    /**
     * A bus with no device injects nothing; that enters as a zero-valued pseudo-measurement. The
     * star bus of a three winding transformer is one by construction and has no IIDM bus to ask.
     */
    private List<LfMeasurement> zeroInjectionLfMeasurements(Network network) {
        if (parameters.getZeroInjectionMode() == ZeroInjectionMode.IGNORED) {
            return List.of();
        }
        List<LfMeasurement> zeroInjections = new ArrayList<>();
        for (LfBus lfBus : lfNetwork.getBuses()) {
            if (lfBus instanceof LfStarBus || hasNoDevice(network, lfBus)) {
                zeroInjections.add(zeroInjection(lfBus, true));
                zeroInjections.add(zeroInjection(lfBus, false));
            }
        }
        zeroInjectionsAdded = zeroInjections.size();
        return zeroInjections;
    }

    private static boolean hasNoDevice(Network network, LfBus lfBus) {
        Bus bus = network.getBusView().getBus(lfBus.getId());
        return bus != null && devicesAt(bus) == 0;
    }

    private LfMeasurement zeroInjection(LfBus lfBus, boolean active) {
        return LfMeasurement.of(injectionType(active), lfBus, 0, parameters.getZeroInjectionStandardDeviationPu());
    }

    /**
     * Applies the duplicate policy to measurements that describe the same quantity at the same
     * place. Bus injections cannot collide here, since one is formed per bus and quantity.
     */
    private List<LfMeasurement> resolveDuplicates(List<LfMeasurement> measurements) {
        Map<DuplicateKey, List<LfMeasurement>> byKey = new LinkedHashMap<>();
        for (LfMeasurement measurement : measurements) {
            byKey.computeIfAbsent(DuplicateKey.of(measurement), key -> new ArrayList<>()).add(measurement);
        }
        List<LfMeasurement> resolved = new ArrayList<>(measurements.size());
        for (Map.Entry<DuplicateKey, List<LfMeasurement>> entry : byKey.entrySet()) {
            List<LfMeasurement> group = entry.getValue();
            if (group.size() == 1) {
                resolved.add(group.get(0));
                continue;
            }
            switch (parameters.getDuplicateMeasurementPolicy()) {
                case KEEP_ALL -> resolved.addAll(group);
                case MERGE_INVERSE_VARIANCE -> resolved.add(mergeByInverseVariance(group));
                case THROW -> throw new PowsyblException(group.size() + " measurements of "
                        + entry.getKey().type() + " at " + entry.getKey().element().getId()
                        + ": duplicate measurement policy is " + parameters.getDuplicateMeasurementPolicy());
            }
        }
        return resolved;
    }

    private static LfMeasurement mergeByInverseVariance(List<LfMeasurement> group) {
        DeviceMeasurement combined = group.stream()
                .map(m -> DeviceMeasurement.of(m.valuePu(), m.sigmaPu()))
                .reduce(DeviceMeasurement::plus)
                .orElseThrow();
        LfMeasurement first = group.get(0);
        warnIfInconsistent(combined, first.type().toString(), first.element().getId());
        List<String> sourceMeasurementIds = group.stream()
                .flatMap(m -> m.sourceMeasurementIds().stream())
                .toList();
        return new LfMeasurement(first.type(), first.element(), combined.value(), Math.sqrt(combined.variance()), sourceMeasurementIds);
    }

    /** Merging by inverse variance assumes the measurements agree, and nothing else checks that. */
    private static void warnIfInconsistent(DeviceMeasurement merged, String quantity, String elementId) {
        if (merged.spread() > INCONSISTENT_MERGE_THRESHOLD) {
            LOGGER.warn("Merged {} measurements of {} on {} although they lie {} standard deviations apart",
                    merged.count(), quantity, elementId, Math.round(merged.spread() * 10) / 10.0);
        }
    }

    /** IIDM allows a measurement without an id. */
    private static List<String> idsOf(Measurement measurement) {
        return measurement.getId() == null ? List.of() : List.of(measurement.getId());
    }

    private static AcEquationType injectionType(boolean active) {
        return active ? AcEquationType.BUS_TARGET_P : AcEquationType.BUS_TARGET_Q;
    }

    /** The devices at a bus that a bus injection is expected to account for. */
    private static long devicesAt(Bus bus) {
        return bus.getConnectedTerminalStream()
                .map(Terminal::getConnectable)
                .filter(MeasurementAggregator::isDevice)
                .count();
    }

    /**
     * Equipment whose power a bus injection accounts for. A busbar section and a ground carry
     * none, and {@code LfNetwork} holds a shunt compensator and a boundary line in the network
     * itself. IIDM does not class an AC/DC converter as an {@code Injection}, yet it injects at its
     * AC bus like one.
     */
    static boolean isDevice(Connectable<?> connectable) {
        if (connectable instanceof AcDcConverter<?>) {
            return true;
        }
        return connectable instanceof Injection<?>
                && !(connectable instanceof ShuntCompensator)
                && !(connectable instanceof BoundaryLine)
                && !(connectable instanceof BusbarSection)
                && !(connectable instanceof Ground);
    }

    /** A boundary line is an injection in IIDM and a branch in {@code LfNetwork}. */
    private static boolean isCarriedAsBranch(Connectable<?> connectable) {
        return connectable instanceof Branch<?>
                || connectable instanceof ThreeWindingsTransformer
                || connectable instanceof BoundaryLine;
    }

    private double floored(double sigma, double value) {
        double floor = parameters.getRelativeStandardDeviationFloor() * Math.abs(value);
        return Math.max(sigma, floor);
    }

    private Optional<LfBus> findBus(Terminal terminal) {
        Bus bus = busOf(terminal);
        if (bus == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(lfNetwork.getBusById(bus.getId()));
    }

    private static Bus busOf(Terminal terminal) {
        return Networks.getBus(terminal, false);
    }

    private Optional<ResolvedSide> branchOf(Connectable<?> connectable, Terminal terminal) {
        Optional<LfBus> lfBus = findBus(terminal);
        if (lfBus.isEmpty()) {
            skip(Skipped.OUTSIDE_NETWORK);
            return Optional.empty();
        }
        // the bus is in this network, so a branch that is not must be one the model does not carry
        LfBranch branch = lfNetwork.getBranchById(branchIdOf(connectable, terminal));
        if (branch == null) {
            LOGGER.warn("Ignored measurement on {}: no branch of that identifier in network {}",
                    connectable.getId(), lfNetwork);
            skip(Skipped.UNMODELLED_ELEMENT);
            return Optional.empty();
        }
        return Optional.of(new ResolvedSide(branch, sideOf(branch, lfBus.get())));
    }

    /** The branch orientation in {@code LfNetwork} need not match IIDM's, so the side is resolved by bus. */
    private static TwoSides sideOf(LfBranch branch, LfBus bus) {
        LfBus bus1 = branch.getBus1();
        if (bus1 != null && bus1.getNum() == bus.getNum()) {
            return TwoSides.ONE;
        }
        LfBus bus2 = branch.getBus2();
        if (bus2 != null && bus2.getNum() == bus.getNum()) {
            return TwoSides.TWO;
        }
        throw new IllegalArgumentException("Bus " + bus.getId() + " is not an end of branch " + branch.getId());
    }

    /**
     * A three winding transformer is one connectable in IIDM and three branches in an
     * {@code LfNetwork}, one per leg, so a measurement on it resolves through the leg its
     * terminal belongs to. The two boundary lines of a tie line are one branch.
     */
    private static String branchIdOf(Connectable<?> connectable, Terminal terminal) {
        if (connectable instanceof ThreeWindingsTransformer transformer) {
            return LfLegBranch.getId(transformer.getSide(terminal), transformer.getId());
        }
        if (connectable instanceof BoundaryLine boundaryLine) {
            return boundaryLine.getTieLine().map(TieLine::getId).orElse(boundaryLine.getId());
        }
        return connectable.getId();
    }

    private static Terminal terminalOf(Connectable<?> connectable, ThreeSides side) {
        if (connectable instanceof Injection<?> injection) {
            return injection.getTerminal();
        }
        if (side == null) {
            return null;
        }
        if (connectable instanceof Branch<?> branch) {
            return branch.getTerminal(side.toTwoSides());
        }
        List<? extends Terminal> terminals = connectable.getTerminals();
        return side.getNum() <= terminals.size() ? terminals.get(side.getNum() - 1) : null;
    }

    /** Why a measurement was left out. Each reason is counted for the summary logged per network. */
    private enum Skipped {
        INVALID("flagged invalid"),
        NOT_FINITE("value is not a finite number"),
        BAD_STANDARD_DEVIATION("standard deviation is not a positive finite number"),
        UNSUPPORTED_TYPE("type not estimated"),
        NO_SIDE("no side given"),
        OUTSIDE_NETWORK("outside this network"),
        UNMODELLED_ELEMENT("element not in the network model"),
        MODELLED_AS_SHUNT("carried in the network admittance"),
        INCOMPLETE_INJECTION("at a bus where not every device is metered");

        private final String text;

        Skipped(String text) {
            this.text = text;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private void skip(Skipped reason) {
        skip(reason, 1);
    }

    private void skip(Skipped reason, int count) {
        skipped.merge(reason, count, Integer::sum);
    }

    /**
     * Accounts for every measurement the network carried. A feed that silently loses a tenth of its
     * measurements looks the same as one that does not, so the counts say where they went.
     * Measurements outside this network are normal, since one network per connected component is
     * aggregated separately.
     */
    private void logSummary(int iidmMeasurementCount, int produced, int merged) {
        int skippedCount = skipped.values().stream().mapToInt(Integer::intValue).sum();
        if (skippedCount == 0 && merged == 0 && summedIntoInjections == 0 && zeroInjectionsAdded == 0) {
            LOGGER.info("Network {}: aggregated {} measurements from {} IIDM measurements", lfNetwork, produced, iidmMeasurementCount);
            return;
        }
        StringBuilder detail = new StringBuilder();
        if (skippedCount > 0) {
            detail.append(", ").append(skippedCount).append(" skipped: ")
                    .append(skipped.entrySet().stream()
                            .filter(e -> e.getValue() > 0)
                            .map(e -> e.getValue() + " " + e.getKey())
                            .collect(Collectors.joining(", ")));
        }
        if (merged > 0) {
            detail.append(", ").append(merged).append(" merged as duplicates");
        }
        if (summedIntoInjections > 0) {
            detail.append(", ").append(summedIntoInjections).append(" summed into bus injections");
        }
        if (zeroInjectionsAdded > 0) {
            detail.append(", ").append(zeroInjectionsAdded).append(" added at zero injection buses");
        }
        LOGGER.info("Network {}: aggregated {} measurements from {} IIDM measurements{}",
                lfNetwork, produced, iidmMeasurementCount, detail);
    }

    /**
     * Writes the summary to the report node of the network. Measurements outside this network
     * are left out, because they belong to another network of the same estimation.
     */
    private void reportSummary(int iidmMeasurementCount, int produced, int merged) {
        ReportNode reportNode = StateEstimationReports.reportMeasurementAggregation(lfNetwork.getReportNode(), produced, iidmMeasurementCount);
        skipped.forEach((reason, count) -> {
            if (reason != Skipped.OUTSIDE_NETWORK) {
                StateEstimationReports.reportIgnoredMeasurements(reportNode, count, reason.toString());
            }
        });
        if (merged > 0) {
            StateEstimationReports.reportMergedMeasurements(reportNode, merged);
        }
        if (summedIntoInjections > 0) {
            StateEstimationReports.reportMeasurementsSummedIntoBusInjections(reportNode, summedIntoInjections);
        }
        if (zeroInjectionsAdded > 0) {
            StateEstimationReports.reportZeroInjections(reportNode, zeroInjectionsAdded);
        }
    }

    /**
     * One device's measurement, held as weighted sums so that several meters merge by inverse variance
     * and their disagreement can be measured.
     */
    private record DeviceMeasurement(double weightedValue, double weight, double weightedSquare, int count) {

        private static DeviceMeasurement of(double value, double standardDeviation) {
            double weight = 1 / (standardDeviation * standardDeviation);
            return new DeviceMeasurement(weight * value, weight, weight * value * value, 1);
        }

        private DeviceMeasurement plus(DeviceMeasurement other) {
            return new DeviceMeasurement(weightedValue + other.weightedValue, weight + other.weight,
                    weightedSquare + other.weightedSquare, count + other.count);
        }

        private double value() {
            return weightedValue / weight;
        }

        private double variance() {
            return 1 / weight;
        }

        /**
         * How far apart the merged measurements lie, in standard deviations. For two measurements it is
         * their difference over the standard deviation of that difference. Zero for a single one.
         */
        private double spread() {
            if (count < 2) {
                return 0;
            }
            // the weighted squared distance of the measurements to their merged value, per degree of freedom
            double chiSquare = weightedSquare - weightedValue * weightedValue / weight;
            return Math.sqrt(Math.max(chiSquare, 0) / (count - 1));
        }
    }

    /** Two measurements are duplicates when they share a type and an element. */
    private record DuplicateKey(AcEquationType type, LfElement element) {

        private static DuplicateKey of(LfMeasurement measurement) {
            return new DuplicateKey(measurement.type(), measurement.element());
        }
    }

    private record InjectionKey(String busId, boolean active) {
    }

    private record ResolvedSide(LfBranch branch, TwoSides side) {
    }

    /**
     * The device measurements seen at one bus for one quantity, and the bus they sit on, so the
     * policy can ask how many of its devices carry a meter.
     */
    private static final class InjectionBucket {

        private final LfBus lfBus;

        private final Bus bus;

        private final Map<String, DeviceMeasurement> measurementsByDevice = new LinkedHashMap<>();

        private final List<String> sourceMeasurementIds = new ArrayList<>();

        private int measurementCount;

        private InjectionBucket(LfBus lfBus, Bus bus) {
            this.lfBus = lfBus;
            this.bus = bus;
        }

        /**
         * Several meters on one device read the same power, so they are merged by inverse variance
         * into one measurement of that device before the devices are summed. The duplicate measurement
         * policy does not apply to them.
         */
        private void add(String deviceId, String measurementId, double value, double standardDeviation) {
            measurementCount++;
            if (measurementId != null) {
                sourceMeasurementIds.add(measurementId);
            }
            measurementsByDevice.merge(deviceId, DeviceMeasurement.of(value, standardDeviation), DeviceMeasurement::plus);
        }

        private List<String> sourceMeasurementIds() {
            return sourceMeasurementIds;
        }

        private Map<String, DeviceMeasurement> measurementsByDevice() {
            return measurementsByDevice;
        }

        private int measurementCount() {
            return measurementCount;
        }

        private LfBus lfBus() {
            return lfBus;
        }

        private double sum() {
            return measurementsByDevice.values().stream().mapToDouble(DeviceMeasurement::value).sum();
        }

        private double standardDeviation() {
            return Math.sqrt(measurementsByDevice.values().stream().mapToDouble(DeviceMeasurement::variance).sum());
        }

        private int meteredDeviceCount() {
            return measurementsByDevice.size();
        }

        private long deviceCount() {
            return bus == null ? meteredDeviceCount() : devicesAt(bus);
        }

        private boolean coversEveryDevice() {
            return meteredDeviceCount() >= deviceCount();
        }
    }
}
