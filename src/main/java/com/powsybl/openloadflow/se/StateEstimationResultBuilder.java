/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.Connectable;
import com.powsybl.iidm.network.Injection;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ShuntCompensator;
import com.powsybl.iidm.network.Terminal;
import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfElement;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.LfSynchronousNetwork;
import com.powsybl.openloadflow.network.impl.LfLegBranch;
import com.powsybl.stateestimation.Quantity;
import com.powsybl.stateestimation.StateEstimationResult;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult.Status;
import com.powsybl.stateestimation.StateEstimationResultImpl;
import com.powsybl.stateestimation.StateEstimationResultImpl.BranchResultImpl;
import com.powsybl.stateestimation.StateEstimationResultImpl.BusResultImpl;
import com.powsybl.stateestimation.StateEstimationResultImpl.ComponentResultImpl;
import com.powsybl.stateestimation.StateEstimationResultImpl.InjectionResultImpl;
import com.powsybl.stateestimation.StateEstimationResultImpl.MeasurementResultImpl;
import com.powsybl.stateestimation.StateEstimationResultImpl.QuantityAccuracyImpl;
import com.powsybl.stateestimation.StateEstimationResultImpl.ThreeWindingsTransformerResultImpl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Collects the results of the estimator on each {@code LfNetwork} into one result of the Core API.
 * The results are identified by the IIDM equipment that the elements of an {@code LfNetwork}
 * represent.
 *
 * <p>For a synchronous component whose status is not {@code ESTIMATED}, only the component result
 * is added, because the result of the estimator contains no island of such a component.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
final class StateEstimationResultBuilder {

    private static final int VALUES_PER_LEG = 3;

    private final Network network;

    private final double residualThreshold;

    private final List<ComponentResult> componentResults = new ArrayList<>();

    private final List<StateEstimationResult.BusResult> busResults = new ArrayList<>();

    private final List<StateEstimationResult.BranchResult> branchResults = new ArrayList<>();

    private final List<StateEstimationResult.ThreeWindingsTransformerResult> threeWindingsTransformerResults = new ArrayList<>();

    private final List<StateEstimationResult.InjectionResult> injectionResults = new ArrayList<>();

    private final List<StateEstimationResult.MeasurementResult> measurementResults = new ArrayList<>();

    private final List<StateEstimationResult.QuantityAccuracy> quantityAccuracies = new ArrayList<>();

    /**
     * @param network the IIDM network, read in its working variant
     * @param residualThreshold the absolute normalized residual above which a measurement is flagged
     */
    StateEstimationResultBuilder(Network network, double residualThreshold) {
        this.network = Objects.requireNonNull(network);
        this.residualThreshold = residualThreshold;
    }

    /**
     * @param lfNetwork the network that was estimated
     * @param measurements the measurements it was estimated from
     * @param result the result of the estimation
     */
    void add(LfNetwork lfNetwork, List<LfMeasurement> measurements, WlsResult result) {
        addComponentResults(lfNetwork, measurements, result);
        addBusResults(lfNetwork, result);
        addBranchResults(lfNetwork, result);
        addMeasurementResults(result);
    }

    StateEstimationResult build(String variantId) {
        return new StateEstimationResultImpl(variantId, componentResults, busResults, branchResults,
                threeWindingsTransformerResults, injectionResults, measurementResults, quantityAccuracies);
    }

    /**
     * An {@code LfNetwork} holds several synchronous components when detailed DC equipment connects
     * them. The {@code WlsResult} holds the status, the status text and the iteration count of each
     * of them. Each measurement belongs to one synchronous component, so each component also has
     * its own objective function value.
     */
    private void addComponentResults(LfNetwork lfNetwork, List<LfMeasurement> measurements, WlsResult result) {
        Map<Integer, Double> objective = new HashMap<>();
        for (WlsResult.MeasurementResult measurement : result.getMeasurementResults()) {
            objective.merge(synchronousComponentOf(measurements.get(measurement.measurementIndex()).element()),
                    measurement.weightedSquaredResidual(), Double::sum);
        }
        for (WlsResult.SynchronousComponentResult componentResult : result.getSynchronousComponentResults()) {
            int numSC = componentResult.synchronousComponentNumber();
            LfSynchronousNetwork synchronousNetwork = lfNetwork.getSynchronousNetworks().stream()
                    .filter(candidate -> candidate.getNumSC() == numSC)
                    .findFirst()
                    .orElseThrow();
            componentResults.add(new ComponentResultImpl(componentResult.status(), buildStatusText(result, componentResult),
                    componentResult.iterationCount(), collectReferenceBusIds(lfNetwork, synchronousNetwork, result),
                    objective.getOrDefault(numSC, 0.0)));
        }
    }

