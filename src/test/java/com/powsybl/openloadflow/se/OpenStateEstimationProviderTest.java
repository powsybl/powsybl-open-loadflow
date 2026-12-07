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
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ShuntCompensator;
import com.powsybl.iidm.network.Terminal;
import com.powsybl.iidm.network.ThreeWindingsTransformer;
import com.powsybl.iidm.network.extensions.Measurement;
import com.powsybl.iidm.network.extensions.Measurements;
import com.powsybl.iidm.network.test.BoundaryLineNetworkFactory;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.math.matrix.DenseMatrixFactory;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.test.LoadFlowAssert;
import com.powsybl.openloadflow.test.networks.AcDcNetworkFactory;
import com.powsybl.openloadflow.test.networks.HvdcNetworkFactory;
import com.powsybl.openloadflow.test.networks.T3wtFactory;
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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionException;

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
    void callsANetworkMeteredAtOnlySomeOfItsBusesUnobservable() {
        Network partlyMetered = IeeeCdfNetworkFactory.create14();
        TestMeasurements.addFromLoadFlow(partlyMetered);
        String referenceBusId = runner.estimate(partlyMetered, new StateEstimationParameters())
                .getComponentResults().get(0).getReferenceBusIds().get(0);
        // keep the meters of the equipment at the reference bus and take every other one out
        for (Connectable<?> connectable : partlyMetered.getConnectables()) {
            List<? extends Terminal> terminals = connectable.getTerminals();
            if (terminals.stream().noneMatch(terminal -> terminal.getBusView().getBus().getId().equals(referenceBusId))) {
                Measurements<?> measurements = (Measurements<?>) connectable.getExtensionByName(Measurements.NAME);
                measurements.getMeasurements().forEach(measurement -> measurement.setValid(false));
            }
        }
        StateEstimationParameters parameters = new StateEstimationParameters().setZeroInjectionMode(ZeroInjectionMode.IGNORED);

        StateEstimationResult result = runner.estimate(partlyMetered, parameters);

        ComponentResult component = result.getComponentResults().get(0);
        assertEquals(ComponentResult.Status.UNOBSERVABLE, component.getStatus(), "its observable part is not estimated on its own");
        assertTrue(component.getStatusText().contains("of 14 buses undetermined"), component.getStatusText());
        assertTrue(result.getBusResults().isEmpty() && result.getMeasurementResults().isEmpty());
        parameters.setUnobservablePolicy(UnobservablePolicy.THROW);
        assertInstanceOf(PowsyblException.class,
                assertThrows(CompletionException.class, () -> runner.estimate(partlyMetered, parameters)).getCause());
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
                         Voltage initialization with method Uniform Values
                         + State estimation completed with error (status=UNOBSERVABLE, iterationCount=0)
                            No measurement ties the voltage angle at bus VL4_0 to an angle reference bus, so it is determined only up to an arbitrary shift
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
    }

    @Test
    void refusesTheOperationsItDoesNotImplement() {
        StateEstimationResult result = runner.estimate(network, new StateEstimationParameters());

        assertThrows(UnsupportedOperationException.class, () -> runner.analyseObservability(network));
        assertThrows(UnsupportedOperationException.class,
                () -> provider.detectBadData(network, result, null, new StateEstimationRunParameters()));
    }
}
