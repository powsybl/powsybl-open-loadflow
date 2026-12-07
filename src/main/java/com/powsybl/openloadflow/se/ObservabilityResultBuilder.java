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
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ShuntCompensator;
import com.powsybl.iidm.network.Terminal;
import com.powsybl.iidm.network.ThreeSides;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.impl.LfLegBranch;
import com.powsybl.stateestimation.ObservabilityResult;
import com.powsybl.stateestimation.ObservabilityResultImpl;
import com.powsybl.stateestimation.ObservabilityResultImpl.ElementObservabilityImpl;
import com.powsybl.stateestimation.ObservabilityResultImpl.ObservableIslandImpl;
import com.powsybl.stateestimation.ObservabilityResultImpl.QuantityRedundancyImpl;
import com.powsybl.stateestimation.Quantity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Collects the result of the observability analysis of each {@code LfNetwork} into one result of
 * the Core API, which identifies IIDM equipment:
 * <ul>
 *   <li>An island keeps its buses that exist in the IIDM network. Islands are numbered from 1 over
 *       all {@code LfNetwork}s.</li>
 *   <li>A branch is observable when the buses it is connected to are in the same observable island,
 *       and an injection when its bus is in an observable island.</li>
 *   <li>A measurement is redundant when it is not critical. The redundancy of a flow is given to its
 *       branch at the measured side, that of a bus injection to every device that the injection
 *       accounts for, and that of a voltage to every device and shunt compensator of the bus.</li>
 * </ul>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
final class ObservabilityResultBuilder {

    /** A quantity of an equipment. The side is null for an injection and for a voltage. */
    private record MeasuredQuantity(Quantity quantity, ThreeSides side) {
    }

    /** The observability and the redundancies of one IIDM equipment. */
    private static final class Element {

        private boolean observable = true;

        /** Per measured quantity, whether its measurement is redundant. */
        private final Map<MeasuredQuantity, Boolean> redundancies = new LinkedHashMap<>();
    }

    private final Network network;

    private final List<ObservabilityResult.ObservableIsland> islands = new ArrayList<>();

    private final Map<String, Element> elements = new LinkedHashMap<>();

    /** The network is read in its working variant. */
    ObservabilityResultBuilder(Network network) {
        this.network = Objects.requireNonNull(network);
    }

    void add(LfNetwork lfNetwork, List<LfMeasurement> measurements, LfObservabilityResult observability) {
        addIslands(lfNetwork, observability);
        for (LfBranch branch : lfNetwork.getBranches()) {
            equipmentIdOf(branch).ifPresent(id -> getOrCreateElement(id).observable &= isObservable(observability, branch));
        }
        for (LfBus bus : lfNetwork.getBuses()) {
            for (Connectable<?> connectable : iidmInjectionsAt(bus)) {
                getOrCreateElement(connectable.getId()).observable &= observability.getObservableIslandNumber(bus) > 0;
            }
        }
        for (int i = 0; i < measurements.size(); i++) {
            Optional<Boolean> critical = observability.isCritical(i);
            if (critical.isPresent()) {
                addRedundancy(measurements.get(i), !critical.get());
            }
        }
    }

    ObservabilityResult build() {
        List<ObservabilityResult.ElementObservability> elementObservabilities = new ArrayList<>();
        elements.forEach((id, element) -> {
            List<ObservabilityResult.QuantityRedundancy> redundancies = new ArrayList<>();
            element.redundancies.forEach((measured, redundant) ->
                    redundancies.add(new QuantityRedundancyImpl(measured.quantity(), measured.side(), redundant)));
            elementObservabilities.add(new ElementObservabilityImpl(id, element.observable, redundancies));
        });
        return new ObservabilityResultImpl(ObservabilityResult.Status.COMPLETED, "", islands, elementObservabilities);
    }

    private Element getOrCreateElement(String id) {
        return elements.computeIfAbsent(id, ignored -> new Element());
    }

    /** Buses that do not exist in the IIDM network are not in the result, and neither is an island without any other bus. */
    private void addIslands(LfNetwork lfNetwork, LfObservabilityResult observability) {
        for (LfObservabilityResult.Island island : observability.getIslands()) {
            Set<String> busIds = new LinkedHashSet<>();
            for (String busId : island.busIds()) {
                if (!lfNetwork.getBusById(busId).isFictitious()) {
                    busIds.add(busId);
                }
            }
            if (!busIds.isEmpty()) {
                islands.add(new ObservableIslandImpl(islands.size() + 1, island.status(), busIds));
            }
        }
    }

    /** The identifier of the IIDM equipment of a branch, which for a leg is its three-winding transformer. Empty for a switch. */
    private static Optional<String> equipmentIdOf(LfBranch branch) {
        return switch (branch.getBranchType()) {
            case LINE, TRANSFO_2, TIE_LINE, BOUNDARY_LINE -> Optional.of(branch.getId());
            case TRANSFO_3_LEG_1, TRANSFO_3_LEG_2, TRANSFO_3_LEG_3 -> Optional.of(((LfLegBranch) branch).getTwt().getId());
            case SWITCH -> Optional.empty();
        };
    }

