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
import com.powsybl.commons.test.PowsyblTestReportResourceBundle;
import com.powsybl.ieeecdf.converter.IeeeCdfNetworkFactory;
import com.powsybl.iidm.network.BoundaryLine;
import com.powsybl.iidm.network.Branch;
import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.Connectable;
import com.powsybl.iidm.network.Injection;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ShuntCompensator;
import com.powsybl.iidm.network.Terminal;
import com.powsybl.iidm.network.ThreeSides;
import com.powsybl.iidm.network.ThreeWindingsTransformer;
import com.powsybl.iidm.network.TieLine;
import com.powsybl.iidm.network.TwoWindingsTransformer;
import com.powsybl.iidm.network.extensions.Measurement;
import com.powsybl.iidm.network.extensions.Measurements;
import com.powsybl.iidm.network.test.BoundaryLineNetworkFactory;
import com.powsybl.iidm.network.test.EurostagTutorialExample1Factory;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.math.matrix.DenseMatrixFactory;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.test.LoadFlowAssert;
import com.powsybl.openloadflow.test.networks.AcDcNetworkFactory;
import com.powsybl.openloadflow.test.networks.HvdcNetworkFactory;
import com.powsybl.openloadflow.test.networks.T3wtFactory;
import com.powsybl.stateestimation.ObservabilityResult;
import com.powsybl.stateestimation.ObservabilityResult.IslandStatus;
import com.powsybl.stateestimation.Quantity;
import com.powsybl.stateestimation.StateEstimation;
import com.powsybl.stateestimation.StateEstimationParameters;
import com.powsybl.stateestimation.StateEstimationParameters.UnobservablePolicy;
import com.powsybl.stateestimation.StateEstimationParameters.VoltageInitMode;
import com.powsybl.stateestimation.StateEstimationParameters.ZeroInjectionMode;
import com.powsybl.stateestimation.StateEstimationProvider;
import com.powsybl.stateestimation.StateEstimationResult;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult;
import com.powsybl.stateestimation.StateEstimationRunParameters;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every network here is solved by a load flow and then metered without error, so the estimate has
 * to come back to what the network already holds.
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
class OpenStateEstimationProviderTest {

    /** What the load flow leaves of a bus balance, in MW or MVar, and its trace in kV, degrees and A. */
    private static final double POWER_TOLERANCE = 1e-2;

    private static final double STATE_TOLERANCE = 1e-3;

    private static final double CURRENT_TOLERANCE = 0.1;

    private final StateEstimationProvider provider = new OpenStateEstimationProvider(new DenseMatrixFactory());

    private final StateEstimation.Runner runner = new StateEstimation.Runner(provider);

    private Network network;

    @BeforeEach
    void setUp() {
        network = solvedAndMetered(IeeeCdfNetworkFactory.create14());
    }

    private static Network solvedAndMetered(Network network) {
        TestMeasurements.addFromLoadFlow(network);
        return network;
    }

    private static Measurement measurement(Network network, String equipmentId, String measurementId) {
        Measurements<?> measurements = (Measurements<?>) network.getIdentifiable(equipmentId).getExtensionByName(Measurements.NAME);
        return measurements.getMeasurement(measurementId);
    }

    private static Optional<StateEstimationResult.MeasurementResult> measurementResult(StateEstimationResult result, String measurementId) {
        return result.getMeasurementResults().stream().filter(m -> m.getMeasurementId().equals(measurementId)).findFirst();
    }

    private static Optional<StateEstimationResult.InjectionResult> injectionResult(StateEstimationResult result, String injectionId) {
        return result.getInjectionResults().stream().filter(i -> i.getInjectionId().equals(injectionId)).findFirst();
    }

    private static StateEstimationResult.BusResult busResult(StateEstimationResult result, String busId) {
        return result.getBusResults().stream().filter(b -> b.getBusId().equals(busId)).findFirst().orElseThrow();
    }

    @Test
    void isFoundUnderTheNameOfTheLoadFlow() {
        StateEstimation.Runner found = StateEstimation.find("OpenLoadFlow");

        assertEquals("OpenLoadFlow", found.getName());
        assertFalse(found.getVersion().isEmpty());
    }

    @Test
    void recoversTheStateTheLoadFlowLeftInTheNetwork() {
        StateEstimationResult result = runner.estimate(network, new StateEstimationParameters());

        assertEquals(StateEstimationResult.Status.FULLY_ESTIMATED, result.getStatus());
        assertEquals(network.getVariantManager().getWorkingVariantId(), result.getVariantId());
        assertEquals(1, result.getComponentResults().size());
        ComponentResult component = result.getComponentResults().get(0);
        assertEquals(ComponentResult.Status.ESTIMATED, component.getStatus(), component.getStatusText());
        assertTrue(component.getIterationCount() <= 6, "a handful of iterations, got " + component.getIterationCount());
        assertEquals(0, component.getObjectiveFunctionValue(), 1e-3, "meters that agree leave nothing to minimize");

        // the estimate and the load flow need not hold the same bus at angle zero
        Bus reference = network.getBusView().getBus(component.getReferenceBusIds().get(0));
        double shift = busResult(result, reference.getId()).getAngle() - reference.getAngle();
        assertEquals(network.getBusView().getBusStream().count(), result.getBusResults().size());
        for (Bus bus : network.getBusView().getBuses()) {
            StateEstimationResult.BusResult estimated = busResult(result, bus.getId());
            assertEquals(bus.getVoltageLevel().getId(), estimated.getVoltageLevelId());
            assertEquals(bus.getV(), estimated.getV(), STATE_TOLERANCE, "voltage at " + bus.getId());
            assertEquals(bus.getAngle(), estimated.getAngle() - shift, STATE_TOLERANCE, "angle at " + bus.getId());
            assertEquals(bus.getP(), estimated.getP(), POWER_TOLERANCE, "active power at " + bus.getId());
            assertEquals(bus.getQ(), estimated.getQ(), POWER_TOLERANCE, "reactive power at " + bus.getId());
        }
        assertEquals(result.getBusResults().size(), result.getQuantityAccuracies().size(), "one voltage accuracy per bus");
        assertTrue(result.getQuantityAccuracies().stream().allMatch(a -> a.getStandardDeviation() > 0 && a.getSide().isEmpty()));
    }

