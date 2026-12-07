/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.powsybl.commons.PowsyblException;
import com.powsybl.math.matrix.Matrix;
import com.powsybl.math.matrix.MatrixException;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.openloadflow.ac.AcLoadFlowParameters;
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
import com.powsybl.openloadflow.network.LfSynchronousNetwork;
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
import com.powsybl.stateestimation.StateEstimationParameters.UnobservablePolicy;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * AC weighted-least-squares state estimator. It works in four steps:
 * <ol>
 *   <li>it builds the measurement model in an {@code EquationSystem} of the load flow;</li>
 *   <li>it runs {@link ObservabilityAnalysis} to find the observable islands of the network;</li>
 *   <li>it runs a {@link WlsSolver} on each observable island;</li>
 *   <li>it returns the estimated state of the islands and its standard deviations.</li>
 * </ol>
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

    /** The equation of each measurement, in measurement order. */
    private final List<Equation<AcVariableType, AcEquationType>> equations;

    private LfObservabilityResult observability;

    private double minRealisticVoltage = AcLoadFlowParameters.DEFAULT_MIN_REALISTIC_VOLTAGE;

    private double maxRealisticVoltage = AcLoadFlowParameters.DEFAULT_MAX_REALISTIC_VOLTAGE;

    /** The problem of the last estimation, over the islands that are in the result. The result is built from it. */
    private WlsProblem problem;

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

        equations = new ArrayList<>(this.measurements.size());
        for (LfMeasurement measurement : this.measurements) {
            LfElement element = measurement.element();
            AcEquationType type = measurement.type();
            equations.add(equationSystem.getEquation(element.getNum(), type).orElseGet(
                    () -> equationSystem.createEquation(element, type)
                            .addTerms(MeasurementFunctionTerms.terms(type, element, equationSystem.getVariableSet()))));
        }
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
        initializer.prepare(network, network.getReportNode());
        AcStateVectorUtil.initStateVector(network, equationSystem, initializer);
    }

    /**
     * Sets the range of realistic voltage magnitudes, in per unit. An island whose iteration converges
     * to a voltage magnitude outside this range ends {@code FAILED}. The default is the default range
     * of the load flow.
     *
     * @throws IllegalArgumentException if a bound is negative or not a number, or if the upper bound
     *                                  is not above the lower bound
     */
    public void setRealisticVoltageRange(double minRealisticVoltage, double maxRealisticVoltage) {
        if (Double.isNaN(minRealisticVoltage) || Double.isNaN(maxRealisticVoltage) || minRealisticVoltage < 0
                || maxRealisticVoltage <= minRealisticVoltage) {
            throw new IllegalArgumentException("The realistic voltage range must start at 0 or above and end above its start, was "
                    + minRealisticVoltage + " to " + maxRealisticVoltage);
        }
        this.minRealisticVoltage = minRealisticVoltage;
        this.maxRealisticVoltage = maxRealisticVoltage;
    }

    private int row(LfBus bus, AcVariableType type) {
        return equationSystem.getVariableSet().getVariable(bus.getNum(), type).getRow();
    }

    /**
     * The result of the observability analysis of the network, which is computed once and kept. It
     * does not hold the critical measurements. Use
     * {@link ObservabilityAnalysis#analyse(LfNetwork, List, boolean)} for those.
     */
    public LfObservabilityResult getObservability() {
        if (observability == null) {
            observability = ObservabilityAnalysis.analyse(network, measurements);
        }
        return observability;
    }

    /** The bus of a bus measurement, or one end of the branch of a branch measurement. */
    private static LfBus busOf(LfMeasurement measurement) {
        if (measurement.element() instanceof LfBranch branch) {
            return branch.getBus1() != null ? branch.getBus1() : branch.getBus2();
        }
        return (LfBus) measurement.element();
    }

    /** What the meters are predicted to read at the current state, per unit, in measurement order. */
    public double[] evaluate() {
        double[] predicted = new double[equations.size()];
        for (int i = 0; i < predicted.length; i++) {
            predicted[i] = equations.get(i).eval();
        }
        return predicted;
    }

    public WlsResult estimate() {
        return estimate(new WlsParameters());
    }

    /** Estimates every observable island. */
    public WlsResult estimate(WlsParameters parameters) {
        return estimate(parameters, UnobservablePolicy.ESTIMATE_OBSERVABLE_ISLANDS);
    }

    /**
     * Starts from a flat profile unless {@link #init} set another start. Each observable island is
     * solved separately, so a failure on one island does not prevent the estimation of the others.
     * {@link WlsResult} describes the status of each synchronous component and the islands that the
     * result contains.
     *
     * @param parameters the settings of the iteration, applied to each island
     * @param policy     the action taken for a synchronous component that is not fully observable
     * @return the result
     * @throws PowsyblException if a synchronous component is not fully observable and the policy is
     *                          {@code THROW}
     */
    public WlsResult estimate(WlsParameters parameters, UnobservablePolicy policy) {
        Objects.requireNonNull(parameters);
        Objects.requireNonNull(policy);
        gain = null;
        Map<Integer, List<LfObservabilityResult.Island>> islandsToSolve = selectIslandsToSolve(policy);
        if (equationSystem.getStateVector().get() == null) {
            init(new UniformValueVoltageInitializer());
        }

        try (JacobianMatrix<AcVariableType, AcEquationType> jacobian =
                     new JacobianMatrix<>(equationSystem, matrixFactory)) {
            boolean[] islandInResult = new boolean[observability.getIslands().size() + 1];
            List<WlsResult.IslandResult> islandResults = new ArrayList<>();
            List<WlsResult.SynchronousComponentResult> componentResults = new ArrayList<>();
            for (LfSynchronousNetwork synchronousNetwork : network.getSynchronousNetworks()) {
                int numSC = synchronousNetwork.getNumSC();
                List<WlsResult.IslandResult> islandResultsOfComponent = new ArrayList<>();
                for (LfObservabilityResult.Island island : islandsToSolve.getOrDefault(numSC, List.of())) {
                    islandResultsOfComponent.add(estimateIsland(island, numSC, jacobian, parameters));
                }
                WlsResult.SynchronousComponentResult componentResult = buildComponentResult(numSC, islandResultsOfComponent);
                componentResults.add(componentResult);
                if (componentResult.status() == Status.ESTIMATED) {
                    islandResultsOfComponent.forEach(islandResult -> islandInResult[islandResult.islandNumber()] = islandResult.isEstimated());
                }
                islandResults.addAll(islandResultsOfComponent);
            }
            islandResults.sort(Comparator.comparingInt(WlsResult.IslandResult::islandNumber));
            problem = formulate(islandInResult);
            if (problem.getUnknownCount() == 0) {
                return buildResult(componentResults, islandResults, null, null);
            }
            // the last linearization of a solver is one step behind the final state and can exclude measurements
            WlsProblem.ScaledJacobian linearization = problem.scaleJacobian(jacobian.getMatrix(), true);
            if (!linearization.finite()) {
                return buildResult(componentResults, islandResults, null, null);
            }
            // a dense LU decomposes lazily, so a singular gain can also throw from the solves inside
            try (GainFactorization factorization = solverFactory.create(problem, jacobian, parameters).factorizeGain(linearization.matrix())) {
                gain = factorization.getGainMatrix();
                return buildResult(componentResults, islandResults, factorization, linearization.matrix());
            } catch (MatrixException e) {
                LOGGER.debug("Gain matrix of network {} could not be factorized, so the estimate carries"
                        + " no accuracy: {}", network, e.getMessage());
                return buildResult(componentResults, islandResults, null, null);
            }
        }
    }

    /**
     * Selects the islands to solve, per number of a synchronous component. A component is fully
     * observable when it is one observable island. The policy applies to every other component.
     */
    private Map<Integer, List<LfObservabilityResult.Island>> selectIslandsToSolve(UnobservablePolicy policy) {
        Map<Integer, List<LfObservabilityResult.Island>> islandsOfComponent = new TreeMap<>();
        for (LfObservabilityResult.Island island : getObservability().getIslands()) {
            int numSC = network.getBusById(island.busIds().get(0)).getNumSC();
            islandsOfComponent.computeIfAbsent(numSC, ignored -> new ArrayList<>()).add(island);
        }
        Map<Integer, List<LfObservabilityResult.Island>> islandsToSolve = new TreeMap<>();
        islandsOfComponent.forEach((numSC, islands) -> {
            List<LfObservabilityResult.Island> observableIslands = islands.stream().filter(LfObservabilityResult.Island::isObservable).toList();
            boolean fullyObservable = islands.size() == 1 && observableIslands.size() == 1;
            islandsToSolve.put(numSC, fullyObservable ? observableIslands : switch (policy) {
                case ESTIMATE_OBSERVABLE_ISLANDS -> observableIslands;
                case SKIP_COMPONENT -> List.of();
                case THROW -> throw new PowsyblException("Network " + network + " is not fully observable. " + observability.getSummary());
            });
        });
        return islandsToSolve;
    }

    /** Without an island that was solved, the status is {@code UNOBSERVABLE}. Otherwise it is the status of the island with the most buses. */
    private WlsResult.SynchronousComponentResult buildComponentResult(int numSC, List<WlsResult.IslandResult> islandResults) {
        if (islandResults.isEmpty()) {
            return new WlsResult.SynchronousComponentResult(numSC, Status.UNOBSERVABLE, observability.getSummary(), 0);
        }
        Status status = findIslandWithMostBuses(islandResults).status();
        int iterationCount = islandResults.stream().mapToInt(WlsResult.IslandResult::iterationCount).max().orElse(0);
        return new WlsResult.SynchronousComponentResult(numSC, status, buildStatusText(status, islandResults), iterationCount);
    }

    /** Of two islands with the same number of buses, the one with the lower number is returned. */
    private WlsResult.IslandResult findIslandWithMostBuses(List<WlsResult.IslandResult> islandResults) {
        return Collections.max(islandResults, Comparator.comparingInt(this::getBusCount)
                .thenComparing(Comparator.comparingInt(WlsResult.IslandResult::islandNumber).reversed()));
    }

    /** Runs the solver on one island. When the island is not estimated, its state is restored to the values it had before the iteration. */
    private WlsResult.IslandResult estimateIsland(LfObservabilityResult.Island island, int numSC,
                                                  JacobianMatrix<AcVariableType, AcEquationType> jacobian, WlsParameters parameters) {
        boolean[] islandInProblem = new boolean[observability.getIslands().size() + 1];
        islandInProblem[island.number()] = true;
        WlsProblem islandProblem = formulate(islandInProblem);
        double[] start = equationSystem.getStateVector().get().clone();
        WlsSolverResult solved = solverFactory.create(islandProblem, jacobian, parameters).run();
        int iterationCount = solved.iterations();
        boolean voltageResidualChanged = solved.status() == WlsSolverStatus.CONVERGED && makeVoltageMagnitudesPositive(island, islandProblem);
        if (voltageResidualChanged) {
            // the sign of the voltage magnitude changed at a bus with a voltage measurement, so the state is no longer a minimum
            solved = solverFactory.create(islandProblem, jacobian, parameters).run();
            iterationCount += solved.iterations();
            if (solved.status() == WlsSolverStatus.CONVERGED) {
                makeVoltageMagnitudesPositive(island, islandProblem);
            }
        }
        Status status = statusOf(solved.status());
        String statusText = solved.status() == WlsSolverStatus.SINGULAR_GAIN_MATRIX
                ? solved.statusText() + ". The observability analysis classified this island as observable, so the cause is numerical"
                : solved.statusText();
        Optional<String> unrealisticVoltages = status == Status.ESTIMATED ? describeUnrealisticVoltages(island) : Optional.empty();
        if (unrealisticVoltages.isPresent()) {
            status = Status.FAILED;
            statusText = unrealisticVoltages.get();
        }
        if (status != Status.ESTIMATED) {
            equationSystem.getStateVector().set(start);
        }
        return new WlsResult.IslandResult(island.number(), numSC, status, statusText, iterationCount);
    }

    /**
     * Replaces each negative voltage magnitude in an island by its absolute value, and shifts the
     * angle of that bus by pi. Every power and current of the measurement model has the same value at
     * {@code (v, phi)} and at {@code (-v, phi + pi)}, so the iteration can converge to either of them.
     * The angle of the reference bus stays fixed. When its magnitude is negative, the angles of the
     * buses whose magnitude is not negative are shifted instead.
     *
     * @return whether a bus with a voltage measurement was changed. The predicted value of that
     *         measurement changed with it, so the state is no longer a minimum of the objective function
     */
    private boolean makeVoltageMagnitudesPositive(LfObservabilityResult.Island island, WlsProblem islandProblem) {
        double[] x = equationSystem.getStateVector().get().clone();
        LfBus reference = network.getBusById(island.referenceBusId());
        int referencePhi = row(reference, AcVariableType.BUS_PHI);
        double referenceAngle = referencePhi >= 0 ? x[referencePhi] : 0;
        boolean referenceIsNegative = isNegative(x, row(reference, AcVariableType.BUS_V));
        boolean[] changed = new boolean[network.getBuses().size()];
        boolean anyChanged = false;
        for (String busId : island.busIds()) {
            LfBus bus = network.getBusById(busId);
            int v = row(bus, AcVariableType.BUS_V);
            int phi = row(bus, AcVariableType.BUS_PHI);
            boolean negative = isNegative(x, v);
            if (negative) {
                x[v] = -x[v];
                changed[bus.getNum()] = true;
                anyChanged = true;
            }
            if (bus != reference && phi >= 0 && negative != referenceIsNegative) {
                // the shifted angle is kept within pi of the reference angle
                x[phi] = referenceAngle + Math.IEEEremainder(x[phi] + Math.PI - referenceAngle, 2 * Math.PI);
            }
        }
        if (!anyChanged) {
            return false;
        }
        equationSystem.getStateVector().set(x);
        for (int i = 0; i < measurements.size(); i++) {
            LfMeasurement measurement = measurements.get(i);
            if (islandProblem.isIncluded(i) && measurement.type() == AcEquationType.BUS_TARGET_V && changed[measurement.element().getNum()]) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNegative(double[] x, int row) {
        return row >= 0 && x[row] < 0;
    }

    /** Lists the buses of an island whose voltage magnitude is outside the realistic range. Fictitious buses are not checked, as in the load flow. */
    private Optional<String> describeUnrealisticVoltages(LfObservabilityResult.Island island) {
        double[] x = equationSystem.getStateVector().get();
        List<String> unrealistic = new ArrayList<>();
        for (String busId : island.busIds()) {
            LfBus bus = network.getBusById(busId);
            int v = row(bus, AcVariableType.BUS_V);
            if (v >= 0 && !bus.isFictitious() && (x[v] < minRealisticVoltage || x[v] > maxRealisticVoltage)) {
                unrealistic.add(busId + " (" + String.format(Locale.ROOT, "%.3f", x[v]) + ")");
            }
        }
        if (unrealistic.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of("The iteration converged to a state with " + unrealistic.size()
                + (unrealistic.size() == 1 ? " voltage magnitude" : " voltage magnitudes") + " outside the realistic range from "
                + minRealisticVoltage + " to " + maxRealisticVoltage + " per unit: " + String.join(", ", unrealistic));
    }

    /**
     * Builds the problem of the islands that are flagged, per island number. It includes the
     * measurements used in these islands. Its unknowns are the voltage magnitudes and the angles of
     * their buses, without the angle of the reference bus of each island.
     */
    private WlsProblem formulate(boolean[] islandInProblem) {
        double[] values = new double[measurements.size()];
        double[] standardDeviations = new double[values.length];
        boolean[] included = new boolean[values.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = measurements.get(i).valuePu();
            standardDeviations[i] = measurements.get(i).sigmaPu();
            included[i] = observability.isUsed(i) && islandInProblem[observability.getObservableIslandNumber(busOf(measurements.get(i)))];
        }
        boolean[] unknown = new boolean[equationSystem.getIndex().getRowCount()];
        for (Variable<AcVariableType> variable : equationSystem.getIndex().getSortedVariablesToFind()) {
            LfBus bus = network.getBus(variable.getElementNum());
            boolean fixed = variable.getType() == AcVariableType.BUS_PHI && observability.isReferenceBusOfIsland(bus);
            unknown[variable.getRow()] = islandInProblem[observability.getObservableIslandNumber(bus)] && !fixed;
        }
        return new WlsProblem(equationSystem, equations, values, standardDeviations, included, unknown, matrixFactory);
    }

    /** The observability analysis has classified the island as observable, so the cause of a singular gain matrix is numerical. */
    private static Status statusOf(WlsSolverStatus status) {
        return switch (status) {
            case CONVERGED -> Status.ESTIMATED;
            case MAX_ITERATION_REACHED -> Status.DID_NOT_CONVERGE;
            case SINGULAR_GAIN_MATRIX, SOLVER_FAILED -> Status.FAILED;
        };
    }

    /**
     * Builds the status text of a synchronous component. With one island, it is the status text of
     * that island. With several, it gives the number of islands that are not estimated, and the reason
     * for the one of them that has the most buses.
     */
    private String buildStatusText(Status status, List<WlsResult.IslandResult> islandResults) {
        List<WlsResult.IslandResult> notEstimated = islandResults.stream().filter(islandResult -> !islandResult.isEstimated()).toList();
        if (notEstimated.isEmpty()) {
            return "";
        }
        WlsResult.IslandResult notEstimatedWithMostBuses = findIslandWithMostBuses(notEstimated);
        if (islandResults.size() == 1) {
            return notEstimatedWithMostBuses.statusText();
        }
        String reason = notEstimatedWithMostBuses.status() == Status.DID_NOT_CONVERGE
                ? "The maximum number of iterations was reached"
                : notEstimatedWithMostBuses.statusText();
        int busCount = getBusCount(notEstimatedWithMostBuses);
        String statusText = notEstimated.size() + " of " + islandResults.size() + " observable islands " + (notEstimated.size() == 1 ? "is" : "are")
                + " not estimated. The one of them with the most buses is island " + notEstimatedWithMostBuses.islandNumber() + " with "
                + busCount + (busCount == 1 ? " bus: " : " buses: ") + reason;
        boolean anotherIslandIsEstimated = notEstimated.size() < islandResults.size();
        return status != Status.ESTIMATED && anotherIslandIsEstimated
                ? statusText + ". The result contains no island of this synchronous component, because this island has the most buses"
                : statusText;
    }

    private int getBusCount(WlsResult.IslandResult islandResult) {
        return observability.getIslands().get(islandResult.islandNumber() - 1).busCount();
    }

    /**
     * The gain matrix H^T W H at the final state, over the unknowns of the islands that are in the
     * result. Null before {@link #estimate}, when the result is empty, when a derivative is not a
     * finite number, and when the gain matrix could not be factorized.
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
     * Builds the result from the islands of {@code problem}, in the units and with the identifiers of
     * IIDM. Without a factorized gain matrix, the standard deviations are {@code NaN} and the residuals
     * cannot be tested.
     */
    private WlsResult buildResult(List<WlsResult.SynchronousComponentResult> componentResults, List<WlsResult.IslandResult> islandResults,
                                  GainFactorization factorization, Matrix scaledJacobian) {
        double[] x = equationSystem.getStateVector().get();
        double[] variance = estimateVariances(factorization);

        List<WlsResult.BusResult> busResults = new ArrayList<>();
        List<String> referenceBusIds = new ArrayList<>();
        for (LfBus bus : network.getBuses()) {
            if (!isInResult(bus)) {
                continue;
            }
            int v = row(bus, AcVariableType.BUS_V);
            int phi = row(bus, AcVariableType.BUS_PHI);
            busResults.add(new WlsResult.BusResult(bus.getId(), bus.getVoltageLevelId(),
                    x[v] * bus.getNominalV(),
                    // an angle that is in no measurement equation has no state row. Its bus is then an island by itself
                    phi >= 0 ? Math.toDegrees(x[phi]) : 0,
                    estimated(bus, AcEquationType.BUS_TARGET_P),
                    estimated(bus, AcEquationType.BUS_TARGET_Q),
                    standardDeviation(variance, v) * bus.getNominalV(),
                    Math.toDegrees(standardDeviation(variance, phi))));
            if (observability.isReferenceBusOfIsland(bus)) {
                referenceBusIds.add(bus.getId());
            }
        }

        List<WlsResult.BranchResult> branchResults = new ArrayList<>();
        for (LfBranch branch : network.getBranches()) {
            if (observability.isObservable(branch) && isInResult(branch.getBus1())) {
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

        return new WlsResult(componentResults, referenceBusIds, objective,
                problem.getIncludedMeasurementCount() - problem.getUnknownCount(), observability, islandResults, busResults, branchResults,
                measurementResults);
    }

    /** Whether the bus is in an island of the result. Its voltage magnitude is then an unknown of the problem. */
    private boolean isInResult(LfBus bus) {
        return problem.getGainColumn(row(bus, AcVariableType.BUS_V)) >= 0;
    }

    /** {@code NaN} where the quantity is not an unknown, which is what a fixed angle is. */
    private double standardDeviation(double[] variance, int stateRow) {
        int column = problem.getGainColumn(stateRow);
        return column < 0 ? Double.NaN : Math.sqrt(variance[column]);
    }

    /**
     * The value of the quantity of this type at this element, computed from the estimated state, in
     * the unit that IIDM uses. {@code NaN} when the value depends on a bus outside the islands of
     * the result, and for the injection of a bus with an unobservable branch, whose flow is unknown.
     */
    private double estimated(LfElement element, AcEquationType type) {
        if (element instanceof LfBus bus && type != AcEquationType.BUS_TARGET_V && isAtAnUnobservableBranch(bus)) {
            return Double.NaN;
        }
        double sum = 0;
        for (SingleEquationTerm<AcVariableType, AcEquationType> term : MeasurementFunctionTerms.terms(
                type, element, equationSystem.getVariableSet())) {
            for (Variable<AcVariableType> variable : term.getVariables()) {
                if (variable.getRow() < 0 || !isInResult(network.getBus(variable.getElementNum()))) {
                    return Double.NaN;
                }
            }
            term.setStateVector(equationSystem.getStateVector());
            sum += term.eval();
        }
        return sum * unitFactor(type, element);
    }

    /** Whether a branch of this bus is connected at both ends and unobservable. */
    private boolean isAtAnUnobservableBranch(LfBus bus) {
        return bus.getBranches().stream()
                .anyMatch(branch -> branch.getBus1() != null && branch.getBus2() != null && !observability.isObservable(branch));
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
            if (!problem.isIncluded(i)) {
                continue;
            }
            LfMeasurement measurement = measurements.get(i);
            double variance = measurement.sigmaPu() * measurement.sigmaPu();
            double residualVariance = variance - propagated[problem.getEquationColumn(i)];
            double redundancy = residualVariance / variance;
            boolean testable = redundancy >= MINIMUM_TESTABLE_REDUNDANCY;
            // without a factorized gain matrix the redundancy is unknown, which is not critical
            boolean unknown = Double.isNaN(redundancy);
            double unit = unitFactor(measurement.type(), measurement.element());
            double residualPu = measurement.valuePu() - estimated[i];
            results.add(new WlsResult.MeasurementResult(i,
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
