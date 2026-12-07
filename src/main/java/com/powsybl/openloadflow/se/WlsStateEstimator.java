/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.math.matrix.Matrix;
import com.powsybl.math.matrix.MatrixException;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.ac.equations.AcStateVectorUtil;
import com.powsybl.openloadflow.ac.equations.AcVariableType;
import com.powsybl.openloadflow.equations.Equation;
import com.powsybl.openloadflow.equations.EquationSystem;
import com.powsybl.openloadflow.equations.JacobianMatrix;
import com.powsybl.openloadflow.equations.SingleEquationTerm;
import com.powsybl.openloadflow.equations.Variable;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfElement;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.util.UniformValueVoltageInitializer;
import com.powsybl.openloadflow.network.util.VoltageInitializer;
import com.powsybl.openloadflow.se.equations.MeasurementFunctionTerms;
import com.powsybl.openloadflow.se.solver.GainFactorization;
import com.powsybl.openloadflow.se.solver.GaussNewtonFactory;
import com.powsybl.openloadflow.se.solver.WlsParameters;
import com.powsybl.openloadflow.se.solver.WlsProblem;
import com.powsybl.openloadflow.se.solver.WlsSolver;
import com.powsybl.openloadflow.se.solver.WlsSolverFactory;
import com.powsybl.openloadflow.se.solver.WlsSolverResult;
import com.powsybl.openloadflow.se.solver.WlsSolverStatus;
import com.powsybl.openloadflow.util.PerUnit;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * AC weighted-least-squares state estimator. It builds the measurement model of a set of measurements
 * in the load flow's {@code EquationSystem}, hands the minimization to a {@link WlsSolver}, and
 * reports the state it ended on with the accuracy the measurements allow.
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public class WlsStateEstimator {

    private static final Logger LOGGER = LoggerFactory.getLogger(WlsStateEstimator.class);

    /**
     * Redundancy below which a measurement counts as critical. Round-off keeps a critical
     * measurement's redundancy slightly above zero, and its normalized residual would be noise.
     */
    public static final double MINIMUM_TESTABLE_REDUNDANCY = 1e-9;

    /**
     * The smallest branch impedance the estimator accepts, per unit. A branch enters the gain
     * matrix with its admittance squared, so below this the rest of the network no longer registers
     * against it and the iteration diverges. A network holding such a branch is estimated by
     * loading it with {@code LfNetworkParameters.setMinImpedance(true)} and at least this value as
     * the low impedance threshold.
     */
    public static final double MINIMUM_BRANCH_IMPEDANCE = 1e-6;

    private final LfNetwork network;

    private final List<LfMeasurement> measurements;

    private final MatrixFactory matrixFactory;

    private final WlsSolverFactory solverFactory;

    private final EquationSystem<AcVariableType, AcEquationType> equationSystem;

    private final WlsProblem problem;

    private Matrix gain;

    public WlsStateEstimator(LfNetwork network, List<LfMeasurement> measurements) {
        this(network, measurements, new SparseMatrixFactory());
    }

    public WlsStateEstimator(LfNetwork network, List<LfMeasurement> measurements, MatrixFactory matrixFactory) {
        this(network, measurements, matrixFactory, new GaussNewtonFactory());
    }

    public WlsStateEstimator(LfNetwork network, List<LfMeasurement> measurements, MatrixFactory matrixFactory,
                             WlsSolverFactory solverFactory) {
        this.network = Objects.requireNonNull(network);
        this.measurements = List.copyOf(Objects.requireNonNull(measurements));
        this.matrixFactory = Objects.requireNonNull(matrixFactory);
        this.solverFactory = Objects.requireNonNull(solverFactory);
        this.equationSystem = new EquationSystem<>(AcEquationType.class, network);
        checkBranchImpedances(network);

        List<Equation<AcVariableType, AcEquationType>> equations = new ArrayList<>(this.measurements.size());
        double[] values = new double[this.measurements.size()];
        double[] standardDeviations = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            LfMeasurement measurement = this.measurements.get(i);
            LfElement element = measurement.element();
            AcEquationType type = measurement.type();
            equations.add(equationSystem.getEquation(element.getNum(), type).orElseGet(
                    () -> equationSystem.createEquation(element, type)
                            .addTerms(MeasurementFunctionTerms.terms(type, element, equationSystem.getVariableSet()))));
            values[i] = measurement.valuePu();
            standardDeviations[i] = measurement.sigmaPu();
        }
        this.problem = new WlsProblem(network, equationSystem, equations, values, standardDeviations, matrixFactory);
    }

    private static void checkBranchImpedances(LfNetwork network) {
        for (LfBranch branch : network.getBranches()) {
            double z = branch.getPiModel().getZ();
            // the load flow's own cut to a minimum impedance lands within round-off of it
            if ((branch.getBus1() != null || branch.getBus2() != null) && z < MINIMUM_BRANCH_IMPEDANCE * (1 - 1e-9)) {
                throw new PowsyblException("Branch " + branch.getId() + " has an impedance of " + z + " per unit, below the "
                        + MINIMUM_BRANCH_IMPEDANCE + " a state estimation can resolve. Load the network with a minimum impedance"
                        + " (LfNetworkParameters.setMinImpedance) and a low impedance threshold of at least that");
            }
        }
    }

    /** The measurement model, for anything that needs the equations themselves. */
    public EquationSystem<AcVariableType, AcEquationType> getEquationSystem() {
        return equationSystem;
    }

    /**
     * Sets the state the iteration starts from, with one of the load flow's own initializers:
     * {@code UniformValueVoltageInitializer} for a flat start, {@code PreviousValueVoltageInitializer}
     * for the voltages the network already holds.
     */
    public void init(VoltageInitializer initializer) {
        Objects.requireNonNull(initializer);
        initializer.prepare(network, ReportNode.NO_OP);
        AcStateVectorUtil.initStateVector(network, equationSystem, initializer);
    }

    private int row(LfBus bus, AcVariableType type) {
        return equationSystem.getVariableSet().getVariable(bus.getNum(), type).getRow();
    }

    /** What the meters are predicted to read at the current state, per unit, in measurement order. */
    public double[] evaluate() {
        return problem.evaluate();
    }

    public WlsResult estimate() {
        return estimate(new WlsParameters());
    }

    /** Starts from a flat profile unless {@link #init} set another start. */
    public WlsResult estimate(WlsParameters parameters) {
        Objects.requireNonNull(parameters);
        gain = null;
        if (equationSystem.getStateVector().get() == null) {
            init(new UniformValueVoltageInitializer());
        }
        if (problem.getUnknownCount() == 0) {
            return buildResult(Status.UNOBSERVABLE,
                    "No measurement depends on the state of the network, so there is nothing to estimate", 0, null, null);
        }
        Optional<LfBus> unpinned = problem.findBusWithUnpinnedAngle();
        if (unpinned.isPresent()) {
            return buildResult(Status.UNOBSERVABLE, "No measurement ties the voltage angle at bus "
                    + unpinned.get().getId() + " to an angle reference bus, so it is determined only up to an"
                    + " arbitrary shift", 0, null, null);
        }

        try (JacobianMatrix<AcVariableType, AcEquationType> jacobian =
                     new JacobianMatrix<>(equationSystem, matrixFactory)) {
            WlsSolver solver = solverFactory.create(problem, jacobian, parameters);
            WlsSolverResult solved = solver.run();
            // the solver's last linearization is one step behind the final state and may have left measurements out
            WlsProblem.ScaledJacobian linearization = problem.scaleJacobian(jacobian.getMatrix(), true);
            return buildResultWithAccuracy(solver, solved, linearization);
        }
    }

    private static Status statusOf(WlsSolverStatus status) {
        return switch (status) {
            case CONVERGED -> Status.ESTIMATED;
            case MAX_ITERATION_REACHED -> Status.DID_NOT_CONVERGE;
            case SINGULAR_GAIN_MATRIX -> Status.UNOBSERVABLE;
            case SOLVER_FAILED -> Status.FAILED;
        };
    }

    /** Accuracies are {@code NaN} and residuals untestable when the gain matrix cannot be factorized. */
    private WlsResult buildResultWithAccuracy(WlsSolver solver, WlsSolverResult solved,
                                              WlsProblem.ScaledJacobian linearization) {
        Status status = statusOf(solved.status());
        if (!linearization.finite()) {
            return buildResult(status, solved.statusText(), solved.iterations(), null, null);
        }
        // a dense LU decomposes lazily, so a singular gain can also throw from the solves inside
        try (GainFactorization factorization = solver.factorizeGain(linearization.matrix())) {
            gain = factorization.getGainMatrix();
            return buildResult(status, solved.statusText(), solved.iterations(), factorization, linearization.matrix());
        } catch (MatrixException e) {
            LOGGER.debug("Gain matrix of network {} could not be factorized, so the estimate carries"
                    + " no accuracy: {}", network, e.getMessage());
            return buildResult(status, solved.statusText(), solved.iterations(), null, null);
        }
    }

    /**
     * The gain matrix H^T W H at the final state, over the unknowns only. Null before
     * {@link #estimate} and where it could not be factorized.
     */
    public Matrix getGainMatrix() {
        return gain;
    }

    /**
     * The diagonal of G^-1, one solve per unknown, without forming the inverse.
     */
    private double[] estimateVariances(GainFactorization factorization) {
        int unknownCount = problem.getUnknownCount();
        double[] variance = new double[unknownCount];
        if (factorization == null) {
            Arrays.fill(variance, Double.NaN);
            return variance;
        }
        for (int column = 0; column < unknownCount; column++) {
            double[] unit = new double[unknownCount];
            unit[column] = 1;
            factorization.solve(unit);
            variance[column] = unit[column];
        }
        return variance;
    }

    /**
     * The diagonal of {@code H G^-1 H^T}, per equation.
     */
    private double[] propagatedVariances(GainFactorization factorization, Matrix scaledJacobian) {
        double[] propagated = new double[problem.getEquationCount()];
        if (factorization == null) {
            Arrays.fill(propagated, Double.NaN);
            return propagated;
        }
        int unknownCount = problem.getUnknownCount();
        for (int column = 0; column < propagated.length; column++) {
            double[] row = new double[unknownCount];
            scaledJacobian.iterateNonZeroValueOfColumn(column, (r, ignored, value) -> row[r] = value);
            double[] solved = row.clone();
            factorization.solve(solved);
            double quadraticForm = 0;
            for (int i = 0; i < unknownCount; i++) {
                quadraticForm += row[i] * solved[i];
            }
            // the column carries the scaling of its own weight, which this takes back out
            propagated[column] = quadraticForm / problem.getEquationWeight(column);
        }
        return propagated;
    }

    /**
     * The state is in per unit and radians indexed by the equation system; the result is in the
     * units and identifiers IIDM uses.
     */
    private WlsResult buildResult(Status status, String statusText, int iteration,
                                  GainFactorization factorization, Matrix scaledJacobian) {
        double[] x = equationSystem.getStateVector().get();
        double[] variance = estimateVariances(factorization);

        List<WlsResult.BusResult> busResults = new ArrayList<>(network.getBuses().size());
        for (LfBus bus : network.getBuses()) {
            int v = row(bus, AcVariableType.BUS_V);
            int phi = row(bus, AcVariableType.BUS_PHI);
            busResults.add(new WlsResult.BusResult(bus.getId(), bus.getVoltageLevelId(),
                    value(x, v) * bus.getNominalV(),
                    // no measurement involves the angle of a reference bus that is a component by itself
                    bus.isReference() && v >= 0 && phi < 0 ? 0 : Math.toDegrees(value(x, phi)),
                    estimated(bus, AcEquationType.BUS_TARGET_P),
                    estimated(bus, AcEquationType.BUS_TARGET_Q),
                    standardDeviation(variance, v) * bus.getNominalV(),
                    Math.toDegrees(standardDeviation(variance, phi))));
        }

        List<WlsResult.BranchResult> branchResults = new ArrayList<>();
        for (LfBranch branch : network.getBranches()) {
            if (branch.getBus1() != null && branch.getBus2() != null) {
                branchResults.add(new WlsResult.BranchResult(branch.getId(),
                        estimated(branch, AcEquationType.BRANCH_TARGET_P1), estimated(branch, AcEquationType.BRANCH_TARGET_Q1),
                        estimated(branch, AcEquationType.BRANCH_TARGET_I1),
                        estimated(branch, AcEquationType.BRANCH_TARGET_P2), estimated(branch, AcEquationType.BRANCH_TARGET_Q2),
                        estimated(branch, AcEquationType.BRANCH_TARGET_I2)));
            }
        }

        List<WlsResult.MeasurementResult> measurementResults = buildMeasurementResults(factorization, scaledJacobian);
        double objective = 0;
        for (WlsResult.MeasurementResult measurementResult : measurementResults) {
            objective += measurementResult.weightedSquaredResidual();
        }

        return new WlsResult(status, statusText, iteration, referenceBusIds(), objective,
                measurements.size() - problem.getUnknownCount(), busResults, branchResults, measurementResults);
    }

    private static double value(double[] x, int row) {
        return row >= 0 ? x[row] : Double.NaN;
    }

    /** {@code NaN} where the quantity is not an unknown, which is what a fixed angle is. */
    private double standardDeviation(double[] variance, int stateRow) {
        int column = problem.getGainColumn(stateRow);
        return column < 0 ? Double.NaN : Math.sqrt(variance[column]);
    }

    /** One per synchronous component. */
    private List<String> referenceBusIds() {
        return network.getBuses().stream()
                .filter(LfBus::isReference)
                .map(LfBus::getId)
                .toList();
    }

    /** What a meter of this type on this element would read at the estimated state, in the unit IIDM uses. */
    private double estimated(LfElement element, AcEquationType type) {
        double sum = 0;
        for (SingleEquationTerm<AcVariableType, AcEquationType> term : MeasurementFunctionTerms.terms(
                type, element, equationSystem.getVariableSet())) {
            for (Variable<AcVariableType> variable : term.getVariables()) {
                if (variable.getRow() < 0) {
                    return Double.NaN; // a state the measurements left undetermined
                }
            }
            term.setStateVector(equationSystem.getStateVector());
            sum += term.eval();
        }
        return sum * unitFactor(type, element);
    }

    /**
     * Residuals normalized by {@code Omega = R - H G^-1 H^T}. {@code Omega_ii = 0} marks a critical
     * measurement, whose residual cannot be tested.
     */
    private List<WlsResult.MeasurementResult> buildMeasurementResults(GainFactorization factorization,
                                                                      Matrix scaledJacobian) {
        double[] propagated = propagatedVariances(factorization, scaledJacobian);
        double[] estimated = problem.evaluate();
        List<WlsResult.MeasurementResult> results = new ArrayList<>(measurements.size());
        for (int i = 0; i < measurements.size(); i++) {
            LfMeasurement measurement = measurements.get(i);
            double variance = measurement.sigmaPu() * measurement.sigmaPu();
            double residualVariance = variance - propagated[problem.getEquationColumn(i)];
            double redundancy = residualVariance / variance;
            boolean testable = redundancy >= MINIMUM_TESTABLE_REDUNDANCY;
            // without a factorized gain matrix the redundancy is unknown, which is not critical
            boolean unknown = Double.isNaN(redundancy);
            double unit = unitFactor(measurement.type(), measurement.element());
            double residualPu = measurement.valuePu() - estimated[i];
            results.add(new WlsResult.MeasurementResult(
                    measurement.element().getId(), measurement.type(), measurement.sourceMeasurementIds(),
                    measurement.valuePu() * unit,
                    estimated[i] * unit,
                    residualPu * unit,
                    measurement.sigmaPu() * unit,
                    testable ? residualPu / Math.sqrt(residualVariance) : Double.NaN,
                    testable || unknown ? redundancy : 0));
        }
        return results;
    }

    /** What a per unit value of this quantity is multiplied by to reach the unit IIDM uses. */
    private static double unitFactor(AcEquationType type, LfElement element) {
        return switch (type) {
            case BUS_TARGET_V -> ((LfBus) element).getNominalV();
            case BRANCH_TARGET_I1 -> PerUnit.ib(((LfBranch) element).getBus1().getNominalV());
            case BRANCH_TARGET_I2 -> PerUnit.ib(((LfBranch) element).getBus2().getNominalV());
            default -> PerUnit.SB;
        };
    }
}
