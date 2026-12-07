/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.google.common.collect.Iterables;
import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.ieeecdf.converter.IeeeCdfNetworkFactory;
import com.powsybl.iidm.network.Branch;
import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.Generator;
import com.powsybl.iidm.network.Line;
import com.powsybl.iidm.network.Load;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ShuntCompensator;
import com.powsybl.iidm.network.ShuntCompensatorNonLinearModel;
import com.powsybl.iidm.network.Terminal;
import com.powsybl.iidm.network.TopologyKind;
import com.powsybl.iidm.network.TwoSides;
import com.powsybl.iidm.network.VoltageLevel;
import com.powsybl.loadflow.LoadFlow;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.math.matrix.DenseMatrix;
import com.powsybl.math.matrix.DenseMatrixFactory;
import com.powsybl.math.matrix.LUDecomposition;
import com.powsybl.math.matrix.Matrix;
import com.powsybl.math.matrix.SparseMatrix;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.openloadflow.OpenLoadFlowProvider;
import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.ac.equations.AcVariableType;
import com.powsybl.openloadflow.dc.DcValueVoltageInitializer;
import com.powsybl.openloadflow.dc.equations.DcApproximationType;
import com.powsybl.openloadflow.equations.JacobianMatrix;
import com.powsybl.openloadflow.network.FirstSlackBusSelector;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfDcBus;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.LfNetworkParameters;
import com.powsybl.openloadflow.network.impl.Networks;
import com.powsybl.openloadflow.network.util.PreviousValueVoltageInitializer;
import com.powsybl.openloadflow.network.util.UniformValueVoltageInitializer;
import com.powsybl.openloadflow.network.util.VoltageInitializer;
import com.powsybl.openloadflow.se.solver.GainFactorization;
import com.powsybl.openloadflow.se.solver.GaussNewtonFactory;
import com.powsybl.openloadflow.se.solver.LuGainFactorization;
import com.powsybl.openloadflow.se.solver.WlsParameters;
import com.powsybl.openloadflow.se.solver.WlsProblem;
import com.powsybl.openloadflow.se.solver.WlsSolver;
import com.powsybl.openloadflow.se.solver.WlsSolverFactory;
import com.powsybl.openloadflow.se.solver.WlsSolverResult;
import com.powsybl.openloadflow.se.solver.WlsSolverStatus;
import com.powsybl.openloadflow.test.networks.ShuntNetworkFactory;
import com.powsybl.openloadflow.util.PerUnit;
import com.powsybl.stateestimation.ObservabilityResult.IslandStatus;
import com.powsybl.stateestimation.StateEstimationParameters.UnobservablePolicy;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A converged load flow gives a state whose answer is known independently. Measuring
 * it without error must lead the estimator back to it from a flat start: the
 * least-squares optimum of a consistent, noise-free measurement set is the state that
 * produced it.
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
class WlsStateEstimatorTest {

    private Network network;

    private LfNetwork lfNetwork;

    private double[] trueV;

    private double[] trueAngle;

    @BeforeEach
    void setUp() {
        solveAndLoad(IeeeCdfNetworkFactory.create14());
    }

    /** Makes the load-flow state of this network the one the meter sets of this class read. */
    private void solveAndLoad(Network network) {
        LoadFlow.Runner runner = new LoadFlow.Runner(new OpenLoadFlowProvider(new DenseMatrixFactory()));
        LoadFlowResult result = runner.run(network, new LoadFlowParameters());
        assertTrue(result.isFullyConverged(), "the reference load flow must converge");
        this.network = network;

        lfNetwork = Networks.load(network, new FirstSlackBusSelector()).get(0);
        int busCount = lfNetwork.getBuses().size();
        trueV = new double[busCount];
        trueAngle = new double[busCount];
        for (LfBus bus : lfNetwork.getBuses()) {
            trueV[bus.getNum()] = bus.getV();
            trueAngle[bus.getNum()] = bus.getAngle();
        }
    }

