/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
class ObservableIslandSearchTest {

    private static final double ZERO_TOLERANCE = 1e-7;

    /** An array of this size that is true at these indices. */
    private static boolean[] flagsAt(int size, int... indices) {
        boolean[] flags = new boolean[size];
        for (int index : indices) {
            flags[index] = true;
        }
        return flags;
    }

    /** Runs the search on the active problem alone, which needs no level. */
    private static ObservableIslandSearch searchActiveProblem(int nodeCount, int[] node1OfBranch, int[] node2OfBranch, boolean[] flow, boolean[] injection) {
        return new ObservableIslandSearch(nodeCount, node1OfBranch, node2OfBranch, List.of(new ObservableIslandSearch.MeasuredQuantities(flow, injection, null)));
    }

    @Test
    void oneInjectionDoesNotMakeItsTwoBranchesObservable() {
        // 0 - 1 - 2 with the injection at 1: one equation for two angle differences
        ObservableIslandSearch search = searchActiveProblem(3, new int[] {0, 1}, new int[] {1, 2}, flagsAt(2), flagsAt(3, 1));

        assertArrayEquals(new boolean[] {true, true}, search.getBranchBetweenIslands());
        assertArrayEquals(new int[] {0, 1, 2}, search.getIslandIndexOfNode());
    }

    @Test
    void injectionsAtAllNodesButOneMakeAMeshedNetworkObservable() {
        // a square with one diagonal
        int[] node1OfBranch = {0, 1, 2, 3, 0};
        int[] node2OfBranch = {1, 2, 3, 0, 2};
        ObservableIslandSearch search = searchActiveProblem(4, node1OfBranch, node2OfBranch, flagsAt(5), flagsAt(4, 0, 1, 2));

        assertArrayEquals(new boolean[5], search.getBranchBetweenIslands());
        assertArrayEquals(new int[4], search.getIslandIndexOfNode());
        assertArrayEquals(new boolean[] {true, true, true, false}, search.getCriticalQuantities(0).injection(),
                "three injections for three angle differences, so every injection is critical");
    }

    @Test
    void anInjectionMakesItsSecondBranchObservableWhenTheFlowOnTheFirstIsMeasured() {
        // 0 - 1 - 2 - 3: flows on 0-1 and 1-2, and an injection at 2, which includes the flow on 2-3
        ObservableIslandSearch search = searchActiveProblem(4, new int[] {0, 1, 2}, new int[] {1, 2, 3}, flagsAt(3, 0, 1), flagsAt(4, 2));

        assertArrayEquals(new boolean[] {false, false, false}, search.getBranchBetweenIslands(),
                "two flows and the injection at 2 make three equations for three angle differences");
        assertTrue(search.isInjectionKept(2));
    }

    @Test
    void doesNotKeepAnInjectionAtTheEndOfAnUnobservableBranch() {
        // 0 - 1 - 2 - 3: a flow on 0-1, and an injection at 2, which is one equation for the two flows on 1-2 and 2-3
        ObservableIslandSearch search = searchActiveProblem(4, new int[] {0, 1, 2}, new int[] {1, 2, 3}, flagsAt(3, 0), flagsAt(4, 2));

        assertArrayEquals(new boolean[] {false, true, true}, search.getBranchBetweenIslands());
        assertFalse(search.isInjectionKept(2));
        assertArrayEquals(new int[] {0, 0, 1, 2}, search.getIslandIndexOfNode());
    }

    @Test
    void aFlowThatClosesACycleIsNotCritical() {
        int[] node1OfBranch = {0, 1, 2};
        int[] node2OfBranch = {1, 2, 0};

        ObservableIslandSearch tree = searchActiveProblem(3, node1OfBranch, node2OfBranch, flagsAt(3, 0, 1), flagsAt(3));
        assertArrayEquals(new boolean[] {true, true, false}, tree.getCriticalQuantities(0).flow());

        ObservableIslandSearch loop = searchActiveProblem(3, node1OfBranch, node2OfBranch, flagsAt(3, 0, 1, 2), flagsAt(3));
        assertArrayEquals(new boolean[3], loop.getCriticalQuantities(0).flow());
    }

