/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation;

import gnu.trove.list.array.TIntArrayList;

import java.util.Arrays;
import java.util.List;

/**
 * Splits a network into islands and finds the observable ones. The search uses the measured
 * quantities and the elements they are measured at. It does not use the measured values.
 *
 * <p>Active and reactive quantities are analyzed separately, as two decoupled problems with the
 * same structure. A flow relates the two ends of its branch. An injection relates its node to all
 * neighboring nodes. In one decoupled problem, a set of nodes is observable when its branches
 * contain a spanning tree in which each branch is assigned a different measured quantity.
 * {@link MeasurementForest} finds such trees.</p>
 *
 * <p>In the reactive problem, flows and injections give only the differences between voltage
 * magnitudes. The voltage magnitude of a node is called its level. A measured level connects its
 * node to an additional ground node, and only the nodes of the tree that contains the ground node
 * are observable in this problem.</p>
 *
 * <p>A branch between two trees is unobservable. A flow that is measured on such a branch is
 * removed, and so is an injection at one of its ends, which includes the unknown flow of that
 * branch. The forests are then computed again, until no more branches become unobservable. The
 * branches that are left connect the nodes into islands. An island is observable when it also has
 * a measured level for each decoupled problem that needs one.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
final class ObservableIslandSearch {

    /**
     * The measured quantities of one decoupled problem.
     *
     * @param flow      per branch, whether its flow is measured
     * @param injection per node, whether its injection is measured
     * @param level     per node, whether its level is measured. Null when the problem needs no level
     */
    record MeasuredQuantities(boolean[] flow, boolean[] injection, boolean[] level) {
    }

    /**
     * The measured quantities without which the forest of one decoupled problem would be smaller.
     *
     * @param flow      per branch, whether its flow is critical
     * @param injection per node, whether its injection is critical
     * @param level     per node, whether its level is critical
     */
    record CriticalQuantities(boolean[] flow, boolean[] injection, boolean[] level) {
    }

    private final int nodeCount;

    private final int[] node1OfBranch;

    private final int[] node2OfBranch;

    private final List<MeasuredQuantities> measuredQuantitiesOfProblem;

    private final TIntArrayList[] branchesAtNode;

    private final boolean[] branchBetweenIslands;

    private final int[] islandIndexOfNode;

    private final boolean[] nodeObservable;

    private final DecoupledProblemForest[] forests;

    private final CriticalQuantities[] criticalQuantities;

    /** The branches are given by their two ends, and each decoupled problem by its measured quantities. */
    ObservableIslandSearch(int nodeCount, int[] node1OfBranch, int[] node2OfBranch, List<MeasuredQuantities> measuredQuantitiesOfProblem) {
        this.nodeCount = nodeCount;
        this.node1OfBranch = node1OfBranch;
        this.node2OfBranch = node2OfBranch;
        this.measuredQuantitiesOfProblem = measuredQuantitiesOfProblem;
        branchesAtNode = new TIntArrayList[nodeCount];
        for (int node = 0; node < nodeCount; node++) {
            branchesAtNode[node] = new TIntArrayList(4);
        }
        for (int branch = 0; branch < node1OfBranch.length; branch++) {
            if (node1OfBranch[branch] != node2OfBranch[branch]) {
                branchesAtNode[node1OfBranch[branch]].add(branch);
                branchesAtNode[node2OfBranch[branch]].add(branch);
            }
        }
        branchBetweenIslands = new boolean[node1OfBranch.length];
        nodeObservable = new boolean[nodeCount];
        forests = new DecoupledProblemForest[measuredQuantitiesOfProblem.size()];
        criticalQuantities = new CriticalQuantities[measuredQuantitiesOfProblem.size()];
        islandIndexOfNode = split();
    }

    private int[] split() {
        boolean foundUnobservableBranch = true;
        while (foundUnobservableBranch) {
            foundUnobservableBranch = false;
            for (int problem = 0; problem < forests.length; problem++) {
                forests[problem] = new DecoupledProblemForest(measuredQuantitiesOfProblem.get(problem));
                int[] treeOfNode = forests[problem].computeTreeOfEachNode();
                for (int branch = 0; branch < node1OfBranch.length; branch++) {
                    if (!branchBetweenIslands[branch] && treeOfNode[node1OfBranch[branch]] != treeOfNode[node2OfBranch[branch]]) {
                        branchBetweenIslands[branch] = true;
                        foundUnobservableBranch = true;
                    }
                }
            }
        }

        Arrays.fill(nodeObservable, true);
        int groundNode = nodeCount;
        for (int problem = 0; problem < forests.length; problem++) {
            if (measuredQuantitiesOfProblem.get(problem).level() != null) {
                int[] treeOfNode = forests[problem].computeTreeOfEachNode();
                for (int node = 0; node < nodeCount; node++) {
                    nodeObservable[node] &= treeOfNode[node] == treeOfNode[groundNode];
                }
            }
        }

        // the branches that are not between two islands connect the nodes of each island
        int[] parent = new int[nodeCount];
        Arrays.setAll(parent, node -> node);
        for (int branch = 0; branch < node1OfBranch.length; branch++) {
            if (!branchBetweenIslands[branch]) {
                parent[MeasurementForest.findRoot(parent, node1OfBranch[branch])] = MeasurementForest.findRoot(parent, node2OfBranch[branch]);
            }
        }
        int[] islandIndexOfRoot = new int[nodeCount];
        Arrays.fill(islandIndexOfRoot, -1);
        int[] islandIndex = new int[nodeCount];
        int islandCount = 0;
        for (int node = 0; node < nodeCount; node++) {
            int root = MeasurementForest.findRoot(parent, node);
            if (islandIndexOfRoot[root] < 0) {
                islandIndexOfRoot[root] = islandCount++;
            }
            islandIndex[node] = islandIndexOfRoot[root];
        }
        return islandIndex;
    }

    /** Whether the search keeps the injection of a node, if it is measured: no branch at the node is between two islands. */
    boolean isInjectionKept(int node) {
        TIntArrayList branches = branchesAtNode[node];
        for (int i = 0; i < branches.size(); i++) {
            if (branchBetweenIslands[branches.getQuick(i)]) {
                return false;
            }
        }
        return true;
    }

    /** The index of the island of each node, from 0. An island can be observable or not, see {@link #getNodeObservable()}. */
    int[] getIslandIndexOfNode() {
        return islandIndexOfNode;
    }

    /** Per node, whether the node is observable in every decoupled problem. */
    boolean[] getNodeObservable() {
        return nodeObservable;
    }

    /** Per branch, whether its two ends are in different islands. */
    boolean[] getBranchBetweenIslands() {
        return branchBetweenIslands;
    }

    /** The critical quantities of the decoupled problem at this position. They are computed at the first call, with one search per measured quantity. */
    CriticalQuantities getCriticalQuantities(int problem) {
        if (criticalQuantities[problem] == null) {
            criticalQuantities[problem] = forests[problem].findCriticalQuantities();
        }
        return criticalQuantities[problem];
    }

    /** The forest of one decoupled problem, without the branches between two islands, and the number that it gives to each measured quantity. */
    private final class DecoupledProblemForest {

        private final MeasurementForest forest;

        /** Per branch, the number of its flow quantity, or -1 when the flow is not measured or not kept. */
        private final int[] quantityOfFlow = new int[node1OfBranch.length];

        private final int[] quantityOfInjection = new int[nodeCount];

        private final int[] quantityOfLevel = new int[nodeCount];

        private DecoupledProblemForest(MeasuredQuantities measured) {
            Arrays.fill(quantityOfFlow, -1);
            Arrays.fill(quantityOfInjection, -1);
            Arrays.fill(quantityOfLevel, -1);
            TIntArrayList node1OfCandidate = new TIntArrayList();
            TIntArrayList node2OfCandidate = new TIntArrayList();
            TIntArrayList quantityOfCandidate = new TIntArrayList();
            int quantityCount = 0;
            // flows and levels come first: each has one candidate only, so the greedy pass of the forest adds each of them unless it closes a cycle
            for (int branch = 0; branch < node1OfBranch.length; branch++) {
                if (measured.flow()[branch] && !branchBetweenIslands[branch] && node1OfBranch[branch] != node2OfBranch[branch]) {
                    quantityOfFlow[branch] = quantityCount++;
                    node1OfCandidate.add(node1OfBranch[branch]);
                    node2OfCandidate.add(node2OfBranch[branch]);
                    quantityOfCandidate.add(quantityOfFlow[branch]);
                }
            }
            boolean withLevel = measured.level() != null;
            int groundNode = nodeCount;
            for (int node = 0; withLevel && node < nodeCount; node++) {
                if (measured.level()[node]) {
                    quantityOfLevel[node] = quantityCount++;
                    node1OfCandidate.add(node);
                    node2OfCandidate.add(groundNode);
                    quantityOfCandidate.add(quantityOfLevel[node]);
                }
            }
            for (int node = 0; node < nodeCount; node++) {
                if (measured.injection()[node] && isInjectionKept(node)) {
                    quantityOfInjection[node] = quantityCount++;
                    TIntArrayList branches = branchesAtNode[node];
                    for (int i = 0; i < branches.size(); i++) {
                        int branch = branches.getQuick(i);
                        node1OfCandidate.add(node1OfBranch[branch]);
                        node2OfCandidate.add(node2OfBranch[branch]);
                        quantityOfCandidate.add(quantityOfInjection[node]);
                    }
                }
            }
            forest = new MeasurementForest(nodeCount + (withLevel ? 1 : 0), node1OfCandidate.toArray(), node2OfCandidate.toArray(),
                    quantityOfCandidate.toArray(), quantityCount);
        }

        /** The number of the tree of each node, and of the ground node after them when the problem has a level. */
        private int[] computeTreeOfEachNode() {
            return forest.computeTreeOfEachNode();
        }

        private CriticalQuantities findCriticalQuantities() {
            boolean[] flow = new boolean[node1OfBranch.length];
            boolean[] injection = new boolean[nodeCount];
            boolean[] level = new boolean[nodeCount];
            for (int branch = 0; branch < flow.length; branch++) {
                flow[branch] = quantityOfFlow[branch] >= 0 && forest.isCritical(quantityOfFlow[branch]);
            }
            for (int node = 0; node < nodeCount; node++) {
                injection[node] = quantityOfInjection[node] >= 0 && forest.isCritical(quantityOfInjection[node]);
                level[node] = quantityOfLevel[node] >= 0 && forest.isCritical(quantityOfLevel[node]);
            }
            return new CriticalQuantities(flow, injection, level);
        }
    }
}