    @Test
    void returnsTheFlowsAndCurrentsAtBothEndsOfEveryBranch() {
        StateEstimationResult result = runner.estimate(network, new StateEstimationParameters());

        assertEquals(network.getBranchCount(), result.getBranchResults().size());
        for (StateEstimationResult.BranchResult estimated : result.getBranchResults()) {
            Branch<?> branch = network.getBranch(estimated.getBranchId());
            assertEquals(branch.getTerminal1().getP(), estimated.getP1(), POWER_TOLERANCE, branch.getId());
            assertEquals(branch.getTerminal1().getQ(), estimated.getQ1(), POWER_TOLERANCE, branch.getId());
            assertEquals(branch.getTerminal1().getI(), estimated.getI1(), CURRENT_TOLERANCE, branch.getId());
            assertEquals(branch.getTerminal2().getP(), estimated.getP2(), POWER_TOLERANCE, branch.getId());
            assertEquals(branch.getTerminal2().getQ(), estimated.getQ2(), POWER_TOLERANCE, branch.getId());
            assertEquals(branch.getTerminal2().getI(), estimated.getI2(), CURRENT_TOLERANCE, branch.getId());
        }
    }

    @Test
    void returnsAShuntFromItsVoltageAndADeviceThatIsAloneAtItsBus() {
        StateEstimationResult result = runner.estimate(network, new StateEstimationParameters());

        for (ShuntCompensator shunt : network.getShuntCompensators()) {
            StateEstimationResult.InjectionResult estimated = injectionResult(result, shunt.getId()).orElseThrow();
            assertEquals(shunt.getTerminal().getQ(), estimated.getQ(), POWER_TOLERANCE);
            assertEquals(shunt.getTerminal().getI(), estimated.getI(), CURRENT_TOLERANCE);
        }
        Terminal alone = network.getGenerator("B1-G").getTerminal();
        StateEstimationResult.InjectionResult generator = injectionResult(result, "B1-G").orElseThrow();
        assertEquals(alone.getP(), generator.getP(), POWER_TOLERANCE, "in the terminal convention, so generation is negative");
        assertEquals(alone.getQ(), generator.getQ(), POWER_TOLERANCE);
        assertEquals(alone.getI(), generator.getI(), CURRENT_TOLERANCE);
        assertTrue(injectionResult(result, "B2-G").isEmpty() && injectionResult(result, "B2-L").isEmpty(),
                "the estimate holds a generator and a load at one bus only as their sum");
    }

    @Test
    void returnsEveryMeterAgainstTheEstimateInTheConventionOfTheMeter() {
        StateEstimationResult result = runner.estimate(network, new StateEstimationParameters());

        StateEstimationResult.MeasurementResult load = measurementResult(result, "B4-L_P").orElseThrow();
        assertEquals(measurement(network, "B4-L", "B4-L_P").getValue(), load.getMeasuredValue(), 1e-12);
        assertEquals(load.getMeasuredValue(), load.getEstimatedValue(), POWER_TOLERANCE);
        assertFalse(load.isResidualAboveThreshold());
        StateEstimationResult.MeasurementResult flow = measurementResult(result, "L1-2-1_P1").orElseThrow();
        assertEquals(network.getLine("L1-2-1").getTerminal1().getP(), flow.getMeasuredValue(), 1e-12);
        assertTrue(measurementResult(result, "B2-G_P").isPresent() && measurementResult(result, "B2-L_P").isPresent(),
                "every meter summed into a bus injection is reported");
        assertTrue(result.getMeasurementResults().stream().noneMatch(StateEstimationResult.MeasurementResult::isResidualAboveThreshold));
    }

    @Test
    void flagsAMeterThatReadsFarFromTheEstimate() {
        Measurement meter = measurement(network, "B4-L", "B4-L_P");
        meter.setValue(meter.getValue() + 20 * TestMeasurements.POWER_STANDARD_DEVIATION);

        StateEstimationResult result = runner.estimate(network, new StateEstimationParameters());

        StateEstimationResult.MeasurementResult flagged = measurementResult(result, "B4-L_P").orElseThrow();
        assertTrue(flagged.isResidualAboveThreshold());
        assertTrue(flagged.getNormalizedResidual() > 3, "the meter read above the estimate, got " + flagged.getNormalizedResidual());
        assertTrue(flagged.getResidual() > 0);
        assertTrue(result.getComponentResults().get(0).getObjectiveFunctionValue() > 1);
        assertFalse(runner.estimate(network, new StateEstimationParameters().setResidualThreshold(1e6))
                .getMeasurementResults().stream().anyMatch(StateEstimationResult.MeasurementResult::isResidualAboveThreshold));
    }

    @Test
    void writesTheEstimateIntoTheNetworkWhenAsked() {
        double v = network.getBusView().getBus("VL4_0").getV();
        double p = network.getLine("L1-2-1").getTerminal1().getP();
        network.getBusView().getBuses().forEach(bus -> bus.setV(Double.NaN).setAngle(Double.NaN));
        network.getLine("L1-2-1").getTerminal1().setP(Double.NaN);

        runner.estimate(network, new StateEstimationParameters());
        assertTrue(Double.isNaN(network.getBusView().getBus("VL4_0").getV()), "nothing is written unless asked for");

        runner.estimate(network, new StateEstimationParameters().setWriteResultsToNetwork(true));
        assertEquals(v, network.getBusView().getBus("VL4_0").getV(), STATE_TOLERANCE);
        assertEquals(p, network.getLine("L1-2-1").getTerminal1().getP(), POWER_TOLERANCE);
    }

    @Test
    void startsFromTheVoltagesOfTheNetworkOrFromADcLoadFlow() {
        StateEstimationResult fromPrevious = runner.estimate(network,
                new StateEstimationParameters().setVoltageInitMode(VoltageInitMode.PREVIOUS_VALUES));
        StateEstimationResult fromDc = runner.estimate(network,
                new StateEstimationParameters().setVoltageInitMode(VoltageInitMode.DC_VALUES));

        assertEquals(StateEstimationResult.Status.FULLY_ESTIMATED, fromPrevious.getStatus());
        assertTrue(fromPrevious.getComponentResults().get(0).getIterationCount() <= 2, "it starts at the answer");
        assertEquals(StateEstimationResult.Status.FULLY_ESTIMATED, fromDc.getStatus());
        assertEquals(busResult(fromPrevious, "VL4_0").getV(), busResult(fromDc, "VL4_0").getV(), STATE_TOLERANCE);
    }