    @Test
    void recoversTheLoadFlowStateFromAFlatStart() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        estimator.init(new UniformValueVoltageInitializer());
        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), "the estimate must converge from a flat start");
        assertTrue(result.getIterationCount() <= 6,
                "expected a handful of iterations, got " + result.getIterationCount());

        // the result is in IIDM units and keyed by identifier, so compare through the network
        for (LfBus b : lfNetwork.getBuses()) {
            WlsResult.BusResult busResult = busResult(result, b.getId());
            assertEquals(trueV[b.getNum()] * b.getNominalV(), busResult.v(), 1e-6,
                    "voltage magnitude at " + b.getId());
            assertEquals(Math.toDegrees(trueAngle[b.getNum()]), busResult.angle(), 1e-6,
                    "voltage angle at " + b.getId());
            assertEquals(b.getVoltageLevelId(), busResult.voltageLevelId());
        }
    }

    @Test
    void derivesTheBranchFlowsTheEstimatedStateImplies() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        estimator.init(new UniformValueVoltageInitializer());
        WlsResult result = estimator.estimate();

        long connectedBranches = lfNetwork.getBranches().stream()
                .filter(b -> b.getBus1() != null && b.getBus2() != null)
                .count();
        assertEquals(connectedBranches, result.getBranchResults().size(),
                "one flow per branch connected at both ends");

        for (WlsResult.BranchResult branchResult : result.getBranchResults()) {
            assertTrue(Double.isFinite(branchResult.p1()) && Double.isFinite(branchResult.p2()));
            assertTrue(branchResult.p1() + branchResult.p2() >= -1e-9,
                    "active losses cannot be negative on branch " + branchResult.branchId());
        }
    }

    @Test
    void derivesTheBranchCurrentsTheEstimatedStateImplies() {
        WlsResult result = estimateFromFlat(withNoiseFreeValues(describeRedundantMeterSet()));

        for (WlsResult.BranchResult branchResult : result.getBranchResults()) {
            Branch<?> branch = network.getBranch(branchResult.branchId());
            assertEquals(branch.getTerminal1().getI(), branchResult.i1(), 1e-3, "current at side 1 of " + branch.getId());
            assertEquals(branch.getTerminal2().getI(), branchResult.i2(), 1e-3, "current at side 2 of " + branch.getId());
            assertTrue(branchResult.i1() > 1, "amperes, so a loaded branch reads well above the per unit scale");
        }
    }

    @Test
    void derivesTheBusInjectionsTheEstimatedStateImplies() {
        WlsResult result = estimateFromFlat(withNoiseFreeValues(describeRedundantMeterSet()));

        double total = 0;
        for (Bus bus : network.getBusView().getBuses()) {
            WlsResult.BusResult busResult = busResult(result, bus.getId());
            // a terminal counts what flows into its device, an injection what the devices put out
            double p = 0;
            double q = 0;
            for (Terminal terminal : Iterables.concat(Iterables.transform(bus.getGenerators(), Generator::getTerminal),
                    Iterables.transform(bus.getLoads(), Load::getTerminal))) {
                p -= terminal.getP();
                q -= terminal.getQ();
            }
            // the load flow stops within its own mismatch tolerance of the balance at each bus
            assertEquals(p, busResult.p(), 1e-2, "active injection at " + bus.getId());
            assertEquals(q, busResult.q(), 1e-2, "reactive injection at " + bus.getId());
            total += busResult.p();
        }
        double losses = result.getBranchResults().stream().mapToDouble(b -> b.p1() + b.p2()).sum();
        assertEquals(losses, total, 1e-6, "what the buses inject in total is what the branches lose");
    }

    @Test
    void leavesAnInjectionUnknownNextToABusNoMeasurementReaches() {
        // only the flows of one branch are read, so its two buses are all the measurements determine
        LfBranch branch = branchAtTheReferenceBus();
        List<LfMeasurement> described = new ArrayList<>();
        described.add(LfMeasurement.of(AcEquationType.BUS_TARGET_V, branch.getBus1(), 0, 0.004));
        for (TwoSides side : TwoSides.values()) {
            described.add(LfMeasurement.of(AcEquationType.branchTargetP(side), branch, 0, 0.01));
            described.add(LfMeasurement.of(AcEquationType.branchTargetQ(side), branch, 0, 0.01));
        }

        WlsResult result = estimateFromFlat(withNoiseFreeValues(described));

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertTrue(Double.isNaN(busResult(result, branch.getBus1().getId()).p()),
                "the other branches at the bus lead to buses with no estimate");
        WlsResult.BranchResult read = result.getBranchResults().stream()
                .filter(b -> b.branchId().equals(branch.getId())).findFirst().orElseThrow();
        assertTrue(Double.isFinite(read.i1()) && Double.isFinite(read.i2()));
    }

    @Test
    void returnsTheAngleReferenceAndTheObjectiveItMinimized() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        estimator.init(new UniformValueVoltageInitializer());
        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus());
        assertEquals(lfNetwork.getBuses().stream().filter(LfBus::isReference).count(),
                result.getReferenceBusIds().size(),
                "every pinned angle must be reported, one per synchronous component");
        assertTrue(result.getReferenceBusIds().stream()
                .allMatch(id -> lfNetwork.getBusById(id).isReference()));
        assertEquals(0.0, result.getObjectiveFunctionValue(), 1e-12,
                "noise-free measurements leave no residual to minimize");
        assertTrue(result.getStatusText().isEmpty(), "an estimate that worked has nothing to explain");
    }

    private static WlsResult.BusResult busResult(WlsResult result, String busId) {
        return result.getBusResults().stream()
                .filter(b -> b.busId().equals(busId))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void leavesTheStateUntouchedWhenStartedAtTheAnswer() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        estimator.init(new PreviousValueVoltageInitializer());
        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus());
        assertEquals(1, result.getIterationCount(), "a converged start needs a single confirming iteration");
    }

    @Test
    void weighsAPreciseMeterMoreThanACrudeOne() {
        LfBus bus = lfNetwork.getBuses().get(1);
        // two measurements of the same voltage disagreeing by 0.1 pu, the second ten times
        // more precise: the estimate must land near the second
        List<LfMeasurement> measurements = new ArrayList<>(withNoiseFreeValues(describeRedundantMeterSet()));
        measurements.add(LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, trueV[bus.getNum()] - 0.05, 0.1));
        measurements.add(LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, trueV[bus.getNum()] + 0.05, 0.01));

        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        estimator.init(new UniformValueVoltageInitializer());
        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus());
        assertTrue(busResult(result, bus.getId()).v() > trueV[bus.getNum()] * bus.getNominalV(),
                "the estimate must be pulled towards the more precise of the two measurements");
    }

    @Test
    void refusesAMeasurementOfSomethingNoMeterReads() {
        LfBus bus = lfNetwork.getBuses().get(0);
        LfBranch branch = lfNetwork.getBranches().get(0);

        assertThrows(IllegalArgumentException.class,
                () -> LfMeasurement.of(AcEquationType.BUS_TARGET_PHI, bus, 0, 0.01));
        assertThrows(IllegalArgumentException.class,
                () -> LfMeasurement.of(AcEquationType.BRANCH_TARGET_P1, bus, 0, 0.01));
        assertThrows(IllegalArgumentException.class,
                () -> LfMeasurement.of(AcEquationType.BUS_TARGET_V, branch, 0, 0.01));
    }

    @Test
    void refusesAMeasurementThatIsNotAFiniteNumber() {
        LfBus bus = lfNetwork.getBuses().get(0);

        assertThrows(IllegalArgumentException.class,
                () -> LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, Double.NaN, 0.01));
        assertThrows(IllegalArgumentException.class,
                () -> LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, Double.POSITIVE_INFINITY, 0.01));
        assertThrows(IllegalArgumentException.class,
                () -> LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, 1, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, 1, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, 1, 0));
    }

    @Test
    void countsBothShuntContributionsInABusInjection() {
        Network network = ShuntNetworkFactory.create();
        ShuntCompensator shunt = network.getShuntCompensator("SHUNT");
        shunt.setSectionCount(1);
        // a lossy shunt, so the active contribution G*V^2 is separable from zero
        ((ShuntCompensatorNonLinearModel) shunt.getModel()).getAllSections().getFirst().setG(1e-5);

        LoadFlow.Runner runner = new LoadFlow.Runner(new OpenLoadFlowProvider(new DenseMatrixFactory()));
        assertTrue(runner.run(network, new LoadFlowParameters()).isFullyConverged());

        LfNetwork lf = Networks.load(network, new FirstSlackBusSelector()).get(0);
        LfBus shuntBus = lf.getBuses().stream()
                .filter(b -> b.getShunt().isPresent() || b.getControllerShunt().isPresent() || b.getSvcShunt().isPresent())
                .findFirst()
                .orElseThrow();

        // the bus carries a shunt and a line and nothing else, so its device injection is
        // zero: the line flow and the shunt must cancel on both axes
        List<LfMeasurement> injections = List.of(
                LfMeasurement.of(AcEquationType.BUS_TARGET_P, shuntBus, 0, 0.01),
                LfMeasurement.of(AcEquationType.BUS_TARGET_Q, shuntBus, 0, 0.01));
        WlsStateEstimator probe = new WlsStateEstimator(lf, injections);
        probe.init(new PreviousValueVoltageInitializer());
        double[] predicted = probe.evaluate();

        assertEquals(0, predicted[0], 1e-9, "active injection at a bus carrying only a shunt and a line");
        assertEquals(0, predicted[1], 1e-9, "reactive injection at the same bus");
    }

    /**
     * Voltage at every bus, injections everywhere, and flows on both sides of every
     * branch: comfortably more measurements than the 2n - 1 unknowns.
     */
    private List<LfMeasurement> describeRedundantMeterSet() {
        List<LfMeasurement> measurements = new ArrayList<>();
        for (LfBus bus : lfNetwork.getBuses()) {
            measurements.add(LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, 0, 0.004));
            measurements.add(LfMeasurement.of(AcEquationType.BUS_TARGET_P, bus, 0, 0.01));
            measurements.add(LfMeasurement.of(AcEquationType.BUS_TARGET_Q, bus, 0, 0.01));
        }
        for (LfBranch branch : lfNetwork.getBranches()) {
            if (branch.getBus1() == null || branch.getBus2() == null) {
                continue;
            }
            for (TwoSides side : TwoSides.values()) {
                measurements.add(LfMeasurement.of(AcEquationType.branchTargetP(side), branch, 0, 0.01));
                measurements.add(LfMeasurement.of(AcEquationType.branchTargetQ(side), branch, 0, 0.01));
            }
        }
        return measurements;
    }

    /**
     * Replaces the placeholder values of a meter set with what those meters would read
     * in the load-flow state, so the measurements carry no error.
     */
    private List<LfMeasurement> withNoiseFreeValues(List<LfMeasurement> described) {
        WlsStateEstimator probe = new WlsStateEstimator(lfNetwork, described);
        probe.init(new PreviousValueVoltageInitializer());
        double[] exact = probe.evaluate();

        List<LfMeasurement> measurements = new ArrayList<>(described.size());
        for (int i = 0; i < described.size(); i++) {
            LfMeasurement m = described.get(i);
            measurements.add(new LfMeasurement(m.type(), m.element(), exact[i], m.sigmaPu(),
                    m.sourceMeasurementIds()));
        }
        return measurements;
    }

    @Test
    void returnsOneResidualPerMeasurementInTheUnitsIidmUses() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(measurements.size(), result.getMeasurementResults().size(),
                "every measurement must be reported on, whether or not it stood out");
        for (int i = 0; i < measurements.size(); i++) {
            LfMeasurement measurement = measurements.get(i);
            WlsResult.MeasurementResult reported = result.getMeasurementResults().get(i);
            assertEquals(measurement.type(), reported.type(), "measurement " + i);
            double unit = measurement.type() == AcEquationType.BUS_TARGET_V
                    ? ((LfBus) measurement.element()).getNominalV()
                    : PerUnit.SB;
            assertEquals(measurement.valuePu() * unit, reported.value(), 1e-9,
                    "the measurement must come back in the unit IIDM uses");
            assertEquals(0, reported.residual(), 1e-6,
                    "noise-free measurements leave nothing for the estimate to disagree with");
        }
    }

    @Test
    void countsTheMeasurementsInExcessOfTheUnknowns() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsResult result = estimateFromFlat(measurements);

        long references = lfNetwork.getBuses().stream().filter(LfBus::isReference).count();
        int unknowns = 2 * lfNetwork.getBuses().size() - (int) references;
        assertEquals(measurements.size() - unknowns, result.getDegreesOfFreedom());
    }

    @Test
    void addsTheWeightedResidualsUpIntoTheObjectiveFunction() {
        List<LfMeasurement> measurements = moveOneMeasurement(
                withNoiseFreeValues(describeRedundantMeterSet()), 1, 20);

        WlsResult result = estimateFromFlat(measurements);

        double sum = result.getMeasurementResults().stream()
                .mapToDouble(WlsResult.MeasurementResult::weightedSquaredResidual)
                .sum();
        assertTrue(sum > 0, "a measurement moved off the true state must leave a residual behind");
        assertEquals(sum, result.getObjectiveFunctionValue(), 1e-6 * sum,
                "the objective function is what a chi-square test reads, so it must be the sum of"
                        + " exactly the residuals reported");
    }

    @Test
    void returnsTheObjectiveTheSolverComputesAtTheFinalState() {
        WlsProblem[] problem = new WlsProblem[1];
        GaussNewtonFactory gaussNewton = new GaussNewtonFactory();
        WlsSolverFactory remembering = new WlsSolverFactory() {
            @Override
            public String getName() {
                return gaussNewton.getName();
            }

            @Override
            public WlsSolver create(WlsProblem created, JacobianMatrix<AcVariableType, AcEquationType> jacobian,
                                    WlsParameters parameters) {
                problem[0] = created;
                return gaussNewton.create(created, jacobian, parameters);
            }
        };
        List<LfMeasurement> measurements = moveOneMeasurement(
                withNoiseFreeValues(describeRedundantMeterSet()), 1, 20);
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements, new SparseMatrixFactory(), remembering);
        estimator.init(new UniformValueVoltageInitializer());

        WlsResult result = estimator.estimate();

        // the solver evaluates its objective before each step, so its own last value is one step behind
        double atTheFinalState = problem[0].objective(problem[0].residuals());
        assertEquals(Status.ESTIMATED, result.getStatus());
        assertTrue(atTheFinalState > 0, "a measurement moved off the true state must leave a residual behind");
        assertEquals(atTheFinalState, result.getObjectiveFunctionValue(), 1e-9 * atTheFinalState,
                "the estimator adds its objective up from the residuals it reports, in other units than"
                        + " the solver's, and the two must agree at the same state");
    }

    @Test
    void makesABadMeasurementStandOutInTheNormalizedResiduals() {
        int corrupted = 1; // the active injection at the first bus
        List<LfMeasurement> clean = withNoiseFreeValues(describeRedundantMeterSet());
        assertEquals(AcEquationType.BUS_TARGET_P, clean.get(corrupted).type());
        List<LfMeasurement> measurements = moveOneMeasurement(clean, corrupted, 20);

        WlsResult result = estimateFromFlat(measurements);

        List<WlsResult.MeasurementResult> reported = result.getMeasurementResults();
        int worst = 0;
        for (int i = 1; i < reported.size(); i++) {
            if (Math.abs(reported.get(i).normalizedResidual())
                    > Math.abs(reported.get(worst).normalizedResidual())) {
                worst = i;
            }
        }
        assertEquals(corrupted, worst, "the measurement that was moved must be the one that stands out");
        assertTrue(Math.abs(reported.get(worst).normalizedResidual()) > 3,
                "a measurement 20 standard deviations off must clear any sane detection threshold, was "
                        + reported.get(worst).normalizedResidual());
    }

    @Test
    void keepsEveryRedundancyBetweenNothingAndTheWholeMeasurement() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsResult result = estimateFromFlat(measurements);

        for (WlsResult.MeasurementResult reported : result.getMeasurementResults()) {
            assertTrue(reported.redundancy() >= 0 && reported.redundancy() <= 1 + 1e-9,
                    "a residual cannot keep more variance than its measurement had: "
                            + reported.redundancy() + " on " + reported.elementId());
        }
    }

    @Test
    void leavesNoTestableResidualWhenEveryMeasurementIsCritical() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeMinimalMeterSet());

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(Status.ESTIMATED, result.getStatus());
        assertEquals(0, result.getDegreesOfFreedom(), "a minimal meter set has no measurement to spare");
        for (WlsResult.MeasurementResult reported : result.getMeasurementResults()) {
            assertTrue(reported.isCritical(),
                    "removing any of these measurements loses observability: " + reported.elementId());
            assertEquals(0, reported.redundancy());
            assertTrue(Double.isNaN(reported.normalizedResidual()),
                    "the estimate reproduces a critical measurement whatever it says, so there is no"
                            + " residual of it to test");
        }
    }

    @Test
    void solvesSparselyUnlessAskedForDenseMatrices() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsStateEstimator sparse = new WlsStateEstimator(lfNetwork, measurements);
        sparse.init(new UniformValueVoltageInitializer());
        WlsResult sparseResult = sparse.estimate();

        WlsStateEstimator dense = new WlsStateEstimator(lfNetwork, measurements, new DenseMatrixFactory());
        dense.init(new UniformValueVoltageInitializer());
        WlsResult denseResult = dense.estimate();

        assertInstanceOf(SparseMatrix.class, sparse.getGainMatrix(),
                "the gain matrix must come from the factory the estimator was given");
        assertInstanceOf(DenseMatrix.class, dense.getGainMatrix());
        assertEquals(sparseResult.getIterationCount(), denseResult.getIterationCount(),
                "the two differ in storage, not in arithmetic");
        for (int i = 0; i < sparseResult.getBusResults().size(); i++) {
            WlsResult.BusResult fromSparse = sparseResult.getBusResults().get(i);
            WlsResult.BusResult fromDense = denseResult.getBusResults().get(i);
            assertEquals(fromDense.v(), fromSparse.v(), 1e-9, fromSparse.busId());
            assertEquals(fromDense.angle(), fromSparse.angle(), 1e-9, fromSparse.busId());
            assertEquals(fromDense.vStandardDeviation(), fromSparse.vStandardDeviation(), 1e-9,
                    fromSparse.busId());
        }
    }

    @Test
    void returnsBusAccuraciesThatMatchTheInverseOfTheGainMatrix() {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork,
                withNoiseFreeValues(describeRedundantMeterSet()));
        estimator.init(new UniformValueVoltageInitializer());
        WlsResult result = estimator.estimate();

        // invert the gain matrix the long way round, as a check on accuracies the estimator derives
        // one unknown at a time without ever forming the inverse
        DenseMatrix gain = estimator.getGainMatrix().toDense();
        DenseMatrix inverse = new DenseMatrix(gain.getRowCount(), gain.getColumnCount());
        for (int i = 0; i < gain.getRowCount(); i++) {
            inverse.set(i, i, 1);
        }
        try (LUDecomposition lu = gain.decomposeLU()) {
            lu.solve(inverse);
        }
        double[] expected = new double[gain.getRowCount()];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = inverse.get(i, i);
        }
        Arrays.sort(expected);

        List<Double> reported = new ArrayList<>();
        for (WlsResult.BusResult busResult : result.getBusResults()) {
            double nominalV = lfNetwork.getBusById(busResult.busId()).getNominalV();
            reported.add(Math.pow(busResult.vStandardDeviation() / nominalV, 2));
            if (!Double.isNaN(busResult.angleStandardDeviation())) {
                reported.add(Math.pow(Math.toRadians(busResult.angleStandardDeviation()), 2));
            }
        }
        double[] actual = reported.stream().mapToDouble(Double::doubleValue).sorted().toArray();

        assertEquals(expected.length, actual.length,
                "every unknown must get an accuracy and nothing else may");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], actual[i], 1e-12 + 1e-6 * Math.abs(expected[i]), "variance " + i);
        }
    }

    @Test
    void returnsHowTightlyTheMetersPinEachBusDown() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());

        WlsResult result = estimateFromFlat(measurements);

        for (WlsResult.BusResult busResult : result.getBusResults()) {
            assertTrue(busResult.vStandardDeviation() > 0 && busResult.vStandardDeviation() < 1,
                    "a metered bus voltage must come with a usable accuracy, was "
                            + busResult.vStandardDeviation() + " kV at " + busResult.busId());
            boolean reference = result.getReferenceBusIds().contains(busResult.busId());
            assertEquals(reference, Double.isNaN(busResult.angleStandardDeviation()),
                    "a pinned angle is not estimated, so it has no accuracy: " + busResult.busId());
        }
    }

    private WlsResult estimateFromFlat(List<LfMeasurement> measurements) {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        estimator.init(new UniformValueVoltageInitializer());
        return estimator.estimate();
    }

    /** Moves one measurement off the true state by a multiple of its own standard deviation. */
    private static List<LfMeasurement> moveOneMeasurement(List<LfMeasurement> measurements, int index,
                                                      double standardDeviations) {
        List<LfMeasurement> moved = new ArrayList<>(measurements);
        LfMeasurement m = moved.get(index);
        moved.set(index, new LfMeasurement(m.type(), m.element(),
                m.valuePu() + standardDeviations * m.sigmaPu(), m.sigmaPu(), m.sourceMeasurementIds()));
        return moved;
    }

    /**
     * Voltage at every bus and one active flow per branch of a spanning tree: 2n - 1 measurements for
     * 2n - 1 unknowns, which determines the state and leaves nothing over to check it with.
     */
    private List<LfMeasurement> describeMinimalMeterSet() {
        List<LfMeasurement> measurements = new ArrayList<>();
        for (LfBus bus : lfNetwork.getBuses()) {
            measurements.add(LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, 0, 0.004));
        }
        int[] component = new int[lfNetwork.getBuses().size()];
        for (int i = 0; i < component.length; i++) {
            component[i] = i;
        }
        for (LfBranch branch : lfNetwork.getBranches()) {
            if (branch.getBus1() == null || branch.getBus2() == null) {
                continue;
            }
            int end1 = rootOf(component, branch.getBus1().getNum());
            int end2 = rootOf(component, branch.getBus2().getNum());
            if (end1 == end2) {
                continue; // the branch closes a loop, and a loop flow adds no new angle
            }
            component[end1] = end2;
            measurements.add(LfMeasurement.of(AcEquationType.branchTargetP(TwoSides.ONE), branch, 0, 0.01));
        }
        return measurements;
    }

    private static int rootOf(int[] component, int bus) {
        int root = bus;
        while (component[root] != root) {
            root = component[root];
        }
        return root;
    }

    @Test
    void estimatesFromCurrentMeasurementsAlongsidePowerOnes() {
        List<LfMeasurement> measurements = withNoiseFreeValues(withCurrentMeasurements(describeRedundantMeterSet()));

        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        estimator.init(new PreviousValueVoltageInitializer());
        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus());
        List<WlsResult.MeasurementResult> currents = result.getMeasurementResults().stream()
                .filter(m -> m.type() == AcEquationType.BRANCH_TARGET_I1 || m.type() == AcEquationType.BRANCH_TARGET_I2)
                .toList();
        assertFalse(currents.isEmpty(), "a current measurement must reach the solver, not be refused by it");
        for (WlsResult.MeasurementResult current : currents) {
            assertEquals(0, current.residual(), 1e-6,
                    "a noise-free current measurement leaves no residual on " + current.elementId());
            assertTrue(current.value() > 0, "a current comes back in amperes, so it is positive");
        }
    }

    @Test
    void leavesCurrentMeasurementsOutOfTheFirstIterationFromAFlatStart() {
        List<LfMeasurement> measurements = withNoiseFreeValues(withCurrentMeasurements(describeRedundantMeterSet()));

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (LfBus bus : lfNetwork.getBuses()) {
            assertEquals(trueV[bus.getNum()] * bus.getNominalV(), busResult(result, bus.getId()).v(), 1e-6);
        }
    }

    @Test
    void aCurrentMeasurementHasNoDerivativeAtAFlatStart() {
        List<LfMeasurement> measurements = withNoiseFreeValues(withCurrentMeasurements(describeRedundantMeterSet()));
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);

        WlsResult result = estimator.estimate(new WlsParameters(WlsParameters.DEFAULT_MAX_ITERATIONS,
                WlsParameters.DEFAULT_TOLERANCE, WlsParameters.DEFAULT_MAX_STEP, false));

        assertEquals(Status.FAILED, result.getStatus(),
                "which is why the first iteration leaves current measurements out unless told otherwise");
        assertTrue(result.getStatusText().contains("derivative"), result.getStatusText());
    }

    private List<LfMeasurement> withCurrentMeasurements(List<LfMeasurement> described) {
        List<LfMeasurement> withCurrents = new ArrayList<>(described);
        for (LfBranch branch : lfNetwork.getBranches()) {
            if (branch.getBus1() != null && branch.getBus2() != null) {
                for (TwoSides side : TwoSides.values()) {
                    withCurrents.add(LfMeasurement.of(AcEquationType.branchTargetI(side), branch, 0, 0.05));
                }
            }
        }
        return withCurrents;
    }

    @Test
    void scalesAStepLongerThanTheLimitDownToIt() {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork,
                withNoiseFreeValues(describeRedundantMeterSet()));

        // from a flat start the first whole step moves some angle by more than 0.05 rad. The step is below the
        // tolerance of 1, so the iteration stops after it and the result is the state after one step
        WlsResult result = estimator.estimate(new WlsParameters(1, 1, 0.05, true));

        double largestChange = 0;
        for (LfBus bus : lfNetwork.getBuses()) {
            WlsResult.BusResult busResult = busResult(result, bus.getId());
            largestChange = Math.max(largestChange, Math.abs(busResult.v() / bus.getNominalV() - 1));
            largestChange = Math.max(largestChange, Math.abs(Math.toRadians(busResult.angle())));
        }
        assertEquals(0.05, largestChange, 1e-12, "the largest change is brought to the limit and the rest keep their proportion");
    }

    @Test
    void iteratesWithTheSolverItIsGiven() {
        // a solver that calls the start the answer, which no other could be mistaken for
        WlsSolverFactory standingStill = new WlsSolverFactory() {
            @Override
            public String getName() {
                return "STANDING_STILL";
            }

            @Override
            public WlsSolver create(WlsProblem problem, JacobianMatrix<AcVariableType, AcEquationType> jacobian,
                                    WlsParameters parameters) {
                return new WlsSolver() {
                    @Override
                    public String getName() {
                        return "STANDING_STILL";
                    }

                    @Override
                    public WlsSolverResult run() {
                        return new WlsSolverResult(WlsSolverStatus.CONVERGED, "", 0);
                    }

                    @Override
                    public GainFactorization factorizeGain(Matrix scaledJacobian) {
                        return new LuGainFactorization(scaledJacobian);
                    }
                };
            }
        };
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork,
                withNoiseFreeValues(describeRedundantMeterSet()), new SparseMatrixFactory(), standingStill);

        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus());
        assertEquals(0, result.getIterationCount());
        LfBus bus = lfNetwork.getBuses().get(1);
        assertEquals(bus.getNominalV(), busResult(result, bus.getId()).v(), 1e-9, "still at the flat start");
        assertTrue(busResult(result, bus.getId()).vStandardDeviation() > 0,
                "the accuracy is worked out with the factorization the solver supplies");
    }

    @Test
    void endsUnobservableWhenTheMeasurementsMakeNoBusObservable() {
        LfBranch branch = branchAtTheReferenceBus();
        // one flow measurement for three unknowns: the voltage at each end and the angle at the far end
        List<LfMeasurement> measurements = List.of(
                LfMeasurement.of(AcEquationType.branchTargetP(TwoSides.ONE), branch, 0.1, 0.01));

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(Status.UNOBSERVABLE, result.getStatus());
        assertTrue(result.getStatusText().contains("0 of 14 buses"), result.getStatusText());
        assertEquals(0, result.getIterationCount(), "the observability analysis already gives the answer, so no iteration is run");
        assertTrue(result.getBusResults().isEmpty(), "no bus is estimated");
        assertTrue(result.getMeasurementResults().isEmpty(), "no measurement is used");
        assertFalse(result.getObservability().isUsed(0));
    }

    private LfBranch branchAtTheReferenceBus() {
        return lfNetwork.getBranches().stream()
                .filter(b -> b.getBus1() != null && b.getBus2() != null)
                .filter(b -> b.getBus1().isReference() || b.getBus2().isReference())
                .findFirst()
                .orElseThrow();
    }

    @Test
    void estimatesAnIslandThatDoesNotContainTheReferenceBusOfTheNetwork() {
        LfBranch branch = lfNetwork.getBranches().stream()
                .filter(b -> b.getBus1() != null && b.getBus2() != null)
                .filter(b -> !b.getBus1().isReference() && !b.getBus2().isReference())
                .findFirst()
                .orElseThrow();
        // these measurements make both buses observable, and neither bus is the reference bus of the network
        List<LfMeasurement> measurements = withNoiseFreeValues(List.of(
                LfMeasurement.of(AcEquationType.BUS_TARGET_V, branch.getBus1(), 0, 0.004),
                LfMeasurement.of(AcEquationType.BUS_TARGET_V, branch.getBus2(), 0, 0.004),
                LfMeasurement.of(AcEquationType.BRANCH_TARGET_P1, branch, 0, 0.01),
                LfMeasurement.of(AcEquationType.BRANCH_TARGET_Q1, branch, 0, 0.01)));

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertEquals(2, result.getBusResults().size(), "only the two observable buses are in the result");
        assertEquals(1, result.getReferenceBusIds().size(), "the island has its own reference bus");
        LfBus first = branch.getBus1().getNum() < branch.getBus2().getNum() ? branch.getBus1() : branch.getBus2();
        assertEquals(first.getId(), result.getReferenceBusIds().get(0));
        double angle1 = busResult(result, branch.getBus1().getId()).angle();
        double angle2 = busResult(result, branch.getBus2().getId()).angle();
        assertEquals(Math.toDegrees(trueAngle[branch.getBus1().getNum()] - trueAngle[branch.getBus2().getNum()]), angle1 - angle2, 1e-6);
        assertEquals(trueV[branch.getBus1().getNum()] * branch.getBus1().getNominalV(), busResult(result, branch.getBus1().getId()).v(), 1e-6);
        assertEquals(List.of(branch.getId()), result.getBranchResults().stream().map(WlsResult.BranchResult::branchId).toList());
    }

    @Test
    void callsAnEmptyMeasurementSetUnobservable() {
        WlsResult result = estimateFromFlat(List.of());

        assertEquals(Status.UNOBSERVABLE, result.getStatus());
        assertTrue(result.getBusResults().isEmpty(), "without measurements nothing is estimated");
    }

    /** The measurements of the redundant set, without those that this predicate selects. */
    private List<LfMeasurement> redundantSetWithout(Predicate<LfMeasurement> dropped) {
        return describeRedundantMeterSet().stream().filter(dropped.negate()).toList();
    }

    private static boolean isAt(LfMeasurement measurement, LfBus bus) {
        return measurement.element() == bus;
    }

    private static boolean isInjection(LfMeasurement measurement) {
        return measurement.type() == AcEquationType.BUS_TARGET_P || measurement.type() == AcEquationType.BUS_TARGET_Q;
    }

    @Test
    void classifiesTheWholeNetworkAsObservableWithARedundantMeasurementSet() {
        List<LfMeasurement> measurements = describeRedundantMeterSet();

        LfObservabilityResult observability = ObservabilityAnalysis.analyse(lfNetwork, measurements, true);

        assertTrue(observability.isFullyObservable());
        assertEquals(1, observability.getIslands().size());
        LfObservabilityResult.Island island = observability.getIslands().get(0);
        assertEquals(IslandStatus.OBSERVABLE, island.status());
        assertEquals(lfNetwork.getBuses().size(), island.busIds().size());
        assertTrue(lfNetwork.getBusById(island.referenceBusId()).isReference(), "the island contains the reference bus of the network and uses it as its own");
        assertTrue(observability.getUnobservableBranchIds().isEmpty());
        for (int i = 0; i < measurements.size(); i++) {
            assertTrue(observability.isUsed(i));
            assertEquals(Optional.of(false), observability.isCritical(i), "the network stays observable without any one measurement of this set");
        }
    }

    @Test
    void analysisAndEstimationAgreeOnTheCriticalMeasurementsOfAMinimalSet() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeMinimalMeterSet());

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        LfObservabilityResult observability = ObservabilityAnalysis.analyse(lfNetwork, measurements, true);
        for (int i = 0; i < measurements.size(); i++) {
            assertEquals(Optional.of(true), observability.isCritical(i),
                    "the observability analysis and the estimation must agree on the critical measurements: " + measurements.get(i).element().getId());
            assertTrue(result.getMeasurementResults().get(i).isCritical());
        }
        assertTrue(result.getObservability().isCritical(0).isEmpty(), "an estimation does not search for the critical measurements");
    }

    @Test
    void classifiesABusWithoutMeasurementsAsObservableThroughTheInjectionOfItsNeighbor() {
        LfBranch radialBranch = lfNetwork.getBranchById("L7-8-1");
        LfBus endBus = radialBranch.getBus2();
        List<LfMeasurement> measurements = redundantSetWithout(measurement -> isAt(measurement, endBus) || measurement.element() == radialBranch);

        LfObservabilityResult observability = ObservabilityAnalysis.analyse(lfNetwork, measurements);

        assertTrue(observability.isFullyObservable(),
                "the injection at the near end minus the measured flows on its other branches gives the flow on the radial branch");
    }

    @Test
    void estimatesTheObservableIslandWhenARadialBranchIsUnobservable() {
        LfBranch radialBranch = lfNetwork.getBranchById("L7-8-1");
        LfBus nearBus = radialBranch.getBus1();
        LfBus endBus = radialBranch.getBus2();
        List<LfMeasurement> measurements = withNoiseFreeValues(
                redundantSetWithout(measurement -> isAt(measurement, endBus) || measurement.element() == radialBranch || isAt(measurement, nearBus) && isInjection(measurement)));

        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        WlsResult result = estimator.estimate();

        LfObservabilityResult observability = result.getObservability();
        assertFalse(observability.isFullyObservable());
        assertEquals(List.of(radialBranch.getId()), observability.getUnobservableBranchIds());
        assertEquals(IslandStatus.NON_OBSERVABLE, observability.getIsland(endBus.getId()).orElseThrow().status());
        assertEquals(List.of(endBus.getId()), observability.getIsland(endBus.getId()).orElseThrow().busIds());
        assertEquals(13, observability.getIsland(nearBus.getId()).orElseThrow().busIds().size());

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertEquals(13, result.getBusResults().size());
        assertTrue(result.getBusResults().stream().noneMatch(bus -> bus.busId().equals(endBus.getId())), "the bus at the end of the radial branch is not estimated");
        assertTrue(result.getBranchResults().stream().noneMatch(branch -> branch.branchId().equals(radialBranch.getId())));
        for (WlsResult.BusResult bus : result.getBusResults()) {
            LfBus lfBus = lfNetwork.getBusById(bus.busId());
            assertEquals(trueV[lfBus.getNum()] * lfBus.getNominalV(), bus.v(), 1e-6);
        }
        assertEquals(measurements.size() - (2 * 13 - 1), result.getDegreesOfFreedom());
    }

    @Test
    void doesNotUseAnInjectionAtTheEndOfAnUnobservableBranch() {
        LfBus bus6 = lfNetwork.getBranchById("L6-12-1").getBus1();
        LfBus bus12 = lfNetwork.getBranchById("L6-12-1").getBus2();
        LfBus bus13 = lfNetwork.getBranchById("L6-13-1").getBus2();
        List<LfMeasurement> measurements = withNoiseFreeValues(describeSetWithoutMeasurementsAtBuses12And13());

        WlsResult result = estimateFromFlat(measurements);

        LfObservabilityResult observability = ObservabilityAnalysis.analyse(lfNetwork, measurements, true);
        assertEquals(4, observability.getUnobservableBranchIds().size(), "the three branches that lead to the two buses, and the branch between them");
        assertEquals(List.of(bus12.getId(), bus13.getId()), observability.getIsland(bus12.getId()).orElseThrow().busIds(),
                "the two buses form one island that is not observable");
        for (int i = 0; i < measurements.size(); i++) {
            // the injection at bus 6 includes the flows of two unobservable branches, so it gives no information about its own island
            boolean injectionAtBus6 = isAt(measurements.get(i), bus6) && isInjection(measurements.get(i));
            assertEquals(!injectionAtBus6, observability.isUsed(i));
            assertEquals(injectionAtBus6, observability.isCritical(i).isEmpty());
        }
        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertEquals(12, result.getBusResults().size());
        assertEquals(measurements.size() - 2, result.getMeasurementResults().size(), "the two measurements that are not used have no result");
        assertEquals(IntStream.range(0, measurements.size()).filter(observability::isUsed).boxed().toList(),
                result.getMeasurementResults().stream().map(WlsResult.MeasurementResult::measurementIndex).toList(),
                "each entry gives the index of its measurement");
        assertEquals(trueV[bus6.getNum()] * bus6.getNominalV(), busResult(result, bus6.getId()).v(), 1e-6);
    }

    /**
     * The redundant set without the measurements at buses 12 and 13 and on their branches. Both buses
     * are connected to bus 6. The injection at bus 14 is removed too, because it would make the
     * branch between buses 13 and 14 observable.
     */
    private List<LfMeasurement> describeSetWithoutMeasurementsAtBuses12And13() {
        LfBus bus12 = lfNetwork.getBranchById("L6-12-1").getBus2();
        LfBus bus13 = lfNetwork.getBranchById("L6-13-1").getBus2();
        LfBus bus14 = lfNetwork.getBranchById("L13-14-1").getBus2();
        Predicate<LfMeasurement> isAtBus12Or13 = measurement -> isAt(measurement, bus12) || isAt(measurement, bus13)
                || measurement.element() instanceof LfBranch branch && (bus12.getBranches().contains(branch) || bus13.getBranches().contains(branch));
        return redundantSetWithout(isAtBus12Or13.or(measurement -> isAt(measurement, bus14) && isInjection(measurement)));
    }

    @Test
    void estimatesTheObservableIslandWhenABusOutsideItHasNoInitialVoltage() {
        LfBus unobservableBus = lfNetwork.getBranchById("L6-12-1").getBus2();
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, withNoiseFreeValues(describeSetWithoutMeasurementsAtBuses12And13()));
        // NaN is the initial voltage of a bus when the network has no voltage for it
        VoltageInitializer flat = new UniformValueVoltageInitializer();
        estimator.init(new VoltageInitializer() {
            @Override
            public void prepare(LfNetwork network, ReportNode reportNode) {
                flat.prepare(network, reportNode);
            }

            @Override
            public double getMagnitude(LfBus bus) {
                return bus == unobservableBus ? Double.NaN : flat.getMagnitude(bus);
            }

            @Override
            public double getAngle(LfBus bus) {
                return flat.getAngle(bus);
            }

            @Override
            public double getDcVoltage(LfDcBus dcBus) {
                return flat.getDcVoltage(dcBus);
            }
        });

        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), "a NaN initial voltage at a bus outside the observable island must not make the estimation fail: "
                + result.getStatusText());
        assertEquals(12, result.getBusResults().size());
    }

    @Test
    void setsTheAngleOfASingleBusIslandToZero() {
        LfBus bus = lfNetwork.getBuses().get(3);
        List<LfMeasurement> measurements = withNoiseFreeValues(List.of(LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, 0, 0.004)));

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertEquals(List.of(bus.getId()), result.getReferenceBusIds());
        assertEquals(1, result.getBusResults().size());
        assertEquals(trueV[bus.getNum()] * bus.getNominalV(), result.getBusResults().get(0).v(), 1e-6);
        assertEquals(0, result.getBusResults().get(0).angle(), "no measurement involves the angle of this bus, which is its own reference bus");
    }

    /** The three transformers between the high voltage buses and the low voltage buses of the 14 bus network. */
    private List<LfBranch> transformersBetweenHighAndLowVoltage() {
        return List.of(lfNetwork.getBranchById("T4-7-1"), lfNetwork.getBranchById("T4-9-1"), lfNetwork.getBranchById("T5-6-1"));
    }

    private List<LfMeasurement> describeSetThatSplitsTheNetworkIntoTwoIslands() {
        List<LfBranch> transformers = transformersBetweenHighAndLowVoltage();
        return redundantSetWithout(measurement -> transformers.contains(measurement.element())
                || isInjection(measurement) && transformers.stream().anyMatch(transformer -> isAt(measurement, transformer.getBus1()) || isAt(measurement, transformer.getBus2())));
    }

    @Test
    void estimatesTwoIslandsEachWithItsOwnReferenceBus() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeSetThatSplitsTheNetworkIntoTwoIslands());

        WlsResult result = estimateFromFlat(measurements);

        LfObservabilityResult observability = result.getObservability();
        assertFalse(observability.isFullyObservable(), "every bus is observable, but the angle difference between the two islands is unknown");
        assertEquals(2, observability.getIslands().size());
        assertTrue(observability.getIslands().stream().allMatch(island -> island.status() == IslandStatus.OBSERVABLE));
        assertEquals(3, observability.getUnobservableBranchIds().size());

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertEquals(14, result.getBusResults().size());
        assertEquals(2, result.getReferenceBusIds().size());
        assertEquals(0, result.getObjectiveFunctionValue(), 1e-12);
        assertEquals(lfNetwork.getBranches().size() - 3, result.getBranchResults().size());
        for (LfObservabilityResult.Island island : observability.getIslands()) {
            double reference = trueAngle[lfNetwork.getBusById(island.referenceBusId()).getNum()];
            for (String busId : island.busIds()) {
                LfBus bus = lfNetwork.getBusById(busId);
                assertEquals(trueV[bus.getNum()] * bus.getNominalV(), busResult(result, busId).v(), 1e-6);
                assertEquals(Math.toDegrees(trueAngle[bus.getNum()] - reference), busResult(result, busId).angle(), 1e-6,
                        "inside an island, angles are relative to its reference bus");
            }
        }
    }

    /**
     * The measurements of two islands, with their values. In each of the given islands, the value of
     * one bus measurement is moved by 1e300 standard deviations, so that the iteration on that island
     * overflows.
     */
    private List<LfMeasurement> twoIslandsWithAnOverflowingValueIn(int... islandNumbers) {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeSetThatSplitsTheNetworkIntoTwoIslands());
        List<LfObservabilityResult.Island> islands = ObservabilityAnalysis.analyse(lfNetwork, measurements).getIslands();
        for (int number : islandNumbers) {
            List<String> busIds = islands.get(number - 1).busIds();
            List<LfMeasurement> current = measurements;
            int measurementIndex = IntStream.range(0, current.size())
                    .filter(i -> current.get(i).element() instanceof LfBus bus && busIds.contains(bus.getId()))
                    .findFirst()
                    .orElseThrow();
            measurements = moveOneMeasurement(current, measurementIndex, 1e300);
        }
        return measurements;
    }

    @Test
    void estimatesTheIslandWithTheMostBusesWhenTheEstimationOfAnIslandWithFewerBusesFails() {
        // island 1 has 5 buses and island 2 has 9
        WlsResult result = estimateFromFlat(twoIslandsWithAnOverflowingValueIn(1));

        assertEquals(List.of(Status.FAILED, Status.ESTIMATED),
                result.getIslandResults().stream().map(WlsResult.IslandResult::status).toList(), "each island is solved separately");
        assertEquals(Status.ESTIMATED, result.getStatus(), "the status is the status of the island with the most buses");
        assertTrue(result.getStatusText().contains("1 of 2 observable islands is not estimated"), result.getStatusText());
        assertFalse(result.getStatusText().contains("The result contains no island of this synchronous component"), result.getStatusText());
        LfObservabilityResult.Island estimatedIsland = result.getObservability().getIslands().get(1);
        assertEquals(estimatedIsland.busIds(), result.getBusResults().stream().map(WlsResult.BusResult::busId).toList(), "the results contain only that island");
        assertEquals(List.of(estimatedIsland.referenceBusId()), result.getReferenceBusIds());
        assertEquals(0, result.getObjectiveFunctionValue(), 1e-12, "the measurements of the other island are not in the objective");
        for (String busId : estimatedIsland.busIds()) {
            LfBus bus = lfNetwork.getBusById(busId);
            assertEquals(trueV[bus.getNum()] * bus.getNominalV(), busResult(result, busId).v(), 1e-6);
        }
    }

    @Test
    void returnsAnEmptyResultWhenTheIslandWithTheMostBusesIsNotEstimated() {
        WlsResult result = estimateFromFlat(twoIslandsWithAnOverflowingValueIn(2));

        assertEquals(List.of(Status.ESTIMATED, Status.FAILED),
                result.getIslandResults().stream().map(WlsResult.IslandResult::status).toList());
        assertEquals(Status.FAILED, result.getStatus(), "the status is the status of the island with the most buses");
        assertTrue(result.getStatusText().contains("1 of 2 observable islands is not estimated"), result.getStatusText());
        assertTrue(result.getStatusText().contains("The result contains no island of this synchronous component"), result.getStatusText());
        assertTrue(result.getBusResults().isEmpty(), "the island with 5 buses converged, but it is not returned without the island with 9 buses");
        assertTrue(result.getBranchResults().isEmpty());
        assertTrue(result.getMeasurementResults().isEmpty());
        assertTrue(result.getReferenceBusIds().isEmpty());
    }

    /** The voltages and the flows at side 1 of a line. They make the two buses of the line one observable island. */
    private List<LfMeasurement> describeIslandOfTwoBuses(String lineId) {
        LfBranch line = lfNetwork.getBranchById(lineId);
        return List.of(
                LfMeasurement.of(AcEquationType.BUS_TARGET_V, line.getBus1(), 0, 0.004),
                LfMeasurement.of(AcEquationType.BUS_TARGET_V, line.getBus2(), 0, 0.004),
                LfMeasurement.of(AcEquationType.BRANCH_TARGET_P1, line, 0, 0.01),
                LfMeasurement.of(AcEquationType.BRANCH_TARGET_Q1, line, 0, 0.01));
    }

    @Test
    void takesTheIslandWithTheLowerNumberWhenTwoIslandsHaveTheSameNumberOfBuses() {
        List<LfMeasurement> exact = new ArrayList<>(describeIslandOfTwoBuses("L1-2-1"));
        exact.addAll(describeIslandOfTwoBuses("L9-10-1"));
        List<LfMeasurement> measurements = withNoiseFreeValues(exact);
        // the first measurement of each island is the voltage at its first bus
        WlsResult firstIslandFails = estimateFromFlat(moveOneMeasurement(measurements, 0, 1e300));
        WlsResult secondIslandFails = estimateFromFlat(moveOneMeasurement(measurements, 4, 1e300));

        assertEquals(List.of(Status.FAILED, Status.ESTIMATED), firstIslandFails.getIslandResults().stream().map(WlsResult.IslandResult::status).toList());
        assertEquals(Status.FAILED, firstIslandFails.getStatus());
        assertTrue(firstIslandFails.getBusResults().isEmpty());
        assertEquals(List.of(Status.ESTIMATED, Status.FAILED), secondIslandFails.getIslandResults().stream().map(WlsResult.IslandResult::status).toList());
        assertEquals(Status.ESTIMATED, secondIslandFails.getStatus());
        assertEquals(2, secondIslandFails.getBusResults().size());
        int secondIslandNumber = secondIslandFails.getIslandResults().get(1).islandNumber();
        assertTrue(secondIslandFails.getStatusText().contains("island " + secondIslandNumber + " with 2 buses"), secondIslandFails.getStatusText());
    }

    @Test
    void endsFailedWhenTheEstimationOfEveryIslandFails() {
        WlsResult result = estimateFromFlat(twoIslandsWithAnOverflowingValueIn(1, 2));

        List<LfObservabilityResult.Island> islands = result.getObservability().getIslands();
        LfObservabilityResult.Island withMostBuses = islands.get(0).busCount() >= islands.get(1).busCount() ? islands.get(0) : islands.get(1);
        assertEquals(Status.FAILED, result.getStatus());
        assertTrue(result.getStatusText().contains("2 of 2 observable islands are not estimated"), result.getStatusText());
        assertTrue(result.getStatusText().contains("island " + withMostBuses.number() + " with " + withMostBuses.busCount() + " buses"), result.getStatusText());
        assertTrue(result.getBusResults().isEmpty());
        assertTrue(result.getReferenceBusIds().isEmpty());
    }

    /** Starts every bus at the given voltage magnitude and angle, per unit and radians, indexed by bus number. */
    private static VoltageInitializer startingAt(double[] v, double[] angle) {
        return new VoltageInitializer() {
            @Override
            public void prepare(LfNetwork network, ReportNode reportNode) {
                // nothing to prepare
            }

            @Override
            public double getMagnitude(LfBus bus) {
                return v[bus.getNum()];
            }

            @Override
            public double getAngle(LfBus bus) {
                return angle[bus.getNum()];
            }

            @Override
            public double getDcVoltage(LfDcBus dcBus) {
                return 1;
            }
        };
    }

    @Test
    void doesNotReturnAnIslandThatReachesTheMaximumNumberOfIterations() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeSetThatSplitsTheNetworkIntoTwoIslands());
        List<LfObservabilityResult.Island> islands = ObservabilityAnalysis.analyse(lfNetwork, measurements).getIslands();
        // island 2, which has the most buses, starts at the solution. Island 1 starts at a flat profile, which one iteration does not solve
        double[] v = trueV.clone();
        double[] angle = trueAngle.clone();
        for (String busId : islands.get(0).busIds()) {
            LfBus bus = lfNetwork.getBusById(busId);
            v[bus.getNum()] = 1;
            angle[bus.getNum()] = 0;
        }
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        estimator.init(startingAt(v, angle));

        WlsResult result = estimator.estimate(new WlsParameters(1, 1e-6));

        assertEquals(List.of(Status.DID_NOT_CONVERGE, Status.ESTIMATED),
                result.getIslandResults().stream().map(WlsResult.IslandResult::status).toList());
        assertEquals(Status.ESTIMATED, result.getStatus(), "an island that did not converge is not in the results, like an island that failed");
        assertTrue(result.getStatusText().contains("1 of 2 observable islands is not estimated"), result.getStatusText());
        assertTrue(result.getStatusText().contains("The maximum number of iterations was reached"), result.getStatusText());
        assertEquals(islands.get(1).busIds(), result.getBusResults().stream().map(WlsResult.BusResult::busId).toList(), "the results contain only the estimated island");
        assertEquals(List.of(islands.get(1).referenceBusId()), result.getReferenceBusIds());
    }

    @Test
    void takesTheStatusOfTheIslandWithTheMostBusesWhenNoIslandIsEstimated() {
        List<LfObservabilityResult.Island> islands = ObservabilityAnalysis.analyse(lfNetwork, describeSetThatSplitsTheNetworkIntoTwoIslands()).getIslands();
        int numberOfIslandWithMostBuses = islands.get(0).busCount() >= islands.get(1).busCount() ? 1 : 2;
        // one iteration from a flat start is not enough for an island, and a value of 1e300 makes its iteration overflow
        WlsParameters oneIteration = new WlsParameters(1, 1e-6);

        WlsResult mostBusesFailed = new WlsStateEstimator(lfNetwork, twoIslandsWithAnOverflowingValueIn(numberOfIslandWithMostBuses)).estimate(oneIteration);
        WlsResult mostBusesDidNotConverge = new WlsStateEstimator(lfNetwork, twoIslandsWithAnOverflowingValueIn(3 - numberOfIslandWithMostBuses)).estimate(oneIteration);

        assertEquals(Status.FAILED, mostBusesFailed.getStatus());
        assertEquals(Status.DID_NOT_CONVERGE, mostBusesDidNotConverge.getStatus());
        assertTrue(mostBusesDidNotConverge.getStatusText().contains("2 of 2 observable islands are not estimated"), mostBusesDidNotConverge.getStatusText());
        assertTrue(mostBusesDidNotConverge.getStatusText().contains("The maximum number of iterations was reached"), mostBusesDidNotConverge.getStatusText());
        assertTrue(mostBusesFailed.getBusResults().isEmpty() && mostBusesDidNotConverge.getBusResults().isEmpty());
    }

    @Test
    void returnsNoInjectionForABusAtAnUnobservableBranch() {
        WlsResult result = estimateFromFlat(withNoiseFreeValues(describeSetThatSplitsTheNetworkIntoTwoIslands()));

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertEquals(14, result.getBusResults().size());
        List<String> endsOfTheTransformers = transformersBetweenHighAndLowVoltage().stream()
                .flatMap(transformer -> Stream.of(transformer.getBus1().getId(), transformer.getBus2().getId()))
                .toList();
        for (WlsResult.BusResult bus : result.getBusResults()) {
            boolean withoutInjection = Double.isNaN(bus.p()) && Double.isNaN(bus.q());
            boolean withInjection = Double.isFinite(bus.p()) && Double.isFinite(bus.q());
            assertTrue(endsOfTheTransformers.contains(bus.busId()) ? withoutInjection : withInjection,
                    "the flow of an unobservable branch is unknown, although the islands at both of its ends are estimated: " + bus);
        }
    }

    /** The load-flow state, with a negative voltage magnitude at one bus and the angles of some buses shifted by 180 degrees. */
    private VoltageInitializer startingAtTheTrueStateWith(LfBus busWithNegativeMagnitude, Predicate<LfBus> hasShiftedAngle) {
        double[] v = trueV.clone();
        double[] angle = trueAngle.clone();
        v[busWithNegativeMagnitude.getNum()] = -v[busWithNegativeMagnitude.getNum()];
        for (LfBus bus : lfNetwork.getBuses()) {
            if (hasShiftedAngle.test(bus)) {
                angle[bus.getNum()] += Math.PI;
            }
        }
        return startingAt(v, angle);
    }

    private void assertTheTrueStateIsReturned(WlsResult result) {
        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertEquals(0, result.getObjectiveFunctionValue(), 1e-9);
        double referenceAngle = busResult(result, result.getReferenceBusIds().get(0)).angle();
        double trueReferenceAngle = trueAngle[lfNetwork.getBusById(result.getReferenceBusIds().get(0)).getNum()];
        for (LfBus bus : lfNetwork.getBuses()) {
            WlsResult.BusResult busResult = busResult(result, bus.getId());
            assertEquals(trueV[bus.getNum()] * bus.getNominalV(), busResult.v(), 1e-6, "the voltage magnitude of " + bus.getId() + " is positive");
            assertEquals(Math.toDegrees(trueAngle[bus.getNum()] - trueReferenceAngle), busResult.angle() - referenceAngle, 1e-6);
        }
    }

    @Test
    void returnsAPositiveMagnitudeWhenTheIterationConvergedToANegativeOne() {
        LfBus bus = lfNetwork.getBusById("VL5_0");
        // without a voltage measurement at the bus, the model predicts the same value for every measurement at (v, phi) and at (-v, phi + 180 degrees)
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork,
                withNoiseFreeValues(redundantSetWithout(measurement -> measurement.type() == AcEquationType.BUS_TARGET_V && isAt(measurement, bus))));
        estimator.init(startingAtTheTrueStateWith(bus, other -> other == bus));

        assertTheTrueStateIsReturned(estimator.estimate());
    }

    @Test
    void returnsAPositiveMagnitudeWhenTheReferenceBusConvergedToANegativeOne() {
        LfBus reference = lfNetwork.getBuses().stream().filter(LfBus::isReference).findFirst().orElseThrow();
        // the angle of the reference bus is fixed, so the equivalent state has the angles of all other buses shifted
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork,
                withNoiseFreeValues(redundantSetWithout(measurement -> measurement.type() == AcEquationType.BUS_TARGET_V && isAt(measurement, reference))));
        estimator.init(startingAtTheTrueStateWith(reference, other -> other != reference));

        assertTheTrueStateIsReturned(estimator.estimate());
    }

    @Test
    void iteratesAgainWhenABusWithAVoltageMeasurementConvergedToANegativeMagnitude() {
        LfBus bus = lfNetwork.getBusById("VL5_0");
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, withNoiseFreeValues(describeRedundantMeterSet()));
        // the power measurements keep the iteration close to this start, although the voltage measurement at the bus contradicts it
        estimator.init(startingAtTheTrueStateWith(bus, other -> other == bus));

        WlsResult result = estimator.estimate();

        // without a second iteration, the voltage measurement at the bus would keep a residual and the state would not be the true one
        assertTheTrueStateIsReturned(result);
        WlsResult withoutSignChange = estimateFromFlat(withNoiseFreeValues(describeRedundantMeterSet()));
        assertTrue(result.getIterationCount() > withoutSignChange.getIterationCount() + 1,
                "the iteration count is the sum of the two iterations on the island");
    }

    /**
     * A set in which the flows at the other end of its line are the only measurements that depend on
     * the state of bus 8. The estimate therefore reproduces a wrong value of these flows exactly. The
     * reactive flow is set to 8 per unit. The voltage at bus 8 is then approximately
     * v7 - x q / v7 = -0.27 per unit. The estimator returns it as 0.27 per unit after the sign change.
     */
    private List<LfMeasurement> describeSetWithAWrongReactiveFlowTowardsBus8() {
        LfBranch line = lfNetwork.getBranchById("L7-8-1");
        List<LfMeasurement> measurements = new ArrayList<>(withNoiseFreeValues(redundantSetWithout(measurement -> isAt(measurement, line.getBus2())
                || isInjection(measurement) && isAt(measurement, line.getBus1())
                || measurement.element() == line && (measurement.type() == AcEquationType.BRANCH_TARGET_P2 || measurement.type() == AcEquationType.BRANCH_TARGET_Q2))));
        int reactiveFlowIndex = IntStream.range(0, measurements.size())
                .filter(i -> measurements.get(i).element() == line && measurements.get(i).type() == AcEquationType.BRANCH_TARGET_Q1)
                .findFirst()
                .orElseThrow();
        LfMeasurement exact = measurements.get(reactiveFlowIndex);
        measurements.set(reactiveFlowIndex, new LfMeasurement(exact.type(), exact.element(), 8, exact.sigmaPu(), exact.sourceMeasurementIds()));
        return measurements;
    }

    @Test
    void endsFailedWhenAnEstimatedVoltageIsNotRealistic() {
        WlsResult result = estimateFromFlat(describeSetWithAWrongReactiveFlowTowardsBus8());

        assertEquals(Status.FAILED, result.getStatus(), "no residual reveals the wrong measurement, but the voltage it leads to is not realistic");
        assertTrue(result.getStatusText().contains("1 voltage magnitude outside the realistic range from 0.5 to 2.0 per unit: VL8_0 (0.266"), result.getStatusText());
        assertTrue(result.getBusResults().isEmpty());
    }

    @Test
    void checksTheVoltagesAgainstTheRealisticRangeThatWasSet() {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, describeSetWithAWrongReactiveFlowTowardsBus8());
        estimator.setRealisticVoltageRange(0.2, 2);

        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        LfBus bus8 = lfNetwork.getBusById("VL8_0");
        assertEquals(0.266 * bus8.getNominalV(), busResult(result, "VL8_0").v(), 1e-3 * bus8.getNominalV());
    }

    @Test
    void throwsForARealisticVoltageRangeThatIsNotValid() {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, List.of());

        assertThrows(IllegalArgumentException.class, () -> estimator.setRealisticVoltageRange(-0.1, 2));
        assertThrows(IllegalArgumentException.class, () -> estimator.setRealisticVoltageRange(1, 1));
        assertThrows(IllegalArgumentException.class, () -> estimator.setRealisticVoltageRange(Double.NaN, 2));
        assertThrows(IllegalArgumentException.class, () -> estimator.setRealisticVoltageRange(0.5, Double.NaN));
    }

    @Test
    void estimatesNothingOfANetworkThatIsNotFullyObservableUnderTheSkipComponentPolicy() {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, withNoiseFreeValues(describeSetThatSplitsTheNetworkIntoTwoIslands()));

        WlsResult result = estimator.estimate(new WlsParameters(), UnobservablePolicy.SKIP_COMPONENT);

        assertEquals(Status.UNOBSERVABLE, result.getStatus());
        assertTrue(result.getStatusText().contains("2 observable islands"), result.getStatusText());
        assertTrue(result.getBusResults().isEmpty());
        assertEquals(2, result.getObservability().getIslands().size(), "the result of the observability analysis is still returned");
    }

    @Test
    void throwsForANetworkThatIsNotFullyObservableUnderTheThrowPolicy() {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, withNoiseFreeValues(describeSetThatSplitsTheNetworkIntoTwoIslands()));
        WlsParameters parameters = new WlsParameters();

        PowsyblException exception = assertThrows(PowsyblException.class, () -> estimator.estimate(parameters, UnobservablePolicy.THROW));

        assertTrue(exception.getMessage().contains("3 branches are unobservable"), exception.getMessage());
    }

    @Test
    void estimatesAFullyObservableNetworkUnderEveryPolicy() {
        for (UnobservablePolicy policy : UnobservablePolicy.values()) {
            WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, withNoiseFreeValues(describeRedundantMeterSet()));

            WlsResult result = estimator.estimate(new WlsParameters(), policy);

            assertEquals(Status.ESTIMATED, result.getStatus(), "the policy applies only to a network that is not fully observable: " + policy);
            assertEquals(14, result.getBusResults().size());
        }
    }

    @Test
    void findsNoObservableIslandWithoutAVoltageMeasurement() {
        List<LfMeasurement> measurements = redundantSetWithout(measurement -> measurement.type() == AcEquationType.BUS_TARGET_V);

        LfObservabilityResult observability = ObservabilityAnalysis.analyse(lfNetwork, measurements);

        assertTrue(observability.getIslands().stream().noneMatch(island -> island.status() == IslandStatus.OBSERVABLE),
                "flows and injections give only magnitude differences, and the analysis does not use the shunt admittances");
        assertEquals(1, observability.getIslands().size(), "connected buses that are not observable form one island");

        List<LfMeasurement> withOneVoltage = new ArrayList<>(measurements);
        withOneVoltage.add(LfMeasurement.of(AcEquationType.BUS_TARGET_V, lfNetwork.getBuses().get(3), 1, 0.004));
        LfObservabilityResult withVoltageMeasurement = ObservabilityAnalysis.analyse(lfNetwork, withOneVoltage, true);
        assertTrue(withVoltageMeasurement.isFullyObservable());
        assertEquals(Optional.of(true), withVoltageMeasurement.isCritical(withOneVoltage.size() - 1), "the only voltage measurement is critical");
    }

    @Test
    void startsFromAFlatProfileWhenGivenNoStart() {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork,
                withNoiseFreeValues(describeRedundantMeterSet()));

        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
    }

    @Test
    void startsFromADcLoadFlowWhenGivenThatInitializer() {
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);

        estimator.init(new DcValueVoltageInitializer(new LfNetworkParameters(), false,
                LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX, true, DcApproximationType.IGNORE_R,
                new DenseMatrixFactory(), 1));
        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (LfBus bus : lfNetwork.getBuses()) {
            assertEquals(trueV[bus.getNum()] * bus.getNominalV(), busResult(result, bus.getId()).v(), 1e-6);
        }
    }

    @Test
    void refusesABranchWhoseImpedanceItCannotResolve() {
        Network network = IeeeCdfNetworkFactory.create14();
        network.getLine("L1-2-1").setR(0).setX(0);
        solveAndLoad(network);
        List<LfMeasurement> measurements = describeRedundantMeterSet();

        PowsyblException refused = assertThrows(PowsyblException.class, () -> new WlsStateEstimator(lfNetwork, measurements));

        assertTrue(refused.getMessage().contains("L1-2-1"), refused.getMessage());
        assertTrue(refused.getMessage().contains("setMinImpedance"), "the message says how the network can be estimated");
    }

    @Test
    void readsTheLiveEndOfABranchOpenAtTheOther() {
        Network network = IeeeCdfNetworkFactory.create14();
        Line line = network.getLine("L1-2-1");
        line.getTerminal2().disconnect();
        LoadFlow.Runner runner = new LoadFlow.Runner(new OpenLoadFlowProvider(new DenseMatrixFactory()));
        assertTrue(runner.run(network, new LoadFlowParameters()).isFullyConverged());

        LfNetwork lf = Networks.load(network, new FirstSlackBusSelector()).get(0);
        LfBranch halfOpen = lf.getBranchById("L1-2-1");

        // the line still charges from the end that is connected, and a meter there reads it
        WlsStateEstimator probe = new WlsStateEstimator(lf, List.of(
                LfMeasurement.of(AcEquationType.BRANCH_TARGET_P1, halfOpen, 0, 0.01),
                LfMeasurement.of(AcEquationType.BRANCH_TARGET_Q1, halfOpen, 0, 0.01)));
        probe.init(new PreviousValueVoltageInitializer());
        double[] predicted = probe.evaluate();

        assertEquals(line.getTerminal1().getP() / PerUnit.SB, predicted[0], 1e-6);
        assertEquals(line.getTerminal1().getQ() / PerUnit.SB, predicted[1], 1e-6);
        assertNotEquals(0, predicted[1], 1e-3, "the charging of an open line is not nothing");

        List<LfMeasurement> atTheOpenEnd = List.of(LfMeasurement.of(AcEquationType.BRANCH_TARGET_P2, halfOpen, 0, 0.01));
        assertThrows(IllegalArgumentException.class, () -> new WlsStateEstimator(lf, atTheOpenEnd));
    }

    @Test
    void readsTheChargingCurrentAtTheLiveEndOfAnOpenBranch() {
        Line line = openAtSide2(true);
        List<LfMeasurement> described = describeRedundantMeterSet();
        described.add(LfMeasurement.of(AcEquationType.BRANCH_TARGET_I1, lfNetwork.getBranchById(line.getId()), 0, 0.05));

        WlsResult result = estimateFromFlat(withNoiseFreeValues(described));

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        WlsResult.MeasurementResult current = result.getMeasurementResults().get(described.size() - 1);
        assertEquals(line.getTerminal1().getI(), current.estimatedValue(), 1e-3);
        assertTrue(current.estimatedValue() > 1, "the charging of an open line is a current a meter reads");
    }

    @Test
    void estimatesWithACurrentMeasurementOnAnOpenBranchThatCarriesNone() {
        Line line = openAtSide2(false);
        List<LfMeasurement> described = describeRedundantMeterSet();
        described.add(LfMeasurement.of(AcEquationType.BRANCH_TARGET_I1, lfNetwork.getBranchById(line.getId()), 0, 0.05));

        WlsResult result = estimateFromFlat(withNoiseFreeValues(described));

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (LfBus bus : lfNetwork.getBuses()) {
            assertEquals(trueV[bus.getNum()] * bus.getNominalV(), busResult(result, bus.getId()).v(), 1e-6);
        }
        WlsResult.MeasurementResult current = result.getMeasurementResults().get(described.size() - 1);
        assertEquals(0, current.estimatedValue(), 0, "a branch without shunt admittance carries nothing once it is open");
        assertEquals(0, current.residual(), 0);
    }

    @Test
    void leavesACurrentReadWhereNoneCanFlowWhollyInItsResidual() {
        Line line = openAtSide2(false);
        List<LfMeasurement> measurements = withNoiseFreeValues(describeRedundantMeterSet());
        measurements.add(LfMeasurement.of(AcEquationType.BRANCH_TARGET_I1, lfNetwork.getBranchById(line.getId()), 0.1, 0.05));

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (LfBus bus : lfNetwork.getBuses()) {
            assertEquals(trueV[bus.getNum()] * bus.getNominalV(), busResult(result, bus.getId()).v(), 1e-6,
                    "no state explains the measurement any better, so it must not move one");
        }
        WlsResult.MeasurementResult current = result.getMeasurementResults().get(measurements.size() - 1);
        assertEquals(1, current.redundancy(), 1e-12);
        assertEquals(0.1 / 0.05, current.normalizedResidual(), 1e-9);
    }

    /** Opens a line of the 14 bus network at its second end, with or without its charging, and solves it. */
    private Line openAtSide2(boolean charging) {
        Network network = IeeeCdfNetworkFactory.create14();
        Line line = network.getLine("L1-2-1");
        if (!charging) {
            line.setG1(0).setB1(0).setG2(0).setB2(0);
        }
        line.getTerminal2().disconnect();
        solveAndLoad(network);
        return line;
    }

    @Test
    void callsADivergingIterationFailedRatherThanUnconverged() {
        // 500 MW into every branch at side 1 at once, which no state can produce: that violates
        // Kirchhoff at every bus, and Gauss-Newton walks away from it rather than settling
        List<LfMeasurement> measurements = new ArrayList<>();
        for (LfBus bus : lfNetwork.getBuses()) {
            measurements.add(LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, 1.0, 0.004));
        }
        for (LfBranch branch : lfNetwork.getBranches()) {
            if (branch.getBus1() == null || branch.getBus2() == null) {
                continue;
            }
            measurements.add(LfMeasurement.of(AcEquationType.branchTargetP(TwoSides.ONE), branch, 5, 0.01));
            measurements.add(LfMeasurement.of(AcEquationType.branchTargetQ(TwoSides.ONE), branch, 5, 0.01));
        }

        // every step applied whole: the step limit exists to keep a run like this one from diverging
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements);
        WlsResult result = estimator.estimate(new WlsParameters(WlsParameters.DEFAULT_MAX_ITERATIONS,
                WlsParameters.DEFAULT_TOLERANCE, Double.POSITIVE_INFINITY, true));

        assertEquals(Status.FAILED, result.getStatus(),
                "a run walking away from the answer is a different outcome from one closing in slowly");
        assertTrue(result.getIterationCount() < WlsParameters.DEFAULT_MAX_ITERATIONS,
                "divergence must be caught rather than left to exhaust the iteration cap, was "
                        + result.getIterationCount());
        assertTrue(result.getStatusText().contains("diverging"), result.getStatusText());
        assertTrue(result.getBusResults().isEmpty() && result.getBranchResults().isEmpty() && result.getMeasurementResults().isEmpty(),
                "a failed run returns no state");
    }

    @Test
    void refusesSolverSettingsItCannotIterateWith() {
        assertThrows(IllegalArgumentException.class, () -> new WlsParameters(0, 1e-6));
        assertThrows(IllegalArgumentException.class, () -> new WlsParameters(30, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new WlsParameters(30, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> new WlsParameters(30, 1e-6, Double.NaN, true));
    }

    @Test
    void stopsAtTheIterationCapWithoutCallingItAFailure() {
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork,
                withNoiseFreeValues(describeRedundantMeterSet()));
        estimator.init(new UniformValueVoltageInitializer());

        WlsResult result = estimator.estimate(new WlsParameters(1, 1e-6));

        assertEquals(Status.DID_NOT_CONVERGE, result.getStatus());
        assertEquals(1, result.getIterationCount());
        assertTrue(result.getStatusText().isEmpty(), "running out of iterations needs no explaining");
        assertTrue(result.getBusResults().isEmpty(), "the state at which the iteration stopped is not an estimate");
    }

    @Test
    void endsFailedWithANumericalCauseWhenTheGainMatrixOfAnObservableIslandIsSingular() {
        // the measurements make the network fully observable, but this solver returns the status SINGULAR_GAIN_MATRIX
        WlsSolverFactory singular = new WlsSolverFactory() {
            @Override
            public String getName() {
                return "SINGULAR";
            }

            @Override
            public WlsSolver create(WlsProblem problem, JacobianMatrix<AcVariableType, AcEquationType> jacobian,
                                    WlsParameters parameters) {
                return new WlsSolver() {
                    @Override
                    public String getName() {
                        return "SINGULAR";
                    }

                    @Override
                    public WlsSolverResult run() {
                        return new WlsSolverResult(WlsSolverStatus.SINGULAR_GAIN_MATRIX, "The gain matrix could not be decomposed", 0);
                    }

                    @Override
                    public GainFactorization factorizeGain(Matrix scaledJacobian) {
                        return new LuGainFactorization(scaledJacobian);
                    }
                };
            }
        };
        WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork,
                withNoiseFreeValues(describeRedundantMeterSet()), new SparseMatrixFactory(), singular);

        WlsResult result = estimator.estimate();

        assertEquals(Status.FAILED, result.getStatus(),
                "the network is fully observable, so the cause of a singular gain matrix is numerical");
        assertTrue(result.getObservability().isFullyObservable());
        assertTrue(result.getStatusText().contains("numerical"), result.getStatusText());
        assertTrue(result.getBusResults().isEmpty(), "nothing was estimated");
    }

    @Test
    void callsARunThatLeavesTheFiniteNumbersFailed() {
        List<LfMeasurement> measurements = moveOneMeasurement(
                withNoiseFreeValues(describeRedundantMeterSet()), 1, 1e300);

        WlsResult result = estimateFromFlat(measurements);

        assertEquals(Status.FAILED, result.getStatus(),
                "an overflow must stop the run rather than carry a NaN state to the iteration cap");
        assertTrue(result.getStatusText().contains("not a finite number"), result.getStatusText());
        assertTrue(result.getIterationCount() < WlsParameters.DEFAULT_MAX_ITERATIONS);
    }

    @Test
    void neverMistakesRoundOffAtTheMinimumForDivergence() {
        // noisy measurements leave a real minimum, and a tolerance no iteration can reach keeps the run
        // going after it, where the objective moves by round-off alone
        List<LfMeasurement> described = describeRedundantMeterSet();
        WlsStateEstimator probe = new WlsStateEstimator(lfNetwork, described);
        probe.init(new PreviousValueVoltageInitializer());
        double[] exact = probe.evaluate();
        for (int seed = 0; seed < 20; seed++) {
            Random random = new Random(seed);
            List<LfMeasurement> noisy = new ArrayList<>(described.size());
            for (int i = 0; i < described.size(); i++) {
                LfMeasurement m = described.get(i);
                noisy.add(new LfMeasurement(m.type(), m.element(),
                        exact[i] + random.nextGaussian() * m.sigmaPu(), m.sigmaPu(), m.sourceMeasurementIds()));
            }
            WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, noisy);
            estimator.init(new UniformValueVoltageInitializer());

            WlsResult result = estimator.estimate(new WlsParameters(60, 1e-15));

            assertNotEquals(Status.FAILED, result.getStatus(),
                    "seed " + seed + ": " + result.getStatusText());
        }
    }

    @Test
    void estimatesAlongsideAMeasurementNoUnknownCanMove() {
        Network network = Network.create("one-bus", "test");
        VoltageLevel vl = network.newSubstation().setId("S").add()
                .newVoltageLevel().setId("VL").setNominalV(100).setTopologyKind(TopologyKind.BUS_BREAKER).add();
        vl.getBusBreakerView().newBus().setId("B").add();
        vl.newLoad().setId("L").setBus("B").setConnectableBus("B").setP0(10).setQ0(0).add();
        LfNetwork oneBus = Networks.load(network, new FirstSlackBusSelector()).get(0);
        LfBus bus = oneBus.getBuses().get(0);
        // an injection is the sum of branch and shunt terms, and this bus has neither, so the
        // measurement reaches no unknown and its column of the Jacobian is empty. It is ordered ahead of
        // the voltage measurement's column, which is the gap a sparse matrix does not close by itself.
        List<LfMeasurement> measurements = List.of(
                LfMeasurement.of(AcEquationType.BUS_TARGET_P, bus, 0.1, 0.01),
                LfMeasurement.of(AcEquationType.BUS_TARGET_V, bus, 1.02, 0.004));

        WlsStateEstimator estimator = new WlsStateEstimator(oneBus, measurements);
        estimator.init(new UniformValueVoltageInitializer());
        WlsResult result = estimator.estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        assertEquals(102, result.getBusResults().get(0).v(), 1e-9);
        WlsResult.MeasurementResult injection = result.getMeasurementResults().get(0);
        assertEquals(1, injection.redundancy(), 1e-12,
                "the estimate cannot move a measurement nothing depends on, so all of its variance survives");
    }
}
