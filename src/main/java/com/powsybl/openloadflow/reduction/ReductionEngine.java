/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.reduction;

import com.powsybl.iidm.network.*;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.impl.LfBranchImpl;
import com.powsybl.openloadflow.network.impl.LfLegBranch;
import com.powsybl.openloadflow.network.impl.LfTieLineBranch;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The Reduction engine.
 *
 * <p>Perform a network reduction, keeping the zone of interest (the internal zone) preserved
 * and replacing the external area with calculated equivalents.</p>
 *
 * @author Romain Courtier {@literal <romain.courtier at rte-france.com>}
 */
public final class ReductionEngine {

    /**
     * Create a new ReductionEngine instance for performing network reduction.
     *
     */
    private ReductionEngine() {
    }

    /**
     * Reduce the network, removing the external part and replacing it with equivalents
     * calculated using the Ward reduction method.
     *
     * @param wardEquivalent The {@link WardEquivalent} model.
     * @param equivalentSuffix The suffix to append to the equivalent names.
     * @return a {@link ReductionChanges} record containing the list of removed voltage levels and added equivalents.
     */
    public static ReductionChanges reduce(WardEquivalent wardEquivalent, String equivalentSuffix) {
        // Retrieve the zones decomposition
        ZoneDecomposition zones = wardEquivalent.getZones();

        String suffix = equivalentSuffix == null ? "" : equivalentSuffix;

        // Init list of reduction changes
        // Retrieve now the list of voltage levels and substations to remove as the following operations may invalidate buses
        Map<LfBus, String> boundaryBusToVoltageLevel = zones.getBoundaryBuses().stream()
            .collect(Collectors.toMap(Function.identity(), LfBus::getVoltageLevelId));

        List<VoltageLevel> voltageLevelsToRemove = Stream.concat(zones.getBoundaryBuses().stream(), zones.getExternalBuses().stream())
            .map(b -> zones.getNetwork().getVoltageLevel(b.getVoltageLevelId()))
            .distinct()
            .toList();
        List<Substation> internalSubstations = getBusesSubstations(zones.getInternalBuses(), zones.getNetwork());
        List<Substation> boundarySubstations = getBusesSubstations(zones.getBoundaryBuses(), zones.getNetwork());
        List<Substation> externalSubstations = getBusesSubstations(zones.getExternalBuses(), zones.getNetwork());
        List<Substation> substationsToRemove = externalSubstations.stream()
            .filter(s -> !boundarySubstations.contains(s) && !internalSubstations.contains(s))
            .toList();

        // Create new voltage levels for boundary buses
        for (LfBus boundaryBus : zones.getBoundaryBuses()) {
            String newVlId = boundaryBusToVoltageLevel.get(boundaryBus) + suffix;
            VoltageLevel newVl = zones.getNetwork().getVoltageLevel(newVlId);
            if (newVl == null) {
                Substation boundarySubstation = zones.getNetwork().getVoltageLevel(boundaryBus.getVoltageLevelId()).getNullableSubstation();
                VoltageLevelAdder vlAdder;
                if (boundarySubstation != null) {
                    vlAdder = boundarySubstation.newVoltageLevel();
                } else {
                    vlAdder = zones.getNetwork().newVoltageLevel();
                }
                newVl = vlAdder.setId(newVlId)
                    .setNominalV(boundaryBus.getNominalV())
                    .setTopologyKind(TopologyKind.BUS_BREAKER)
                    .add();
            }

            Bus newBus = newVl.getBusBreakerView().newBus()
                .setId(getBusId(boundaryBus, suffix))
                .add();

            // Move the internal-boundary branches to the new bus on the boundary side
            boundaryBus.getBranches().forEach(b -> moveBranch(b, newBus, zones.getNetwork(), zones.getLfNetwork(), zones.getInternalBuses()));
        }

        // Remove external branches, voltage levels and substations
        zones.getLfNetwork().getBranches().stream()
            .filter(b -> !zones.getInternalBuses().contains(b.getBus1())
                && !zones.getInternalBuses().contains(b.getBus2()))
            .forEach(b -> removeBranch(b, zones.getNetwork()));
        voltageLevelsToRemove.forEach(VoltageLevel::remove);
        substationsToRemove.forEach(Substation::remove);

        // Add equivalents
        List<Line> addedLines = addEquivalentBranches(wardEquivalent.getEquivalentBranches(), zones.getNetwork(), suffix);
        List<ShuntCompensator> addedShuntCompensators = addEquivalentShunts(wardEquivalent.getEquivalentShunts(), zones.getNetwork(), suffix);
        List<Generator> addedGenerators = addEquivalentInjections(wardEquivalent.getEquivalentInjections(), zones.getNetwork(), suffix);

        return new ReductionChanges(voltageLevelsToRemove, addedLines, addedShuntCompensators, addedGenerators);
    }