    @Test
    void magnitudesAreNotObservableWithoutALevelMeasurement() {
        int[] node1OfBranch = {0, 1};
        int[] node2OfBranch = {1, 2};
        ObservableIslandSearch.MeasuredQuantities withoutLevel = new ObservableIslandSearch.MeasuredQuantities(flagsAt(2, 0, 1), flagsAt(3), flagsAt(3));
        ObservableIslandSearch.MeasuredQuantities withLevel = new ObservableIslandSearch.MeasuredQuantities(flagsAt(2, 0, 1), flagsAt(3), flagsAt(3, 1));

        ObservableIslandSearch searchWithoutLevel = new ObservableIslandSearch(3, node1OfBranch, node2OfBranch, List.of(withoutLevel));
        assertArrayEquals(new boolean[3], searchWithoutLevel.getNodeObservable());
        assertArrayEquals(new boolean[2], searchWithoutLevel.getBranchBetweenIslands(), "the magnitude differences between the nodes are still observable");

        ObservableIslandSearch searchWithLevel = new ObservableIslandSearch(3, node1OfBranch, node2OfBranch, List.of(withLevel));
        assertArrayEquals(new boolean[] {true, true, true}, searchWithLevel.getNodeObservable());
        assertArrayEquals(new boolean[] {false, true, false}, searchWithLevel.getCriticalQuantities(0).level(), "the only level measurement is critical");
    }

    @Test
    void aNodeIsObservableOnlyWhenItIsObservableInBothProblems() {
        // 0 - 1 - 2: active flows on both branches, reactive flow on the first only, voltage at 0
        int[] node1OfBranch = {0, 1};
        int[] node2OfBranch = {1, 2};
        ObservableIslandSearch search = new ObservableIslandSearch(3, node1OfBranch, node2OfBranch, List.of(
                new ObservableIslandSearch.MeasuredQuantities(flagsAt(2, 0, 1), flagsAt(3), null),
                new ObservableIslandSearch.MeasuredQuantities(flagsAt(2, 0), flagsAt(3), flagsAt(3, 0))));

        assertArrayEquals(new boolean[] {false, true}, search.getBranchBetweenIslands());
        assertArrayEquals(new int[] {0, 0, 1}, search.getIslandIndexOfNode());
        assertArrayEquals(new boolean[] {true, true, false}, search.getNodeObservable());
    }

