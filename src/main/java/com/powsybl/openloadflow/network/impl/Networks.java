/**
 * Copyright (c) 2019, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network.impl;

import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.util.HypotheticalTopology;
import com.powsybl.iidm.network.util.TopologyHypothesis;
import com.powsybl.openloadflow.graph.GraphConnectivity;
import com.powsybl.openloadflow.network.*;

import java.util.*;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public final class Networks {

    private static final String PROPERTY_V = "v";
    private static final String PROPERTY_ANGLE = "angle";

    private Networks() {
    }

    private static <T extends Injection<T>> void resetInjectionsState(Iterable<T> injections) {
        for (T injection : injections) {
            injection.getTerminal().setP(Double.NaN)
                    .setQ(Double.NaN);
        }
    }

    public static void resetState(Network network) {
        for (Bus b : network.getBusView().getBuses()) {
            b.setV(Double.NaN)
                    .setAngle(Double.NaN);
        }
        for (Branch<?> b : network.getBranches()) {
            b.getTerminal1().setP(Double.NaN)
                    .setQ(Double.NaN);
            b.getTerminal2().setP(Double.NaN)
                    .setQ(Double.NaN);
        }
        for (ThreeWindingsTransformer twt : network.getThreeWindingsTransformers()) {
            twt.getLeg1().getTerminal().setP(Double.NaN)
                    .setQ(Double.NaN);
            twt.getLeg2().getTerminal().setP(Double.NaN)
                    .setQ(Double.NaN);
            twt.getLeg3().getTerminal().setP(Double.NaN)
                    .setQ(Double.NaN);
        }
        for (ShuntCompensator sc : network.getShuntCompensators()) {
            sc.getTerminal().setP(Double.NaN)
                    .setQ(Double.NaN);
        }
        resetInjectionsState(network.getGenerators());
        resetInjectionsState(network.getStaticVarCompensators());
        resetInjectionsState(network.getVscConverterStations());
        resetInjectionsState(network.getLoads());
        resetInjectionsState(network.getLccConverterStations());
        resetInjectionsState(network.getBatteries());
        resetInjectionsState(network.getBoundaryLines());

        for (DcBus dcb : network.getDcBuses()) {
            dcb.setV(Double.NaN);
        }
        for (DcLine dcl : network.getDcLines()) {
            dcl.unsetSolvedValues();
        }
        for (VoltageSourceConverter vsc : network.getVoltageSourceConverters()) {
            vsc.unsetSolvedValues();
        }
    }

    private static double getDoubleProperty(Identifiable<?> identifiable, String name) {
        Objects.requireNonNull(identifiable);
        String value = identifiable.getProperty(name);
        return value != null ? Double.parseDouble(value) : Double.NaN;
    }

    private static void setDoubleProperty(Identifiable<?> identifiable, String name, double value) {
        Objects.requireNonNull(identifiable);
        if (Double.isNaN(value)) {
            identifiable.removeProperty(name);
        } else {
            identifiable.setProperty(name, Double.toString(value));
        }
    }

    public static double getPropertyV(Identifiable<?> identifiable) {
        return getDoubleProperty(identifiable, PROPERTY_V);
    }

    public static void setPropertyV(Identifiable<?> identifiable, double v) {
        setDoubleProperty(identifiable, PROPERTY_V, v);
    }

    public static double getPropertyAngle(Identifiable<?> identifiable) {
        return getDoubleProperty(identifiable, PROPERTY_ANGLE);
    }

    public static void setPropertyAngle(Identifiable<?> identifiable, double angle) {
        setDoubleProperty(identifiable, PROPERTY_ANGLE, angle);
    }

    public static double zeroIfNan(double value) {
        return Double.isNaN(value) ? 0.0 : value;
    }

    public static List<LfNetwork> load(Network network, SlackBusSelector slackBusSelector) {
        return LfNetwork.load(network, new LfNetworkLoaderImpl(), slackBusSelector);
    }

    public static List<LfNetwork> load(Network network, LfNetworkParameters parameters) {
        return LfNetwork.load(network, new LfNetworkLoaderImpl(), parameters);
    }

    public static List<LfNetwork> load(Network network, LfNetworkParameters parameters, ReportNode reportNode) {
        return LfNetwork.load(network, new LfNetworkLoaderImpl(), parameters, reportNode);
    }

    public static List<LfNetwork> load(Network network, LfTopoConfig topoConfig, LfNetworkParameters parameters, ReportNode reportNode) {
        return LfNetwork.load(network, new LfNetworkLoaderImpl(), topoConfig, parameters, reportNode);
    }

    private static Set<String> retainAndCloseNecessarySwitches(Network network, LfTopoConfig topoConfig) {
        network.getSwitchStream()
                .filter(sw -> sw.getVoltageLevel().getTopologyKind() == TopologyKind.NODE_BREAKER)
                .forEach(sw -> sw.setRetained(false));
        topoConfig.getSwitchesToOpen().stream()
                .filter(sw -> sw.getVoltageLevel().getTopologyKind() == TopologyKind.NODE_BREAKER)
                .forEach(sw -> sw.setRetained(true));
        topoConfig.getSwitchesToClose().stream()
                .filter(sw -> sw.getVoltageLevel().getTopologyKind() == TopologyKind.NODE_BREAKER)
                .forEach(sw -> sw.setRetained(true));

        Set<String> closedBranchesOrSwitches = new LinkedHashSet<>();
        topoConfig.getSwitchesToClose().forEach(sw -> {
            sw.setOpen(false);
            closedBranchesOrSwitches.add(sw.getId());
        }); // in order to be present in the network.
        topoConfig.getBranchIdsToClose().stream().map(network::getBranch).forEach(branch -> {
            branch.getTerminal1().connect();
            branch.getTerminal2().connect();
            closedBranchesOrSwitches.add(branch.getId());
        }); // in order to be present in the network.
        return closedBranchesOrSwitches;
    }

    private static void restoreInitialTopology(LfNetwork network, Set<String> switchAndBranchIdsToClose, LfNetworkParameters networkParameters) {
        var connectivity = network.getConnectivity();
        connectivity.startTemporaryChanges();
        Set<String> toRemove = new HashSet<>();
        switchAndBranchIdsToClose.forEach(id -> {
            LfBranch branch = network.getBranchById(id);
            if (branch != null) {
                connectivity.removeEdge(branch);
                network.addConnectivityRemovedBranch(branch);
                toRemove.add(id);
            }
        });
        switchAndBranchIdsToClose.removeAll(toRemove);

        Set<LfBus> removedBuses = connectivity.getVerticesRemovedFromMainComponent();
        removedBuses.forEach(bus -> bus.setDisabled(true));
        Set<LfBranch> removedBranches = new HashSet<>(connectivity.getEdgesRemovedFromMainComponent());
        // we should manage branches open at one side.
        for (LfBus bus : removedBuses) {
            bus.getBranches().stream().filter(b -> !b.isConnectedAtBothSides()).forEach(removedBranches::add);
        }
        removedBranches.forEach(branch -> branch.setDisabled(true));

        for (LfHvdc hvdc : network.getHvdcs()) {
            if (isIsolatedBusForHvdc(hvdc.getBus1(), connectivity) || isIsolatedBusForHvdc(hvdc.getBus2(), connectivity)) {
                hvdc.setDisabled(true);
                hvdc.getConverterStation1().setTargetP(0.0);
                hvdc.getConverterStation2().setTargetP(0.0);
            }
        }
    }

    private static void addSwitchToOperateByAutomationSystem(Network network, LfTopoConfig topoConfig, OverloadManagementSystem.SwitchTripping tripping) {
        Switch aSwitch = network.getSwitch(tripping.getSwitchToOperateId());
        if (aSwitch != null) {
            if (tripping.isOpenAction()) {
                topoConfig.getSwitchesToOpen().add(aSwitch);
            } else {
                topoConfig.getSwitchesToClose().add(aSwitch);
            }
        }
    }

    private static void addBranchToOperateByAutomationSystem(Network network, LfTopoConfig topoConfig, OverloadManagementSystem.BranchTripping tripping) {
        Branch<?> branch = network.getBranch(tripping.getBranchToOperateId());
        if (branch != null && !tripping.isOpenAction()
                && !branch.getTerminal1().isConnected() && !branch.getTerminal2().isConnected()) {
            topoConfig.getBranchIdsToClose().add(branch.getId());
        }
    }

    private static void addElementsToOperateByAutomationSystem(Network network, LfTopoConfig topoConfig) {
        for (Substation substation : network.getSubstations()) {
            for (OverloadManagementSystem system : substation.getOverloadManagementSystems()) {
                system.getTrippings()
                        .forEach(tripping -> {
                            if (tripping.getType() == OverloadManagementSystem.Tripping.Type.SWITCH_TRIPPING) {
                                addSwitchToOperateByAutomationSystem(network, topoConfig, (OverloadManagementSystem.SwitchTripping) tripping);
                            } else if (tripping.getType() == OverloadManagementSystem.Tripping.Type.BRANCH_TRIPPING) {
                                addBranchToOperateByAutomationSystem(network, topoConfig, (OverloadManagementSystem.BranchTripping) tripping);
                            } else if (tripping.getType() == OverloadManagementSystem.Tripping.Type.THREE_WINDINGS_TRANSFORMER_TRIPPING) {
                                // TODO
                            }
                        });
            }
        }
    }

    public static LfNetworkList loadWithReconnectableElements(Network network, LfTopoConfig topoConfig, LfNetworkParameters networkParameters,
                                                              ReportNode reportNode) {
        return loadWithReconnectableElements(network, topoConfig, networkParameters, reportNode, false);
    }

    /**
     * Loads the LF networks with the switches which may be operated and the branches which may be closed during the
     * simulation. The network is <b>not modified</b> and no variant is created: the LF networks are built on the
     * hypothetical topology the network would have with these switches retained and closed and these branches
     * connected.
     */
    public static LfNetworkList loadWithReconnectableElements(Network network, LfTopoConfig topoConfig, LfNetworkParameters networkParameters,
                                                              ReportNode reportNode, boolean keepForPermanentContingency) {
        LfTopoConfig modifiedTopoConfig = getModifiedTopoConfig(network, topoConfig, networkParameters);
        if (!modifiedTopoConfig.isBreaker() && modifiedTopoConfig.getBranchIdsToClose().isEmpty()) {
            return new LfNetworkList(load(network, topoConfig, networkParameters, reportNode));
        }
        if (!networkParameters.isBreakers() && modifiedTopoConfig.isBreaker()) {
            throw new PowsyblException("LF networks have to be built from bus/breaker view");
        }

        // the topology the network would have with all the switches that could be open or closed retained, and with
        // the switches and the branches that could be closed during the simulation closed
        TopologyHypothesis.Builder hypothesisBuilder = TopologyHypothesis.builder();
        Set<String> retainedSwitchIds = new HashSet<>();
        Set<String> closedBranchesOrSwitches = new LinkedHashSet<>();
        modifiedTopoConfig.getSwitchesToOpen().forEach(sw -> retainedSwitchIds.add(sw.getId()));
        modifiedTopoConfig.getSwitchesToClose().forEach(sw -> {
            retainedSwitchIds.add(sw.getId());
            hypothesisBuilder.withSwitchOpen(sw.getId(), false);
            closedBranchesOrSwitches.add(sw.getId());
        });
        modifiedTopoConfig.getBranchIdsToClose().stream().map(network::getBranch).forEach(branch -> {
            hypothesisBuilder.withTerminalConnected(branch.getTerminal1(), true);
            hypothesisBuilder.withTerminalConnected(branch.getTerminal2(), true);
            closedBranchesOrSwitches.add(branch.getId());
        });
        TopologyHypothesis hypothesis = hypothesisBuilder.build();
        HypotheticalTopology topology = networkParameters.isBreakers()
                ? HypotheticalTopology.computeBusBreakerView(network, hypothesis, sw -> retainedSwitchIds.contains(sw.getId()))
                : HypotheticalTopology.compute(network, hypothesis);

        // the topology is the one of the LF networks of this thread until the list is closed
        HypotheticalTopology previousTopology = HYPOTHETICAL_TOPOLOGY.get();
        HYPOTHETICAL_TOPOLOGY.set(topology);
        try {
            // save IDs before restoreInitialTopology mutates the set
            List<String> permanentContingencyBranchIds = keepForPermanentContingency
                    ? new ArrayList<>(closedBranchesOrSwitches)
                    : Collections.emptyList();

            List<LfNetwork> lfNetworks = load(network, modifiedTopoConfig, networkParameters, reportNode);

            if (!keepForPermanentContingency && !closedBranchesOrSwitches.isEmpty()) {
                for (LfNetwork lfNetwork : lfNetworks) {
                    // disable all buses and branches not connected to main component (because of switch to close)
                    restoreInitialTopology(lfNetwork, closedBranchesOrSwitches, networkParameters);
                }
            }
            return new LfNetworkList(lfNetworks, new HypotheticalTopologyCleaner(topology, previousTopology), permanentContingencyBranchIds);
        } catch (RuntimeException e) {
            restoreTopology(topology, previousTopology);
            throw e;
        }
    }

    // the hypothetical topology the LF networks of the current thread are built on (null if it is the one of the network)
    private static final ThreadLocal<HypotheticalTopology> HYPOTHETICAL_TOPOLOGY = new ThreadLocal<>();

    /**
     * Stops using, in the current thread, the hypothetical topology of LF networks which are closed by another thread
     */
    public static void stopUsingHypotheticalTopology() {
        HYPOTHETICAL_TOPOLOGY.remove();
    }

    private static void restoreTopology(HypotheticalTopology topology, HypotheticalTopology previousTopology) {
        if (HYPOTHETICAL_TOPOLOGY.get() == topology) {
            if (previousTopology != null) {
                HYPOTHETICAL_TOPOLOGY.set(previousTopology);
            } else {
                HYPOTHETICAL_TOPOLOGY.remove();
            }
        }
    }

    /**
     * Stops using a hypothetical topology when the LF networks built on it are closed
     */
    private record HypotheticalTopologyCleaner(HypotheticalTopology topology, HypotheticalTopology previousTopology) implements LfNetworkList.VariantCleaner {

        @Override
        public void clean() {
            restoreTopology(topology, previousTopology);
        }

        @Override
        public String getTmpVariantId() {
            return null; // no variant is created
        }
    }

    /**
     * The hypothetical topology to read the given view of the network in, null if it has to be read in the network
     */
    private static HypotheticalTopology getHypotheticalTopology(Network network, boolean breakers) {
        // the network is not compared to the one of the topology: the same network may be seen through different
        // objects (a network given by the caller may be a wrapper of the one its voltage levels give)
        HypotheticalTopology topology = HYPOTHETICAL_TOPOLOGY.get();
        if (topology == null) {
            return null;
        }
        if (topology.isBusBreakerView() == breakers) {
            return topology;
        }
        // a bus/breaker view also gives the bus view; a bus view does not give the bus/breaker view
        return breakers ? null : topology.getBusViewTopology();
    }

    private static LfTopoConfig getModifiedTopoConfig(Network network, LfTopoConfig topoConfig, LfNetworkParameters networkParameters) {
        if (networkParameters.isSimulateAutomationSystems()) {
            LfTopoConfig modifiedTopoConfig = new LfTopoConfig(topoConfig);
            addElementsToOperateByAutomationSystem(network, modifiedTopoConfig);
            if (modifiedTopoConfig.isBreaker()) {
                networkParameters.setBreakers(true);
            }
            return modifiedTopoConfig;
        }
        return topoConfig;
    }

    /**
     * The switches of the bus/breaker view the LF networks are built on
     */
    public static List<Switch> getBusBreakerViewSwitches(Network network) {
        HypotheticalTopology topology = getHypotheticalTopology(network, true);
        List<Switch> switches = new ArrayList<>();
        if (topology != null) {
            topology.getSwitchIds().forEach(switchId -> switches.add(network.getSwitch(switchId)));
        } else {
            for (VoltageLevel vl : network.getVoltageLevels()) {
                vl.getBusBreakerView().getSwitches().forEach(switches::add);
            }
        }
        return switches;
    }

    public static Bus getSwitchBus1(Switch sw) {
        HypotheticalTopology topology = getHypotheticalTopology(sw.getVoltageLevel().getNetwork(), true);
        return topology != null ? topology.getSwitchBus1(sw.getId()).orElse(null) : sw.getVoltageLevel().getBusBreakerView().getBus1(sw.getId());
    }

    public static Bus getSwitchBus2(Switch sw) {
        HypotheticalTopology topology = getHypotheticalTopology(sw.getVoltageLevel().getNetwork(), true);
        return topology != null ? topology.getSwitchBus2(sw.getId()).orElse(null) : sw.getVoltageLevel().getBusBreakerView().getBus2(sw.getId());
    }

    /**
     * Whether a switch is open in the topology the LF networks are built on
     */
    public static boolean isOpen(Switch sw) {
        HypotheticalTopology topology = getHypotheticalTopology(sw.getVoltageLevel().getNetwork(), true);
        return topology != null ? topology.isOpen(sw) : sw.isOpen();
    }

    /**
     * Whether a terminal is connected in the topology the LF networks are built on
     */
    public static boolean isConnected(Terminal terminal, boolean breakers) {
        return getBus(terminal, breakers) != null;
    }

    public static LfNetworkList loadWithReconnectableElements(Network network, LfTopoConfig topoConfig, LfNetworkParameters networkParameters,
                                                              LfNetworkList.VariantProvider variantProvider, LfNetworkList.VariantCleanerFactory variantCleanerFactory, ReportNode reportNode) {
        return loadWithReconnectableElements(network, topoConfig, networkParameters, variantProvider, variantCleanerFactory, reportNode, false);
    }

    public static LfNetworkList loadWithReconnectableElements(Network network, LfTopoConfig topoConfig, LfNetworkParameters networkParameters,
                                                              LfNetworkList.VariantProvider variantProvider, LfNetworkList.VariantCleanerFactory variantCleanerFactory, ReportNode reportNode,
                                                              boolean keepForPermanentContingency) {
        LfTopoConfig modifiedTopoConfig;
        if (networkParameters.isSimulateAutomationSystems()) {
            modifiedTopoConfig = new LfTopoConfig(topoConfig);
            addElementsToOperateByAutomationSystem(network, modifiedTopoConfig);
            if (modifiedTopoConfig.isBreaker()) {
                networkParameters.setBreakers(true);
            }
        } else {
            modifiedTopoConfig = topoConfig;
        }
        if (!modifiedTopoConfig.isBreaker() && modifiedTopoConfig.getBranchIdsToClose().isEmpty()) {
            return new LfNetworkList(load(network, topoConfig, networkParameters, reportNode));
        } else {
            if (!networkParameters.isBreakers() && modifiedTopoConfig.isBreaker()) {
                throw new PowsyblException("LF networks have to be built from bus/breaker view");
            }

            // create a temporary working variant to build LF networks
            String workingVariantId = network.getVariantManager().getWorkingVariantId();
            String tmpVariantId = variantProvider.getTmpVariantId(workingVariantId);

            // retain in topology all switches that could be open or close
            // and close switches that could be closed during the simulation
            Set<String> closedBranchesOrSwitches = retainAndCloseNecessarySwitches(network, modifiedTopoConfig);

            // save IDs before restoreInitialTopology mutates the set
            List<String> permanentContingencyBranchIds = keepForPermanentContingency
                    ? new ArrayList<>(closedBranchesOrSwitches)
                    : Collections.emptyList();

            List<LfNetwork> lfNetworks = load(network, modifiedTopoConfig, networkParameters, reportNode);

            if (!keepForPermanentContingency && !closedBranchesOrSwitches.isEmpty()) {
                for (LfNetwork lfNetwork : lfNetworks) {
                    // disable all buses and branches not connected to main component (because of switch to close)
                    restoreInitialTopology(lfNetwork, closedBranchesOrSwitches, networkParameters);
                }
            }

            LfNetworkList.VariantCleaner variantCleaner = variantCleanerFactory.create(network, workingVariantId, tmpVariantId);
            return new LfNetworkList(lfNetworks, variantCleaner, permanentContingencyBranchIds);
        }
    }

    public static Iterable<Bus> getBuses(Network network, boolean breaker) {
        HypotheticalTopology topology = getHypotheticalTopology(network, breaker);
        if (topology != null) {
            return new ArrayList<>(topology.getBuses());
        }
        return breaker ? network.getBusBreakerView().getBuses()
                       : network.getBusView().getBuses();
    }

    public static Iterable<DcBus> getDcBuses(Network network) {
        return network.getDcBuses();
    }

    public static Bus getBus(Terminal terminal, boolean breakers) {
        HypotheticalTopology topology = getHypotheticalTopology(terminal.getVoltageLevel().getNetwork(), breakers);
        if (topology != null) {
            return topology.getBus(terminal).orElse(null);
        }
        return breakers ? terminal.getBusBreakerView().getBus()
                        : terminal.getBusView().getBus();
    }

    public static DcBus getDcBus(DcTerminal terminal) {
        return terminal.getDcBus();
    }

    public static boolean isIsolatedBusForHvdc(LfBus bus, GraphConnectivity<LfBus, LfBranch> connectivity) {
        // used only for hvdc lines.
        // this criteria can be improved later depending on use case
        return connectivity.getConnectedComponent(bus).size() == 1 && bus.getNonFictitiousLoadTargetP() == 0.0
                && bus.getGenerators().stream().noneMatch(LfGeneratorImpl.class::isInstance);
    }

    public static boolean isIsolatedBusForHvdc(LfBus bus, Set<LfBus> disabledBuses) {
        // used only for hvdc lines for DC sensitivity analysis where we don't have the connectivity.
        // this criteria can be improved later depending on use case
        return disabledBuses.contains(bus) && bus.getNonFictitiousLoadTargetP() == 0.0
                && bus.getGenerators().stream().noneMatch(LfGeneratorImpl.class::isInstance);
    }

    public static Optional<Terminal> getEquipmentRegulatingTerminal(Network network, String equipmentId) {
        Objects.requireNonNull(network);
        Objects.requireNonNull(equipmentId);
        Identifiable<?> identifiable = network.getIdentifiable(equipmentId);
        if (identifiable != null) {
            return getEquipmentRegulatingTerminal(identifiable);
        }
        return Optional.empty();
    }

    public static Optional<Terminal> getEquipmentRegulatingTerminal(Identifiable<?> identifiable) {
        Objects.requireNonNull(identifiable);
        return switch (identifiable.getType()) {
            case TWO_WINDINGS_TRANSFORMER -> {
                RatioTapChanger rtc = ((TwoWindingsTransformer) identifiable).getRatioTapChanger();
                if (rtc != null && rtc.isRegulating()) {
                    yield Optional.ofNullable(rtc.getRegulatingTerminal());
                }
                yield Optional.empty();
            }
            case THREE_WINDINGS_TRANSFORMER -> {
                for (ThreeWindingsTransformer.Leg leg : ((ThreeWindingsTransformer) identifiable).getLegs()) {
                    RatioTapChanger rtc = leg.getRatioTapChanger();
                    if (rtc != null && rtc.isRegulating()) {
                        yield Optional.ofNullable(rtc.getRegulatingTerminal());
                    }
                }
                yield Optional.empty();
            }
            case GENERATOR -> Optional.of(((Generator) identifiable).getRegulatingTerminal());
            case BATTERY -> Optional.of(((Battery) identifiable).getRegulatingTerminal());
            case SHUNT_COMPENSATOR -> Optional.of(((ShuntCompensator) identifiable).getRegulatingTerminal());
            case STATIC_VAR_COMPENSATOR -> Optional.of(((StaticVarCompensator) identifiable).getRegulatingTerminal());
            case HVDC_CONVERTER_STATION -> ((HvdcConverterStation<?>) identifiable).getHvdcType() == HvdcConverterStation.HvdcType.VSC
                    ? Optional.of(((VscConverterStation) identifiable).getTerminal()) // local regulation only
                    : Optional.empty();
            default -> Optional.empty();
        };
    }
}
