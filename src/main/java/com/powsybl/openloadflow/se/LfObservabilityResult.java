/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.stateestimation.ObservabilityResult.IslandStatus;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The result of {@link ObservabilityAnalysis} on one {@link LfNetwork}: its islands, its
 * unobservable branches and, for each measurement, whether it is used and whether it is critical.
 *
 * <p>A bus is observable when the measurements determine its voltage magnitude, and its angle
 * relative to a reference bus. An observable island is a set of buses that are connected by
 * observable branches. Buses that are not observable and that are connected to each other form
 * one island that is not observable. Each observable island has its own reference bus, because no
 * measurement that the estimation uses relates its angles to the angles of another island.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public final class LfObservabilityResult {

    /**
     * @param number         the number of the island, from 1, in the order of the first bus of each island
     * @param status         {@code OBSERVABLE} or {@code NON_OBSERVABLE}, never {@code BORDER}
     * @param busIds         the identifiers of the buses of the island
     * @param referenceBusId the identifier of the bus whose angle is held fixed when the island is
     *                       estimated: the first bus of the island that is a reference bus of the
     *                       {@code LfNetwork}, or else its first bus. Null for an island that is not
     *                       observable
     */
    public record Island(int number, IslandStatus status, List<String> busIds, String referenceBusId) {

        public Island {
            Objects.requireNonNull(status);
            busIds = List.copyOf(busIds);
        }

        public boolean isObservable() {
            return status == IslandStatus.OBSERVABLE;
        }

        public int busCount() {
            return busIds.size();
        }
    }

    private final List<Island> islands;

    private final Map<String, Island> islandOfBus = new HashMap<>();

    private final List<String> unobservableBranchIds;

    /** Per measurement, whether the estimation of the observable islands uses it. */
    private final boolean[] used;

    /** Per measurement, whether it is critical, or null when the analysis gives no answer. The array is null without a search for the critical measurements. */
    private final Boolean[] critical;

    /** Per bus, the number of its observable island, or 0 when the bus is not observable. */
    private final int[] observableIslandNumberOfBus;

    /** Per bus, whether the angle of the bus is held fixed when its island is estimated. */
    private final boolean[] isIslandReferenceBus;

    LfObservabilityResult(LfNetwork network, List<Island> islands, List<String> unobservableBranchIds, boolean[] used, Boolean[] critical) {
        this.islands = List.copyOf(islands);
        this.unobservableBranchIds = List.copyOf(unobservableBranchIds);
        this.used = used;
        this.critical = critical;
        observableIslandNumberOfBus = new int[network.getBuses().size()];
        isIslandReferenceBus = new boolean[observableIslandNumberOfBus.length];
        for (Island island : this.islands) {
            for (String busId : island.busIds()) {
                islandOfBus.put(busId, island);
                if (island.isObservable()) {
                    observableIslandNumberOfBus[network.getBusById(busId).getNum()] = island.number();
                }
            }
            if (island.isObservable()) {
                isIslandReferenceBus[network.getBusById(island.referenceBusId()).getNum()] = true;
            }
        }
    }

    /** All islands, observable or not, in the order of their numbers. Every bus is in exactly one of them. */
    public List<Island> getIslands() {
        return islands;
    }

    /** The island of this bus, or empty when the network has no such bus. */
    public Optional<Island> getIsland(String busId) {
        return Optional.ofNullable(islandOfBus.get(busId));
    }

    /**
     * Whether every bus is observable, and every branch that is connected at both ends. Two
     * observable islands with an unobservable branch between them are not a fully observable network.
     */
    public boolean isFullyObservable() {
        return unobservableBranchIds.isEmpty() && islands.stream().allMatch(Island::isObservable);
    }

    /**
     * The identifiers of the branches that are connected at both ends and whose two ends are not in
     * the same observable island.
     */
    public List<String> getUnobservableBranchIds() {
        return unobservableBranchIds;
    }

    /**
     * Whether the estimation of the observable islands uses this measurement. It does not use a
     * measurement in an island that is not observable, a flow on a branch between two islands, and the
     * injection of a bus at an end of such a branch, because that injection includes an unknown flow.
     *
     * @param measurementIndex the position of the measurement in the list given to the analysis
     * @return whether the estimation of the observable islands uses the measurement
     */
    public boolean isUsed(int measurementIndex) {
        return used[measurementIndex];
    }

    /**
     * Whether this measurement is critical: its island is not observable without it, so an error in
     * it cannot be detected. The analysis treats active and reactive measurements separately, so a
     * measurement that is critical here can have a small redundancy after an estimation.
     *
     * @param measurementIndex the position of the measurement in the list given to the analysis
     * @return whether the measurement is critical. Empty without a search for the critical measurements,
     *         for a measurement that is not used, for a current magnitude, and for a measurement at the
     *         connected end of a branch that is open at the other end
     */
    public Optional<Boolean> isCritical(int measurementIndex) {
        return critical == null ? Optional.empty() : Optional.ofNullable(critical[measurementIndex]);
    }

    /**
     * The observability summary: the numbers of observable buses, observable islands and unobservable
     * branches of the {@code LfNetwork}. They include star buses, legs and the far ends of boundary lines.
     */
    public String getSummary() {
        int observableIslandCount = getObservableIslandCount();
        return getObservableBusCount() + " of " + getBusCount() + " buses are observable, in " + observableIslandCount
                + (observableIslandCount == 1 ? " observable island" : " observable islands") + ". "
                + unobservableBranchIds.size() + (unobservableBranchIds.size() == 1 ? " branch is" : " branches are") + " unobservable";
    }

    int getObservableIslandCount() {
        return (int) islands.stream().filter(Island::isObservable).count();
    }

    /** The number of buses that are in an observable island. */
    int getObservableBusCount() {
        return (int) Arrays.stream(observableIslandNumberOfBus).filter(number -> number > 0).count();
    }

    int getBusCount() {
        return observableIslandNumberOfBus.length;
    }

    /** The number of measurements that the estimation of the observable islands does not use, see {@link #isUsed(int)}. */
    int getNotUsedMeasurementCount() {
        int notUsedCount = 0;
        for (boolean measurementUsed : used) {
            notUsedCount += measurementUsed ? 0 : 1;
        }
        return notUsedCount;
    }

    /** The number of the observable island of this bus, or 0 when the bus is not observable. */
    int getObservableIslandNumber(LfBus bus) {
        return observableIslandNumberOfBus[bus.getNum()];
    }

    /** Whether the angle of this bus is held fixed when its island is estimated. */
    boolean isReferenceBusOfIsland(LfBus bus) {
        return isIslandReferenceBus[bus.getNum()];
    }

    /** Whether both ends of this branch are in the same observable island. */
    boolean isObservable(LfBranch branch) {
        LfBus bus1 = branch.getBus1();
        LfBus bus2 = branch.getBus2();
        return bus1 != null && bus2 != null && observableIslandNumberOfBus[bus1.getNum()] > 0
                && observableIslandNumberOfBus[bus1.getNum()] == observableIslandNumberOfBus[bus2.getNum()];
    }
}