    private static String getBusId(LfBus lfBus, String suffix) {
        return lfBus.getId() + suffix;
    }

    private static List<Substation> getBusesSubstations(List<LfBus> buses, Network network) {
        return buses.stream()
            .map(b -> network.getVoltageLevel(b.getVoltageLevelId()))
            .map(VoltageLevel::getNullableSubstation)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
    }

    private static void moveBranch(LfBranch lfBranch, Bus newBus, Network network, LfNetwork lfNetwork, List<LfBus> internalBuses) {
        // Check if the branch is connecting an internal bus to a boundary bus.
        Terminal boundaryTerminal = null;
        if (lfBranch instanceof LfBranchImpl) {
            Branch<?> branch = network.getBranch(lfBranch.getId());
            if (internalBuses.contains(lfBranch.getBus1())) {
                boundaryTerminal = branch.getTerminal2();
            } else if (internalBuses.contains(lfBranch.getBus2())) {
                boundaryTerminal = branch.getTerminal1();
            }
        } else if (lfBranch instanceof LfLegBranch legBranch
            && lfNetwork.getBranchesByOriginalId(legBranch.getTwt().getId()).stream().anyMatch(
                l -> internalBuses.contains(l.getBus1()))) {
            boundaryTerminal = legBranch.getTwt().getLeg(legBranch.getOriginalSide().orElseThrow()).getTerminal();
        } else if (lfBranch instanceof LfTieLineBranch tieLineBranch) {
            TieLine tieLine = network.getTieLine(tieLineBranch.getId());
            if (internalBuses.contains(tieLineBranch.getBus1())) {
                boundaryTerminal = tieLine.getTerminal2();
            } else if (internalBuses.contains(tieLineBranch.getBus2())) {
                boundaryTerminal = tieLine.getTerminal1();
            }
        }

        // If that is the case, move the branch terminal on the boundary side to the new bus.
        if (boundaryTerminal != null) {
            boundaryTerminal.getBusBreakerView().moveConnectable(newBus.getId(), boundaryTerminal.isConnected());
        }
    }

    private static void removeBranch(LfBranch lfBranch, Network network) {
        // Remove the given branch from the network
        if (lfBranch instanceof LfLegBranch legBranch) {
            ThreeWindingsTransformer tw3 = network.getThreeWindingsTransformer(legBranch.getTwt().getId());
            // The three-winding transformer may have already been removed from another leg branch
            if (tw3 != null) {
                tw3.remove();
            }
        } else if (lfBranch instanceof LfBranchImpl) {
            network.getConnectable(lfBranch.getId()).remove();
        } else if (lfBranch instanceof LfTieLineBranch) {
            network.getTieLine(lfBranch.getId()).remove();
        }
    }

    private static List<Line> addEquivalentBranches(List<EquivalentBranch> equivalentBranches, Network network, String suffix) {
        // Add equivalent branches to the network
        List<Line> addedLines = new ArrayList<>();

        for (EquivalentBranch equivalentBranch : equivalentBranches) {
            double ySquare = equivalentBranch.g * equivalentBranch.g + equivalentBranch.b * equivalentBranch.b;
            if (ySquare == 0.0) {
                continue;
            }

            Bus bus1 = network.getBusBreakerView().getBus(getBusId(equivalentBranch.bus1, suffix));
            Bus bus2 = network.getBusBreakerView().getBus(getBusId(equivalentBranch.bus2, suffix));

            Line line = network.newLine()
                .setId(equivalentBranch.bus1.getId() + "-" + equivalentBranch.bus2.getId() + "-branch" + suffix)
                .setName("Equivalent branch " + equivalentBranch.bus1.getId() + "-" + equivalentBranch.bus2.getId())
                .setEquivalent(true)
                .setR(equivalentBranch.g / ySquare)
                .setX(-equivalentBranch.b / ySquare)
                .setVoltageLevel1(bus1.getVoltageLevel().getId())
                .setBus1(bus1.getId())
                .setVoltageLevel2(bus2.getVoltageLevel().getId())
                .setBus2(bus2.getId())
                .add();

            addedLines.add(line);
        }

        return addedLines;
    }