    @Test
    void returnsAThreeWindingsTransformerByItsLegsAndLeavesItsStarBusOut() {
        Network twtNetwork = solvedAndMetered(T3wtFactory.create());

        StateEstimationResult result = runner.estimate(twtNetwork, new StateEstimationParameters());

        assertEquals(StateEstimationResult.Status.FULLY_ESTIMATED, result.getStatus());
        assertEquals(twtNetwork.getBusView().getBusStream().count(), result.getBusResults().size());
        assertEquals(1, result.getThreeWindingsTransformerResults().size());
        StateEstimationResult.ThreeWindingsTransformerResult estimated = result.getThreeWindingsTransformerResults().get(0);
        ThreeWindingsTransformer transformer = twtNetwork.getThreeWindingsTransformer(estimated.getThreeWindingsTransformerId());
        // the load flow leaves the losses off the terminal of the one generator, so its meter and the leg's disagree by them
        double losses = 0.1;
        assertEquals(transformer.getLeg1().getTerminal().getP(), estimated.getP1(), losses);
        assertEquals(transformer.getLeg2().getTerminal().getQ(), estimated.getQ2(), losses);
        assertEquals(transformer.getLeg2().getTerminal().getI(), estimated.getI2(), CURRENT_TOLERANCE);
        assertEquals(0, estimated.getP3(), losses, "nothing is connected behind the third leg but a shunt");
        assertTrue(result.getBranchResults().isEmpty(), "a leg is no branch of the network");
    }

    @Test
    void returnsABoundaryLineAsABranchWithTheNetworkAtSide1() {
        Network boundaryNetwork = solvedAndMetered(BoundaryLineNetworkFactory.create());
        BoundaryLine boundaryLine = boundaryNetwork.getBoundaryLines().iterator().next();

        StateEstimationResult result = runner.estimate(boundaryNetwork, new StateEstimationParameters());

        assertEquals(StateEstimationResult.Status.FULLY_ESTIMATED, result.getStatus());
        StateEstimationResult.BranchResult estimated = result.getBranchResults().stream()
                .filter(b -> b.getBranchId().equals(boundaryLine.getId())).findFirst().orElseThrow();
        assertEquals(boundaryLine.getTerminal().getP(), estimated.getP1(), POWER_TOLERANCE);
        assertEquals(boundaryLine.getTerminal().getQ(), estimated.getQ1(), POWER_TOLERANCE);
        assertEquals(boundaryNetwork.getBusView().getBusStream().count(), result.getBusResults().size(),
                "the boundary end is no bus of the network");
        assertTrue(injectionResult(result, boundaryLine.getId()).isEmpty());
    }

    @Test
    void returnsEachSideOfADcLinkAsAComponentOfItsOwn() {
        Network hvdcNetwork = solvedAndMetered(HvdcNetworkFactory.createVsc());

        StateEstimationResult result = runner.estimate(hvdcNetwork, new StateEstimationParameters());

        assertEquals(StateEstimationResult.Status.FULLY_ESTIMATED, result.getStatus());
        assertEquals(2, result.getComponentResults().size());
        assertEquals(2, result.getComponentResults().stream().map(component -> component.getReferenceBusIds().get(0)).distinct().count());
        assertEquals(hvdcNetwork.getBusView().getBusStream().count(), result.getBusResults().size());
        assertEquals(0, busResult(result, "vl3_0").getAngle(), "the one bus behind the link is its own angle reference");
    }

    @Test
    void estimatesTheTwoSidesOfDetailedDcEquipmentTogether() {
        Network converterNetwork = AcDcNetworkFactory.createAcDcNetwork1();
        LoadFlowParameters loadFlowParameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(loadFlowParameters).setAcDcNetwork(true);
        TestMeasurements.addFromLoadFlow(converterNetwork, loadFlowParameters);

        StateEstimationResult result = runner.estimate(converterNetwork, new StateEstimationParameters());

        assertEquals(StateEstimationResult.Status.FULLY_ESTIMATED, result.getStatus(), result.getComponentResults().get(0).getStatusText());
        assertEquals(converterNetwork.getBusView().getBusStream().count(), result.getBusResults().size());
        double objective = result.getComponentResults().stream().mapToDouble(ComponentResult::getObjectiveFunctionValue).sum();
        assertEquals(0, objective, 1e-3, "each component holds the residuals of its own meters");
        assertEquals(result.getComponentResults().size(),
                result.getComponentResults().stream().map(component -> component.getReferenceBusIds().get(0)).distinct().count());
    }

    @Test
    void appliesTheUnobservablePolicyToANetworkThatIsNotFullyObservable() {
        Network notFullyObservable = IeeeCdfNetworkFactory.create14();
        TestMeasurements.addFromLoadFlow(notFullyObservable);
        String referenceBusId = runner.estimate(notFullyObservable, new StateEstimationParameters())
                .getComponentResults().get(0).getReferenceBusIds().get(0);
        keepOnlyTheMeasurementsAt(notFullyObservable, referenceBusId);
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);

        StateEstimationResult result = runner.estimate(notFullyObservable, parameters);

        ComponentResult component = result.getComponentResults().get(0);
        assertEquals(ComponentResult.Status.ESTIMATED, component.getStatus(), component.getStatusText());
        assertTrue(component.getStatusText().contains("3 of 14 buses are observable"), component.getStatusText());
        assertEquals(List.of(referenceBusId), component.getReferenceBusIds());
        assertEquals(3, result.getBusResults().size(), "only the buses of the observable island are in the result");
        assertFalse(result.getMeasurementResults().isEmpty());

        parameters.setUnobservablePolicy(UnobservablePolicy.SKIP_COMPONENT);
        StateEstimationResult skipped = runner.estimate(notFullyObservable, parameters);
        assertEquals(ComponentResult.Status.UNOBSERVABLE, skipped.getComponentResults().get(0).getStatus());
        assertTrue(skipped.getBusResults().isEmpty() && skipped.getMeasurementResults().isEmpty());

