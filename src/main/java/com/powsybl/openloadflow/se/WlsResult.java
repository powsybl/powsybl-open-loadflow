/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult.Status;

import java.util.List;
import java.util.Objects;

/**
 * The outcome of estimating one {@link com.powsybl.openloadflow.network.LfNetwork}.
 *
 * <p>The network is estimated one observable island at a time, see {@link LfObservabilityResult}. An
 * island is <em>estimated</em> when its iteration converged and its voltage magnitudes are realistic.
 * The result contains the estimated islands of each synchronous component whose status is
 * {@code ESTIMATED}, see {@link SynchronousComponentResult}.</p>
 *
 * <p>Identifiers are IIDM identifiers and quantities are in the units IIDM uses, not the per unit
 * and radians the solver works in, so that a caller publishing these results has nothing to
 * convert. Normalized residuals and redundancies are ratios and carry no unit.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public final class WlsResult {

    private final List<SynchronousComponentResult> synchronousComponentResults;

    private final List<String> referenceBusIds;

    private final double objectiveFunctionValue;

    private final int degreesOfFreedom;

    private final LfObservabilityResult observability;

    private final List<IslandResult> islandResults;

    private final List<BusResult> busResults;

    private final List<BranchResult> branchResults;

    private final List<MeasurementResult> measurementResults;

    /**
     * @param synchronousComponentResults one entry per synchronous component of the network, in their order
     * @param referenceBusIds the buses whose angles were held fixed, one per island that the result contains
     * @param objectiveFunctionValue the weighted sum of squared residuals at the final state
     * @param degreesOfFreedom the number of measurement results minus the number of unknowns
     * @param observability the result of the observability analysis
     * @param islandResults one entry per observable island that was solved, in the order of the island numbers
     * @param busResults one entry per bus of an island that the result contains
     * @param branchResults one entry per branch inside an island that the result contains
     * @param measurementResults one entry per measurement used in an island that the result contains, in
     *                           the order in which the measurements were given
     */
    public WlsResult(List<SynchronousComponentResult> synchronousComponentResults, List<String> referenceBusIds,
                     double objectiveFunctionValue, int degreesOfFreedom, LfObservabilityResult observability,
                     List<IslandResult> islandResults, List<BusResult> busResults, List<BranchResult> branchResults,
                     List<MeasurementResult> measurementResults) {
        this.synchronousComponentResults = List.copyOf(Objects.requireNonNull(synchronousComponentResults));
        if (this.synchronousComponentResults.isEmpty()) {
            throw new IllegalArgumentException("Expected the result of at least one synchronous component");
        }
        this.referenceBusIds = List.copyOf(Objects.requireNonNull(referenceBusIds));
        this.objectiveFunctionValue = objectiveFunctionValue;
        this.degreesOfFreedom = degreesOfFreedom;
        this.observability = Objects.requireNonNull(observability);
        this.islandResults = List.copyOf(Objects.requireNonNull(islandResults));
        this.busResults = List.copyOf(Objects.requireNonNull(busResults));
        this.branchResults = List.copyOf(Objects.requireNonNull(branchResults));
        this.measurementResults = List.copyOf(Objects.requireNonNull(measurementResults));
    }

    /**
     * One entry per synchronous component of the network. A network has several synchronous
     * components only when detailed DC equipment connects them.
     */
    public List<SynchronousComponentResult> getSynchronousComponentResults() {
        return synchronousComponentResults;
    }

    /** The status of the first synchronous component. */
    public Status getStatus() {
        return synchronousComponentResults.get(0).status();
    }

    /** The status text of the first synchronous component. */
    public String getStatusText() {
        return synchronousComponentResults.get(0).statusText();
    }

    /** The largest number of iterations run on one island of the first synchronous component. */
    public int getIterationCount() {
        return synchronousComponentResults.get(0).iterationCount();
    }

    /**
     * The buses whose voltage angles were held fixed, one per island that the result contains. The
     * angle of a bus is relative to the reference bus of its own island, so the angles of two buses in
     * different islands cannot be compared.
     */
    public List<String> getReferenceBusIds() {
        return referenceBusIds;
    }

    /** The weighted sum of squared residuals at the final state, the input to a chi-square test. */
    public double getObjectiveFunctionValue() {
        return objectiveFunctionValue;
    }

    /**
     * The number of entries in {@link #getMeasurementResults()} minus the number of unknowns, for the
     * chi-square test. There is nothing to test when it is zero or less.
     */
    public int getDegreesOfFreedom() {
        return degreesOfFreedom;
    }

    /** The result of the observability analysis, whatever the status is. */
    public LfObservabilityResult getObservability() {
        return observability;
    }

    /** One entry per observable island that was solved, in the order of the island numbers. */
    public List<IslandResult> getIslandResults() {
        return islandResults;
    }

    /** One entry per bus of an island that the result contains. */
    public List<BusResult> getBusResults() {
        return busResults;
    }

    /** One entry per branch whose two ends are in the same island, for the islands that the result contains. */
    public List<BranchResult> getBranchResults() {
        return branchResults;
    }

    /**
     * One entry per measurement that is used in an island that the result contains, in the order in
     * which the measurements were given. {@link MeasurementResult#measurementIndex()} gives the
     * position of the measurement of an entry.
     */
    public List<MeasurementResult> getMeasurementResults() {
        return measurementResults;
    }

    /**
     * The outcome of the estimation of one synchronous component. Its status is the status of its
     * observable island with the most buses, or of the one with the lower number when two islands have
     * the same number of buses:
     * <ul>
     *   <li>{@code ESTIMATED}: this island is estimated. The result contains every estimated island of
     *       the component, and some of its other observable islands may not be estimated;</li>
     *   <li>{@code DID_NOT_CONVERGE} or {@code FAILED}: this island is not estimated, and the result
     *       contains no island of the component. A singular gain matrix gives {@code FAILED}, because
     *       the observability analysis has classified the island as observable;</li>
     *   <li>{@code UNOBSERVABLE}: no island of the component was solved. Either the component has no
     *       observable island, or it is not fully observable and the policy is
     *       {@code SKIP_COMPONENT}.</li>
     * </ul>
     *
     * @param synchronousComponentNumber the number of the synchronous component in the {@code LfNetwork}
     * @param status the status of the component
     * @param statusText the reason of a status that is not {@code ESTIMATED}, or the number of observable
     *                   islands that are not estimated. Empty when every observable island is estimated
     * @param iterationCount the largest number of iterations run on one island of the component
     */
    public record SynchronousComponentResult(int synchronousComponentNumber, Status status, String statusText, int iterationCount) {

        public SynchronousComponentResult {
            Objects.requireNonNull(status);
            Objects.requireNonNull(statusText);
        }
    }

    /**
     * The outcome of the estimation of one observable island.
     *
     * @param islandNumber the number of the island, as in {@link LfObservabilityResult.Island#number()}
     * @param synchronousComponentNumber the number of the synchronous component that contains the island
     * @param status {@code ESTIMATED}, {@code DID_NOT_CONVERGE} or {@code FAILED}
     * @param statusText text explaining the status, empty when there is nothing to add
     * @param iterationCount the number of iterations run on this island, over both runs when the island
     *                       was iterated again after a sign change of a voltage magnitude
     */
    public record IslandResult(int islandNumber, int synchronousComponentNumber, Status status, String statusText, int iterationCount) {

        public IslandResult {
            Objects.requireNonNull(status);
            Objects.requireNonNull(statusText);
        }

        /** Whether the iteration on this island converged to realistic voltage magnitudes. */
        public boolean isEstimated() {
            return status == Status.ESTIMATED;
        }
    }

    /**
     * The estimated state at one bus and the injection it implies, in the units IIDM uses.
     *
     * <p>The injection is what the generators, loads and other devices at the bus put into the
     * network together, positive for generation. It is the sum of the flows leaving the bus into
     * its branches and shunt compensators. It is {@code NaN} when one of these branches is unobservable
     * or leads to a bus outside the islands that the result contains, because the flow of that branch is
     * then unknown.</p>
     *
     * <p>The standard deviation of the angle is {@code NaN} at a reference bus, where the angle is
     * held fixed and is not an unknown.</p>
     *
     * @param busId the identifier of the bus
     * @param voltageLevelId the identifier of the voltage level holding the bus
     * @param v the voltage magnitude, in kV
     * @param angle the voltage angle, in degrees
     * @param p the active power injected at the bus, in MW
     * @param q the reactive power injected at the bus, in MVar
     * @param vStandardDeviation the standard deviation of the voltage magnitude, in kV
     * @param angleStandardDeviation the standard deviation of the voltage angle, in degrees
     */
    public record BusResult(String busId, String voltageLevelId, double v, double angle, double p, double q,
                            double vStandardDeviation, double angleStandardDeviation) {

        public BusResult {
            Objects.requireNonNull(busId);
            Objects.requireNonNull(voltageLevelId);
        }
    }

    /**
     * The flows and currents at the two ends of one branch, a power positive when flowing from the
     * bus into the branch at that side. Derived from the estimated state rather than estimated.
     *
     * @param branchId the identifier of the branch
     * @param p1 the active power at side 1, in MW
     * @param q1 the reactive power at side 1, in MVar
     * @param i1 the current magnitude at side 1, in A
     * @param p2 the active power at side 2, in MW
     * @param q2 the reactive power at side 2, in MVar
     * @param i2 the current magnitude at side 2, in A
     */
    public record BranchResult(String branchId, double p1, double q1, double i1, double p2, double q2, double i2) {

        public BranchResult {
            Objects.requireNonNull(branchId);
        }
    }

    /**
     * One measurement compared with the value the estimated state gives for the same quantity.
     *
     * <p>The residual is the measurement minus that value. Two numbers derived from it serve bad
     * data detection:</p>
     * <ul>
     *   <li>{@code normalizedResidual} is the residual divided by its own standard deviation. It
     *       has no unit, so measurements of different quantities and precisions can be compared.</li>
     *   <li>{@code redundancy} is the share of an error in the measurement that shows up in its
     *       residual. Near 1, other measurements determine the same quantity and almost the whole
     *       error shows. At 0, no other measurement does: the estimate follows the measurement exactly,
     *       the residual is zero and an error in it cannot be detected.</li>
     * </ul>
     *
     * @param measurementIndex the position of the measurement in the list given to the estimator
     * @param elementId the identifier of the bus or branch of the measurement
     * @param type what the meter reads, and at which side for a branch quantity
     * @param sourceMeasurementIds see {@link LfMeasurement#sourceMeasurementIds()}
     * @param value the measurement, in the unit IIDM uses for the quantity
     * @param estimatedValue what the estimate says this meter should read, in the same unit
     * @param residual the measurement less the estimated value, in the same unit
     * @param standardDeviation the standard deviation the estimation used for the measurement, after any
     *                          summing, merging and floor, in the same unit
     * @param normalizedResidual the residual divided by its own standard deviation, or {@code NaN}
     *                           where the measurement is critical or the gain matrix could not be
     *                           factorized
     * @param redundancy the share of an error in the measurement that shows up in its residual, between
     *                   0 and 1, reported as exactly 0 below
     *                   {@link WlsStateEstimator#MINIMUM_TESTABLE_REDUNDANCY}, or {@code NaN}
     *                   where the gain matrix could not be factorized
     */
    public record MeasurementResult(int measurementIndex, String elementId, AcEquationType type,
                                    List<String> sourceMeasurementIds, double value,
                                    double estimatedValue, double residual, double standardDeviation,
                                    double normalizedResidual, double redundancy) {

        public MeasurementResult {
            Objects.requireNonNull(elementId);
            Objects.requireNonNull(type);
            sourceMeasurementIds = List.copyOf(Objects.requireNonNull(sourceMeasurementIds));
        }

        /**
         * Whether the redundancy of this measurement is zero. The estimate then reproduces the
         * measurement exactly, an error in it cannot be detected, and {@link #normalizedResidual()} is
         * {@code NaN}. {@link LfObservabilityResult#isCritical(int)} is another test, and the two can differ.
         */
        public boolean isCritical() {
            return redundancy == 0;
        }

        /** What this measurement contributes to the objective function. */
        public double weightedSquaredResidual() {
            double normalized = residual / standardDeviation;
            return normalized * normalized;
        }
    }
}
