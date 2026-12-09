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

/**
 * A forest with the largest possible number of candidates, in which each candidate has a measured
 * quantity of its own. A candidate is a pair of two nodes and a measured quantity that relates them.
 * A flow has one candidate, the branch that it is measured on. An injection has one candidate for
 * each branch at its node. A measured level has one candidate, between its node and the ground node.
 * The nodes of one tree of the forest are observable relative to each other in one decoupled
 * problem.
 *
 * <p>A set of candidates without a cycle is independent in a graphic matroid. A set that uses no
 * quantity twice is independent in a partition matroid. The forest is a largest set that is
 * independent in both. It is computed with shortest augmenting paths in the exchange graph.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
final class MeasurementForest {

    private static final int UNVISITED = -2;

    private static final int SOURCE = -1;

    private final int nodeCount;

    private final int[] node1OfCandidate;

    private final int[] node2OfCandidate;

    /** The quantity that each candidate would use. */
    private final int[] quantityOfCandidate;

    private final boolean[] inForest;

    /** The forest candidate that uses each quantity, or -1 when the quantity is free. */
    private final int[] candidateOfQuantity;

    /** Per quantity, whether it is temporarily excluded, to test whether it is critical. */
    private final boolean[] quantityExcluded;

    /** The forest candidates at each node. */
    private final TIntArrayList[] forestCandidatesAtNode;

    /** All candidates, grouped by node. The group of a node starts at the position that {@code firstCandidateAtNode} gives. */
    private final int[] candidatesAtNode;

    private final int[] firstCandidateAtNode;

    /** Per node, the stamp of the part from which {@link #markSmallerPartOf} last reached it. Each call uses two new stamps. */
    private final int[] partStamp;

    private int stamp;

    /** The nodes that the last call of {@link #markSmallerPartOf} reached from each end of its candidate. */
    private final int[][] partNodes;

    private int smallerPartSize;

    private int smallerPartStamp;

    /** The candidates are given by their two ends and by the number of the quantity that each of them would use. */
    MeasurementForest(int nodeCount, int[] node1OfCandidate, int[] node2OfCandidate, int[] quantityOfCandidate, int quantityCount) {
        this.nodeCount = nodeCount;
        this.node1OfCandidate = node1OfCandidate;
        this.node2OfCandidate = node2OfCandidate;
        this.quantityOfCandidate = quantityOfCandidate;
        int candidateCount = node1OfCandidate.length;
        inForest = new boolean[candidateCount];
        candidateOfQuantity = new int[quantityCount];
        Arrays.fill(candidateOfQuantity, -1);
        quantityExcluded = new boolean[quantityCount];
        forestCandidatesAtNode = new TIntArrayList[nodeCount];
        for (int node = 0; node < nodeCount; node++) {
            forestCandidatesAtNode[node] = new TIntArrayList(2);
        }
        firstCandidateAtNode = new int[nodeCount + 1];
        for (int candidate = 0; candidate < candidateCount; candidate++) {
            firstCandidateAtNode[node1OfCandidate[candidate] + 1]++;
            firstCandidateAtNode[node2OfCandidate[candidate] + 1]++;
        }
        for (int node = 0; node < nodeCount; node++) {
            firstCandidateAtNode[node + 1] += firstCandidateAtNode[node];
        }
        candidatesAtNode = new int[2 * candidateCount];
        int[] nextPosition = Arrays.copyOf(firstCandidateAtNode, nodeCount);
        for (int candidate = 0; candidate < candidateCount; candidate++) {
            candidatesAtNode[nextPosition[node1OfCandidate[candidate]]++] = candidate;
            candidatesAtNode[nextPosition[node2OfCandidate[candidate]]++] = candidate;
        }
        partStamp = new int[nodeCount];
        partNodes = new int[2][nodeCount];
        growGreedily();
        while (augment()) {
            // each pass adds one candidate
        }
    }

    /** Adds every candidate that can be added, in order. Few augmenting paths are then needed. */
    private void growGreedily() {
        int[] parent = new int[nodeCount];
        Arrays.setAll(parent, node -> node);
        for (int candidate = 0; candidate < node1OfCandidate.length; candidate++) {
            int root1 = findRoot(parent, node1OfCandidate[candidate]);
            int root2 = findRoot(parent, node2OfCandidate[candidate]);
            if (candidateOfQuantity[quantityOfCandidate[candidate]] < 0 && root1 != root2) {
                parent[root1] = root2;
                add(candidate);
            }
        }
    }

    /** Finds the root of the set of a node in a disjoint-set structure, and compresses the path to it. */
    static int findRoot(int[] parent, int node) {
        int root = node;
        while (parent[root] != root) {
            root = parent[root];
        }
        int current = node;
        while (parent[current] != root) {
            int next = parent[current];
            parent[current] = root;
            current = next;
        }
        return root;
    }

    private void add(int candidate) {
        inForest[candidate] = true;
        candidateOfQuantity[quantityOfCandidate[candidate]] = candidate;
        forestCandidatesAtNode[node1OfCandidate[candidate]].add(candidate);
        forestCandidatesAtNode[node2OfCandidate[candidate]].add(candidate);
    }

    private void remove(int candidate) {
        inForest[candidate] = false;
        candidateOfQuantity[quantityOfCandidate[candidate]] = -1;
        forestCandidatesAtNode[node1OfCandidate[candidate]].remove(candidate);
        forestCandidatesAtNode[node2OfCandidate[candidate]].remove(candidate);
    }

    private int otherEnd(int candidate, int node) {
        return node1OfCandidate[candidate] == node ? node2OfCandidate[candidate] : node1OfCandidate[candidate];
    }

    /** Computes the number of the tree of each node. Trees are numbered from 0. */
    int[] computeTreeOfEachNode() {
        int[] treeOfNode = new int[nodeCount];
        Arrays.fill(treeOfNode, -1);
        int[] stack = new int[nodeCount];
        int treeCount = 0;
        for (int start = 0; start < nodeCount; start++) {
            if (treeOfNode[start] >= 0) {
                continue;
            }
            int top = 0;
            stack[top++] = start;
            treeOfNode[start] = treeCount;
            while (top > 0) {
                int node = stack[--top];
                TIntArrayList forestCandidates = forestCandidatesAtNode[node];
                for (int i = 0; i < forestCandidates.size(); i++) {
                    int other = otherEnd(forestCandidates.getQuick(i), node);
                    if (treeOfNode[other] < 0) {
                        treeOfNode[other] = treeCount;
                        stack[top++] = other;
                    }
                }
            }
            treeCount++;
        }
        return treeOfNode;
    }

    /**
     * Whether the forest would be smaller without this quantity. The call can exchange candidates of
     * the forest, but the forest keeps its size.
     */
    boolean isCritical(int quantity) {
        int forestCandidate = candidateOfQuantity[quantity];
        if (forestCandidate < 0) {
            return false;
        }
        remove(forestCandidate);
        quantityExcluded[quantity] = true;
        boolean replaced = reconnectWithAFreeQuantity(forestCandidate) || augment();
        quantityExcluded[quantity] = false;
        if (!replaced) {
            add(forestCandidate);
        }
        return !replaced;
    }

    /**
     * Adds a candidate that has a free quantity and connects the two ends of a candidate that was
     * just removed, if there is one. This costs less than {@link #augment()}.
     */
    private boolean reconnectWithAFreeQuantity(int removedCandidate) {
        int[] part = markSmallerPartOf(removedCandidate);
        for (int i = 0; i < smallerPartSize; i++) {
            int node = part[i];
            for (int position = firstCandidateAtNode[node]; position < firstCandidateAtNode[node + 1]; position++) {
                int candidate = candidatesAtNode[position];
                if (isAvailable(candidate) && candidateOfQuantity[quantityOfCandidate[candidate]] < 0
                        && partStamp[otherEnd(candidate, node)] != smallerPartStamp) {
                    add(candidate);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Adds one candidate to the forest if the forest is not yet a largest one. An augmenting path
     * alternates between a candidate that enters the forest and the forest candidate that it
     * displaces. The first candidate of the path connects two trees. Every entering candidate takes
     * the quantity of the candidate that it displaces, except the last one, which uses a free quantity.
     */
    private boolean augment() {
        int[] treeOfNode = computeTreeOfEachNode();
        int candidateCount = node1OfCandidate.length;
        int[] reachedFrom = new int[candidateCount];
        Arrays.fill(reachedFrom, UNVISITED);
        int[] queue = new int[candidateCount];
        int head = 0;
        int tail = 0;
        for (int candidate = 0; candidate < candidateCount; candidate++) {
            if (isAvailable(candidate) && treeOfNode[node1OfCandidate[candidate]] != treeOfNode[node2OfCandidate[candidate]]) {
                reachedFrom[candidate] = SOURCE;
                queue[tail++] = candidate;
            }
        }
        while (head < tail) {
            int candidate = queue[head++];
            int displaced = candidateOfQuantity[quantityOfCandidate[candidate]];
            if (displaced < 0) {
                exchangeAlong(candidate, reachedFrom);
                return true;
            }
            if (reachedFrom[displaced] != UNVISITED) {
                continue;
            }
            reachedFrom[displaced] = candidate;
            int[] part = markSmallerPartOf(displaced);
            for (int i = 0; i < smallerPartSize; i++) {
                int node = part[i];
                for (int position = firstCandidateAtNode[node]; position < firstCandidateAtNode[node + 1]; position++) {
                    int crossing = candidatesAtNode[position];
                    // a candidate whose other end is in another tree is already in the queue
                    if (reachedFrom[crossing] == UNVISITED && isAvailable(crossing)
                            && partStamp[otherEnd(crossing, node)] != smallerPartStamp) {
                        reachedFrom[crossing] = displaced;
                        queue[tail++] = crossing;
                    }
                }
            }
        }
        return false;
    }

    /** Whether the candidate can enter the forest: it is not in the forest and its quantity is not excluded. */
    private boolean isAvailable(int candidate) {
        return !inForest[candidate] && !quantityExcluded[quantityOfCandidate[candidate]];
    }

    /**
     * Without this candidate, its tree has two parts, one at each end of the candidate. The method
     * visits both parts in turn, one step each, and stops when it has visited every node of one part.
     * Its cost is proportional to the size of the smaller part.
     *
     * @return the nodes of that part, in the first {@code smallerPartSize} positions. Their
     *         {@code partStamp} is {@code smallerPartStamp}
     */
    private int[] markSmallerPartOf(int forestCandidate) {
        int[] head = new int[2];
        int[] tail = new int[2];
        int[] position = new int[2];
        int[] stampOfPart = {++stamp, ++stamp};
        for (int part = 0; part < 2; part++) {
            int start = part == 0 ? node1OfCandidate[forestCandidate] : node2OfCandidate[forestCandidate];
            partStamp[start] = stampOfPart[part];
            partNodes[part][tail[part]++] = start;
        }
        int part = 0;
        while (head[part] < tail[part]) {
            int node = partNodes[part][head[part]];
            TIntArrayList forestCandidates = forestCandidatesAtNode[node];
            if (position[part] == forestCandidates.size()) {
                head[part]++;
                position[part] = 0;
            } else {
                int candidate = forestCandidates.getQuick(position[part]++);
                int other = otherEnd(candidate, node);
                if (candidate != forestCandidate && partStamp[other] != stampOfPart[part]) {
                    partStamp[other] = stampOfPart[part];
                    partNodes[part][tail[part]++] = other;
                }
            }
            part = 1 - part;
        }
        smallerPartStamp = stampOfPart[part];
        smallerPartSize = tail[part];
        return partNodes[part];
    }

    private void exchangeAlong(int last, int[] reachedFrom) {
        TIntArrayList entering = new TIntArrayList();
        int candidate = last;
        while (true) {
            entering.add(candidate);
            int displaced = reachedFrom[candidate];
            if (displaced == SOURCE) {
                break;
            }
            remove(displaced);
            candidate = reachedFrom[displaced];
        }
        for (int i = 0; i < entering.size(); i++) {
            add(entering.getQuick(i));
        }
    }
}
