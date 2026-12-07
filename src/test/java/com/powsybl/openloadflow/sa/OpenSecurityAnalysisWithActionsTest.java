/*
 * Copyright (c) 2023-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sa;

import com.powsybl.action.*;
import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.datasource.ResourceDataSource;
import com.powsybl.commons.datasource.ResourceSet;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.commons.test.PowsyblTestReportResourceBundle;
import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.contingency.*;
import com.powsybl.contingency.strategy.OperatorStrategy;
import com.powsybl.contingency.strategy.condition.*;
import com.powsybl.contingency.violations.LimitViolation;
import com.powsybl.contingency.violations.LimitViolationType;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.extensions.HvdcAngleDroopActivePowerControlAdder;
import com.powsybl.iidm.network.test.EurostagTutorialExample1Factory;
import com.powsybl.iidm.serde.test.MetrixTutorialSixBusesFactory;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.openloadflow.CommonTestConfig;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.ac.AcLoadFlowContext;
import com.powsybl.openloadflow.ac.AcLoadFlowParameters;
import com.powsybl.openloadflow.ac.AcloadFlowEngine;
import com.powsybl.openloadflow.ac.solver.NewtonRaphsonStoppingCriteriaType;
import com.powsybl.openloadflow.graph.EvenShiloachGraphDecrementalConnectivityFactory;
import com.powsybl.openloadflow.graph.GraphConnectivityFactory;
import com.powsybl.openloadflow.graph.NaiveGraphConnectivityFactory;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.network.impl.Networks;
import com.powsybl.openloadflow.sa.extensions.ContingencyLoadFlowParameters;
import com.powsybl.openloadflow.util.LoadFlowAssert;
import com.powsybl.openloadflow.util.PerUnit;
import com.powsybl.openloadflow.util.report.PowsyblOpenLoadFlowReportResourceBundle;
import com.powsybl.security.PostContingencyComputationStatus;
import com.powsybl.security.SecurityAnalysisParameters;
import com.powsybl.security.SecurityAnalysisResult;
import com.powsybl.security.SecurityAnalysisRunParameters;
import com.powsybl.security.monitor.StateMonitor;
import com.powsybl.security.results.BranchResult;
import com.powsybl.security.results.BusResult;
import com.powsybl.security.results.OperatorStrategyResult;
import com.powsybl.security.results.PostContingencyResult;
import com.powsybl.security.results.PreContingencyResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static com.powsybl.openloadflow.util.LoadFlowAssert.DELTA_POWER;
import static com.powsybl.openloadflow.util.LoadFlowAssert.DELTA_V;
import static com.powsybl.openloadflow.util.LoadFlowAssert.assertReportEquals;
import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 * @author Anne Tilloy {@literal <anne.tilloy at rte-france.com>}
 */
class OpenSecurityAnalysisWithActionsTest extends AbstractOpenSecurityAnalysisTest {

    OpenSecurityAnalysisWithActionsTest(CommonTestConfig commonTestConfig) {
        super(commonTestConfig);
    }

    @Test
    void testDcEquationSystemUpdater() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();

        LoadFlowParameters lfParameters = new LoadFlowParameters().setDc(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        String id = network.getTwoWindingsTransformer("tr2").getId();
        List<Contingency> contingencies = List.of(new Contingency(id, new TwoWindingsTransformerContingency(id)));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        List<Action> actions = List.of(new LoadActionBuilder().withId("action").withLoadId("l4").withRelativeValue(false).withActivePowerValue(260).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("tr2"), new TrueCondition(), List.of("action")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);
        assertFalse(result.getPostContingencyResults().isEmpty());
    }

    @Test
    void testSecurityAnalysisReport() throws IOException {
        Network network = createNodeBreakerNetwork();
        network.getLine("L1").getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(200));