    /**
     * Checks the island search against a numerical computation. The null space of the linearized
     * measurement model with random branch parameters contains every state change that the measured
     * quantities cannot detect. A branch is observable when no such state change alters the
     * difference between its two ends.
     */
    @Test
    void agreesWithTheRankOfTheMeasurementModelOnRandomNetworks() {
        Random random = new Random(20261126);
        int splitNetworkCount = 0;
        for (int trial = 0; trial < 3000; trial++) {
            // every tenth trial is a larger network, in which the trees of the forests have many nodes
            int nodeCount = trial % 10 == 0 ? 12 + random.nextInt(24) : 2 + random.nextInt(9);
            int branchCount = 1 + random.nextInt(2 * nodeCount);
            int[] node1OfBranch = new int[branchCount];
            int[] node2OfBranch = new int[branchCount];
            for (int branch = 0; branch < branchCount; branch++) {
                node1OfBranch[branch] = random.nextInt(nodeCount);
                do {
                    node2OfBranch[branch] = random.nextInt(nodeCount);
                } while (node2OfBranch[branch] == node1OfBranch[branch]);
            }
            double flowShare = random.nextDouble();
            double injectionShare = random.nextDouble();
            boolean[] flow = new boolean[branchCount];
            boolean[] injection = new boolean[nodeCount];
            boolean[] level = trial % 2 == 0 ? null : new boolean[nodeCount];
            for (int branch = 0; branch < branchCount; branch++) {
                flow[branch] = random.nextDouble() < flowShare;
            }
            for (int node = 0; node < nodeCount; node++) {
                injection[node] = random.nextDouble() < injectionShare;
                if (level != null) {
                    level[node] = random.nextDouble() < 0.2;
                }
            }
            String trialDescription = "trial " + trial + ": branches " + Arrays.toString(node1OfBranch) + " to " + Arrays.toString(node2OfBranch)
                    + ", flows " + Arrays.toString(flow) + ", injections " + Arrays.toString(injection) + ", levels " + Arrays.toString(level);

            ObservableIslandSearch search = new ObservableIslandSearch(nodeCount, node1OfBranch, node2OfBranch,
                    List.of(new ObservableIslandSearch.MeasuredQuantities(flow, injection, level)));
            boolean[] expectedUnobservableBranch = new boolean[branchCount];
            ObservableIslandSearch.CriticalQuantities expectedCritical = new ObservableIslandSearch.CriticalQuantities(new boolean[branchCount], new boolean[nodeCount], new boolean[nodeCount]);
            boolean[] expectedObservable = computeNumericalObservability(nodeCount, node1OfBranch, node2OfBranch, flow, injection, level, expectedUnobservableBranch, expectedCritical, random);

            assertArrayEquals(expectedUnobservableBranch, search.getBranchBetweenIslands(), trialDescription);
            assertArrayEquals(expectedObservable, search.getNodeObservable(), trialDescription);
            assertArrayEquals(expectedCritical.flow(), search.getCriticalQuantities(0).flow(), "flows whose loss lowers the rank, " + trialDescription);
            assertArrayEquals(expectedCritical.injection(), search.getCriticalQuantities(0).injection(), "injections whose loss lowers the rank, " + trialDescription);
            assertArrayEquals(expectedCritical.level(), search.getCriticalQuantities(0).level(), "levels whose loss lowers the rank, " + trialDescription);
            splitNetworkCount += Arrays.stream(search.getIslandIndexOfNode()).max().orElse(0) > 0 && !allTrue(expectedUnobservableBranch) ? 1 : 0;
        }
        assertTrue(splitNetworkCount > 300, "the trials must include networks that split into islands of more than one node, had " + splitNetworkCount);
    }

    private static boolean allTrue(boolean[] flags) {
        for (boolean flag : flags) {
            if (!flag) {
                return false;
            }
        }
        return true;
    }