    /**
     * Builds the status text of a component. For a component that is {@code ESTIMATED} in a network
     * that is not fully observable, the text starts with the observability summary.
     */
    private static String buildStatusText(WlsResult result, WlsResult.SynchronousComponentResult componentResult) {
        LfObservabilityResult observability = result.getObservability();
        if (componentResult.status() != Status.ESTIMATED || observability.isFullyObservable()) {
            return componentResult.statusText();
        }
        return componentResult.statusText().isEmpty()
                ? observability.getSummary()
                : observability.getSummary() + ". " + componentResult.statusText();
    }

    /**
     * The reference buses of the islands of a synchronous component that the result contains, by
     * decreasing number of buses of their island, then by island number. Without such an island, the
     * reference bus of the component in the {@code LfNetwork}.
     */
    private static List<String> collectReferenceBusIds(LfNetwork lfNetwork, LfSynchronousNetwork synchronousNetwork, WlsResult result) {
        List<String> referenceBusIds = result.getReferenceBusIds().stream()
                .filter(busId -> lfNetwork.getBusById(busId).getNumSC() == synchronousNetwork.getNumSC())
                .map(busId -> result.getObservability().getIsland(busId).orElseThrow())
                .sorted(Comparator.comparingInt(LfObservabilityResult.Island::busCount).reversed()
                        .thenComparingInt(LfObservabilityResult.Island::number))
                .map(LfObservabilityResult.Island::referenceBusId)
                .toList();
        return referenceBusIds.isEmpty() ? List.of(synchronousNetwork.getReferenceBus().getId()) : referenceBusIds;
    }

    private static int synchronousComponentOf(LfElement element) {
        if (element instanceof LfBus bus) {
            return bus.getNumSC();
        }
        LfBranch branch = (LfBranch) element;
        return (branch.getBus1() != null ? branch.getBus1() : branch.getBus2()).getNumSC();
    }

    /**
     * The star bus of a three-winding transformer and the bus at the far end of a boundary line do
     * not exist in the IIDM network, so they are left out.
     *
     * <p>The power of a bus is converted to the convention of {@code Bus.getP()} and
     * {@code Bus.getQ()}. The estimated injection is positive for generation, and IIDM counts the
     * power that the equipment consumes. The estimated injection leaves out the shunt
     * compensators, and IIDM counts them in the reactive power of the bus.</p>
     */
    private void addBusResults(LfNetwork lfNetwork, WlsResult result) {
        for (WlsResult.BusResult estimated : result.getBusResults()) {
            if (lfNetwork.getBusById(estimated.busId()).isFictitious()) {
                continue;
            }
            Bus bus = network.getVoltageLevel(estimated.voltageLevelId()).getBusView().getBus(estimated.busId());
            busResults.add(new BusResultImpl(estimated.busId(), estimated.voltageLevelId(), estimated.v(), estimated.angle(),
                    -estimated.p(), -estimated.q() + shuntReactivePower(bus, estimated.v())));
            if (!Double.isNaN(estimated.vStandardDeviation())) {
                quantityAccuracies.add(new QuantityAccuracyImpl(estimated.busId(), Quantity.VOLTAGE, null,
                        estimated.vStandardDeviation()));
            }
            addInjectionResults(bus, estimated);
        }
    }

    /** The reactive power that the shunt compensators of the bus consume at this voltage, in MVar. */
    private static double shuntReactivePower(Bus bus, double v) {
        double q = 0;
        for (Terminal terminal : bus.getConnectedTerminals()) {
            if (terminal.getConnectable() instanceof ShuntCompensator shunt) {
                q -= shunt.getB() * v * v;
            }
        }
        return q;
    }