        List<Contingency> contingencies = List.of(new Contingency("L2", new BranchContingency("L2")));

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setReportedFeatures(Set.of(OpenLoadFlowParameters.ReportedFeatures.NEWTON_RAPHSON_SECURITY_ANALYSIS));
        lfParameters.addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);

        SecurityAnalysisParameters saParameters = new SecurityAnalysisParameters();
        saParameters.setLoadFlowParameters(lfParameters);

        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(PowsyblOpenLoadFlowReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("testSaReport")
                .build();
        runSecurityAnalysis(network, contingencies, Collections.emptyList(),
                saParameters, Collections.emptyList(), Collections.emptyList(), reportNode);

        assertReportEquals("/detailedNrReportSecurityAnalysis.txt", reportNode);
    }

    @Test
    void testThresholdAction() {
        Network network = NodeBreakerNetworkFactory.create3Bars();
        network.getSwitch("C1").setOpen(true);
        network.getSwitch("C2").setOpen(true);
        List<Contingency> contingencies = List.of(new Contingency("L3", new BranchContingency("L3")));
        List<Action> actions = List.of(
            new SwitchAction("action1", "C1", false),
            new SwitchAction("action2", "C2", false));

        // This condition should trigger (current goes above 600.0 after contingency)
        BranchThresholdCondition condition1 = new BranchThresholdCondition(
            "L1", AbstractThresholdCondition.Variable.CURRENT, AbstractThresholdCondition.ComparisonType.GREATER_THAN_OR_EQUALS,
            600.0, TwoSides.ONE);

        // This condition should not trigger (current is under 650.0 after contingency)
        BranchThresholdCondition condition2 = new BranchThresholdCondition(
            "L1", AbstractThresholdCondition.Variable.CURRENT, AbstractThresholdCondition.ComparisonType.GREATER_THAN_OR_EQUALS,
            650.0, TwoSides.ONE);

        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategyL3_1", ContingencyContext.specificContingency("L3"), condition1, List.of("action1")),
            new OperatorStrategy("strategyL3_2", ContingencyContext.specificContingency("L3"), condition2, List.of("action2")));

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        setSlackBusId(parameters, "VL2_0");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        // L1 current goes from 578 to 602
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters,
            operatorStrategies, actions, ReportNode.NO_OP);

        // Only a single operator strategy result : strategyL3_1, the other is not triggered
        assertEquals(1, result.getOperatorStrategyResults().size());
        assertEquals("strategyL3_1", result.getOperatorStrategyResults().getFirst().getOperatorStrategy().getId());
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getOperatorStrategyResults().getFirst().getStatus());
    }

    @Test
    void testThresholdConditionEvaluator() {
        Network network = VoltageControlNetworkFactory.createNetworkWithT3wtAndT2wt();
        List<LfNetwork> lfNetworks = Networks.load(network, new MostMeshedSlackBusSelector());
        LfNetwork lfNetwork = lfNetworks.get(0);

        AcLoadFlowParameters acParameters = new AcLoadFlowParameters()
            .setMatrixFactory(commonTestConfig.matrixFactory());
        try (var context = new AcLoadFlowContext(lfNetwork, acParameters)) {
            new AcloadFlowEngine(context).run();

            // Branch Condition
            var branch = network.getBranch("LINE_12");
            double currentSide1 = lfNetwork.getBranchById(branch.getId()).getI1().eval() * PerUnit.ib(branch.getTerminal1().getVoltageLevel().getNominalV());
            testWithAllComparisonType(lfNetwork, currentSide1, (comparisonType, value) ->
                new BranchThresholdCondition(branch.getId(), AbstractThresholdCondition.Variable.CURRENT, comparisonType, value, TwoSides.ONE));
            double currentSide2 = lfNetwork.getBranchById(branch.getId()).getI2().eval() * PerUnit.ib(branch.getTerminal2().getVoltageLevel().getNominalV());
            testWithAllComparisonType(lfNetwork, currentSide2, (comparisonType, value) ->
                new BranchThresholdCondition(branch.getId(), AbstractThresholdCondition.Variable.CURRENT, comparisonType, value, TwoSides.TWO));

            double activePowerSide1 = lfNetwork.getBranchById(branch.getId()).getP1().eval() * PerUnit.SB;
            testWithAllComparisonType(lfNetwork, activePowerSide1, (comparisonType, value) ->
                new BranchThresholdCondition(branch.getId(), AbstractThresholdCondition.Variable.ACTIVE_POWER, comparisonType, value, TwoSides.ONE));

            double reactivePowerSide1 = lfNetwork.getBranchById(branch.getId()).getQ1().eval() * PerUnit.SB;
            testWithAllComparisonType(lfNetwork, reactivePowerSide1, (comparisonType, value) ->
                new BranchThresholdCondition(branch.getId(), AbstractThresholdCondition.Variable.REACTIVE_POWER, comparisonType, value, TwoSides.ONE));

            // 3WT Condition
            var transformer = network.getThreeWindingsTransformer("T3wT");
            LfBranch lfLegBranch = lfNetwork.getBranchById(transformer.getId() + "_leg_1");
            double current3WtSide1 = lfLegBranch.getI1().eval() * PerUnit.ib(branch.getTerminal1().getVoltageLevel().getNominalV());
            testWithAllComparisonType(lfNetwork, current3WtSide1, (comparisonType, value) ->
                new ThreeWindingsTransformerThresholdCondition(transformer.getId(), AbstractThresholdCondition.Variable.CURRENT, comparisonType, value, ThreeSides.ONE));
            double activePower3WtSide1 = lfLegBranch.getP1().eval() * PerUnit.SB;
            testWithAllComparisonType(lfNetwork, activePower3WtSide1, (comparisonType, value) ->
                new ThreeWindingsTransformerThresholdCondition(transformer.getId(), AbstractThresholdCondition.Variable.ACTIVE_POWER, comparisonType, value, ThreeSides.ONE));
            double reactivePower3WtSide1 = lfLegBranch.getQ1().eval() * PerUnit.SB;
            testWithAllComparisonType(lfNetwork, reactivePower3WtSide1, (comparisonType, value) ->
                new ThreeWindingsTransformerThresholdCondition(transformer.getId(), AbstractThresholdCondition.Variable.REACTIVE_POWER, comparisonType, value, ThreeSides.ONE));

            // Injection condition
            var gen = network.getGenerator("GEN_1");
            double targetP = lfNetwork.getGeneratorById(gen.getId()).getInitialTargetP();
            double p = lfNetwork.getGeneratorById(gen.getId()).getTargetP();
            testWithAllComparisonType(lfNetwork, p, (comparisonType, value) ->
                new InjectionThresholdCondition(gen.getId(), AbstractThresholdCondition.Variable.ACTIVE_POWER, comparisonType, value));
            testWithAllComparisonType(lfNetwork, targetP, (comparisonType, value) ->
                new InjectionThresholdCondition(gen.getId(), AbstractThresholdCondition.Variable.TARGET_P, comparisonType, value));
        }

        // Test invalid ids
        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork,
            new InjectionThresholdCondition("dummy", AbstractThresholdCondition.Variable.CURRENT,
                AbstractThresholdCondition.ComparisonType.EQUALS, 0.0)));
        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork,
            new BranchThresholdCondition("dummy", AbstractThresholdCondition.Variable.CURRENT,
                AbstractThresholdCondition.ComparisonType.EQUALS, 0.0, TwoSides.ONE)));
        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork,
            new ThreeWindingsTransformerThresholdCondition("dummy", AbstractThresholdCondition.Variable.CURRENT,
                AbstractThresholdCondition.ComparisonType.EQUALS, 0.0, ThreeSides.ONE)));

        var badInjectionCondition = new InjectionThresholdCondition("GEN_1", AbstractThresholdCondition.Variable.CURRENT,
            AbstractThresholdCondition.ComparisonType.EQUALS, 0.0);
        var badBranchCondition = new BranchThresholdCondition("LINE_12", AbstractThresholdCondition.Variable.TARGET_P,
            AbstractThresholdCondition.ComparisonType.EQUALS, 0.0, TwoSides.ONE);
        assertThrows(PowsyblException.class, () -> ThresholdConditionEvaluator.evaluate(lfNetwork, badInjectionCondition),
            "Unsupported variable CURRENT for threshold condition on generator GEN_1");
        assertThrows(PowsyblException.class, () -> ThresholdConditionEvaluator.evaluate(lfNetwork, badBranchCondition),
            "Unsupported variable TARGET_P for threshold condition on branch LINE_12");
    }

    void testWithAllComparisonType(LfNetwork lfNetwork, double value,
                                   BiFunction<AbstractThresholdCondition.ComparisonType, Double, Condition> conditionBuilder) {
        assertTrue(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.EQUALS, value)));
        assertTrue(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.GREATER_THAN, value - 1.0)));
        assertTrue(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.GREATER_THAN_OR_EQUALS, value - 1.0)));
        assertTrue(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.GREATER_THAN_OR_EQUALS, value)));
        assertTrue(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.LESS_THAN, value + 1.0)));
        assertTrue(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.LESS_THAN_OR_EQUALS, value + 1.0)));
        assertTrue(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.LESS_THAN_OR_EQUALS, value)));
        assertTrue(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.NOT_EQUAL, value - 1.0)));

        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.EQUALS, value - 1.0)));
        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.GREATER_THAN, value + 1.0)));
        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.GREATER_THAN_OR_EQUALS, value + 1.0)));
        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.LESS_THAN, value - 1.0)));
        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.LESS_THAN_OR_EQUALS, value - 1.0)));
        assertFalse(ThresholdConditionEvaluator.evaluate(lfNetwork, conditionBuilder.apply(AbstractThresholdCondition.ComparisonType.NOT_EQUAL, value)));
    }

    @Test
    void testSecurityAnalysisWithOperatorStrategy() throws IOException {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = NodeBreakerNetworkFactory.create3Bars();
        network.getSwitch("C1").setOpen(true);
        network.getSwitch("C2").setOpen(true);
        network.getLineStream().forEach(line -> {
            if (line.getCurrentLimits1().isPresent()) {
                line.getCurrentLimits1().orElseThrow().setPermanentLimit(310);
            }
            if (line.getCurrentLimits2().isPresent()) {
                line.getCurrentLimits2().orElseThrow().setPermanentLimit(310);
            }
        });

        List<Contingency> contingencies = Stream.of("L1", "L3", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new SwitchAction("action1", "C1", false),
                                       new SwitchAction("action3", "C2", false));

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("L1"), new TrueCondition(), List.of("action1")),
                                                            new OperatorStrategy("strategyL3", ContingencyContext.specificContingency("L3"), new TrueCondition(), List.of("action3")),
                                                            new OperatorStrategy("strategyL2", ContingencyContext.specificContingency("L2"), new TrueCondition(), List.of("action1", "action3")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        setSlackBusId(parameters, "VL2_0");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(PowsyblOpenLoadFlowReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("testSaReportWithOperatorStrategies")
                .build();
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, reportNode);
        assertReportEquals("/saReportOperatorStrategies.txt", reportNode);
        assertEquals(578.740, result.getPreContingencyResult().getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(0.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(292.708, result.getPreContingencyResult().getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(0.002, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(318.294, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(583.624, getOperatorStrategyResult(result, "strategyL1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(303.513, getOperatorStrategyResult(result, "strategyL1").getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(0.0, getPostContingencyResult(result, "L3").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(602.965, getPostContingencyResult(result, "L3").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(303.513, getOperatorStrategyResult(result, "strategyL3").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(583.624, getOperatorStrategyResult(result, "strategyL3").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(583.624, getPostContingencyResult(result, "L2").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(303.513, getPostContingencyResult(result, "L2").getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(441.539, getOperatorStrategyResult(result, "strategyL2").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(441.539, getOperatorStrategyResult(result, "strategyL2").getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);

        // re-run with loadflows
        loadFlowRunner.run(network, parameters);
        assertEquals(578.740, network.getLine("L1").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(0.0, network.getLine("L2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(292.708, network.getLine("L3").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getLine("L1").getTerminal1().disconnect();
        network.getLine("L1").getTerminal2().disconnect();
        loadFlowRunner.run(network, parameters);
        assertEquals(0.002, network.getLine("L2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(318.284, network.getLine("L3").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getSwitch("C1").setOpen(false);
        loadFlowRunner.run(network, parameters);
        assertEquals(583.624, network.getLine("L2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(303.513, network.getLine("L3").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getLine("L1").getTerminal1().connect();
        network.getLine("L1").getTerminal2().connect();
        network.getLine("L3").getTerminal1().disconnect();
        network.getLine("L3").getTerminal2().disconnect();
        network.getSwitch("C1").setOpen(true);
        loadFlowRunner.run(network, parameters);
        assertEquals(602.965, network.getLine("L1").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(0.0, network.getLine("L2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getSwitch("C2").setOpen(false);
        loadFlowRunner.run(network, parameters);
        assertEquals(583.624, network.getLine("L1").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(303.513, network.getLine("L2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getLine("L3").getTerminal1().connect();
        network.getLine("L3").getTerminal2().connect();
        network.getLine("L2").getTerminal1().disconnect();
        network.getLine("L2").getTerminal2().disconnect();
        network.getSwitch("C2").setOpen(true);
        loadFlowRunner.run(network, parameters);
        assertEquals(583.624, network.getLine("L1").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(303.513, network.getLine("L3").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getSwitch("C1").setOpen(false);
        network.getSwitch("C2").setOpen(false);
        loadFlowRunner.run(network, parameters);
        assertEquals(441.539, network.getLine("L1").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(89.429, network.getLine("L2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
        assertEquals(441.539, network.getLine("L3").getTerminal1().getI(), LoadFlowAssert.DELTA_I);
    }

    @Test
    void testStateMonitorWithSpecificContingencyAndOperatorStrategy() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = NodeBreakerNetworkFactory.create3Bars();
        network.getSwitch("C1").setOpen(true);
        network.getSwitch("C2").setOpen(true);

        List<Contingency> contingencies = List.of(new Contingency("L1", new BranchContingency("L1")));
        List<Action> actions = List.of(new SwitchAction("action1", "C1", false));
        List<OperatorStrategy> operatorStrategies = List.of(
                new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("L1"), new TrueCondition(), List.of("action1")));

        Set<String> branchIds = Set.of("L2", "L3");
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.specificContingency("L1"), branchIds, Collections.emptySet(), Collections.emptySet()));

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        setSlackBusId(parameters, "VL2_0");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        assertEquals(0.002, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(318.294, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);

        assertEquals(583.624, getOperatorStrategyResult(result, "strategyL1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(303.513, getOperatorStrategyResult(result, "strategyL1").getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);
    }

    @Test
    void testSecurityAnalysisWithOperatorStrategy2() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = NodeBreakerNetworkFactory.create3Bars();
        network.getSwitch("C1").setOpen(true);
        network.getSwitch("C2").setOpen(true);
        network.getLine("L1").getCurrentLimits1().orElseThrow().setPermanentLimit(580.0);
        network.getLine("L1").getCurrentLimits2().orElseThrow().setPermanentLimit(580.0);
        network.getLine("L2").getCurrentLimits1().orElseThrow().setPermanentLimit(500.0);
        network.getLine("L2").getCurrentLimits2().orElseThrow().setPermanentLimit(500.0);

        List<Contingency> contingencies = Stream.of("L1", "L3", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new SwitchAction("action1", "C1", false),
                                       new SwitchAction("action3", "C2", false));

        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("L1"), new AnyViolationCondition(), List.of("action1")),
            new OperatorStrategy("strategyL3", ContingencyContext.specificContingency("L3"), new AnyViolationCondition(), List.of("action3")),
            new OperatorStrategy("strategyL2_1", ContingencyContext.specificContingency("L2"),
                new AtLeastOneViolationCondition(List.of("L1")), List.of("action1", "action3")),
            new OperatorStrategy("strategyL2_2", ContingencyContext.specificContingency("L2"),
                new AllViolationCondition(List.of("L1")), List.of("action1", "action3")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        setSlackBusId(parameters, "VL2_0");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(578.740, result.getPreContingencyResult().getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(0.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(292.708, result.getPreContingencyResult().getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);
        // L1 contingency
        assertEquals(0.0, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(318.284, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);
        assertTrue(getPostContingencyResult(result, "L1").getLimitViolationsResult().getLimitViolations().isEmpty());
        assertTrue(getOptionalOperatorStrategyResult(result, "strategyL1").isEmpty());
        // L3 contingency
        assertEquals(0.0, getPostContingencyResult(result, "L3").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(602.965, getPostContingencyResult(result, "L3").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertFalse(getPostContingencyResult(result, "L3").getLimitViolationsResult().getLimitViolations().isEmpty()); // HIGH_VOLTAGE
        assertFalse(getOptionalOperatorStrategyResult(result, "strategyL3").isEmpty());
        // L2 contingency
        assertEquals(583.624, getPostContingencyResult(result, "L2").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(303.513, getPostContingencyResult(result, "L2").getNetworkResult().getBranchResult("L3").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(441.539, getOperatorStrategyResult(result, "strategyL2_1").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(441.539, getOperatorStrategyResult(result, "strategyL2_2").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
    }

    @Test
    void testFilteredCondition() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = NodeBreakerNetworkFactory.create3Bars();
        network.getSwitch("C1").setOpen(true);
        network.getSwitch("C2").setOpen(true);
        network.getLine("L1").getCurrentLimits1().orElseThrow().setPermanentLimit(580.0);
        network.getLine("L1").getCurrentLimits2().orElseThrow().setPermanentLimit(580.0);

        List<Contingency> contingencies = Stream.of("L2")
            .map(id -> new Contingency(id, new BranchContingency(id)))
            .toList();

        List<Action> actions = List.of(new SwitchAction("action1", "C1", false),
            new SwitchAction("action3", "C2", false));

        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategyL2_Current", ContingencyContext.specificContingency("L2"),
                new AtLeastOneViolationCondition(List.of("L1"), Set.of(LimitViolationType.CURRENT)), List.of("action1", "action3")),
            new OperatorStrategy("strategyL2_Voltage", ContingencyContext.specificContingency("L2"),
                new AtLeastOneViolationCondition(List.of("L1"), Set.of(LimitViolationType.HIGH_VOLTAGE)), List.of("action1", "action3")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        setSlackBusId(parameters, "VL2_0");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
            operatorStrategies, actions, ReportNode.NO_OP);
        // L2 contingency
        assertEquals(583.624,
            getPostContingencyResult(result, "L2").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        // Operator strategy with filter on current, we have one current violation on L2
        assertEquals(441.539,
            getOperatorStrategyResult(result, "strategyL2_Current").getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);

        // Operator strategy with filter on voltage, no violation, operator strategy not triggered
        assertTrue(getOptionalOperatorStrategyResult(result, "strategyL2_Voltage").isEmpty());
    }

    @Test
    void testSecurityAnalysisWithOperatorStrategy3() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = NodeBreakerNetworkFactory.create3Bars();
        network.getVoltageLevel("VL1").setLowVoltageLimit(390.0);
        network.getVoltageLevel("VL2").setLowVoltageLimit(390.0);
        network.getSwitch("C1").setOpen(true);
        network.getSwitch("C2").setOpen(true);
        network.getLine("L1").getCurrentLimits1().orElseThrow().setPermanentLimit(580.0);
        network.getLine("L1").getCurrentLimits2().orElseThrow().setPermanentLimit(580.0);
        network.getLine("L2").getCurrentLimits1().orElseThrow().setPermanentLimit(500.0);
        network.getLine("L2").getCurrentLimits2().orElseThrow().setPermanentLimit(500.0);

        List<Contingency> contingencies = Stream.of("L3", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new SwitchAction("action1", "C1", false),
                                       new SwitchAction("action3", "C2", false));

        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategyL3", ContingencyContext.specificContingency("L3"),
                new AllViolationCondition(List.of("VL1", "VL2")), List.of("action3")),
            new OperatorStrategy("strategyL2", ContingencyContext.specificContingency("L2"),
                new AtLeastOneViolationCondition(List.of("L1", "L3")), List.of("action1", "action3")));

        List<StateMonitor> monitors = createNetworkMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        setSlackBusId(parameters, "VL2_0");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        // L3 contingency
        assertFalse(getOptionalOperatorStrategyResult(result, "strategyL3").isEmpty());
        // L2 contingency
        assertFalse(getOptionalOperatorStrategyResult(result, "strategyL2").isEmpty());
    }

    @Test
    void testWithSeveralConnectedComponents() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = ConnectedComponentNetworkFactory.createTwoCcLinkedBySwitches();

        List<Contingency> contingencies = Stream.of("s25")
                .map(id -> new Contingency(id, new SwitchContingency(id)))
                .toList();

        List<Action> actions = List.of(new SwitchAction("action1", "s34", true));

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyS25", ContingencyContext.specificContingency("s25"),
            new TrueCondition(), List.of("action1")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, new SecurityAnalysisParameters(),
                operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(1.255, result.getPreContingencyResult().getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.745, result.getPreContingencyResult().getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.502, result.getPreContingencyResult().getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        // s25 contingency
        assertEquals(1.332, getPostContingencyResult(result, "s25").getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.667, getPostContingencyResult(result, "s25").getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.335, getPostContingencyResult(result, "s25").getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        // strategyS25 operator strategy
        assertEquals(0.666,
            getOperatorStrategyResult(result, "strategyS25").getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.333,
            getOperatorStrategyResult(result, "strategyS25").getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-0.333,
            getOperatorStrategyResult(result, "strategyS25").getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testMetrixTutorial() throws IOException {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = MetrixTutorialSixBusesFactory.create();
        network.getGenerator("SO_G2").setTargetP(960);

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        parameters.setHvdcAcEmulation(false);
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        List<Action> actions = List.of(new SwitchAction("openSwitchS0", "SOO1_SOO1_DJ_OMN", true),
                                       new TerminalsConnectionAction("openLineSSO2", "S_SO_2", true),
                                       new PhaseTapChangerTapPositionAction("pst", "NE_NO_1", false, 1), // PST at tap position 17.
                                       new PhaseTapChangerTapPositionAction("pst2", "NE_NO_1", true, -16));
        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategy1", ContingencyContext.specificContingency("S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("openSwitchS0")),
            new OperatorStrategy("strategy2", ContingencyContext.specificContingency("S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("openLineSSO2")),
            new OperatorStrategy("strategy3", ContingencyContext.specificContingency("S_SO_1"),
                new TrueCondition(), List.of("pst")),
            new OperatorStrategy("strategy4", ContingencyContext.specificContingency("S_SO_1"),
                new TrueCondition(), List.of("pst2")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(346.296, result.getPreContingencyResult().getNetworkResult().getBranchResult("S_SO_2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(642.805,
            getPostContingencyResult(result, "S_SO_1").getNetworkResult().getBranchResult("S_SO_2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(240.523,
            getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("S_SO_2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(599.161,
            getOperatorStrategyResult(result, "strategy2").getNetworkResult().getBranchResult("SO_NO_1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(639.268,
            getOperatorStrategyResult(result, "strategy3").getNetworkResult().getBranchResult("S_SO_2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(639.268,
            getOperatorStrategyResult(result, "strategy4").getNetworkResult().getBranchResult("S_SO_2").getI1(), LoadFlowAssert.DELTA_I);

        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(PowsyblOpenLoadFlowReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("test")
                .build();
        loadFlowRunner.run(network, parameters);
        assertEquals(346.296, network.getLine("S_SO_2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getLine("S_SO_1").getTerminal1().disconnect();
        network.getLine("S_SO_1").getTerminal2().disconnect();
        loadFlowRunner.run(network, network.getVariantManager().getWorkingVariantId(), LocalComputationManager.getDefault(), parameters, reportNode);
        assertEquals(642.805, network.getLine("S_SO_2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getSwitch("SOO1_SOO1_DJ_OMN").setOpen(true);
        OpenLoadFlowParameters.create(parameters)
                .setMaxOuterLoopIterations(50);
        loadFlowRunner.run(network, parameters);
        assertEquals(240.523, network.getLine("S_SO_2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getSwitch("SOO1_SOO1_DJ_OMN").setOpen(false);
        network.getTwoWindingsTransformer("NE_NO_1").getPhaseTapChanger().setTapPosition(1);
        loadFlowRunner.run(network, parameters);
        assertEquals(639.268, network.getLine("S_SO_2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        // Test the report
        String expected = """
                + test
                   + Load flow on network 'MetrixTutorialSixBuses'
                      + Network CC0 SC0
                         + Network info
                            Network has 6 buses and 12 branches
                            Network balance: active generation=1540 MW, active load=960 MW, reactive generation=0 MVar, reactive load=14.400001 MVar
                            Angle reference bus: NE_poste_0
                            Slack bus: NE_poste_0
                         Voltage initialization with method Uniform Values
                         + Outer loop DistributedSlack
                            + Outer loop iteration 1
                               Slack bus active power (-67.604687 MW) distributed in 1 distribution iteration(s)
                            + Outer loop iteration 2
                               Slack bus active power (12.547029 MW) distributed in 1 distribution iteration(s)
                            + Outer loop iteration 3
                               Slack bus active power (-2.479879 MW) distributed in 1 distribution iteration(s)
                         + Outer loop ReactiveLimits
                            + Outer loop iteration 4
                               All PV buses should switch PQ, strongest one will stay PV: SO_poste_0
                               + 2 buses switched PV -> PQ (1 buses remain PV)
                                  Switch bus 'SE_poste_0' PV -> PQ, q=4309.360269 > maxQ=200
                                  Switch bus 'N_poste_0' PV -> PQ, q=-416.060729 < minQ=-200
                            + Outer loop iteration 5
                               + 1 buses switched PQ -> PV (0 buses blocked PQ due to the max number of switches)
                                  Switch bus 'N_poste_0' PQ -> PV, q=minQ and v=401.233656kV < targetV=406.450043kV
                            + Outer loop iteration 6
                               All PV buses should switch PQ, strongest one will stay PV: SO_poste_0
                               + 1 buses switched PV -> PQ (1 buses remain PV)
                                  Switch bus 'N_poste_0' PV -> PQ, q=2356.060037 > maxQ=200
                         + Outer loop DistributedSlack
                            + Outer loop iteration 7
                               Slack bus active power (-499.788814 MW) distributed in 1 distribution iteration(s)
                            + Outer loop iteration 8
                               Slack bus active power (-6.481646 MW) distributed in 1 distribution iteration(s)
                         Outer loop ReactiveLimits
                         AC load flow completed successfully (solverStatus=CONVERGED, outerloopStatus=STABLE)
                """;

        assertReportEquals(new ByteArrayInputStream(expected.getBytes()), reportNode);

    }

    @Test
    void testMetrixCurrent() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = MetrixTutorialSixBusesSecurityAnalysisFactory.createWithCurrentLimits();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        parameters.setHvdcAcEmulation(false);
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        List<Contingency> contingencies = List.of(new Contingency("branch_S_SO_1", new BranchContingency("S_SO_1")));

        List<StateMonitor> monitors = createNetworkMonitors(network);

        List<Action> actions = List.of(new SwitchAction("openSwitch", "SS1_SS1_DJ_OMN", true),
                                       new TerminalsConnectionAction("openLineSSO2", "S_SO_2", true),
                                       new PhaseTapChangerTapPositionAction("pstChangeTap", "NE_NO_1", false, 8));
        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategy1", ContingencyContext.specificContingency("branch_S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("openSwitch")),
            new OperatorStrategy("strategy2", ContingencyContext.specificContingency("branch_S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("openLineSSO2")),
            new OperatorStrategy("strategy3", ContingencyContext.specificContingency("branch_S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("pstChangeTap")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(0, preContingencyResult.getLimitViolationsResult().getLimitViolations().size());

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "branch_S_SO_1");
        assertEquals(2, postContingencyResult.getLimitViolationsResult().getLimitViolations().size());

        for (LimitViolation limitViolation : postContingencyResult.getLimitViolationsResult().getLimitViolations()) {
            assertEquals("S_SO_2", limitViolation.getSubjectId());
            assertEquals(LimitViolationType.CURRENT, limitViolation.getLimitType());
        }

        String[] operatorStrategiesString = {"strategy1", "strategy2", "strategy3"};
        for (String operatorStrategyString : operatorStrategiesString) {
            OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, operatorStrategyString);
            assertEquals(0, operatorStrategyResult.getLimitViolationsResult().getLimitViolations().size());
        }
    }

    @Test
    void testMetrixVoltage() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = MetrixTutorialSixBusesSecurityAnalysisFactory.createWithCurrentLimits2();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        parameters.setHvdcAcEmulation(false);
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        List<Contingency> contingencies = List.of(new Contingency("branch_S_SE_1", new BranchContingency("S_SE_1")));

        List<StateMonitor> monitors = createNetworkMonitors(network);

        List<Action> actions = List.of(new LoadActionBuilder().withId("loadAction").withLoadId("SE_L1").withRelativeValue(false).withActivePowerValue(0.0).build(),
                                       new GeneratorActionBuilder().withId("generatorAction").withGeneratorId("N_G").withActivePowerRelativeValue(false).withActivePowerValue(400.0).build());
        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategy1", ContingencyContext.specificContingency("branch_S_SE_1"),
                new AllViolationCondition(List.of("SE_poste")), List.of("loadAction")),
            new OperatorStrategy("strategy2", ContingencyContext.specificContingency("branch_S_SE_1"),
                new AllViolationCondition(List.of("SE_poste")), List.of("generatorAction")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(0, preContingencyResult.getLimitViolationsResult().getLimitViolations().size());

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "branch_S_SE_1");
        assertEquals(1, postContingencyResult.getLimitViolationsResult().getLimitViolations().size());

        for (LimitViolation limitViolation : postContingencyResult.getLimitViolationsResult().getLimitViolations()) {
            assertEquals("SE_poste", limitViolation.getSubjectId());
            assertEquals(LimitViolationType.LOW_VOLTAGE, limitViolation.getLimitType());
        }

        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy1");
        assertEquals(0, operatorStrategyResult.getLimitViolationsResult().getLimitViolations().size());

        OperatorStrategyResult operatorStrategyResult2 = getOperatorStrategyResult(result, "strategy2");
        assertEquals(0, operatorStrategyResult2.getLimitViolationsResult().getLimitViolations().size());
    }

    @Test
    void testMetrixActivePower() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = MetrixTutorialSixBusesSecurityAnalysisFactory.createWithActivePowerLimits();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        parameters.setHvdcAcEmulation(false);
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        List<Contingency> contingencies = List.of(new Contingency("branch_S_SO_1", new BranchContingency("S_SO_1")));

        List<StateMonitor> monitors = createNetworkMonitors(network);

        List<Action> actions = List.of(new SwitchAction("openSwitch", "SS1_SS1_DJ_OMN", true),
                                       new TerminalsConnectionAction("openLineSSO2", "S_SO_2", true),
                                       new PhaseTapChangerTapPositionAction("pstChangeTap", "NE_NO_1", false, 8));
        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategy1", ContingencyContext.specificContingency("branch_S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("openSwitch")),
            new OperatorStrategy("strategy2", ContingencyContext.specificContingency("branch_S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("openLineSSO2")),
             new OperatorStrategy("strategy3", ContingencyContext.specificContingency("branch_S_SO_1"),
                 new AllViolationCondition(List.of("S_SO_2")), List.of("pstChangeTap")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(0, preContingencyResult.getLimitViolationsResult().getLimitViolations().size());

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "branch_S_SO_1");
        assertEquals(2, postContingencyResult.getLimitViolationsResult().getLimitViolations().size());

        for (LimitViolation limitViolation : postContingencyResult.getLimitViolationsResult().getLimitViolations()) {
            assertEquals("S_SO_2", limitViolation.getSubjectId());
            assertEquals(LimitViolationType.ACTIVE_POWER, limitViolation.getLimitType());
        }

        for (String operatorStrategyString : List.of("strategy1", "strategy2", "strategy3")) {
            OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, operatorStrategyString);
            assertEquals(0, operatorStrategyResult.getLimitViolationsResult().getLimitViolations().size());
        }
    }

    @Test
    void testMetrixApparentPower() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = MetrixTutorialSixBusesSecurityAnalysisFactory.createWithApparentPowerLimits();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        parameters.setHvdcAcEmulation(false);
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        List<Contingency> contingencies = List.of(new Contingency("branch_S_SO_1", new BranchContingency("S_SO_1")));

        List<StateMonitor> monitors = createNetworkMonitors(network);

        List<Action> actions = List.of(new SwitchAction("openSwitch", "SS1_SS1_DJ_OMN", true),
                                       new TerminalsConnectionAction("openLineSSO2", "S_SO_2", true),
                                       new PhaseTapChangerTapPositionAction("pstChangeTap", "NE_NO_1", false, 8));
        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategy1", ContingencyContext.specificContingency("branch_S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("openSwitch")),
            new OperatorStrategy("strategy2", ContingencyContext.specificContingency("branch_S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("openLineSSO2")),
            new OperatorStrategy("strategy3", ContingencyContext.specificContingency("branch_S_SO_1"),
                new AllViolationCondition(List.of("S_SO_2")), List.of("pstChangeTap")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(0, preContingencyResult.getLimitViolationsResult().getLimitViolations().size());

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "branch_S_SO_1");
        assertEquals(2, postContingencyResult.getLimitViolationsResult().getLimitViolations().size());

        for (LimitViolation limitViolation : postContingencyResult.getLimitViolationsResult().getLimitViolations()) {
            assertEquals("S_SO_2", limitViolation.getSubjectId());
            assertEquals(LimitViolationType.APPARENT_POWER, limitViolation.getLimitType());
        }

        for (String operatorStrategyString : List.of("strategy1", "strategy2", "strategy3")) {
            OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, operatorStrategyString);
            assertEquals(0, operatorStrategyResult.getLimitViolationsResult().getLimitViolations().size());
        }
    }

    @Test
    void testBranchOpenAtOneSideRecovery() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);
        var network = ConnectedComponentNetworkFactory.createTwoCcLinkedBySwitches();
        network.getLine("l46").getTerminal1().disconnect();
        network.getSwitch("s25").setOpen(true);
        network.getSwitch("s34").setOpen(true);
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l12")));
        List<Action> actions = List.of(new SwitchAction("closeSwitch", "s25", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("line"),
            new TrueCondition(), List.of("closeSwitch")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setDistributedSlack(false);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(-2.998, getOperatorStrategyResult(result, "strategy").getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-2.990, getOperatorStrategyResult(result, "strategy").getNetworkResult().getBranchResult("l45").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void testCheckValidityActions(int threadCount) {
        Network network = MetrixTutorialSixBusesFactory.create();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenSecurityAnalysisParameters securityAnalysisParametersExt = new OpenSecurityAnalysisParameters()
                .setThreadCount(threadCount);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, securityAnalysisParametersExt);

        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));

        List<Action> actions = List.of(new SwitchAction("openSwitch", "switch", true));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("S_SO_1"),
            new AllViolationCondition(List.of("S_SO_2")), List.of("openSwitch")));
        CompletionException exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP));
        assertEquals("Switch 'switch' not found in the network", exception.getCause().getMessage());

        List<Action> actions2 = List.of(new TerminalsConnectionAction("openLine", "line", true));
        List<OperatorStrategy> operatorStrategies2 = List.of(new OperatorStrategy("strategy2", ContingencyContext.specificContingency("S_SO_1"),
            new AllViolationCondition(List.of("S_SO_2")), List.of("openLine")));
        exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies2, actions2, ReportNode.NO_OP));
        assertEquals("Branch or three windings transformer 'line' not found in the network", exception.getCause().getMessage());

        List<Action> actions3 = List.of(new PhaseTapChangerTapPositionAction("pst", "pst1", false, 1));
        List<OperatorStrategy> operatorStrategies3 = List.of(new OperatorStrategy("strategy3", ContingencyContext.specificContingency("S_SO_1"),
            new TrueCondition(), List.of("pst")));
        exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies3, actions3, ReportNode.NO_OP));
        assertEquals("Transformer 'pst1' not found in the network", exception.getCause().getMessage());

        List<Action> actions4 = List.of(new PhaseTapChangerTapPositionAction("pst", "pst2", false, 1, ThreeSides.ONE));
        List<OperatorStrategy> operatorStrategies4 = List.of(new OperatorStrategy("strategy4", ContingencyContext.specificContingency("S_SO_1"),
            new TrueCondition(), List.of("pst")));
        exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies4, actions4, ReportNode.NO_OP));
        assertEquals("Transformer 'pst2' not found in the network", exception.getCause().getMessage());

        List<Action> actions5 = Collections.emptyList();
        List<OperatorStrategy> operatorStrategies5 = List.of(new OperatorStrategy("strategy5", ContingencyContext.specificContingency("S_SO_1"),
            new TrueCondition(), List.of("x")));
        exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies5, actions5, ReportNode.NO_OP));
        assertEquals("Operator strategy 'strategy5' is associated to action 'x' but this action is not present in the list", exception.getCause().getMessage());

        List<Action> actions6 = List.of(new SwitchAction("openSwitch", "NOD1_NOD1  NE1  1_SC5_0", true));
        List<OperatorStrategy> operatorStrategies6 = List.of(new OperatorStrategy("strategy6", ContingencyContext.specificContingency("y"),
            new TrueCondition(), List.of("openSwitch")));
        exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies6, actions6, ReportNode.NO_OP));
        assertEquals("Operator strategy 'strategy6' is associated to contingency 'y' but this contingency is not present in the list", exception.getCause().getMessage());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcSecurityAnalysisWithOperatorStrategy(boolean dcFastMode) {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = NodeBreakerNetworkFactory.create3Bars();
        network.getSwitch("C1").setOpen(true);
        network.getSwitch("C2").setOpen(true);
        network.getLineStream().forEach(line -> {
            if (line.getCurrentLimits1().isPresent()) {
                line.getCurrentLimits1().orElseThrow().setPermanentLimit(310);
            }
            if (line.getCurrentLimits2().isPresent()) {
                line.getCurrentLimits2().orElseThrow().setPermanentLimit(310);
            }
        });

        List<Contingency> contingencies = Stream.of("L1", "L3", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new SwitchAction("action1", "C1", false),
                new SwitchAction("action3", "C2", false));

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("L1"),
                new TrueCondition(), List.of("action1")),
                new OperatorStrategy("strategyL3", ContingencyContext.specificContingency("L3"), new TrueCondition(), List.of("action3")),
                new OperatorStrategy("strategyL2", ContingencyContext.specificContingency("L2"), new TrueCondition(), List.of("action1", "action3")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        parameters.setDc(true);
        setSlackBusId(parameters, "VL2_0");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(400.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(200.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);

        //L1 Contingency then close C1
        assertEquals(0.0, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(200.0, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(400.0, getOperatorStrategyResult(result, "strategyL1").getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(200.0, getOperatorStrategyResult(result, "strategyL1").getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);

        //L3 Contingency then close C2
        assertEquals(0.0, getPostContingencyResult(result, "L3").getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(400.0, getPostContingencyResult(result, "L3").getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(200.0, getOperatorStrategyResult(result, "strategyL3").getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(400.0, getOperatorStrategyResult(result, "strategyL3").getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);

        //L2 Contingency then close C1 and C2
        assertEquals(400.0, getPostContingencyResult(result, "L2").getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(200.0, getPostContingencyResult(result, "L2").getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(300.0, getOperatorStrategyResult(result, "strategyL2").getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(300.0, getOperatorStrategyResult(result, "strategyL2").getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testSaDcLineDisconnectionAction(boolean dcFastMode) {
        Network network = FourBusNetworkFactory.create();
        List<Contingency> contingencies = Stream.of("l14")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new TerminalsConnectionAction("openLine", "l13", true));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("l14"), new TrueCondition(), List.of("openLine")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        parameters.setDc(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        OperatorStrategyResult resultStratL1 = getOperatorStrategyResult(result, "strategyL1");
        BranchResult brl12 = resultStratL1.getNetworkResult().getBranchResult("l12");
        BranchResult brl23 = resultStratL1.getNetworkResult().getBranchResult("l23");
        BranchResult brl34 = resultStratL1.getNetworkResult().getBranchResult("l34");

        assertEquals(2.0, brl12.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(3.0, brl23.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.0, brl34.getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaAcLineDisconnectionAction() {
        Network network = FourBusNetworkFactory.create();
        List<Contingency> contingencies = Stream.of("l14")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new TerminalsConnectionAction("openLine", "l13", true));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("l14"), new TrueCondition(), List.of("openLine")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        SecurityAnalysisParameters securityAnalysisParametersAc = new SecurityAnalysisParameters();
        securityAnalysisParametersAc.setLoadFlowParameters(parameters);
        SecurityAnalysisResult resultAc = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParametersAc,
                operatorStrategies, actions, ReportNode.NO_OP);

        OperatorStrategyResult resultStratL1Ac = getOperatorStrategyResult(resultAc, "strategyL1");
        BranchResult brl12Ac = resultStratL1Ac.getNetworkResult().getBranchResult("l12");
        BranchResult brl23Ac = resultStratL1Ac.getNetworkResult().getBranchResult("l23");
        BranchResult brl34Ac = resultStratL1Ac.getNetworkResult().getBranchResult("l34");

        assertEquals(2.0, brl12Ac.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(3.0, brl23Ac.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.0, brl34Ac.getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testSaDcPhaseTapChangerTapPositionAction(boolean dcFastMode) {
        Network network = MetrixTutorialSixBusesFactory.create();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<Action> actions = List.of(new PhaseTapChangerTapPositionAction("pstAbsChange", "NE_NO_1", false, 1),
                new PhaseTapChangerTapPositionAction("pstRelChange", "NE_NO_1", true, -1));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyTapAbsChange", ContingencyContext.specificContingency("S_SO_1"),
                new TrueCondition(), List.of("pstAbsChange")),
                new OperatorStrategy("strategyTapRelChange", ContingencyContext.specificContingency("S_SO_1"), new TrueCondition(), List.of("pstRelChange")));

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        parameters.setDc(true);
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        assertNotNull(result);

        OperatorStrategyResult resultAbs = getOperatorStrategyResult(result, "strategyTapAbsChange");
        BranchResult brAbs = resultAbs.getNetworkResult().getBranchResult("S_SO_2");
        OperatorStrategyResult resultRel = getOperatorStrategyResult(result, "strategyTapRelChange");
        BranchResult brRel = resultRel.getNetworkResult().getBranchResult("S_SO_2");

        // Apply contingency by hand
        network.getLine("S_SO_1").getTerminal1().disconnect();
        network.getLine("S_SO_1").getTerminal2().disconnect();
        // Apply remedial action
        int originalTapPosition = network.getTwoWindingsTransformer("NE_NO_1").getPhaseTapChanger().getTapPosition();
        network.getTwoWindingsTransformer("NE_NO_1").getPhaseTapChanger().setTapPosition(1);
        loadFlowRunner.run(network, parameters);
        // Compare results
        assertEquals(network.getLine("S_SO_2").getTerminal1().getP(), brAbs.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getBranch("S_SO_2").getTerminal2().getP(), brAbs.getP2(), LoadFlowAssert.DELTA_POWER);

        // Check the second operator strategy: relative change
        network.getTwoWindingsTransformer("NE_NO_1").getPhaseTapChanger().setTapPosition(originalTapPosition - 1);
        loadFlowRunner.run(network, parameters);
        // Compare results
        assertEquals(network.getLine("S_SO_2").getTerminal1().getP(), brRel.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getBranch("S_SO_2").getTerminal2().getP(), brRel.getP2(), LoadFlowAssert.DELTA_POWER);
    }

    private void testLoadAction(boolean dc) {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();
        network.getLine("l24").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(150).add();
        double initialL4 = network.getLoad("l4").getP0();

        List<Contingency> contingencies = Stream.of("l2")
                .map(id -> new Contingency(id, new LoadContingency(id)))
                .toList();

        List<Action> actions = List.of(new LoadActionBuilder().withId("action1").withLoadId("l4").withRelativeValue(false).withActivePowerValue(90).build(),
                new LoadActionBuilder().withId("action2").withLoadId("l1").withRelativeValue(true).withActivePowerValue(50).build(),
                new LoadActionBuilder().withId("action3").withLoadId("l2").withRelativeValue(true).withActivePowerValue(10).build());

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("l2"),
                new AnyViolationCondition(), List.of("action1", "action2")),
                new OperatorStrategy("strategy2", ContingencyContext.specificContingency("l2"), new AnyViolationCondition(), List.of("action3")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDc(dc);
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        network.getLoad("l2").getTerminal().disconnect();
        loadFlowRunner.run(network, parameters);

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "l2");
        assertEquals(network.getLine("l24").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        network.getLoadStream().filter(load -> !load.getId().equals("l2")).forEach(load -> load.setP0(load.getTerminal().getP()));
        network.getLoad("l2").setP0(0);
        double postContingencyL1 = network.getLoad("l1").getP0();
        double postContingencyL2 = network.getLoad("l2").getP0();
        double postContingencyL4 = network.getLoad("l4").getP0();

        network.getLoad("l4").setP0(90 + postContingencyL4 - initialL4);
        network.getLoad("l1").setP0(postContingencyL1 + 50);
        loadFlowRunner.run(network, parameters);
        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy1");
        assertEquals(network.getLine("l24").getTerminal1().getP(), operatorStrategyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), operatorStrategyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), operatorStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        network.getLoad("l1").setP0(postContingencyL1);
        network.getLoad("l2").setP0(postContingencyL2); // because in contingency
        network.getLoad("l4").setP0(postContingencyL4);
        loadFlowRunner.run(network, parameters);
        OperatorStrategyResult operatorStrategyResult2 = getOperatorStrategyResult(result, "strategy2");
        assertEquals(network.getLine("l24").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testLoadAction() {
        testLoadAction(true);
        testLoadAction(false);
    }

    @Test
    void testLoadActionOnFictitiousLoad() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();
        network.getLoad("l1").setFictitious(true); // single load on bus
        network.getLoad("l4").setLoadType(LoadType.FICTITIOUS); // one load amongst many on the bus

        List<Contingency> contingencies = Stream.of("l2")
                .map(id -> new Contingency(id, new LoadContingency(id)))
                .toList();

        List<Action> actions = List.of(
                new LoadActionBuilder().withId("action1").withLoadId("l4").withRelativeValue(false).withActivePowerValue(90).build(),
                new LoadActionBuilder().withId("action2").withLoadId("l1").withRelativeValue(true).withActivePowerValue(50).build());

        List<OperatorStrategy> operatorStrategies = List.of(
                new OperatorStrategy("strategy1", ContingencyContext.specificContingency("l2"), new TrueCondition(), List.of("action1")),
                new OperatorStrategy("strategy2", ContingencyContext.specificContingency("l2"), new TrueCondition(), List.of("action2")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        network.getLoad("l2").getTerminal().disconnect();
        network.getLoad("l1").setP0(30);
        network.getLoad("l4").setP0(90); // action 1
        loadFlowRunner.run(network, parameters);
        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy1");
        assertEquals(network.getLine("l24").getTerminal1().getP(), operatorStrategyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), operatorStrategyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), operatorStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        network.getLoad("l2").getTerminal().disconnect();
        network.getLoad("l1").setP0(30 + 50); // action 2
        network.getLoad("l4").setP0(140);
        loadFlowRunner.run(network, parameters);
        OperatorStrategyResult operatorStrategyResult2 = getOperatorStrategyResult(result, "strategy2");
        assertEquals(network.getLine("l24").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testActionWithGeneratorPostContingencySlackDistrib() {

        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = FourBusNetworkFactory.create();

        // two contingencies but with the same definition, tripping g1 (2 MW lost).
        // -> g2 and g4 will move in post contingency state due to slack distribution
        // g2 and g4 participate in slack distribution as follows: 66.6% for g2 and 33.3% for g4
        List<Contingency> contingencies = List.of(
                new Contingency("ctg1", new GeneratorContingency("g1")),
                new Contingency("ctg2", new GeneratorContingency("g1")) // only differ by contingency ID
        );
        // an action on g2 covering 1.0 MW (50%) of the 2 MW which were lost by the contingency,
        // therefore slack distribution will happen again in OperatorStrategy state, on both g2 and g4
        List<Action> actions = List.of(
                new GeneratorActionBuilder().withId("g2action")
                        .withGeneratorId("g2")
                        .withActivePowerRelativeValue(false)
                        .withActivePowerValue(3.0)
                        .build()
        );

        // two contingencies and three operator strategies, but all identical
        List<OperatorStrategy> operatorStrategies = List.of(
                new OperatorStrategy("ctg1", ContingencyContext.specificContingency("ctg1"), new TrueCondition(), List.of("g2action")),
                new OperatorStrategy("ctg2 - A", ContingencyContext.specificContingency("ctg2"), new TrueCondition(), List.of("g2action")),
                new OperatorStrategy("ctg2 - B", ContingencyContext.specificContingency("ctg2"), new TrueCondition(), List.of("g2action"))
        );

        LoadFlowParameters parameters = new LoadFlowParameters()
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX)
                .setDistributedSlack(true);
        OpenLoadFlowParameters.create(parameters)
            .setNewtonRaphsonStoppingCriteriaType(NewtonRaphsonStoppingCriteriaType.PER_EQUATION_TYPE_CRITERIA)
            .setMaxActivePowerMismatch(1e-3)
            .setSlackBusPMaxMismatch(1e-3);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
            .setLoadFlowParameters(parameters);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        // all contingencies - operator strategies are identical and must have the same result
        List.of(getOperatorStrategyResult(result, "ctg1"),
                getOperatorStrategyResult(result, "ctg2 - A"),
                getOperatorStrategyResult(result, "ctg2 - B"))
                .forEach(osr -> {
                    assertEquals(-0.6120, osr.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
                    assertEquals(+1.0000, osr.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
                    assertEquals(-0.3881, osr.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
                    assertEquals(+1.6102, osr.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
                    assertEquals(-1.3897, osr.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
                });
    }

    private void testGeneratorAction(boolean dc, LoadFlowParameters.BalanceType balanceType, double deltaG1, double deltaG2,
                                     double targetPG4) {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = FourBusNetworkFactory.create();
        network.getLoad("d2").setP0(2.3); // to unbalance the network.

        final String lineInContingencyId = "l13";
        List<Contingency> contingencies = Stream.of(lineInContingencyId)
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        final String g1 = "g1";
        final String g2 = "g2";
        final String g4 = "g4";
        List<Action> actions = List.of(new GeneratorActionBuilder().withId("genAction_" + g1).withGeneratorId(g1).withActivePowerRelativeValue(true).withActivePowerValue(deltaG1).build(),
                                       new GeneratorActionBuilder().withId("genAction_" + g2).withGeneratorId(g2).withActivePowerRelativeValue(true).withActivePowerValue(deltaG2).build(),
                                       new GeneratorActionBuilder().withId("genAction_" + g4).withGeneratorId(g4).withActivePowerRelativeValue(false).withActivePowerValue(targetPG4).build());

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyG1", ContingencyContext.specificContingency(lineInContingencyId),
                new TrueCondition(), List.of("genAction_" + g1)),
                                                            new OperatorStrategy("strategyG2", ContingencyContext.specificContingency(lineInContingencyId),
                                                                new TrueCondition(), List.of("genAction_" + g2)),
                                                            new OperatorStrategy("strategyG3", ContingencyContext.specificContingency(lineInContingencyId),
                                                                new TrueCondition(), List.of("genAction_" + g4)),
                                                            new OperatorStrategy("strategyG4", ContingencyContext.specificContingency(lineInContingencyId),
                                                                new TrueCondition(), List.of("genAction_" + g1, "genAction_" + g2, "genAction_" + g4)));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(true).setBalanceType(balanceType);
        parameters.setDc(dc);
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setNewtonRaphsonStoppingCriteriaType(NewtonRaphsonStoppingCriteriaType.PER_EQUATION_TYPE_CRITERIA);
        openLoadFlowParameters.setMaxActivePowerMismatch(1e-3);
        openLoadFlowParameters.setSlackBusPMaxMismatch(1e-3);
        parameters.addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        // verify security analysis result through load flows step by step
        // apply contingency
        network.getLine(lineInContingencyId).getTerminal1().disconnect();
        network.getLine(lineInContingencyId).getTerminal2().disconnect();
        loadFlowRunner.run(network, parameters);
        assertEquals(network.getLine("l12").getTerminal1().getP(), getPostContingencyResult(result, lineInContingencyId).getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), getPostContingencyResult(result, lineInContingencyId).getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), getPostContingencyResult(result, lineInContingencyId).getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), getPostContingencyResult(result, lineInContingencyId).getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        network.getGeneratorStream().forEach(gen -> gen.setTargetP(-gen.getTerminal().getP()));
        double g1PostContingencyTargetP = network.getGenerator(g1).getTargetP();
        double g2PostContingencyTargetP = network.getGenerator(g2).getTargetP();

        // apply remedial action
        network.getGenerator(g1).setTargetP(g1PostContingencyTargetP + deltaG1);
        loadFlowRunner.run(network, parameters);
        assertEquals(network.getLine("l12").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG1").getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG1").getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG1").getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG1").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // reverse action and apply second remedial action
        network.getGenerator(g1).setTargetP(g1PostContingencyTargetP);
        network.getGenerator(g2).setTargetP(g2PostContingencyTargetP + deltaG2);
        loadFlowRunner.run(network, parameters);
        assertEquals(network.getLine("l12").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG2").getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG2").getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG2").getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG2").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // reverse action and apply third remedial action
        network.getGenerator(g2).setTargetP(g2PostContingencyTargetP);
        network.getGenerator(g4).setTargetP(targetPG4);
        loadFlowRunner.run(network, parameters);
        assertEquals(network.getLine("l12").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG3").getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG3").getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG3").getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG3").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // reverse action and apply fourth remedial action
        network.getGenerator(g2).setTargetP(g2PostContingencyTargetP + deltaG2);
        network.getGenerator(g1).setTargetP(g1PostContingencyTargetP + deltaG1);
        loadFlowRunner.run(network, parameters);
        assertEquals(network.getLine("l12").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG4").getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG4").getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG4").getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), getOperatorStrategyResult(result, "strategyG4").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

    }

    @Test
    void testGeneratorAction() {
        testGeneratorAction(false, LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD, 2.0, -1.5, 2);
        testGeneratorAction(false, LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD, 1.0, -1.0, 4);
        testGeneratorAction(false, LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX, 1.77, -1.0, 0.0);
        testGeneratorAction(false, LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX, 1.0, -1.0, 2.0);
        testGeneratorAction(true, LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD, 2.0, -1.5, 0);
        testGeneratorAction(true, LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX, 1.0, -1.0, 2);
    }

    @Test
    void testActionOnGeneratorInContingency() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();
        network.getGenerator("g2").setLocalTargetV(400).getVoltageRegulation().setRegulating(true);

        List<Contingency> contingencies = Stream.of("g1")
                .map(id -> new Contingency(id, new GeneratorContingency(id)))
                .toList();

        List<Action> actions = List.of(new GeneratorActionBuilder().withId("action1").withGeneratorId("g1").withActivePowerRelativeValue(true).withActivePowerValue(100).build(),
                                       new GeneratorActionBuilder().withId("action2").withGeneratorId("g2").withActivePowerRelativeValue(false).withActivePowerValue(300).build());

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("g1"), new TrueCondition(), List.of("action1")),
                                                            new OperatorStrategy("strategy2", ContingencyContext.specificContingency("g1"), new TrueCondition(), List.of("action2")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "g1");
        assertEquals(147.059, postContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-26.471, postContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-44.118, postContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy1");
        assertEquals(147.059, operatorStrategyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-26.471, operatorStrategyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-44.118, operatorStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        OperatorStrategyResult operatorStrategyResult2 = getOperatorStrategyResult(result, "strategy2");
        assertEquals(229.412, operatorStrategyResult2.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-35.294, operatorStrategyResult2.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-58.824, operatorStrategyResult2.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testNotFoundHvdcAction() {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        List<Contingency> contingencies = new ArrayList<>();
        contingencies.add(Contingency.generator("g5"));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Action> actions = List.of(new HvdcActionBuilder().withId("action").withHvdcId("hvdc").withAcEmulationEnabled(false).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("g5"),
            new TrueCondition(), List.of("action")));
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        CompletionException e = assertThrows(CompletionException.class,
            () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP));
        assertEquals("Hvdc line 'hvdc' not found in the network", e.getCause().getMessage());
    }

    @Test
    void testHvdcAction() {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        network.getHvdcLine("hvdc34").newExtension(HvdcAngleDroopActivePowerControlAdder.class)
                .withDroop(180)
                .withP0(0.f)
                .withEnabled(true)
                .add();

        List<Contingency> contingencies = new ArrayList<>();
        contingencies.add(Contingency.generator("g5"));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        List<Action> actions = List.of(new HvdcActionBuilder().withId("action1").withHvdcId("hvdc34").withAcEmulationEnabled(false).build(),
                new LoadActionBuilder().withId("action2").withLoadId("d2").withRelativeValue(true).withActivePowerValue(-2).build());

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("g5"), new TrueCondition(), List.of("action1")),
                new OperatorStrategy("strategy2", ContingencyContext.specificContingency("g5"), new TrueCondition(), List.of("action2")));

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        parameters.addExtension(OpenLoadFlowParameters.class, new OpenLoadFlowParameters()
                .setSlackBusPMaxMismatch(0.01));
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);

        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());

        // compare with a loadflow.
        network.getGenerator("g5").getTerminal().disconnect();
        loadFlowRunner.run(network, parameters);
        network.getHvdcLine("hvdc34").setActivePowerSetpoint(Math.abs(Math.abs(network.getVscConverterStation("cs3").getTerminal().getP())));
        network.getHvdcLine("hvdc34").setConvertersMode(HvdcLine.ConvertersMode.SIDE_1_RECTIFIER_SIDE_2_INVERTER);
        parameters.setHvdcAcEmulation(false);
        loadFlowRunner.run(network, parameters);

        OperatorStrategyResult operatorStrategyResult1 = getOperatorStrategyResult(result, "strategy1");
        assertEquals(PostContingencyComputationStatus.CONVERGED, operatorStrategyResult1.getStatus());
        assertEquals(network.getLine("l13").getTerminal1().getP(), operatorStrategyResult1.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l12").getTerminal1().getP(), operatorStrategyResult1.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), operatorStrategyResult1.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);

        parameters.setHvdcAcEmulation(true);
        network.getLoad("d2").setP0(network.getLoad("d2").getP0() - 2);
        loadFlowRunner.run(network, parameters);

        OperatorStrategyResult operatorStrategyResult2 = getOperatorStrategyResult(result, "strategy2");
        assertEquals(PostContingencyComputationStatus.CONVERGED, operatorStrategyResult2.getStatus());
        assertEquals(network.getLine("l13").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l12").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), operatorStrategyResult2.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testWithTieLineContingency() {
        Network network = BoundaryFactory.createWithTwoTieLines();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new TieLineContingency("t12"))));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        List<Action> actions = List.of(new TerminalsConnectionAction("openTieLine", "t12bis", true)); // just for testing, not relevant
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("contingency"), new TrueCondition(), List.of("openTieLine")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(400.0, result.getOperatorStrategyResults().get(0).getNetworkResult().getBusResult("b3").getV(), DELTA_V);
        assertEquals(-0.0038, result.getOperatorStrategyResults().get(0).getNetworkResult().getBranchResult("l34").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testShuntIncrementalOuterLoop() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl2();
        List<Contingency> contingencies = List.of(new Contingency("contingency", new LoadContingency("l4")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        LoadFlowParameters loadFlowParameters = new LoadFlowParameters();
        loadFlowParameters.setShuntCompensatorVoltageControlOn(true);
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setShuntVoltageControlMode(OpenLoadFlowParameters.ShuntVoltageControlMode.INCREMENTAL_VOLTAGE_CONTROL);
        loadFlowParameters.addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(loadFlowParameters);
        List<Action> actions = List.of(new SwitchAction("closeSwitch", "S", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("contingency"), new TrueCondition(), List.of("closeSwitch")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(400.0, preContingencyResult.getNetworkResult().getBusResult("b5").getV(), 0.001);
        assertEquals(385.315, preContingencyResult.getNetworkResult().getBusResult("b4").getV(), 0.001);
        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy");
        assertEquals(400.0, operatorStrategyResult.getNetworkResult().getBusResult("b5").getV(), 0.001);
        assertEquals(400.0, operatorStrategyResult.getNetworkResult().getBusResult("b4").getV(), 0.001);
    }

    @Test
    void testPhaseTapChangerActionThreeWindingsTransformer() {
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        securityAnalysisProvider = new OpenSecurityAnalysisProvider(commonTestConfig.matrixFactory(), connectivityFactory);

        Network network = PhaseControlFactory.createNetworkWithT3wt();

        network.newLine().setId("L3").setConnectableBus1("B2").setBus1("B2").setConnectableBus2("B4").setBus2("B4").setR(2).setX(100).add();
        network.getThreeWindingsTransformer("PS1").getLeg2().getPhaseTapChanger()
                .setRegulationMode(PhaseTapChanger.RegulationMode.valueOf("ACTIVE_POWER_CONTROL"))
                .setTargetDeadband(0)
                .setRegulating(true)
                .setTapPosition(0);

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        parameters.setHvdcAcEmulation(false);
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        List<Contingency> contingencies = List.of(new Contingency("L1", new BranchContingency("L1")));
        List<Action> actions = List.of(new PhaseTapChangerTapPositionAction("pst", "PS1", false, 2, ThreeSides.TWO));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("L1"), new TrueCondition(), List.of("pst")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(80.00, result.getPreContingencyResult().getNetworkResult().getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(132.75, getPostContingencyResult(result, "L1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(68.2, getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);

        loadFlowRunner.run(network, parameters);
        assertEquals(80.00, network.getLine("L1").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getLine("L1").getTerminal1().disconnect();
        network.getLine("L1").getTerminal2().disconnect();
        loadFlowRunner.run(network, parameters);
        assertEquals(132.75, network.getLine("L2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        network.getThreeWindingsTransformer("PS1").getLeg2().getPhaseTapChanger().setTapPosition(2);
        loadFlowRunner.run(network, parameters);
        assertEquals(68.2, network.getLine("L2").getTerminal1().getI(), LoadFlowAssert.DELTA_I);

        //test for exceptions
        List<Action> actions1 = List.of(new PhaseTapChangerTapPositionAction("pst_leg_1", "PS1", false, 2, ThreeSides.ONE));
        List<OperatorStrategy> operatorStrategies1 = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("L1"),
                new TrueCondition(), List.of("pst_leg_1")));
        CompletionException exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies1, actions1, ReportNode.NO_OP));
        assertEquals("Tap position action: only one tap in branch PS1_leg_1", exception.getCause().getMessage());
    }

    @Test
    void testActionOnRetainedPtc() {
        Network network = PhaseControlFactory.createNetworkWithT2wt();
        network.newLine()
                .setId("L3")
                .setVoltageLevel1("VL1")
                .setBus1("B1")
                .setVoltageLevel2("VL2")
                .setBus2("B2")
                .setR(4.0)
                .setX(200.0)
                .add();

        List<Contingency> contingencies = List.of(new Contingency("CL3", new BranchContingency("L3")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Action> actions = List.of(new PhaseTapChangerTapPositionAction("Aps1", "PS1", false, 2));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("CL3"), new TrueCondition(), List.of("Aps1")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, new SecurityAnalysisParameters(),
                operatorStrategies, actions, ReportNode.NO_OP);

        network.getLine("L3").getTerminal1().disconnect();
        network.getLine("L3").getTerminal2().disconnect();
        network.getTwoWindingsTransformer("PS1").getPhaseTapChanger().setTapPosition(2);
        loadFlowRunner.run(network);

        assertEquals(network.getLine("L1").getTerminal1().getP(), getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("L1").getTerminal2().getP(), getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("L2").getTerminal1().getP(), getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("L2").getTerminal2().getP(), getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L2").getP2(), LoadFlowAssert.DELTA_POWER);

        // Test enabling regulation on the pst
        SecurityAnalysisParameters saParameters = new SecurityAnalysisParameters();
        network.getTwoWindingsTransformer("PS1").getPhaseTapChanger().setRegulationMode(PhaseTapChanger.RegulationMode.ACTIVE_POWER_CONTROL);
        network.getTwoWindingsTransformer("PS1").getPhaseTapChanger().setTargetDeadband(0.0);
        network.getTwoWindingsTransformer("PS1").getPhaseTapChanger().setRegulating(true);
        saParameters.getLoadFlowParameters().setPhaseShifterRegulationOn(true);
        runSecurityAnalysis(network, contingencies, monitors, saParameters, operatorStrategies, actions, ReportNode.NO_OP);
    }

    @Test
    void testActionOnRetainedT3wtPtc() {
        Network network = PhaseControlFactory.createNetworkWithT3wt();
        network.newLine()
                .setId("L3")
                .setVoltageLevel1("VL1")
                .setBus1("B1")
                .setVoltageLevel2("VL2")
                .setBus2("B2")
                .setR(4.0)
                .setX(200.0)
                .add();

        List<Contingency> contingencies = List.of(new Contingency("CL3", new BranchContingency("L3")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Action> actions = List.of(new PhaseTapChangerTapPositionAction("Aps1", "PS1", false, 2, ThreeSides.TWO));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("CL3"), new TrueCondition(), List.of("Aps1")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, new SecurityAnalysisParameters(),
                operatorStrategies, actions, ReportNode.NO_OP);

        network.getLine("L3").getTerminal1().disconnect();
        network.getLine("L3").getTerminal2().disconnect();
        network.getThreeWindingsTransformer("PS1").getLeg2().getPhaseTapChanger().setTapPosition(2);
        loadFlowRunner.run(network);

        assertEquals(network.getLine("L1").getTerminal1().getP(), getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("L1").getTerminal2().getP(), getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("L2").getTerminal1().getP(), getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("L2").getTerminal2().getP(), getOperatorStrategyResult(result, "strategy1").getNetworkResult().getBranchResult("L2").getP2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testActionOnRetainedRtc() {
        Network network = VoltageControlNetworkFactory.createNetworkWithT2wt();
        List<Contingency> contingencies = List.of(new Contingency("contingency", new LoadContingency("LOAD_2")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        List<Action> actions = List.of(new RatioTapChangerTapPositionAction("action", "T2wT", false, 2));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("contingency"), new TrueCondition(), List.of("action")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, new SecurityAnalysisParameters(),
                operatorStrategies, actions, ReportNode.NO_OP);

        network.getLoad("LOAD_2").getTerminal().disconnect();
        network.getTwoWindingsTransformer("T2wT").getRatioTapChanger().setTapPosition(2);
        loadFlowRunner.run(network);

        assertEquals(network.getBusBreakerView().getBus("BUS_2").getV(),
                getOperatorStrategyResult(result, "strategy").getNetworkResult().getBusResult("BUS_2").getV(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testShuntAction() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();
        network.getShuntCompensator("SHUNT2").setSectionCount(25);
        network.getShuntCompensator("SHUNT3").setSectionCount(25);

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();

        List<Contingency> contingencies = List.of(new Contingency("tr2", new TwoWindingsTransformerContingency("tr2")),
                new Contingency("tr3", new TwoWindingsTransformerContingency("tr3")));

        List<StateMonitor> monitors = createNetworkMonitors(network);

        List<Action> actions = List.of(new ShuntCompensatorPositionActionBuilder().withId("action").withShuntCompensatorId("SHUNT3").withSectionCount(50).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("tr2"), new TrueCondition(), List.of("action")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);
        assertFalse(result.getPostContingencyResults().isEmpty());
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "tr2");
        PostContingencyResult postContingencyResult2 = getPostContingencyResult(result, "tr3");
        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy");

        assertEquals(392.13, result.getPreContingencyResult().getNetworkResult().getBusResult("b4").getV(), DELTA_V);
        assertEquals(399.62, postContingencyResult.getNetworkResult().getBusResult("b4").getV(), DELTA_V);
        assertEquals(392.41, operatorStrategyResult.getNetworkResult().getBusResult("b4").getV(), DELTA_V);
        assertEquals(399.62, postContingencyResult2.getNetworkResult().getBusResult("b4").getV(), DELTA_V);

        // Test enabling regulation on the shunts
        securityAnalysisParameters.getLoadFlowParameters().setShuntCompensatorVoltageControlOn(true);
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(PostContingencyComputationStatus.CONVERGED, getOperatorStrategyResult(result2, "strategy").getStatus());
    }

    @Test
    void testWrongShuntAction() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        List<Contingency> contingencies = List.of(new Contingency("tr2", new TwoWindingsTransformerContingency("tr2")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        List<Action> actions = List.of(new ShuntCompensatorPositionActionBuilder().withId("action").withShuntCompensatorId("DUMMY").withSectionCount(50).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("tr2"), new TrueCondition(), List.of("action")));

        CompletionException exception = assertThrows(CompletionException.class,
            () -> runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP));
        assertEquals("Shunt compensator 'DUMMY' not found", exception.getCause().getMessage());

    }

    @Test
    void testVSCLossAcEmulation() {
        // contingency leads to the lost of one converter station.
        // contingency leads to zero active power transmission in the hvdc line.
        // but other converter station keeps its voltage control capability.
        // remedial action re-enables the ac emulation of the hvdc line.
        Network network = HvdcNetworkFactory.createHvdcLinkedByTwoLinesAndSwitch(HvdcConverterStation.HvdcType.VSC);
        List<Contingency> contingencies = List.of(new Contingency("contingency", new LineContingency("l12")));
        List<Action> actions = List.of(new SwitchAction("action", "s2", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy",
                ContingencyContext.specificContingency("contingency"),
                new TrueCondition(),
                List.of("action")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, new SecurityAnalysisParameters(),
                operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(193.799, result.getPreContingencyResult().getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0, getPostContingencyResult(result, "contingency").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(193.799, getOperatorStrategyResult(result, "strategy").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // The connectivity result should not report any lost generation active power because both ends of the HVDC belong to the same synchrnous network
        assertEquals(0, getPostContingencyResult(result, "contingency").getConnectivityResult().getDisconnectedGenerationActivePower());
        // However, the VSC station should be reported as disconnected
        assertTrue(getPostContingencyResult(result, "contingency").getConnectivityResult().getDisconnectedElements().contains("cs2"));

    }

    @Test
    void testVSCConnectivityWithSwitch() {
        // The goal is to test the AC connectivity when the LF parameter is in breaker mode
        // This is achieved by running an AS with a contingency on a switch

        Network network = HvdcNetworkFactory.createHvdcAndSwitch(HvdcConverterStation.HvdcType.VSC);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED);

        // Disconect l12 - the HVDC line should still transfer power in N
        network.getLine("l12").getTerminal1().disconnect();
        network.getLine("l12").getTerminal2().disconnect();

        runLoadFlow(network, parameters);

        assertEquals(-250, network.getBranch("l34").getTerminal1().getP(), LoadFlowAssert.DELTA_POWER);
        assertEquals(200.0, network.getHvdcConverterStation("cs3").getTerminal().getP(), LoadFlowAssert.DELTA_POWER);

        network.getSwitch("s3").setOpen(true);
        runLoadFlow(network, parameters);

        assertEquals(-200, network.getBranch("l34").getTerminal1().getP(), LoadFlowAssert.DELTA_POWER);
        assertEquals(200, network.getHvdcConverterStation("cs3").getTerminal().getP(), LoadFlowAssert.DELTA_POWER);

        // Now reconnect the switch and replay the scenario in SA
        network.getSwitch("s3").setOpen(false);

        List<StateMonitor> monitors = createNetworkMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("c_s3", new SwitchContingency("s3")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, new SecurityAnalysisParameters().setLoadFlowParameters(parameters),
                Collections.emptyList(), Collections.emptyList(), ReportNode.NO_OP);

        // HVDC is on in N
        assertEquals(-250, result.getPreContingencyResult().getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        // HVDC is still on - no flow to l7
        assertEquals(-200, getPostContingencyResult(result, "c_s3").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testHvdcDisconnectedThenConnectedByStrategy() {
        // Hvdc initially disconnected in iidm network
        // contingency leads to an action that reconnects the hvdc link
        // VSC only
        Network network = HvdcNetworkFactory.createHvdcLinkedByTwoLinesAndSwitch(HvdcConverterStation.HvdcType.VSC);

        // hvdc flow power from generator to load
        network.getHvdcLine("hvdc23").setConvertersMode(HvdcLine.ConvertersMode.SIDE_1_RECTIFIER_SIDE_2_INVERTER);
        network.getLine("l12").getTerminals().forEach(Terminal::disconnect);
        network.getLine("l14").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits()
                .setPermanentLimit(290)
                .add();
        network.newLine()
                .setId("l14Bis")
                .setBus1("b1")
                .setConnectableBus1("b1")
                .setBus2("b4")
                .setConnectableBus2("b4")
                .setR(0d)
                .setX(0.1d)
                .add();

        List<Contingency> contingencies = List.of(new Contingency("l14Bis", new BranchContingency("l14Bis")));
        List<Action> actions = List.of(new SwitchAction("action1", "s2", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyL1",
                ContingencyContext.specificContingency("l14Bis"),
                new AnyViolationCondition(),
                List.of("action1")));
        List<StateMonitor> monitors = createNetworkMonitors(network);

        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();
        OpenLoadFlowParameters.create(parameters.getLoadFlowParameters());
        parameters.getLoadFlowParameters().getExtension(OpenLoadFlowParameters.class).setSlackBusPMaxMismatch(0.001);

        // with AC emulation first
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, new SecurityAnalysisParameters(),
                operatorStrategies, actions, ReportNode.NO_OP);

        // No power expected since switch is open and L12 is open
        assertEquals(0.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("l34").getP1(), DELTA_POWER);
        assertTrue(result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().isEmpty());

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "l14Bis");
        assertEquals(300.0, postContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), DELTA_POWER);
        assertFalse(postContingencyResult.getLimitViolationsResult().getLimitViolations().isEmpty()); // "One violation expected for l34"

        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategyL1");
        assertEquals(198.158, operatorStrategyResult.getNetworkResult().getBranchResult("l12Bis").getP1(), DELTA_POWER);
        assertEquals(193.798, operatorStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), DELTA_POWER);
        assertEquals(106.202, operatorStrategyResult.getNetworkResult().getBranchResult("l14").getP1(), DELTA_POWER);

        // without AC emulation
        parameters = new SecurityAnalysisParameters();
        parameters.getLoadFlowParameters().setHvdcAcEmulation(false);
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, monitors, parameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        // No power expected since switch is open and L12 is open
        assertEquals(0.0, result2.getPreContingencyResult().getNetworkResult().getBranchResult("l34").getP1(), DELTA_POWER);
        assertTrue(result2.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().isEmpty());

        PostContingencyResult postContingencyResult2 = getPostContingencyResult(result2, "l14Bis");
        assertEquals(300.0, postContingencyResult2.getNetworkResult().getBranchResult("l14").getP1(), DELTA_POWER);
        assertFalse(postContingencyResult2.getLimitViolationsResult().getLimitViolations().isEmpty()); // "One violation expected for l34"

        OperatorStrategyResult operatorStrategyResult2 = getOperatorStrategyResult(result2, "strategyL1");
        assertEquals(200.0, operatorStrategyResult2.getNetworkResult().getBranchResult("l12Bis").getP1(), DELTA_POWER);
        assertEquals(195.60, operatorStrategyResult2.getNetworkResult().getBranchResult("l34").getP1(), DELTA_POWER);
        assertEquals(104.40, operatorStrategyResult2.getNetworkResult().getBranchResult("l14").getP1(), DELTA_POWER);
    }

    private static Generator addGeneratorAtLoadBus(Network network, double targetP, double targetV) {
        return network.getVoltageLevel("VLLOAD").newGenerator()
                .setId("GEN_LOAD")
                .setBus("NLOAD")
                .setConnectableBus("NLOAD")
                .setMinP(10)
                .setMaxP(200)
                .setTargetP(targetP)
                .setTargetV(targetV)
                .setTargetQ(30)
                .setVoltageRegulatorOn(true)
                .add();
    }

    @Test
    void testGeneratorActionStartingAGeneratorStartsItsVoltageControl() {
        // a generator which is not started when the network is loaded (zero target P) does not control voltage, but
        // it must if an action starts it: the operator strategy has to give the result of a load flow run on the
        // network on which the action is applied
        Network network = EurostagTutorialExample1Factory.create();
        addGeneratorAtLoadBus(network, 0, 155);
        LoadFlowParameters parameters = new LoadFlowParameters().setDistributedSlack(false);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters().setLoadFlowParameters(parameters);
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of(), Set.of("VLLOAD", "VLHV2"), Set.of()));
        Action startGenerator = new GeneratorActionBuilder()
                .withId("startGenerator")
                .withGeneratorId("GEN_LOAD")
                .withActivePowerRelativeValue(false)
                .withActivePowerValue(100)
                .build();
        OperatorStrategy strategy = new OperatorStrategy("strategy", ContingencyContext.none(), new TrueCondition(), List.of("startGenerator"));

        SecurityAnalysisResult result = runSecurityAnalysis(network, List.of(), monitors, securityAnalysisParameters,
                List.of(strategy), List.of(startGenerator), ReportNode.NO_OP);
        OperatorStrategyResult strategyResult = getOperatorStrategyResult(result, "strategy");
        assertEquals(PostContingencyComputationStatus.CONVERGED, strategyResult.getStatus());
        // in the base case the generator is not started: it does not hold the voltage
        assertNotEquals(155, result.getPreContingencyResult().getNetworkResult().getBusResult("NLOAD").getV(), 1);

        // reference: the same network with the generator started
        network.getGenerator("GEN_LOAD").setTargetP(100);
        SecurityAnalysisResult expected = runSecurityAnalysis(network, List.of(), monitors, securityAnalysisParameters,
                List.of(), List.of(), ReportNode.NO_OP);
        assertEquals(155, expected.getPreContingencyResult().getNetworkResult().getBusResult("NLOAD").getV(), 1e-3);
        assertEquals(155, strategyResult.getNetworkResult().getBusResult("NLOAD").getV(), 1e-3);
        assertEquals(expected.getPreContingencyResult().getNetworkResult().getBusResult("NHV2").getAngle(),
                strategyResult.getNetworkResult().getBusResult("NHV2").getAngle(), 1e-3);
        assertEquals(expected.getPreContingencyResult().getNetworkResult().getBusResult("NHV2").getV(),
                strategyResult.getNetworkResult().getBusResult("NHV2").getV(), 1e-3);
    }

    @Test
    void testStandByGeneratorDoesNotHideTransformerVoltageControl() {
        // a generator which is not started is kept in stand-by to be able to control voltage if it is started: this
        // must not hide the voltage control of a transformer on the same bus
        LoadFlowParameters parameters = new LoadFlowParameters().setDistributedSlack(false).setTransformerVoltageControlOn(true);

        Network reference = EurostagTutorialExample1Factory.create();
        addGeneratorAtLoadBus(reference, 0, 155).setVoltageRegulatorOn(false);
        reference.getTwoWindingsTransformer("NHV2_NLOAD").getRatioTapChanger().setRegulating(true).setTargetV(130).setTargetDeadband(0);
        assertTrue(loadFlowRunner.run(reference, parameters).isFullyConverged());

        Network network = EurostagTutorialExample1Factory.create();
        addGeneratorAtLoadBus(network, 0, 155);
        network.getTwoWindingsTransformer("NHV2_NLOAD").getRatioTapChanger().setRegulating(true).setTargetV(130).setTargetDeadband(0);
        assertTrue(loadFlowRunner.run(network, parameters).isFullyConverged());

        assertEquals(reference.getTwoWindingsTransformer("NHV2_NLOAD").getRatioTapChanger().getSolvedTapPosition(),
                network.getTwoWindingsTransformer("NHV2_NLOAD").getRatioTapChanger().getSolvedTapPosition());
        assertEquals(reference.getBusBreakerView().getBus("NLOAD").getV(), network.getBusBreakerView().getBus("NLOAD").getV(), 1e-6);
        // the transformer changed its tap to control the voltage
        assertNotEquals(network.getTwoWindingsTransformer("NHV2_NLOAD").getRatioTapChanger().getTapPosition(),
                network.getTwoWindingsTransformer("NHV2_NLOAD").getRatioTapChanger().getSolvedTapPosition());
    }

    @Test
    void testGeneratorActionStoppingAGeneratorStopsItsVoltageControl() {
        // a generator stopped by an action (target P set to zero) must not control voltage any more, as a generator
        // with a zero target P is not started when the network is loaded: the operator strategy has to give the
        // result of a load flow run on the network on which the action is applied
        Network network = EurostagTutorialExample1Factory.create();
        network.getVoltageLevel("VLLOAD").newGenerator()
                .setId("GEN_LOAD")
                .setBus("NLOAD")
                .setConnectableBus("NLOAD")
                .setMinP(10)
                .setMaxP(200)
                .setTargetP(100)
                .setTargetV(155)
                .setTargetQ(30)
                .setVoltageRegulatorOn(true)
                .add();
        LoadFlowParameters parameters = new LoadFlowParameters().setDistributedSlack(false);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters().setLoadFlowParameters(parameters);
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of(), Set.of("VLLOAD", "VLHV2"), Set.of()));
        Action stopGenerator = new GeneratorActionBuilder()
                .withId("stopGenerator")
                .withGeneratorId("GEN_LOAD")
                .withActivePowerRelativeValue(false)
                .withActivePowerValue(0)
                .build();
        OperatorStrategy strategy = new OperatorStrategy("strategy", ContingencyContext.none(), new TrueCondition(), List.of("stopGenerator"));

        SecurityAnalysisResult result = runSecurityAnalysis(network, List.of(), monitors, securityAnalysisParameters,
                List.of(strategy), List.of(stopGenerator), ReportNode.NO_OP);
        OperatorStrategyResult strategyResult = getOperatorStrategyResult(result, "strategy");
        assertEquals(PostContingencyComputationStatus.CONVERGED, strategyResult.getStatus());
        // in the base case the generator holds the voltage
        assertEquals(155, result.getPreContingencyResult().getNetworkResult().getBusResult("NLOAD").getV(), 1e-3);

        // reference: the same network with the generator stopped
        network.getGenerator("GEN_LOAD").setTargetP(0);
        SecurityAnalysisResult expected = runSecurityAnalysis(network, List.of(), monitors, securityAnalysisParameters,
                List.of(), List.of(), ReportNode.NO_OP);
        double expectedV = expected.getPreContingencyResult().getNetworkResult().getBusResult("NLOAD").getV();
        assertNotEquals(155, expectedV, 1);
        assertEquals(expectedV, strategyResult.getNetworkResult().getBusResult("NLOAD").getV(), 1e-3);
        assertEquals(expected.getPreContingencyResult().getNetworkResult().getBusResult("NHV2").getAngle(),
                strategyResult.getNetworkResult().getBusResult("NHV2").getAngle(), 1e-3);
    }

    @Test
    void testPreContingencyOperatorStrategy() {
        // an operator strategy without contingency is simulated on the pre-contingency state
        Network network = EurostagTutorialExample1Factory.create();
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("NHV1_NHV2_2"), Set.of("VLHV1", "VLHV2", "VLLOAD"), Set.of()));
        List<Contingency> contingencies = List.of(Contingency.line("NHV1_NHV2_1"));
        Action openLine = new TerminalsConnectionAction("openLine", "NHV1_NHV2_1", true);
        OperatorStrategy preContingencyStrategy = new OperatorStrategy("preContingencyStrategy", ContingencyContext.none(), new TrueCondition(), List.of("openLine"));
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();

        SecurityAnalysisResult resultWithoutStrategy = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                List.of(), List.of(), ReportNode.NO_OP);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                List.of(preContingencyStrategy), List.of(openLine), ReportNode.NO_OP);

        // opening the line in the pre-contingency state gives the state after the contingency on this line
        OperatorStrategyResult strategyResult = getOperatorStrategyResult(result, "preContingencyStrategy");
        assertEquals(PostContingencyComputationStatus.CONVERGED, strategyResult.getStatus());
        PostContingencyResult postContingencyResult = getPostContingencyResult(resultWithoutStrategy, "NHV1_NHV2_1");
        assertFalse(strategyResult.getNetworkResult().getBusResults().isEmpty());
        assertEquals(postContingencyResult.getNetworkResult().getBusResults().size(), strategyResult.getNetworkResult().getBusResults().size());
        for (BusResult expected : postContingencyResult.getNetworkResult().getBusResults()) {
            BusResult actual = strategyResult.getNetworkResult().getBusResult(expected.getBusId());
            assertEquals(expected.getV(), actual.getV(), 1e-2);
            assertEquals(expected.getAngle(), actual.getAngle(), 1e-2);
        }
        assertEquals(postContingencyResult.getNetworkResult().getBranchResult("NHV1_NHV2_2").getP1(),
                strategyResult.getNetworkResult().getBranchResult("NHV1_NHV2_2").getP1(), 1e-1);
        // and the pre-contingency state is not the one of the base case
        assertNotEquals(result.getPreContingencyResult().getNetworkResult().getBranchResult("NHV1_NHV2_2").getP1(),
                strategyResult.getNetworkResult().getBranchResult("NHV1_NHV2_2").getP1(), 1);

        // the base case and the contingency are simulated as without the strategy
        assertEquals(resultWithoutStrategy.getPreContingencyResult().getNetworkResult().getBranchResult("NHV1_NHV2_2").getP1(),
                result.getPreContingencyResult().getNetworkResult().getBranchResult("NHV1_NHV2_2").getP1(), 1e-6);
        assertEquals(postContingencyResult.getNetworkResult().getBranchResult("NHV1_NHV2_2").getP1(),
                getPostContingencyResult(result, "NHV1_NHV2_1").getNetworkResult().getBranchResult("NHV1_NHV2_2").getP1(), 1e-2);
    }

    @Test
    void testHvdcActionOnADisabledHvdc() {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        network.getHvdcLine("hvdc34").newExtension(HvdcAngleDroopActivePowerControlAdder.class)
                .withDroop(180)
                .withP0(0.f)
                .withEnabled(true)
                .add();
        Contingency contingency = new Contingency("ctg", List.of(new BranchContingency("l45"), new BranchContingency("l46")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Action> actions = List.of(new HvdcActionBuilder().withId("acEmulationOff").withHvdcId("hvdc34").withAcEmulationEnabled(false).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("ctg"),
                new TrueCondition(), List.of("acEmulationOff")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, List.of(contingency), monitors, new SecurityAnalysisParameters(),
                operatorStrategies, actions, ReportNode.NO_OP);
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy");
        // No action is performed, check post-contingency and post-operator-strategy are the same
        assertEquals(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(PostContingencyComputationStatus.CONVERGED, operatorStrategyResult.getStatus());
        for (BranchResult branchResult : postContingencyResult.getNetworkResult().getBranchResults()) {
            assertEquals(branchResult.getP1(), operatorStrategyResult.getNetworkResult().getBranchResult(branchResult.getBranchId()).getP1(),
                    LoadFlowAssert.DELTA_POWER, branchResult.getBranchId());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testHvdcActionDoesNotDependOnThePreviousOperatorStrategy(boolean dc) {
        // the converter stations set point of an HvdcAction should be the flow evaluated at the post-contingency state
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        List<Contingency> contingencies = List.of(Contingency.generator("g5"));
        network.getHvdcLine("hvdc34").newExtension(HvdcAngleDroopActivePowerControlAdder.class)
                .withDroop(180)
                .withP0(0.f)
                .withEnabled(true)
                .add();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        Action hvdcAction = new HvdcActionBuilder()
                .withId("hvdcAction")
                .withHvdcId("hvdc34")
                .withAcEmulationEnabled(false)
                .build();
        Action generatorAction = new GeneratorActionBuilder()
                .withId("generatorAction")
                .withGeneratorId("g1")
                .withActivePowerRelativeValue(true)
                .withActivePowerValue(1)
                .build();
        List<Action> actions = List.of(hvdcAction, generatorAction);
        OperatorStrategy hvdcOpStrat = new OperatorStrategy("hvdcOpStrat", ContingencyContext.specificContingency("g5"), new TrueCondition(), List.of("hvdcAction"));
        OperatorStrategy generatorOpStrat = new OperatorStrategy("generatorOpStrat", ContingencyContext.specificContingency("g5"), new TrueCondition(), List.of("generatorAction"));
        LoadFlowParameters parameters = new LoadFlowParameters().setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD).setDc(dc);
        parameters.addExtension(OpenLoadFlowParameters.class, new OpenLoadFlowParameters().setSlackBusPMaxMismatch(0.01));
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters().setLoadFlowParameters(parameters);
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        // First security analysis with only one operator strategy (hvdcOpStrat)
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                List.of(hvdcOpStrat), actions, ReportNode.NO_OP);
        OperatorStrategyResult resultAlone = getOperatorStrategyResult(result, "hvdcOpStrat");

        // Another security analysis with two operator strategies (the second one is hvdcOpStrat)
        result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                List.of(generatorOpStrat, hvdcOpStrat), actions, ReportNode.NO_OP);
        OperatorStrategyResult resultAfterGenOpStrat = getOperatorStrategyResult(result, "hvdcOpStrat");

        assertEquals(PostContingencyComputationStatus.CONVERGED, resultAlone.getStatus());
        assertEquals(PostContingencyComputationStatus.CONVERGED, resultAfterGenOpStrat.getStatus());

        // Results should be the same
        for (BranchResult branchResult : resultAlone.getNetworkResult().getBranchResults()) {
            double p1Alone = branchResult.getP1();
            double p1AfterGenOpStrat = resultAfterGenOpStrat.getNetworkResult().getBranchResult(branchResult.getBranchId()).getP1();
            assertEquals(p1Alone, p1AfterGenOpStrat, 1e-9);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testVSCLossSetpoint(boolean withFictiveLoad) {
        // contingency leads to the lost of one converter station.
        // contingency leads to zero active power transmission in the hvdc line.
        // but other converter station keeps its voltage control capability.
        // remedial action re-enables the power transmission of the hvdc line.
        Network network = HvdcNetworkFactory.createHvdcLinkedByTwoLinesAndSwitch(HvdcConverterStation.HvdcType.VSC);
        if (withFictiveLoad) {
            network.getBusBreakerView().getBus("b2").getVoltageLevel()
                    .newLoad()
                    .setId("fictiveLoad")
                    .setP0(10)
                    .setQ0(0)
                    .setBus("b2")
                    .setConnectableBus("b2")
                    .setFictitious(true)
                    .add();
        }
        List<Contingency> contingencies = List.of(new Contingency("contingency", new LineContingency("l12")));
        List<Action> actions = List.of(new SwitchAction("action", "s2", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy",
                ContingencyContext.specificContingency("contingency"),
                new TrueCondition(),
                List.of("action")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setHvdcAcEmulation(false);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        assertEquals(-200.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-0.0, getPostContingencyResult(result, "contingency").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-200.0, getOperatorStrategyResult(result, "strategy").getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // The connectivity result should not report any lost generation active power because both ends of the HVDC belong to the same synchrnous network
        assertEquals(0, getPostContingencyResult(result, "contingency").getConnectivityResult().getDisconnectedGenerationActivePower());
        // However, the VSC station should be reported as disconnected
        assertTrue(getPostContingencyResult(result, "contingency").getConnectivityResult().getDisconnectedElements().contains("cs2"));

    }

    @Test
    void testVSCLossSetpointSeparated() {
        // HVDC links to separate components
        // Contingency leads to loss of HVDC that should be counted as a generation loss
        Network network = HvdcNetworkFactory.createHvdcLinkedByTwoLinesAndSwitch(HvdcConverterStation.HvdcType.VSC);

        // Disconnect the two sides of the HVDC and add a load on the main side
        network.getLine("l14").disconnect();
        network.getVoltageLevel("b2_vl").newLoad().setQ0(0).setP0(220).setId("l2").setBus("b2").add();

        List<Contingency> contingencies = List.of(new Contingency("contingency", new LineContingency("l12")));
        List<Action> actions = List.of(new SwitchAction("action", "s2", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy",
                ContingencyContext.specificContingency("contingency"),
                new TrueCondition(),
                List.of("action")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setHvdcAcEmulation(false);
        securityAnalysisParameters.getLoadFlowParameters().setComponentMode(LoadFlowParameters.ComponentMode.MAIN_SYNCHRONOUS);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        // The connectivity result should report the injection loss of the HVDC since the other side of the HVDC is in a different synchronous component
        assertEquals(195.6, getPostContingencyResult(result, "contingency").getConnectivityResult().getDisconnectedGenerationActivePower(), 0.1);
        // However, the VSC station should be reported as disconnected
        assertTrue(getPostContingencyResult(result, "contingency").getConnectivityResult().getDisconnectedElements().contains("cs2"));
        // No injection from g1
        assertEquals(0.0, getPostContingencyResult(result, "contingency").getNetworkResult().getBranchResult("l12Bis").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcTerminalsConnectionAction(boolean dcFastMode) {
        Network network = FourBusNetworkFactory.create();
        network.getLine("l23").getTerminal1().disconnect();
        network.getLine("l23").getTerminal2().disconnect();
        List<Contingency> contingencies = Stream.of("l14")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new TerminalsConnectionAction("closeLine", "l23", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("l14"), new TrueCondition(), List.of("closeLine")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(true);
        parameters.setDc(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        OperatorStrategyResult dcStrategyResult = getOperatorStrategyResult(result, "strategyL1");

        assertEquals(0.333, dcStrategyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.333, dcStrategyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.0, dcStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testAcTerminalsConnectionAction() {
        Network network = FourBusNetworkFactory.create();
        network.getLine("l23").getTerminal1().disconnect();
        network.getLine("l23").getTerminal2().disconnect();
        List<Contingency> contingencies = Stream.of("l14")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new TerminalsConnectionAction("closeLine", "l23", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("l14"), new TrueCondition(), List.of("closeLine")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisParameters securityAnalysisParametersAc = new SecurityAnalysisParameters();
        SecurityAnalysisResult resultAc = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParametersAc,
                operatorStrategies, actions, ReportNode.NO_OP);
        OperatorStrategyResult acStrategyResult = getOperatorStrategyResult(resultAc, "strategyL1");

        assertEquals(0.336, acStrategyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.332, acStrategyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.0, acStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testTerminalsConnectionAction2() {
        Network network = ZeroImpedanceNetworkFactory.createWithVoltageControl();
        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
                .setDistributedSlack(false)
                .setTransformerVoltageControlOn(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setLoadFlowParameters(loadFlowParameters);

        List<StateMonitor> monitors = createNetworkMonitors(network);

        List<Contingency> contingencies = List.of(new Contingency("contingency1", new BranchContingency("l01")));

        // l23 is connected indeed
        List<Action> actions = List.of(new TerminalsConnectionAction("close_l23", "l23", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1",
                ContingencyContext.specificContingency("contingency1"), new TrueCondition(), List.of("close_l23")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        // pre-contingency verification
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(1.000, preContingencyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // g0 is controlling voltage of b1
        assertEquals(1.000, preContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // g0 is controlling voltage of b3
    }

    @Test
    void testTerminalsConnectionActionWithTwoScs() {
        Network network = FourBusNetworkFactory.createWithTwoScs();
        network.getLine("l23").getTerminal1().disconnect();
        network.getLine("l23").getTerminal2().disconnect();
        List<Contingency> contingencies = Stream.of("l14")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        List<Action> actions = List.of(new TerminalsConnectionAction("closeLine", "l23", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyL1", ContingencyContext.specificContingency("l14"), new TrueCondition(), List.of("closeLine")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(true);
        parameters.setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        SecurityAnalysisResult resultAc = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);
        OperatorStrategyResult acStrategyResult = getOperatorStrategyResult(resultAc, "strategyL1");

        assertEquals(1.445, acStrategyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.445, acStrategyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.666, acStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
             dc,    fastDc, expectedPre, expectedPost, expectedOpStrat
             false, false,  21.246,      16.230,       11.220
             true,  false,  21.200,      16.200,       11.200
             true,  true,   21.200,      16.200,       11.200
            """
    )
    void testTerminalsConnectionActionWith3WindingsTransformer(boolean dc, boolean fastDc, double expectedPre, double expectedPost, double expectedOpStrat) {
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters
            .setDistributedSlack(true)
            .setDc(dc);
        OpenLoadFlowParameters.create(parameters)
                .setSlackBusPMaxMismatch(LoadFlowAssert.DELTA_POWER)
                .setNewtonRaphsonStoppingCriteriaType(NewtonRaphsonStoppingCriteriaType.PER_EQUATION_TYPE_CRITERIA)
                .setMaxActivePowerMismatch(LoadFlowAssert.DELTA_POWER)
                .setMaxReactivePowerMismatch(LoadFlowAssert.DELTA_POWER);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setLoadFlowParameters(parameters);
        OpenSecurityAnalysisParameters ext = new OpenSecurityAnalysisParameters()
                .setDcFastMode(fastDc);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, ext);
        Network network = VoltageControlNetworkFactory.createNetworkWithT3wt();

        List<Contingency> contingencies = List.of(Contingency.load("LOAD_4"));

        List<Action> actions = List.of(new TerminalsConnectionAction("disconnect3WT", "T3wT", true));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("Strategy3WT", ContingencyContext.specificContingency("LOAD_4"), new TrueCondition(), List.of("disconnect3WT")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
            operatorStrategies, actions, ReportNode.NO_OP);

        assertTrue(result.getOperatorStrategyResults().stream().findAny().isPresent());

        assertEquals(expectedPre, result.getPreContingencyResult().getNetworkResult().getBranchResult("LINE_12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(expectedPost, result.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("LINE_12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(expectedOpStrat, result.getOperatorStrategyResults().getFirst().getNetworkResult().getBranchResult("LINE_12").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testOperatorStrategyNoMoreBusVoltageControlled() throws IOException {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        // trip one of the two parallel lines
        List<Contingency> contingencies = List.of(new Contingency("NHV1_NHV2_2", new BranchContingency("NHV1_NHV2_2")));
        // opening this transformer will disconnect the only generator and there is no other voltage control
        List<Action> actions = List.of(new TerminalsConnectionAction("open NGEN_NHV1", "NGEN_NHV1", true));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1",
                ContingencyContext.specificContingency("NHV1_NHV2_2"), new TrueCondition(), List.of("open NGEN_NHV1")));

        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(PowsyblOpenLoadFlowReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("testSaReport")
                .build();
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), new SecurityAnalysisParameters(), operatorStrategies, actions, reportNode);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertSame(PostContingencyComputationStatus.SOLVER_FAILED, result.getOperatorStrategyResults().get(0).getStatus());

        assertReportEquals("/saReportOperatorStrategyNoVoltageControl.txt", reportNode);
    }

    @Test
    void testAreaInterchangeTargetAction() {

        Network network = MultiAreaNetworkFactory.createTwoAreasWithTwoXNodes();

        Area area1 = network.getArea("a1");
        Area area2 = network.getArea("a2");
        area1.setInterchangeTarget(-15.0);
        area2.setInterchangeTarget(15.0);

        Contingency lineContingency = new Contingency("l23_A1_1", new BranchContingency("l23_A1_1"));
        List<Contingency> contingencies = List.of(lineContingency);

        // Strategy 1
        AreaInterchangeTargetAction actionArea1 = new AreaInterchangeTargetActionBuilder()
            .withId("ActionArea1")
            .withAreaId("a1")
            .withTarget(-10.0)
            .build();

        AreaInterchangeTargetAction actionArea2 = new AreaInterchangeTargetActionBuilder()
            .withId("ActionArea2")
            .withAreaId("a2")
            .withTarget(10.0)
            .build();

        // Strategy 2
        GeneratorAction actionArea3 = new GeneratorActionBuilder()
            .withId("Action3")
            .withGeneratorId("g1")
            .withActivePowerValue(99.0)
            .withActivePowerRelativeValue(false)
            .build();

        List<Action> actions = List.of(actionArea1, actionArea2, actionArea3);
        List<OperatorStrategy> operatorStrategies = List.of(
            new OperatorStrategy("strategy1", ContingencyContext.specificContingency(lineContingency.getId()), new TrueCondition(), List.of(actionArea1.getId(), actionArea2.getId())),
            new OperatorStrategy("strategy2", ContingencyContext.specificContingency(lineContingency.getId()), new TrueCondition(), List.of(actionArea3.getId())));
        ReportNode reportNode = ReportNode.newRootReportNode()
            .withMessageTemplate("testSaReport")
            .build();

        double areaInterchangePMaxMismatch = 1e-3;

        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();
        OpenLoadFlowParameters.create(parameters.getLoadFlowParameters())
            .setAreaInterchangeControl(true)
            .setSlackBusPMaxMismatch(1e-3)
            .setAreaInterchangePMaxMismatch(areaInterchangePMaxMismatch);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, operatorStrategies, actions, reportNode);

        // Respect of targets in the base case (at 15.0)
        assertEquals(15.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("l23_A1").getP1(), areaInterchangePMaxMismatch);
        assertEquals(-15.0, result.getPreContingencyResult().getNetworkResult().getBranchResult("l23_A2").getP2(), areaInterchangePMaxMismatch);

        // Respect of targets in post contingency state (at 15.0)
        assertEquals(15.0, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("l23_A1").getP1(), areaInterchangePMaxMismatch);
        assertEquals(-15.0, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("l23_A2").getP2(), areaInterchangePMaxMismatch);

        // Respect of targets after remedial actions (now at 10.0)
        assertNotNull(result.getOperatorStrategyResults());
        // Strategy 1
        assertEquals(10.0, result.getOperatorStrategyResults().get(0).getNetworkResult().getBranchResult("l23_A1").getP1(), areaInterchangePMaxMismatch);
        assertEquals(-10.0, result.getOperatorStrategyResults().get(0).getNetworkResult().getBranchResult("l23_A2").getP2(), areaInterchangePMaxMismatch);

        // Strategy 2 (Retrieve post contingency targets)
        assertEquals(15.0, result.getOperatorStrategyResults().get(1).getNetworkResult().getBranchResult("l23_A1").getP1(), areaInterchangePMaxMismatch);
        assertEquals(-15.0, result.getOperatorStrategyResults().get(1).getNetworkResult().getBranchResult("l23_A2").getP2(), areaInterchangePMaxMismatch);
    }

    @ParameterizedTest(name = "DC = {0}, scope = {1}")
    @CsvSource({
        "false, CONTINGENCY_ONLY",
        "true,  CONTINGENCY_ONLY",
        "false, CONTINGENCY_AND_OPERATOR_STRATEGY",
        "true,  CONTINGENCY_AND_OPERATOR_STRATEGY",
    })
    void testContingencyParameters(boolean isDc, ContingencyLoadFlowParameters.Scope scope) {
        Network network = MultiAreaNetworkFactory.createTwoAreasWithTieLine();

        // create a contingency with ContingencyLoadFlowParameters extension
        Contingency contingency1 = new Contingency("load3", new LoadContingency("load3"));

        ContingencyLoadFlowParameters contingencyParameters1 = new ContingencyLoadFlowParameters()
                .setScope(scope)
                .setDistributedSlack(false)
                .setAreaInterchangeControl(true)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);

        contingency1.addExtension(ContingencyLoadFlowParameters.class, contingencyParameters1);
        Action action1 = new GeneratorActionBuilder().withId("action1").withGeneratorId("gen3").withActivePowerRelativeValue(false).withActivePowerValue(45).build();

        OperatorStrategy operatorStrategy1 = new OperatorStrategy("strategy1", ContingencyContext.specificContingency("load3"), new TrueCondition(), List.of("action1"));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        List<Contingency> contingencies = List.of(contingency1);
        List<Action> actions = List.of(action1);
        List<OperatorStrategy> operatorStrategies = List.of(operatorStrategy1);

        // run the security analysis
        LoadFlowParameters parameters = new LoadFlowParameters().setDc(isDc);
        parameters.setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        SecurityAnalysisResult resultAc = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        // Pre-contingency results
        PreContingencyResult preContingencyResult = resultAc.getPreContingencyResult();
        assertEquals(25, preContingencyResult.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(30, preContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // Post-contingency results: AIC on loads
        PostContingencyResult postContingencyResult = getPostContingencyResult(resultAc, "load3");
        assertEquals(50, postContingencyResult.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(75, postContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // Operator strategy results
        OperatorStrategyResult acStrategyResult = getOperatorStrategyResult(resultAc, "strategy1");
        if (scope == ContingencyLoadFlowParameters.Scope.CONTINGENCY_AND_OPERATOR_STRATEGY) {
            // AIC on loads
            assertEquals(50, acStrategyResult.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
            assertEquals(95, acStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        } else {
            // slack distribution on generators
            assertEquals(40, acStrategyResult.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
            assertEquals(75, acStrategyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        }
    }

    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
            isDc,  expectedPre, expectedPost, expectedOpStrat
            false, 21.203,      102.650,      -30.321
            true,  20.000,      102.500,      -30.000
        """)
    void testDistributedActivePower(boolean isDc, double expectedPre, double expectedPost, double expectedOpStrat) {
        Network network = DistributedSlackNetworkFactory.create();
        // with below load change network has initial imbalance (ignoring losses) of 20 MW (lack of generation)
        network.getLoad("l1").setP0(500.);
        // make network a bit resistive so we have different results in AC or DC
        network.getLineStream().forEach(l -> l.setR(0.6));
        // put all generators on voltage control so the network is solvable on g1 contingency
        network.getGeneratorStream().forEach(g -> g.setLocalTargetV(g.getTerminal().getVoltageLevel().getNominalV()).getVoltageRegulation().setRegulating(true));

        // note that g1 has targetP 100 MW but solves in N at ~102.5 MW because of slack distribution
        Contingency g1contingency = Contingency.generator("g1");

        // action to increase g2 by 30 MW in relative
        Action g2action = new GeneratorActionBuilder().withId("g2action")
                .withGeneratorId("g2")
                .withActivePowerRelativeValue(true).withActivePowerValue(30)
                .build();

        OperatorStrategy opStrat = new OperatorStrategy(
                "opStrat",
                ContingencyContext.specificContingency(g1contingency.getId()),
                new TrueCondition(),
                List.of(g2action.getId()));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        List<Contingency> contingencies = List.of(g1contingency);
        List<Action> actions = List.of(g2action);
        List<OperatorStrategy> operatorStrategies = List.of(opStrat);

        // run the security analysis
        LoadFlowParameters parameters = new LoadFlowParameters().setDc(isDc);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                operatorStrategies, actions, ReportNode.NO_OP);

        // pre-contingency
        assertEquals(expectedPre, result.getPreContingencyResult().getDistributedActivePower(), LoadFlowAssert.DELTA_POWER);

        // post-contingency
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, g1contingency.getId());
        assertEquals(expectedPost, postContingencyResult.getDistributedActivePower(), LoadFlowAssert.DELTA_POWER);

        // operator strategy
        OperatorStrategyResult strategyResult = getOperatorStrategyResult(result, opStrat.getId());
        assertEquals(expectedOpStrat, strategyResult.getFinalOperatorStrategyResult().getDistributedActivePower(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testKluIssueBecauseOfVectorization() {
        Network network = Network.read(new ResourceDataSource("3Nodes1LineOpen", new ResourceSet("/", "3Nodes1LineOpen.uct")));

        List<Contingency> contingencies = List.of(Contingency.line("FFR1AA1  FFR2AA1  1")); // fake contingency because already open

        // the operator strategy is to close FFR1AA1  FFR2AA1  1 and FFR2AA1  FFR3AA1  1
        OperatorStrategy reconnect = new OperatorStrategy("Close FR1 FR2 and FR2 FR3",
                ContingencyContext.all(),
                new TrueCondition(),
                List.of("Close FR2 FR3", "Close FR1 FR2"));
        List<OperatorStrategy> operatorStrategies = List.of(reconnect);
        List<Action> actions = List.of(new TerminalsConnectionAction("Close FR1 FR2", "FFR1AA1  FFR2AA1  1", false),
                                       new TerminalsConnectionAction("Close FR2 FR3", "FFR2AA1  FFR3AA1  1", false));

        // run the security analysis
        LoadFlowParameters parameters = new LoadFlowParameters().setDc(false);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        MatrixFactory matrixFactory = new SparseMatrixFactory();
        GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory = new EvenShiloachGraphDecrementalConnectivityFactory<>();
        OpenSecurityAnalysisProvider securityAnalysisProvider = new OpenSecurityAnalysisProvider(matrixFactory, connectivityFactory);
        SecurityAnalysisRunParameters runParameters = new SecurityAnalysisRunParameters()
                .setSecurityAnalysisParameters(securityAnalysisParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions);
        SecurityAnalysisResult result = securityAnalysisProvider.run(network,
                        network.getVariantManager().getWorkingVariantId(),
                n -> contingencies, runParameters)
                .join().getResult();
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getOperatorStrategyResults().getFirst().getStatus());
    }
}