    private static boolean[] computeNumericalObservability(int nodeCount, int[] node1OfBranch, int[] node2OfBranch, boolean[] flow, boolean[] injection,
                                                   boolean[] level, boolean[] expectedUnobservableBranch, ObservableIslandSearch.CriticalQuantities expectedCritical, Random random) {
        double[] susceptance = new double[node1OfBranch.length];
        for (int branch = 0; branch < susceptance.length; branch++) {
            susceptance[branch] = 0.5 + random.nextDouble();
        }
        List<double[]> nullSpace;
        List<double[]> rows;
        List<boolean[]> criticalFlagsOfRow = new ArrayList<>();
        List<Integer> indexOfRow = new ArrayList<>();
        boolean foundUnobservableBranch;
        do {
            rows = new ArrayList<>();
            criticalFlagsOfRow.clear();
            indexOfRow.clear();
            for (int branch = 0; branch < node1OfBranch.length; branch++) {
                if (flow[branch] && !expectedUnobservableBranch[branch]) {
                    double[] row = new double[nodeCount];
                    row[node1OfBranch[branch]] += susceptance[branch];
                    row[node2OfBranch[branch]] -= susceptance[branch];
                    rows.add(row);
                    criticalFlagsOfRow.add(expectedCritical.flow());
                    indexOfRow.add(branch);
                }
            }
            for (int node = 0; node < nodeCount; node++) {
                double[] row = new double[nodeCount];
                boolean used = injection[node];
                for (int branch = 0; branch < node1OfBranch.length; branch++) {
                    if (node1OfBranch[branch] == node || node2OfBranch[branch] == node) {
                        used &= !expectedUnobservableBranch[branch];
                        int other = node1OfBranch[branch] == node ? node2OfBranch[branch] : node1OfBranch[branch];
                        row[node] += susceptance[branch];
                        row[other] -= susceptance[branch];
                    }
                }
                if (used) {
                    rows.add(row);
                    criticalFlagsOfRow.add(expectedCritical.injection());
                    indexOfRow.add(node);
                }
                if (level != null && level[node]) {
                    double[] levelRow = new double[nodeCount];
                    levelRow[node] = 1;
                    rows.add(levelRow);
                    criticalFlagsOfRow.add(expectedCritical.level());
                    indexOfRow.add(node);
                }
            }
            nullSpace = nullSpace(rows, nodeCount);
            foundUnobservableBranch = false;
            for (int branch = 0; branch < node1OfBranch.length; branch++) {
                for (double[] state : nullSpace) {
                    if (!expectedUnobservableBranch[branch] && Math.abs(state[node1OfBranch[branch]] - state[node2OfBranch[branch]]) > ZERO_TOLERANCE) {
                        expectedUnobservableBranch[branch] = true;
                        foundUnobservableBranch = true;
                    }
                }
            }
        } while (foundUnobservableBranch);
        for (int row = 0; row < rows.size(); row++) {
            List<double[]> without = new ArrayList<>(rows);
            without.remove(row);
            criticalFlagsOfRow.get(row)[indexOfRow.get(row)] = nullSpace(without, nodeCount).size() > nullSpace.size();
        }
        boolean[] expectedObservable = new boolean[nodeCount];
        Arrays.fill(expectedObservable, true);
        if (level != null) {
            for (double[] state : nullSpace) {
                for (int node = 0; node < nodeCount; node++) {
                    expectedObservable[node] &= Math.abs(state[node]) < ZERO_TOLERANCE;
                }
            }
        }
        return expectedObservable;
    }

    /** A basis of the null space of the rows, computed by Gauss-Jordan elimination with row pivoting. */
    private static List<double[]> nullSpace(List<double[]> rows, int columnCount) {
        double[][] matrix = rows.stream().map(double[]::clone).toArray(double[][]::new);
        int[] pivotRowOfColumn = new int[columnCount];
        Arrays.fill(pivotRowOfColumn, -1);
        int rank = 0;
        for (int column = 0; column < columnCount && rank < matrix.length; column++) {
            int best = rank;
            for (int row = rank + 1; row < matrix.length; row++) {
                if (Math.abs(matrix[row][column]) > Math.abs(matrix[best][column])) {
                    best = row;
                }
            }
            if (Math.abs(matrix[best][column]) < ZERO_TOLERANCE) {
                continue;
            }
            double[] swap = matrix[rank];
            matrix[rank] = matrix[best];
            matrix[best] = swap;
            double pivot = matrix[rank][column];
            for (int c = 0; c < columnCount; c++) {
                matrix[rank][c] /= pivot;
            }
            for (int row = 0; row < matrix.length; row++) {
                double factor = matrix[row][column];
                if (row != rank && factor != 0) {
                    for (int c = 0; c < columnCount; c++) {
                        matrix[row][c] -= factor * matrix[rank][c];
                    }
                }
            }
            pivotRowOfColumn[column] = rank++;
        }
        List<double[]> basis = new ArrayList<>();
        for (int free = 0; free < columnCount; free++) {
            if (pivotRowOfColumn[free] >= 0) {
                continue;
            }
            double[] state = new double[columnCount];
            state[free] = 1;
            for (int column = 0; column < columnCount; column++) {
                if (pivotRowOfColumn[column] >= 0) {
                    state[column] = -matrix[pivotRowOfColumn[column]][free];
                }
            }
            basis.add(state);
        }
        assertEquals(columnCount - rank, basis.size());
        return basis;
    }
}