    /**
     * The power of a shunt compensator is computed from the estimated voltage at its bus. For the
     * other devices the estimate gives only their sum per bus, so a device is reported only when it
     * is the only one at its bus.
     */
    private void addInjectionResults(Bus bus, WlsResult.BusResult estimated) {
        double v = estimated.v();
        List<Connectable<?>> devices = new ArrayList<>();
        for (Terminal terminal : bus.getConnectedTerminals()) {
            Connectable<?> connectable = terminal.getConnectable();
            if (connectable instanceof ShuntCompensator shunt) {
                addInjectionResult(shunt.getId(), shunt.getG() * v * v, -shunt.getB() * v * v, v);
            } else if (MeasurementAggregator.isDevice(connectable)) {
                devices.add(connectable);
            }
        }
        if (devices.size() == 1 && devices.get(0) instanceof Injection<?> device && !Double.isNaN(estimated.p())) {
            // a terminal value is positive into the device, a bus injection is positive out of its devices
            addInjectionResult(device.getId(), -estimated.p(), -estimated.q(), v);
        }
    }

    /**
     * @param injectionId the identifier of the device
     * @param p the active power into the device, in MW
     * @param q the reactive power into the device, in MVar
     * @param v the voltage magnitude at its bus, in kV
     */
    private void addInjectionResult(String injectionId, double p, double q, double v) {
        injectionResults.add(new InjectionResultImpl(injectionId, p, q, 1000 * Math.hypot(p, q) / (Math.sqrt(3) * v)));
    }

    /** A three-winding transformer is three branches in an {@code LfNetwork}, one per leg, each with the star bus at side 2. */
    private void addBranchResults(LfNetwork lfNetwork, WlsResult result) {
        Map<String, double[]> legValues = new LinkedHashMap<>();
        for (WlsResult.BranchResult estimated : result.getBranchResults()) {
            if (Double.isNaN(estimated.p1())) {
                continue; // the measurements do not determine the state at one end
            }
            LfBranch branch = lfNetwork.getBranchById(estimated.branchId());
            switch (branch.getBranchType()) {
                case LINE, TRANSFO_2, TIE_LINE, BOUNDARY_LINE -> branchResults.add(new BranchResultImpl(estimated.branchId(),
                        estimated.p1(), estimated.q1(), estimated.i1(), estimated.p2(), estimated.q2(), estimated.i2()));
                case TRANSFO_3_LEG_1 -> setLeg(legValues, branch, 0, estimated);
                case TRANSFO_3_LEG_2 -> setLeg(legValues, branch, 1, estimated);
                case TRANSFO_3_LEG_3 -> setLeg(legValues, branch, 2, estimated);
                case SWITCH -> {
                    // no result is reported for a switch
                }
            }
        }
        legValues.forEach((transformerId, values) -> threeWindingsTransformerResults.add(
                new ThreeWindingsTransformerResultImpl(transformerId, values[0], values[1], values[2],
                        values[3], values[4], values[5], values[6], values[7], values[8])));
    }

    /** A leg with no estimate stays {@code NaN}. */
    private static void setLeg(Map<String, double[]> legValues, LfBranch leg, int legIndex, WlsResult.BranchResult estimated) {
        double[] values = legValues.computeIfAbsent(((LfLegBranch) leg).getTwt().getId(), id -> {
            double[] unknown = new double[3 * VALUES_PER_LEG];
            Arrays.fill(unknown, Double.NaN);
            return unknown;
        });
        values[legIndex * VALUES_PER_LEG] = estimated.p1();
        values[legIndex * VALUES_PER_LEG + 1] = estimated.q1();
        values[legIndex * VALUES_PER_LEG + 2] = estimated.i1();
    }

    /**
     * Adds one entry per IIDM measurement that an {@code LfMeasurement} was built from. IIDM
     * measurements that were summed into a bus injection or merged as duplicates all get the values
     * of the resulting {@code LfMeasurement}, the sum or the weighted mean, because the estimation
     * used that value. A zero injection
     * pseudo-measurement has no IIDM measurement and gets no entry.
     */
    private void addMeasurementResults(WlsResult result) {
        for (WlsResult.MeasurementResult measurement : result.getMeasurementResults()) {
            // a bus injection is positive out of its devices, their measurements are positive into them
            boolean injection = measurement.type() == AcEquationType.BUS_TARGET_P || measurement.type() == AcEquationType.BUS_TARGET_Q;
            double sign = injection ? -1 : 1;
            boolean aboveThreshold = Math.abs(measurement.normalizedResidual()) > residualThreshold;
            for (String measurementId : measurement.sourceMeasurementIds()) {
                measurementResults.add(new MeasurementResultImpl(measurementId, sign * measurement.value(),
                        sign * measurement.estimatedValue(), sign * measurement.normalizedResidual(), aboveThreshold));
            }
        }
    }
}