    private static List<ShuntCompensator> addEquivalentShunts(List<EquivalentShunt> equivalentShunts, Network network, String suffix) {
        // Add equivalent shunts to the network
        List<ShuntCompensator> addedShuntCompensators = new ArrayList<>();

        for (EquivalentShunt equivalentShunt : equivalentShunts) {
            Bus bus = network.getBusBreakerView().getBus(getBusId(equivalentShunt.bus, suffix));

            ShuntCompensator shunt = bus.getVoltageLevel().newShuntCompensator()
                .setId(equivalentShunt.bus.getId() + "-shunt" + suffix)
                .setName("Equivalent shunt " + equivalentShunt.bus.getId())
                .setEquivalent(true)
                .setSectionCount(1)
                .newLinearModel()
                    .setMaximumSectionCount(1)
                    .setBPerSection(equivalentShunt.b)
                    .setGPerSection(equivalentShunt.g)
                    .add()
                .setBus(bus.getId())
                .add();

            addedShuntCompensators.add(shunt);
        }

        return addedShuntCompensators;
    }

    private static List<Generator> addEquivalentInjections(List<EquivalentInjection> equivalentInjections, Network network, String suffix) {
        // Add equivalent injections to the network
        List<Generator> addedGenerators = new ArrayList<>();

        for (EquivalentInjection equivalentInjection : equivalentInjections) {
            Bus bus = network.getBusBreakerView().getBus(getBusId(equivalentInjection.bus, suffix));

            Generator generator = bus.getVoltageLevel().newGenerator()
                .setId(equivalentInjection.bus.getId() + "-injection" + suffix)
                .setName("Equivalent injection " + equivalentInjection.bus.getId())
                .setEquivalent(true)
                .setMinP(-Double.MAX_VALUE)
                .setMaxP(Double.MAX_VALUE)
                .setTargetP(equivalentInjection.p)
                .setLocalTargetQ(equivalentInjection.q)
                .setBus(bus.getId())
                .add();

            addedGenerators.add(generator);
        }

        return addedGenerators;
    }

    /**
     * An equivalent branch in the network.
     *
     * @param bus1 The first {@link LfBus} of the branch.
     * @param bus2 The second {@link LfBus} of the branch.
     * @param g The series conductance of the branch.
     * @param b The series susceptance of the branch.
     */
    public record EquivalentBranch(LfBus bus1, LfBus bus2, double g, double b) {
    }

    /**
     * An equivalent shunt in the network.
     *
     * @param bus The bus of the shunt.
     * @param g The shunt conductance.
     * @param b The shunt susceptance.
     */
    public record EquivalentShunt(LfBus bus, double g, double b) {
    }

    /**
     * An equivalent injection in the network.
     *
     * @param bus The bus of the injection.
     * @param p The active power of the injection.
     * @param q The reactive power of the injection.
     */
    public record EquivalentInjection(LfBus bus, double p, double q) {
    }

    /**
     * The changes made to the network during the reduction.
     *
     * @param removedVoltageLevels The list of {@link VoltageLevel} removed from the network.
     * @param addedLines The list of {@link Line} added to the network.
     * @param addedShuntCompensators The list of {@link ShuntCompensator} added to the network.
     * @param addedGenerators The list of {@link Generator} added to the network.
     */
    public record ReductionChanges(List<VoltageLevel> removedVoltageLevels, List<Line> addedLines, List<ShuntCompensator> addedShuntCompensators, List<Generator> addedGenerators) {
    }

}
