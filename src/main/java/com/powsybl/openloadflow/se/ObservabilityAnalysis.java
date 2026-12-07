/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.stateestimation.ObservabilityResult.IslandStatus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Topological observability analysis. It finds the observable islands of a network from the type
 * and the element of each measurement. It does not use the measured values and solves no
 * equations, so its result does not depend on whether an estimation would converge.
 *
 * <p>The analysis uses the decoupling of active power and angles from reactive power and voltage
 * magnitudes. It does not use:</p>
 * <ul>
 *   <li>current magnitude measurements, which belong to neither decoupled problem;</li>
 *   <li>the shunt admittances of branches and buses, through which reactive power depends weakly on
 *       the voltage magnitudes themselves. An island therefore needs a voltage measurement;</li>
 *   <li>measurements at the connected end of a branch that is open at the other end.</li>
 * </ul>
 *
 * <p>The analysis is conservative. It can classify a bus as not observable although an estimation
 * that includes the bus has a gain matrix that is not singular. The opposite case occurs only for
 * special values of the branch parameters.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public final class ObservabilityAnalysis {

    /** The position of the active problem in the list of decoupled problems given to the island search. */
    private static final int ACTIVE = 0;

    private static final int REACTIVE = 1;

    private final List<LfMeasurement> measurements;

    /** The branches that are connected to two different buses. */
    private final List<LfBranch> connectedBranches = new ArrayList<>();

    /** Per branch of the network, its position in {@code connectedBranches}, or -1. */
    private final int[] connectedBranchIndex;

    /** Per connected branch, the number of its bus at side 1. */
    private final int[] bus1OfBranch;

    private final int[] bus2OfBranch;

    /**
     * Per decoupled problem and per connected branch, the number of flow measurements. The flows at
     * the two sides of a branch count as one quantity, so two such measurements are not critical.
     */
    private final int[][] flowMeasurementCount;

    /** Per decoupled problem and per bus, the number of injection measurements. */
    private final int[][] injectionMeasurementCount;

    /** Per bus, the number of voltage measurements. */
    private final int[] voltageMeasurementCount;

    private final ObservableIslandSearch islandSearch;

    /** Per measurement, whether the estimation of the observable islands uses it. */
    private final boolean[] used;

    private ObservabilityAnalysis(LfNetwork network, List<LfMeasurement> measurements) {
        this.measurements = List.copyOf(measurements);
        int busCount = network.getBuses().size();
        connectedBranchIndex = new int[network.getBranches().size()];
        Arrays.fill(connectedBranchIndex, -1);
        for (LfBranch branch : network.getBranches()) {
            if (branch.getBus1() != null && branch.getBus2() != null && branch.getBus1() != branch.getBus2()) {
                connectedBranchIndex[branch.getNum()] = connectedBranches.size();
                connectedBranches.add(branch);
            }
        }
        bus1OfBranch = connectedBranches.stream().mapToInt(branch -> branch.getBus1().getNum()).toArray();
        bus2OfBranch = connectedBranches.stream().mapToInt(branch -> branch.getBus2().getNum()).toArray();

        flowMeasurementCount = new int[2][connectedBranches.size()];
        injectionMeasurementCount = new int[2][busCount];
        voltageMeasurementCount = new int[busCount];
        for (LfMeasurement measurement : this.measurements) {
            int decoupledProblem = decoupledProblemOf(measurement.type());
            int elementNum = measurement.element().getNum();
            switch (measurement.type()) {
                case BUS_TARGET_V -> voltageMeasurementCount[elementNum]++;
                case BUS_TARGET_P, BUS_TARGET_Q -> injectionMeasurementCount[decoupledProblem][elementNum]++;
                default -> {
                    // a current magnitude is not counted, and neither is a measurement on a branch that is open at one end
                    if (decoupledProblem >= 0 && connectedBranchIndex[elementNum] >= 0) {
                        flowMeasurementCount[decoupledProblem][connectedBranchIndex[elementNum]]++;
                    }
                }
            }
        }
        islandSearch = new ObservableIslandSearch(busCount, bus1OfBranch, bus2OfBranch, List.of(
                new ObservableIslandSearch.MeasuredQuantities(toMeasuredFlags(flowMeasurementCount[ACTIVE]),
                        toMeasuredFlags(injectionMeasurementCount[ACTIVE]), null),
                new ObservableIslandSearch.MeasuredQuantities(toMeasuredFlags(flowMeasurementCount[REACTIVE]),
                        toMeasuredFlags(injectionMeasurementCount[REACTIVE]), toMeasuredFlags(voltageMeasurementCount))));
        used = new boolean[this.measurements.size()];
        for (int i = 0; i < used.length; i++) {
            used[i] = isUsed(this.measurements.get(i));
        }
    }

    /**
     * Runs the analysis without searching for the critical measurements.
     *
     * @param network      the network
     * @param measurements the measurements. Only the type and the element of each measurement are used
     * @return the result of the analysis
     */
    public static LfObservabilityResult analyse(LfNetwork network, List<LfMeasurement> measurements) {
        return analyse(network, measurements, false);
    }

    /**
     * @param network                  the network
     * @param measurements             the measurements. Only the type and the element of each measurement
     *                                 are used
     * @param withCriticalMeasurements whether to also search for the critical measurements, which costs
     *                                 one search per measured quantity
     * @return the result of the analysis
     */
    public static LfObservabilityResult analyse(LfNetwork network, List<LfMeasurement> measurements, boolean withCriticalMeasurements) {
        Objects.requireNonNull(network);
        Objects.requireNonNull(measurements);
        ObservabilityAnalysis analysis = new ObservabilityAnalysis(network, measurements);
        boolean[] busObservable = analysis.islandSearch.getNodeObservable();
        List<LfObservabilityResult.Island> islands = toIslands(network.getBuses(), analysis.connectedBranches,
                analysis.islandSearch.getIslandIndexOfNode(), busObservable);
        List<String> unobservableBranchIds = new ArrayList<>();
        for (int branchIndex = 0; branchIndex < analysis.bus1OfBranch.length; branchIndex++) {
            if (!busObservable[analysis.bus1OfBranch[branchIndex]] || analysis.islandSearch.getBranchBetweenIslands()[branchIndex]) {
                unobservableBranchIds.add(analysis.connectedBranches.get(branchIndex).getId());
            }
        }
        return new LfObservabilityResult(network, islands, unobservableBranchIds, analysis.used,
                withCriticalMeasurements ? analysis.findCriticalMeasurements() : null);
    }

    private static boolean[] toMeasuredFlags(int[] measurementCounts) {
        boolean[] measured = new boolean[measurementCounts.length];
        for (int i = 0; i < measurementCounts.length; i++) {
            measured[i] = measurementCounts[i] > 0;
        }
        return measured;
    }

    private boolean isUsed(LfMeasurement measurement) {
        boolean[] busObservable = islandSearch.getNodeObservable();
        int elementNum = measurement.element().getNum();
        return switch (measurement.type()) {
            case BUS_TARGET_V -> busObservable[elementNum];
            case BUS_TARGET_P, BUS_TARGET_Q -> busObservable[elementNum] && islandSearch.isInjectionKept(elementNum);
            default -> {
                LfBranch branch = (LfBranch) measurement.element();
                int branchIndex = connectedBranchIndex[elementNum];
                if (branchIndex >= 0) {
                    yield busObservable[bus1OfBranch[branchIndex]] && !islandSearch.getBranchBetweenIslands()[branchIndex];
                }
                LfBus connectedBus = branch.getBus1() != null ? branch.getBus1() : branch.getBus2();
                yield connectedBus != null && busObservable[connectedBus.getNum()];
            }
        };
    }

    /**
     * Per measurement, whether it is critical: its quantity is critical in the island search and no
     * other measurement measures the same quantity. Null where the analysis gives no answer.
     */
    private Boolean[] findCriticalMeasurements() {
        Boolean[] critical = new Boolean[measurements.size()];
        for (int i = 0; i < critical.length; i++) {
            LfMeasurement measurement = measurements.get(i);
            int decoupledProblem = decoupledProblemOf(measurement.type());
            int elementNum = measurement.element().getNum();
            if (!used[i] || decoupledProblem < 0) {
                continue;
            }
            switch (measurement.type()) {
                case BUS_TARGET_V -> critical[i] = islandSearch.getCriticalQuantities(REACTIVE).level()[elementNum]
                        && voltageMeasurementCount[elementNum] == 1;
                case BUS_TARGET_P, BUS_TARGET_Q -> critical[i] = islandSearch.getCriticalQuantities(decoupledProblem).injection()[elementNum]
                        && injectionMeasurementCount[decoupledProblem][elementNum] == 1;
                default -> {
                    int branchIndex = connectedBranchIndex[elementNum];
                    if (branchIndex >= 0) {
                        critical[i] = islandSearch.getCriticalQuantities(decoupledProblem).flow()[branchIndex]
                                && flowMeasurementCount[decoupledProblem][branchIndex] == 1;
                    }
                }
            }
        }
        return critical;
    }

    /** The decoupled problem that a measurement of this type belongs to, or -1 for a current magnitude. */
    private static int decoupledProblemOf(AcEquationType type) {
        return switch (type) {
            case BUS_TARGET_P, BRANCH_TARGET_P1, BRANCH_TARGET_P2 -> ACTIVE;
            case BUS_TARGET_Q, BRANCH_TARGET_Q1, BRANCH_TARGET_Q2, BUS_TARGET_V -> REACTIVE;
            default -> -1;
        };
    }

    /**
     * Builds the islands of the result from the islands of the search. An observable island is kept
     * as it is. Buses that are not observable and that are connected to each other form one island.
     * The method also chooses the reference bus of each observable island.
     */
    private static List<LfObservabilityResult.Island> toIslands(List<LfBus> buses, List<LfBranch> connectedBranches, int[] islandIndexOfBus,
                                                                boolean[] busObservable) {
        int busCount = buses.size();
        // a disjoint-set structure over the buses: the buses of one island of the result have the same root
        int[] parent = new int[busCount];
        Arrays.setAll(parent, bus -> bus);
        int[] firstBusOfIsland = new int[busCount];
        Arrays.fill(firstBusOfIsland, -1);
        for (int bus = 0; bus < busCount; bus++) {
            if (busObservable[bus]) {
                if (firstBusOfIsland[islandIndexOfBus[bus]] < 0) {
                    firstBusOfIsland[islandIndexOfBus[bus]] = bus;
                }
                parent[bus] = firstBusOfIsland[islandIndexOfBus[bus]];
            }
        }
        for (LfBranch branch : connectedBranches) {
            int bus1 = branch.getBus1().getNum();
            int bus2 = branch.getBus2().getNum();
            if (!busObservable[bus1] && !busObservable[bus2]) {
                parent[MeasurementForest.findRoot(parent, bus1)] = MeasurementForest.findRoot(parent, bus2);
            }
        }

        List<List<LfBus>> busesOfIsland = new ArrayList<>();
        int[] islandIndexOfRoot = new int[busCount];
        Arrays.fill(islandIndexOfRoot, -1);
        for (LfBus bus : buses) {
            int root = MeasurementForest.findRoot(parent, bus.getNum());
            if (islandIndexOfRoot[root] < 0) {
                islandIndexOfRoot[root] = busesOfIsland.size();
                busesOfIsland.add(new ArrayList<>());
            }
            busesOfIsland.get(islandIndexOfRoot[root]).add(bus);
        }
        List<LfObservabilityResult.Island> islands = new ArrayList<>(busesOfIsland.size());
        for (List<LfBus> islandBuses : busesOfIsland) {
            boolean islandObservable = busObservable[islandBuses.get(0).getNum()];
            String referenceBusId = null;
            if (islandObservable) {
                referenceBusId = islandBuses.stream().filter(LfBus::isReference).findFirst().orElse(islandBuses.get(0)).getId();
            }
            islands.add(new LfObservabilityResult.Island(islands.size() + 1,
                    islandObservable ? IslandStatus.OBSERVABLE : IslandStatus.NON_OBSERVABLE,
                    islandBuses.stream().map(LfBus::getId).toList(), referenceBusId));
        }
        return islands;
    }
}
