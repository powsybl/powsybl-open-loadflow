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
 * <p>One {@code LfNetwork} is one connected component, which a DC link can split into several
 * synchronous components, each with its own angle reference.</p>
 *
 * <p>Identifiers are IIDM identifiers and quantities are in the units IIDM uses, not the per unit
 * and radians the solver works in, so that a caller publishing these results has nothing to
 * convert. Normalized residuals and redundancies are ratios and carry no unit.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public final class WlsResult {

    private final Status status;

    private final String statusText;

    private final int iterationCount;

    private final List<String> referenceBusIds;

    private final double objectiveFunctionValue;

    private final int degreesOfFreedom;

    private final List<BusResult> busResults;

    private final List<BranchResult> branchResults;

    private final List<MeasurementResult> measurementResults;

    /**
     * @param status whether the iteration converged
     * @param statusText text explaining the status, empty when there is nothing to add
     * @param iterationCount how many iterations were run
     * @param referenceBusIds the buses whose angles were held fixed, one per synchronous component
     * @param objectiveFunctionValue the weighted sum of squared residuals at the solution
     * @param degreesOfFreedom the measurements in excess of the unknowns
     * @param busResults the estimated state and the injection it implies, one entry per bus
     * @param branchResults the flows and currents the state implies, one entry per branch connected at both ends
     * @param measurementResults one entry per measurement, in the order the measurements were given
     */
    public WlsResult(Status status, String statusText, int iterationCount, List<String> referenceBusIds,
                     double objectiveFunctionValue, int degreesOfFreedom, List<BusResult> busResults,
                     List<BranchResult> branchResults, List<MeasurementResult> measurementResults) {
        this.status = Objects.requireNonNull(status);
        this.statusText = Objects.requireNonNull(statusText);
        this.iterationCount = iterationCount;
        this.referenceBusIds = List.copyOf(Objects.requireNonNull(referenceBusIds));
        this.objectiveFunctionValue = objectiveFunctionValue;
        this.degreesOfFreedom = degreesOfFreedom;
        this.busResults = List.copyOf(Objects.requireNonNull(busResults));
        this.branchResults = List.copyOf(Objects.requireNonNull(branchResults));
        this.measurementResults = List.copyOf(Objects.requireNonNull(measurementResults));
    }

    /**
     * {@code UNOBSERVABLE} where the gain matrix is singular, so the measurements leave the state
     * undetermined, and {@code FAILED} where the iteration diverged or hit a value it cannot use.
     */
    public Status getStatus() {
        return status;
    }

    /** Why the estimation did not succeed; empty when there is nothing to add. */
    public String getStatusText() {
        return statusText;
    }

    public boolean isConverged() {
        return status == Status.ESTIMATED;
    }

    public int getIterationCount() {
        return iterationCount;
    }

    /**
     * The buses whose voltage angles were held fixed, one per synchronous component. A network
     * whose AC parts are connected only through DC equipment has several synchronous components.
     * The angle of a bus is relative to the reference bus of its own component, so the angles of
     * two buses in different components cannot be compared.
     */
    public List<String> getReferenceBusIds() {
        return referenceBusIds;
    }

    /** The weighted sum of squared residuals at the final state, the input to a chi-square test. */
    public double getObjectiveFunctionValue() {
        return objectiveFunctionValue;
    }

    /** Measurements minus unknowns, for the chi-square test. Zero or less leaves nothing to test. */
    public int getDegreesOfFreedom() {
        return degreesOfFreedom;
    }

    /** The estimated state and the injection it implies, one entry per bus. */
    public List<BusResult> getBusResults() {
        return busResults;
    }

    /** The flows and currents the estimated state implies, one entry per branch connected at both ends. */
    public List<BranchResult> getBranchResults() {
        return branchResults;
    }

    /**
     * What each meter read against what the estimate says it should, one entry per measurement, in the
     * order the measurements were given. This is what a bad data detection is run on.
     */
    public List<MeasurementResult> getMeasurementResults() {
        return measurementResults;
    }

    /**
     * The estimated state at one bus and the injection it implies, in the units IIDM uses.
     *
     * <p>The injection is what the generators, loads and other devices at the bus put into the
     * network together, positive for generation. It is the sum of the flows leaving the bus into
     * its branches and shunt compensators, so it is {@code NaN} where one of those depends on a
     * bus no measurement reaches.</p>
     *
     * <p>A standard deviation is {@code NaN} where the quantity is not an unknown: the angle of a
     * reference bus is held fixed, and a bus no measurement reaches has no state to estimate.</p>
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
     * @param elementId the identifier of the bus or branch the meter sits on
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
    public record MeasurementResult(String elementId, AcEquationType type,
                                    List<String> sourceMeasurementIds, double value,
                                    double estimatedValue, double residual, double standardDeviation,
                                    double normalizedResidual, double redundancy) {

        public MeasurementResult {
            Objects.requireNonNull(elementId);
            Objects.requireNonNull(type);
            sourceMeasurementIds = List.copyOf(Objects.requireNonNull(sourceMeasurementIds));
        }

        /**
         * Whether the estimate reproduces this measurement whatever it says, which is the case when
         * nothing else determines the quantity it reads. Removing it would leave the network
         * unobservable, and no error in it can be detected. The residual of such a measurement is
         * zero by construction, so {@link #normalizedResidual()} is {@code NaN}.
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