        parameters.setUnobservablePolicy(UnobservablePolicy.THROW);
        assertInstanceOf(PowsyblException.class,
                assertThrows(CompletionException.class, () -> runner.estimate(notFullyObservable, parameters)).getCause());
    }

    @Test
    void estimatesTwoIslandsAndListsTheReferenceBusOfEach() {
        Network twoIslandNetwork = IeeeCdfNetworkFactory.create14();
        TestMeasurements.addFromLoadFlow(twoIslandNetwork);
        splitAtTheTransformers(twoIslandNetwork);
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);

        StateEstimationResult result = runner.estimate(twoIslandNetwork, parameters);

        ComponentResult component = result.getComponentResults().get(0);
        assertEquals(ComponentResult.Status.ESTIMATED, component.getStatus(), component.getStatusText());
        assertEquals(14, result.getBusResults().size(), "every bus is in one of the two islands");
        assertTrue(component.getStatusText().contains("2 observable islands"), component.getStatusText());
        assertEquals(List.of("VL6_0", "VL1_0"), component.getReferenceBusIds(),
                "each of the two islands has its own reference bus, and the one of the island with 9 buses comes first");
        assertEquals(twoIslandNetwork.getBranchCount() - twoIslandNetwork.getTwoWindingsTransformerCount(), result.getBranchResults().size(),
                "the transformers between the two islands have no result");
    }

    /** Keeps the measurements of the equipment connected to this bus and invalidates every other measurement. */
    private static void keepOnlyTheMeasurementsAt(Network network, String busId) {
        for (Connectable<?> connectable : network.getConnectables()) {
            List<? extends Terminal> terminals = connectable.getTerminals();
            if (terminals.stream().noneMatch(terminal -> terminal.getBusView().getBus().getId().equals(busId))) {
                invalidateMeasurements(connectable);
            }
        }
    }

    /**
     * Invalidates the measurements on the transformers and on the injections at their ends. No measurement
     * then relates the high voltage buses of the 14 bus network to its low voltage buses.
     */
    private static void splitAtTheTransformers(Network network) {
        Set<String> busesAtATransformer = new HashSet<>();
        for (TwoWindingsTransformer transformer : network.getTwoWindingsTransformers()) {
            invalidateMeasurements(transformer);
            transformer.getTerminals().forEach(terminal -> busesAtATransformer.add(terminal.getBusView().getBus().getId()));
        }
        for (Connectable<?> connectable : network.getConnectables()) {
            if (connectable instanceof Injection<?> injection && busesAtATransformer.contains(injection.getTerminal().getBusView().getBus().getId())) {
                invalidateMeasurements(connectable);
            }
        }
    }

    private static void invalidateMeasurements(Connectable<?> connectable) {
        Measurements<?> measurements = (Measurements<?>) connectable.getExtensionByName(Measurements.NAME);
        if (measurements != null) {
            measurements.getMeasurements().forEach(measurement -> measurement.setValid(false));
        }
    }

    @Test
    void estimatesANetworkHoldingABranchWithoutImpedance() {
        Network coupled = IeeeCdfNetworkFactory.create14();
        coupled.getLine("L1-2-1").setR(0).setX(0).setG1(0).setB1(0).setG2(0).setB2(0);
        TestMeasurements.addFromLoadFlow(coupled);

        StateEstimationResult result = runner.estimate(coupled, new StateEstimationParameters());

        assertEquals(StateEstimationResult.Status.FULLY_ESTIMATED, result.getStatus(), result.getComponentResults().get(0).getStatusText());
        assertEquals(coupled.getBusView().getBus("VL4_0").getV(), busResult(result, "VL4_0").getV(), STATE_TOLERANCE);
    }

    @Test
    void callsANetworkWithoutMetersUnobservableOrRefusesIt() {
        Network unmetered = IeeeCdfNetworkFactory.create14();
        StateEstimationParameters parameters = new StateEstimationParameters().setUnobservablePolicy(UnobservablePolicy.SKIP_COMPONENT);

        StateEstimationResult result = runner.estimate(unmetered, parameters);

        assertEquals(StateEstimationResult.Status.FAILED, result.getStatus());
        assertEquals(ComponentResult.Status.UNOBSERVABLE, result.getComponentResults().get(0).getStatus());
        assertFalse(result.getComponentResults().get(0).getStatusText().isEmpty());
        assertTrue(result.getBusResults().isEmpty() && result.getBranchResults().isEmpty() && result.getInjectionResults().isEmpty()
                && result.getMeasurementResults().isEmpty() && result.getQuantityAccuracies().isEmpty());

        parameters.setUnobservablePolicy(UnobservablePolicy.THROW);
        CompletionException thrown = assertThrows(CompletionException.class, () -> runner.estimate(unmetered, parameters));
        assertInstanceOf(PowsyblException.class, thrown.getCause());
        assertTrue(thrown.getCause().getMessage().contains("unobservable"), thrown.getCause().getMessage());
    }

    @Test
    void usesTheSolverSettingsOfItsParametersExtension() {
        StateEstimationParameters parameters = new StateEstimationParameters();
        OpenStateEstimationParameters.create(parameters).setMaxIterations(1);

        ComponentResult component = runner.estimate(network, parameters).getComponentResults().get(0);

        assertEquals(ComponentResult.Status.DID_NOT_CONVERGE, component.getStatus(), "one iteration from a flat start is not enough");
        assertEquals(1, component.getIterationCount());
    }

    @Test
    void writesTheAggregationSummaryAndTheOutcomeToTheReportNode() throws IOException {
        measurement(network, "B2-L", "B2-L_P").setValid(false);
        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(StateEstimationReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("testReport")
                .build();
        StateEstimationRunParameters runParameters = new StateEstimationRunParameters().setReportNode(reportNode);

        runner.estimate(network, network.getVariantManager().getWorkingVariantId(), runParameters);

        LoadFlowAssert.assertReportEqualsString("""
                + Test Report
                   + State estimation on network 'ieee14cdf'
                      + Network CC0 SC0
                         + Network info
                            Network has 14 buses and 20 branches
                            Network balance: active generation=272.4 MW, active load=259 MW, reactive generation=0 MVar, reactive load=73.5 MVar
                            Angle reference bus: VL1_0
                            Slack bus: VL1_0
                         + 121 measurement(s) built from 171 IIDM measurement(s)
                            1 IIDM measurement(s) ignored: flagged invalid
                            2 IIDM measurement(s) ignored: carried in the network admittance
                            1 IIDM measurement(s) ignored: at a bus where not every device is metered
                            43 measurement(s) merged as duplicates
                            5 IIDM measurement(s) summed with another one into a bus injection
                            2 zero injection pseudo-measurement(s) added
                         14 of 14 bus(es) observable, in 1 observable island(s). 0 branch(es) unobservable
                         Voltage initialization with method Uniform Values
                         State estimation completed successfully (status=ESTIMATED, iterationCount=4)
                """, reportNode);
    }

    @Test
    void writesTheReasonOfAnEstimationWithoutResultToTheReportNode() throws IOException {
        Network withoutMeasurements = IeeeCdfNetworkFactory.create14();
        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(StateEstimationReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("testReport")
                .build();
        StateEstimationRunParameters runParameters = new StateEstimationRunParameters()
                .setParameters(new StateEstimationParameters().setUnobservablePolicy(UnobservablePolicy.SKIP_COMPONENT))
                .setReportNode(reportNode);

        runner.estimate(withoutMeasurements, withoutMeasurements.getVariantManager().getWorkingVariantId(), runParameters);

        LoadFlowAssert.assertReportEqualsString("""
                + Test Report
                   + State estimation on network 'ieee14cdf'
                      + Network CC0 SC0
                         + Network info
                            Network has 14 buses and 20 branches
                            Network balance: active generation=272.4 MW, active load=259 MW, reactive generation=0 MVar, reactive load=73.5 MVar
                            Angle reference bus: VL1_0
                            Slack bus: VL1_0
                         + 2 measurement(s) built from 0 IIDM measurement(s)
                            2 zero injection pseudo-measurement(s) added
                         + 0 of 14 bus(es) observable, in 0 observable island(s). 20 branch(es) unobservable
                            2 measurement(s) not used: outside the observable islands, or dependent on the flow of an unobservable branch
                         Voltage initialization with method Uniform Values
                         State estimation completed with error (status=UNOBSERVABLE, iterationCount=0)
                """, reportNode);
    }

    private static ReportNode newReportNode() {
        return ReportNode.newRootReportNode()
                .withResourceBundles(StateEstimationReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("testReport")
                .build();
    }

    /**
     * Splits the 14 bus network into an island of 5 buses and an island of 9 buses. Bus 8 is in the
     * island of 9 buses. After this method, the flows at the other end of its line are the only
     * measurements that depend on the state of bus 8, and a wrong reactive flow gives it a voltage of
     * 0.27 per unit.
     */
    private static void splitAndGiveBus8AnUnrealisticVoltage(Network network) {
        splitAtTheTransformers(network);
        invalidateMeasurements(network.getGenerator("B8-G"));
        for (String measurementId : List.of("L7-8-1_P2", "L7-8-1_Q2", "L7-8-1_V2")) {
            measurement(network, "L7-8-1", measurementId).setValid(false);
        }
        measurement(network, "L7-8-1", "L7-8-1_Q1").setValue(800);
    }

    @Test
    void returnsAnEmptyResultWhenTheIslandWithTheMostBusesIsNotEstimated() {
        splitAndGiveBus8AnUnrealisticVoltage(network);
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);

        StateEstimationResult result = runner.estimate(network, parameters);

        ComponentResult component = result.getComponentResults().get(0);
        assertEquals(ComponentResult.Status.FAILED, component.getStatus());
        assertTrue(component.getStatusText().contains("The result contains no island of this synchronous component"), component.getStatusText());
        assertTrue(result.getBusResults().isEmpty() && result.getBranchResults().isEmpty() && result.getMeasurementResults().isEmpty());
    }

    @Test
    void appliesTheRealisticVoltageRangeOfTheParameters() {
        splitAndGiveBus8AnUnrealisticVoltage(network);
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);
        OpenStateEstimationParameters.create(parameters).setMinRealisticVoltage(0.2);

        StateEstimationResult result = runner.estimate(network, parameters);

        assertEquals(ComponentResult.Status.ESTIMATED, result.getComponentResults().get(0).getStatus());
        assertEquals(14, result.getBusResults().size());
    }

    @Test
    void writesAnIslandThatIsNotEstimatedToTheReportNodeOfAnEstimatedRun() throws IOException {
        splitAtTheTransformers(network);
        // this value makes the iteration on the island of 5 buses overflow
        measurement(network, "L1-2-1", "L1-2-1_P1").setValue(1e300);
        ReportNode reportNode = newReportNode();
        StateEstimationRunParameters runParameters = new StateEstimationRunParameters()
                .setParameters(new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED))
                .setReportNode(reportNode);

        runner.estimate(network, network.getVariantManager().getWorkingVariantId(), runParameters);

        LoadFlowAssert.assertReportEqualsString("""
                + Test Report
                   + State estimation on network 'ieee14cdf'
                      + Network CC0 SC0
                         + Network info
                            Network has 14 buses and 20 branches
                            Network balance: active generation=272.4 MW, active load=259 MW, reactive generation=0 MVar, reactive load=73.5 MVar
                            Angle reference bus: VL1_0
                            Slack bus: VL1_0
                         + 100 measurement(s) built from 171 IIDM measurement(s)
                            36 IIDM measurement(s) ignored: flagged invalid
                            31 measurement(s) merged as duplicates
                            4 IIDM measurement(s) summed with another one into a bus injection
                         14 of 14 bus(es) observable, in 2 observable island(s). 3 branch(es) unobservable
                         Voltage initialization with method Uniform Values
                         + State estimation completed successfully (status=ESTIMATED, iterationCount=4)
                            + Observable island 1 with 5 bus(es) is not estimated (status=FAILED)
                               The weighted sum of squared residuals is not a finite number, so the iteration cannot continue
                """, reportNode);
    }

    @Test
    void writesAFailedRunWithTheIslandThatIsNotEstimatedToTheReportNode() throws IOException {
        splitAndGiveBus8AnUnrealisticVoltage(network);
        ReportNode reportNode = newReportNode();
        StateEstimationRunParameters runParameters = new StateEstimationRunParameters()
                .setParameters(new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED))
                .setReportNode(reportNode);

        runner.estimate(network, network.getVariantManager().getWorkingVariantId(), runParameters);

        LoadFlowAssert.assertReportEqualsString("""
                + Test Report
                   + State estimation on network 'ieee14cdf'
                      + Network CC0 SC0
                         + Network info
                            Network has 14 buses and 20 branches
                            Network balance: active generation=272.4 MW, active load=259 MW, reactive generation=0 MVar, reactive load=73.5 MVar
                            Angle reference bus: VL1_0
                            Slack bus: VL1_0
                         + 95 measurement(s) built from 171 IIDM measurement(s)
                            42 IIDM measurement(s) ignored: flagged invalid
                            30 measurement(s) merged as duplicates
                            4 IIDM measurement(s) summed with another one into a bus injection
                         14 of 14 bus(es) observable, in 2 observable island(s). 3 branch(es) unobservable
                         Voltage initialization with method Uniform Values
                         + State estimation completed with error (status=FAILED, iterationCount=6)
                            + Observable island 2 with 9 bus(es) is not estimated (status=FAILED)
                               The iteration converged to a state with 1 voltage magnitude outside the realistic range from 0.5 to 2.0 per unit: VL8_0 (0.266)
                """, reportNode);
    }

    @Test
    void writesTheObservabilityToTheReportNodeBeforeItThrowsUnderTheThrowPolicy() throws IOException {
        keepOnlyTheMeasurementsAt(network, "VL1_0");
        // without a voltage measurement, this flow makes no bus observable
        measurement(network, "L9-10-1", "L9-10-1_P1").setValid(true);
        ReportNode reportNode = newReportNode();
        StateEstimationRunParameters runParameters = new StateEstimationRunParameters()
                .setParameters(new StateEstimationParameters()
                        .setZeroInjectionMode(ZeroInjectionMode.IGNORED)
                        .setUnobservablePolicy(UnobservablePolicy.THROW))
                .setReportNode(reportNode);
        String variantId = network.getVariantManager().getWorkingVariantId();

        assertThrows(CompletionException.class, () -> runner.estimate(network, variantId, runParameters));

        LoadFlowAssert.assertReportEqualsString("""
                + Test Report
                   + State estimation on network 'ieee14cdf'
                      + Network CC0 SC0
                         + Network info
                            Network has 14 buses and 20 branches
                            Network balance: active generation=272.4 MW, active load=259 MW, reactive generation=0 MVar, reactive load=73.5 MVar
                            Angle reference bus: VL1_0
                            Slack bus: VL1_0
                         + 14 measurement(s) built from 171 IIDM measurement(s)
                            155 IIDM measurement(s) ignored: flagged invalid
                            2 measurement(s) merged as duplicates
                         + 3 of 14 bus(es) observable, in 1 observable island(s). 17 branch(es) unobservable
                            1 measurement(s) not used: outside the observable islands, or dependent on the flow of an unobservable branch
                         Voltage initialization with method Uniform Values
                """, reportNode);
    }

    @Test
    void saysWhichParametersItRefuses() {
        StateEstimationParameters parameters = new StateEstimationParameters();
        StateEstimationRunParameters runParameters = new StateEstimationRunParameters().setParameters(parameters);
        assertTrue(runner.checkParameters(runParameters), "it runs with the defaults");

        parameters.setZeroInjectionMode(ZeroInjectionMode.EQUALITY_CONSTRAINT);
        assertFalse(runner.checkParameters(runParameters));
        CompletionException thrown = assertThrows(CompletionException.class, () -> runner.estimate(network, parameters));
        assertInstanceOf(IllegalArgumentException.class, thrown.getCause());

        StateEstimationParameters emptyRange = new StateEstimationParameters();
        OpenStateEstimationParameters.create(emptyRange).setMinRealisticVoltage(3);
        assertFalse(runner.checkParameters(new StateEstimationRunParameters().setParameters(emptyRange)),
                "the highest realistic voltage of 2 per unit is below the lowest one");
        thrown = assertThrows(CompletionException.class, () -> runner.estimate(network, emptyRange));
        assertInstanceOf(IllegalArgumentException.class, thrown.getCause());
    }

    /** A network with two synchronous components that are connected by detailed DC equipment and loaded as one {@code LfNetwork}. */
    private static Network solvedAcDcNetworkWithTwoSynchronousComponents() {
        Network acDcNetwork = AcDcNetworkFactory.createAcDcNetworkWithAcSubNetworks();
        LoadFlowParameters loadFlowParameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(loadFlowParameters).setAcDcNetwork(true);
        TestMeasurements.addFromLoadFlow(acDcNetwork, loadFlowParameters);
        return acDcNetwork;
    }

    private static ComponentResult componentWithReferenceBus(StateEstimationResult result, String busId) {
        return result.getComponentResults().stream().filter(component -> component.getReferenceBusIds().contains(busId)).findFirst().orElseThrow();
    }

    @Test
    void givesASynchronousComponentWithoutObservableIslandItsOwnStatus() throws IOException {
        Network acDcNetwork = solvedAcDcNetworkWithTwoSynchronousComponents();
        // the synchronous component of bus vl5_0 has no valid measurement after this
        for (Connectable<?> connectable : acDcNetwork.getConnectables()) {
            if (connectable.getTerminals().stream().anyMatch(terminal -> terminal.getBusView().getBus() != null
                    && terminal.getBusView().getBus().getId().equals("vl5_0"))) {
                invalidateMeasurements(connectable);
            }
        }
        ReportNode reportNode = newReportNode();
        StateEstimationRunParameters runParameters = new StateEstimationRunParameters()
                .setParameters(new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED))
                .setReportNode(reportNode);

        StateEstimationResult result = runner.estimate(acDcNetwork, acDcNetwork.getVariantManager().getWorkingVariantId(), runParameters);

        assertEquals(ComponentResult.Status.UNOBSERVABLE, componentWithReferenceBus(result, "vl5_0").getStatus());
        assertEquals(1, result.getComponentResults().stream().filter(component -> component.getStatus() != ComponentResult.Status.ESTIMATED).count(),
                "the other synchronous components are estimated");
        assertEquals(StateEstimationResult.Status.PARTIALLY_ESTIMATED, result.getStatus());
        assertFalse(result.getBusResults().isEmpty());
        assertTrue(result.getBusResults().stream().noneMatch(bus -> bus.getBusId().equals("vl5_0")));
        LoadFlowAssert.assertReportContains("Synchronous component \\d+", reportNode);
    }

    @Test
    void estimatesASynchronousComponentWhenTheEstimationOfAnotherOneFails() {
        Network acDcNetwork = solvedAcDcNetworkWithTwoSynchronousComponents();
        // this value makes the iteration on the other synchronous component overflow
        measurement(acDcNetwork, "l12", "l12_P1").setValue(1e300);
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);

        StateEstimationResult result = runner.estimate(acDcNetwork, parameters);

        assertEquals(ComponentResult.Status.ESTIMATED, componentWithReferenceBus(result, "vl5_0").getStatus());
        assertEquals(1, result.getComponentResults().stream().filter(component -> component.getStatus() == ComponentResult.Status.FAILED).count());
        assertEquals(StateEstimationResult.Status.PARTIALLY_ESTIMATED, result.getStatus());
        assertTrue(result.getBusResults().stream().anyMatch(bus -> bus.getBusId().equals("vl5_0")));
    }

    private ObservabilityResult analyseObservability(Network network, StateEstimationParameters parameters) {
        return runner.analyseObservability(network, network.getVariantManager().getWorkingVariantId(),
                new StateEstimationRunParameters().setParameters(parameters));
    }

    private static ObservabilityResult.ElementObservability elementObservability(ObservabilityResult result, String elementId) {
        return result.getElementObservability(elementId).orElseThrow();
    }

    /** Whether the measurement of this quantity is redundant, or empty when the element has no entry for it. */
    private static Optional<Boolean> redundancy(ObservabilityResult result, String elementId, Quantity quantity, ThreeSides side) {
        return elementObservability(result, elementId).getRedundancies().stream()
                .filter(redundancy -> redundancy.getQuantity() == quantity && redundancy.getSide().equals(Optional.ofNullable(side)))
                .findFirst()
                .flatMap(ObservabilityResult.QuantityRedundancy::isRedundant);
    }

    private static Set<String> busIds(Network network) {
        return network.getBusView().getBusStream().map(Bus::getId).collect(Collectors.toSet());
    }

    @Test
    void classifiesANetworkWithAllMeasurementsAsObservableAndEveryMeasurementAsRedundant() {
        ObservabilityResult result = analyseObservability(network, new StateEstimationParameters());

        assertEquals(ObservabilityResult.Status.COMPLETED, result.getStatus());
        assertEquals(1, result.getObservableIslands().size());
        ObservabilityResult.ObservableIsland island = result.getObservableIslands().get(0);
        assertEquals(1, island.getIslandNumber());
        assertEquals(IslandStatus.OBSERVABLE, island.getStatus());
        assertEquals(busIds(network), island.getBusIds());
        for (Connectable<?> connectable : network.getConnectables()) {
            assertTrue(elementObservability(result, connectable.getId()).isObservable(), connectable.getId());
        }
        assertTrue(result.getElementObservabilities().stream()
                        .flatMap(element -> element.getRedundancies().stream())
                        .allMatch(redundancy -> redundancy.isRedundant().equals(Optional.of(true))),
                "every quantity is measured at both ends of each branch and at each bus");
        assertEquals(4, elementObservability(result, "L1-2-1").getRedundancies().size(), "active and reactive power at both sides");
        assertEquals(Optional.of(true), redundancy(result, "L1-2-1", Quantity.REACTIVE_POWER, ThreeSides.TWO));
        assertEquals(3, elementObservability(result, "B1-G").getRedundancies().size(), "active power, reactive power and voltage");
        assertEquals(Optional.of(true), redundancy(result, "B1-G", Quantity.VOLTAGE, null));
    }

    @Test
    void findsTheCriticalMeasurements() {
        // after this, the flows at the other end of its line are the only measurements that depend on the state of bus 8
        invalidateMeasurements(network.getGenerator("B8-G"));
        for (String measurementId : List.of("L7-8-1_P2", "L7-8-1_Q2", "L7-8-1_V2")) {
            measurement(network, "L7-8-1", measurementId).setValid(false);
        }
        // bus 7 has no device. A zero injection there would give the flow of the line a second time
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);

        ObservabilityResult result = analyseObservability(network, parameters);

        assertEquals(1, result.getObservableIslands().size(), "the network is still observable");
        assertTrue(elementObservability(result, "L7-8-1").isObservable());
        assertEquals(Optional.of(false), redundancy(result, "L7-8-1", Quantity.ACTIVE_POWER, ThreeSides.ONE));
        assertEquals(Optional.of(false), redundancy(result, "L7-8-1", Quantity.REACTIVE_POWER, ThreeSides.ONE));
        assertEquals(Optional.empty(), redundancy(result, "L7-8-1", Quantity.ACTIVE_POWER, ThreeSides.TWO), "a quantity without a measurement has no entry");
        assertTrue(elementObservability(result, "B8-G").isObservable());
        assertTrue(elementObservability(result, "B8-G").getRedundancies().isEmpty());
        assertEquals(Optional.of(true), redundancy(result, "L1-2-1", Quantity.ACTIVE_POWER, ThreeSides.ONE));
    }

    @Test
    void returnsTheIslandsOfANetworkThatIsNotFullyObservable() {
        String measuredBusId = network.getGenerator("B1-G").getTerminal().getBusView().getBus().getId();
        keepOnlyTheMeasurementsAt(network, measuredBusId);
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);

        ObservabilityResult result = analyseObservability(network, parameters);

        assertEquals(ObservabilityResult.Status.COMPLETED, result.getStatus(), "a network that is not observable is still analyzed");
        ObservabilityResult.ObservableIsland observableIsland = result.getIsland(measuredBusId).orElseThrow();
        assertEquals(IslandStatus.OBSERVABLE, observableIsland.getStatus());
        // the flows and voltages at both ends of the two lines of bus 1 make buses 1, 2 and 5 observable
        assertEquals(3, observableIsland.getBusIds().size());
        assertTrue(result.getObservableIslands().stream().filter(island -> island != observableIsland)
                .allMatch(island -> island.getStatus() == IslandStatus.NON_OBSERVABLE));
        assertEquals(busIds(network), result.getObservableIslands().stream().flatMap(island -> island.getBusIds().stream()).collect(Collectors.toSet()),
                "every bus is in an island");
        assertTrue(elementObservability(result, "B1-G").isObservable());
        assertTrue(elementObservability(result, "L1-2-1").isObservable());
        assertFalse(elementObservability(result, "L2-3-1").isObservable(), "the line leaves the observable island");
        assertFalse(elementObservability(result, "B3-L").isObservable());
        assertTrue(elementObservability(result, "B3-L").getRedundancies().isEmpty());
    }

    @Test
    void returnsTheBranchesBetweenTwoObservableIslandsAsUnobservable() {
        splitAtTheTransformers(network);
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);

        ObservabilityResult result = analyseObservability(network, parameters);

        assertEquals(List.of(1, 2), result.getObservableIslands().stream().map(ObservabilityResult.ObservableIsland::getIslandNumber).toList());
        assertTrue(result.getObservableIslands().stream().allMatch(island -> island.getStatus() == IslandStatus.OBSERVABLE));
        for (Branch<?> branch : network.getBranches()) {
            assertEquals(!(branch instanceof TwoWindingsTransformer), elementObservability(result, branch.getId()).isObservable(),
                    "the flow of a transformer is unknown, although the buses at both of its ends are observable: " + branch.getId());
        }
        assertTrue(elementObservability(result, "B3-L").isObservable());
    }

    @Test
    void returnsAThreeWindingsTransformerAsOneElementWithARedundancyPerLeg() {
        Network twtNetwork = solvedAndMetered(T3wtFactory.create());
        ThreeWindingsTransformer transformer = twtNetwork.getThreeWindingsTransformers().iterator().next();

        ObservabilityResult result = analyseObservability(twtNetwork, new StateEstimationParameters());

        assertEquals(1, result.getObservableIslands().size());
        assertEquals(busIds(twtNetwork), result.getObservableIslands().get(0).getBusIds(), "the star bus is no bus of the network");
        assertTrue(result.getElementObservabilities().stream().allMatch(element -> twtNetwork.getIdentifiable(element.getElementId()) != null),
                "a leg is no equipment of the network");
        assertTrue(elementObservability(result, transformer.getId()).isObservable());
        for (ThreeSides side : ThreeSides.values()) {
            assertTrue(redundancy(result, transformer.getId(), Quantity.ACTIVE_POWER, side).isPresent(), "leg " + side);
            assertTrue(redundancy(result, transformer.getId(), Quantity.REACTIVE_POWER, side).isPresent(), "leg " + side);
        }
    }

    @Test
    void returnsABoundaryLineAsAnInjectionWithoutSide() {
        Network boundaryNetwork = solvedAndMetered(BoundaryLineNetworkFactory.create());
        BoundaryLine boundaryLine = boundaryNetwork.getBoundaryLines().iterator().next();

        ObservabilityResult result = analyseObservability(boundaryNetwork, new StateEstimationParameters());

        assertEquals(busIds(boundaryNetwork), result.getObservableIslands().stream().flatMap(island -> island.getBusIds().stream()).collect(Collectors.toSet()),
                "the boundary end is no bus of the network");
        assertTrue(elementObservability(result, boundaryLine.getId()).isObservable());
        assertEquals(Optional.of(true), redundancy(result, boundaryLine.getId(), Quantity.ACTIVE_POWER, null),
                "the injection of the generator gives the flow of the line a second time");
        assertEquals(Optional.of(true), redundancy(result, boundaryLine.getId(), Quantity.REACTIVE_POWER, null));
    }

    @Test
    void numbersTheIslandsOverAllComponents() {
        Network hvdcNetwork = solvedAndMetered(HvdcNetworkFactory.createVsc());

        ObservabilityResult result = analyseObservability(hvdcNetwork, new StateEstimationParameters());

        assertEquals(List.of(1, 2), result.getObservableIslands().stream().map(ObservabilityResult.ObservableIsland::getIslandNumber).toList(),
                "each side of the DC link is a component of its own, with one island");
        assertEquals(busIds(hvdcNetwork), result.getObservableIslands().stream().flatMap(island -> island.getBusIds().stream()).collect(Collectors.toSet()));
    }

    @Test
    void returnsATieLineAsABranchAndGivesItsBoundaryLinesNoEntry() {
        Network tieLineNetwork = solvedAndMetered(EurostagTutorialExample1Factory.createWithTieLine());

        ObservabilityResult result = analyseObservability(tieLineNetwork, new StateEstimationParameters());

        for (TieLine tieLine : tieLineNetwork.getTieLines()) {
            assertTrue(elementObservability(result, tieLine.getId()).isObservable());
            assertTrue(redundancy(result, tieLine.getId(), Quantity.ACTIVE_POWER, ThreeSides.ONE).isPresent());
            assertTrue(result.getElementObservability(tieLine.getBoundaryLine1().getId()).isEmpty(), "a boundary line that is part of a tie line is not a branch of its own");
            assertTrue(result.getElementObservability(tieLine.getBoundaryLine2().getId()).isEmpty());
        }
    }

    @Test
    void writesTheResultOfAnObservabilityAnalysisToTheReportNode() throws IOException {
        splitAtTheTransformers(network);
        ReportNode reportNode = newReportNode();
        StateEstimationRunParameters runParameters = new StateEstimationRunParameters()
                .setParameters(new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED))
                .setReportNode(reportNode);

        runner.analyseObservability(network, network.getVariantManager().getWorkingVariantId(), runParameters);

        LoadFlowAssert.assertReportEqualsString("""
                + Test Report
                   + Observability analysis on network 'ieee14cdf'
                      + Network CC0 SC0
                         + Network info
                            Network has 14 buses and 20 branches
                            Network balance: active generation=272.4 MW, active load=259 MW, reactive generation=0 MVar, reactive load=73.5 MVar
                            Angle reference bus: VL1_0
                            Slack bus: VL1_0
                         + 100 measurement(s) built from 171 IIDM measurement(s)
                            36 IIDM measurement(s) ignored: flagged invalid
                            31 measurement(s) merged as duplicates
                            4 IIDM measurement(s) summed with another one into a bus injection
                         14 of 14 bus(es) observable, in 2 observable island(s). 3 branch(es) unobservable
                """, reportNode);
    }

    @Test
    void throwsForTheOperationThatIsNotImplemented() {
        StateEstimationResult result = runner.estimate(network, new StateEstimationParameters());

        assertThrows(UnsupportedOperationException.class,
                () -> provider.detectBadData(network, result, null, new StateEstimationRunParameters()));
    }
}