    /** Whether the buses that this branch is connected to are in the same observable island. */
    private static boolean isObservable(LfObservabilityResult observability, LfBranch branch) {
        LfBus bus1 = branch.getBus1();
        LfBus bus2 = branch.getBus2();
        if (bus1 != null && bus2 != null) {
            return observability.isObservable(branch);
        }
        LfBus connected = bus1 != null ? bus1 : bus2;
        return connected != null && observability.getObservableIslandNumber(connected) > 0;
    }

    /** The shunt compensators of a bus, and the devices that its bus injection accounts for. */
    private List<Connectable<?>> iidmInjectionsAt(LfBus lfBus) {
        List<Connectable<?>> injections = new ArrayList<>();
        if (lfBus.isFictitious()) {
            return injections;
        }
        Bus bus = network.getVoltageLevel(lfBus.getVoltageLevelId()).getBusView().getBus(lfBus.getId());
        for (Terminal terminal : bus.getConnectedTerminals()) {
            Connectable<?> connectable = terminal.getConnectable();
            if (connectable instanceof ShuntCompensator || MeasurementAggregator.isDevice(connectable)) {
                injections.add(connectable);
            }
        }
        return injections;
    }

    private void addRedundancy(LfMeasurement measurement, boolean redundant) {
        switch (measurement.type()) {
            case BUS_TARGET_V -> iidmInjectionsAt((LfBus) measurement.element())
                    .forEach(connectable -> setRedundancy(connectable.getId(), Quantity.VOLTAGE, null, redundant));
            case BUS_TARGET_P -> addInjectionRedundancy((LfBus) measurement.element(), Quantity.ACTIVE_POWER, redundant);
            case BUS_TARGET_Q -> addInjectionRedundancy((LfBus) measurement.element(), Quantity.REACTIVE_POWER, redundant);
            case BRANCH_TARGET_P1 -> addFlowRedundancy((LfBranch) measurement.element(), Quantity.ACTIVE_POWER, ThreeSides.ONE, redundant);
            case BRANCH_TARGET_Q1 -> addFlowRedundancy((LfBranch) measurement.element(), Quantity.REACTIVE_POWER, ThreeSides.ONE, redundant);
            case BRANCH_TARGET_P2 -> addFlowRedundancy((LfBranch) measurement.element(), Quantity.ACTIVE_POWER, ThreeSides.TWO, redundant);
            case BRANCH_TARGET_Q2 -> addFlowRedundancy((LfBranch) measurement.element(), Quantity.REACTIVE_POWER, ThreeSides.TWO, redundant);
            default -> {
                // the analysis gives no redundancy for a current magnitude
            }
        }
    }

    private void addInjectionRedundancy(LfBus bus, Quantity quantity, boolean redundant) {
        for (Connectable<?> connectable : iidmInjectionsAt(bus)) {
            if (MeasurementAggregator.isDevice(connectable)) {
                setRedundancy(connectable.getId(), quantity, null, redundant);
            }
        }
    }

    /**
     * A boundary line is an injection in IIDM, so its flow has no side. A leg of a three-winding
     * transformer has the star bus at side 2, where IIDM has no measurement.
     */
    private void addFlowRedundancy(LfBranch branch, Quantity quantity, ThreeSides side, boolean redundant) {
        switch (branch.getBranchType()) {
            case LINE, TRANSFO_2, TIE_LINE -> setRedundancy(branch.getId(), quantity, side, redundant);
            case BOUNDARY_LINE -> setFlowRedundancyAtSide1(branch.getId(), quantity, side, null, redundant);
            case TRANSFO_3_LEG_1 -> setFlowRedundancyAtSide1(((LfLegBranch) branch).getTwt().getId(), quantity, side, ThreeSides.ONE, redundant);
            case TRANSFO_3_LEG_2 -> setFlowRedundancyAtSide1(((LfLegBranch) branch).getTwt().getId(), quantity, side, ThreeSides.TWO, redundant);
            case TRANSFO_3_LEG_3 -> setFlowRedundancyAtSide1(((LfLegBranch) branch).getTwt().getId(), quantity, side, ThreeSides.THREE, redundant);
            case SWITCH -> {
                // a switch is not in the result
            }
        }
    }

    private void setFlowRedundancyAtSide1(String equipmentId, Quantity quantity, ThreeSides measuredSide, ThreeSides equipmentSide, boolean redundant) {
        if (measuredSide == ThreeSides.ONE) {
            setRedundancy(equipmentId, quantity, equipmentSide, redundant);
        }
    }

    private void setRedundancy(String equipmentId, Quantity quantity, ThreeSides side, boolean redundant) {
        getOrCreateElement(equipmentId).redundancies.put(new MeasuredQuantity(quantity, side), redundant);
    }
}
