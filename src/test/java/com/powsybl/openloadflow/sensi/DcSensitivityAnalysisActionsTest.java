/**
 * Copyright (c) 2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sensi;

import com.powsybl.action.*;
import com.powsybl.contingency.BranchContingency;
import com.powsybl.contingency.Contingency;
import com.powsybl.contingency.ContingencyContext;
import com.powsybl.contingency.strategy.OperatorStrategy;
import com.powsybl.contingency.strategy.condition.TrueCondition;
import com.powsybl.iidm.network.Branch;
import com.powsybl.iidm.network.Identifiable;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VariantManagerConstants;
import com.powsybl.iidm.network.regulation.RegulationMode;
import com.powsybl.iidm.serde.test.MetrixTutorialSixBusesFactory;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.openloadflow.CommonTestConfig;
import com.powsybl.openloadflow.NetworkCache;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.network.ConnectedComponentNetworkFactory;
import com.powsybl.openloadflow.network.FourBusNetworkFactory;
import com.powsybl.openloadflow.network.NodeBreakerNetworkFactory;
import com.powsybl.openloadflow.util.LoadFlowAssert;
import com.powsybl.sensitivity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
class DcSensitivityAnalysisActionsTest extends AbstractSensitivityAnalysisTest {

    DcSensitivityAnalysisActionsTest(CommonTestConfig commonTestConfig) {
        super(commonTestConfig);
    }

    @Test
    void testUsingContingencies() {
        Network network = FourBusNetworkFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "b1_vl_0", true);
        sensiParameters.getLoadFlowParameters().setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);

        List<Contingency> contingencies = List.of(new Contingency("l23", List.of(new BranchContingency("l23"))),
                                                  new Contingency("l23+l14", List.of(new BranchContingency("l23"), new BranchContingency("l14"))));

        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")),
                network.getBranchStream().toList());

        List<OperatorStrategy> operatorStrategies = Collections.emptyList();
        List<Action> actions = Collections.emptyList();
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        var contSimpleState = SensitivityState.postContingency("l23");
        var contDoubleState = SensitivityState.postContingency("l23+l14");
        assertEquals(5, result.getPreContingencyValues().size());
        assertEquals(5, result.getValues(contSimpleState).size());
        assertEquals(5, result.getValues(contDoubleState).size());

        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contSimpleState));
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contDoubleState));

        // sensi N
        assertEquals(0.05d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.35d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.25d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.15d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.1d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow N
        assertEquals(0.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.5d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // sensi N-1
        assertEquals(0.1333d,
            result.getSensitivityValue(contSimpleState, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.6d,
            result.getSensitivityValue(contSimpleState, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0d,
            result.getSensitivityValue(contSimpleState, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.0666d,
            result.getSensitivityValue(contSimpleState, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.0666d,
            result.getSensitivityValue(contSimpleState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow N-1
        assertEquals(0.666d, result.getFunctionReferenceValue(contSimpleState, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1d, result.getFunctionReferenceValue(contSimpleState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contSimpleState, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
        assertEquals(-1.666d, result.getFunctionReferenceValue(contSimpleState, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(2.333d, result.getFunctionReferenceValue(contSimpleState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // sensi N-2
        assertEquals(0d,
            result.getSensitivityValue(contDoubleState, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.6d,
            result.getSensitivityValue(contDoubleState, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0d,
            result.getSensitivityValue(contDoubleState, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.2d,
            result.getSensitivityValue(contDoubleState, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.2d,
            result.getSensitivityValue(contDoubleState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow N-2
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contDoubleState, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
        assertEquals(-1d, result.getFunctionReferenceValue(contDoubleState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contDoubleState, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
        assertEquals(-1d, result.getFunctionReferenceValue(contDoubleState, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(3d, result.getFunctionReferenceValue(contDoubleState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testUsingContingencyAndOperatorStrategy() {
        Network network = FourBusNetworkFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "b1_vl_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        sensiParameters.getLoadFlowParameters().setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);

        List<Contingency> contingencies = List.of(new Contingency("l23", new BranchContingency("l23")));

        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")),
                network.getBranchStream().toList());

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("open l14",
                ContingencyContext.all(),
                new TrueCondition(), List.of("open l14")));
        List<Action> actions = List.of(new TerminalsConnectionAction("open l14", "l14", true));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        assertEquals(5, result.getPreContingencyValues().size());
        assertEquals(5, result.getValues(SensitivityState.postContingency("l23")).size());
        assertEquals(5, result.getValues(new SensitivityState("l23", "open l14")).size());

        var contSimpleState = SensitivityState.postContingency("l23");
        var contAndOpStratState = new SensitivityState("l23", "open l14");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contSimpleState));
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contAndOpStratState));

        // should give results equivalent to the previous test with a double contingency

        // sensi N
        assertEquals(0.05d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.35d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.25d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.15d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.1d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow N
        assertEquals(0.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.5d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // sensi N-1
        assertEquals(0.1333d,
            result.getSensitivityValue(contSimpleState, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.6d,
            result.getSensitivityValue(contSimpleState, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0d,
            result.getSensitivityValue(contSimpleState, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.0666d,
            result.getSensitivityValue(contSimpleState, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.0666d,
            result.getSensitivityValue(contSimpleState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow N-1
        assertEquals(0.666d, result.getFunctionReferenceValue(contSimpleState, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1d, result.getFunctionReferenceValue(contSimpleState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contSimpleState, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
        assertEquals(-1.666d, result.getFunctionReferenceValue(contSimpleState, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(2.333d, result.getFunctionReferenceValue(contSimpleState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // sensi curative
        assertEquals(0d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.6d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.2d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.2d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow curative
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contAndOpStratState, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
        assertEquals(-1d, result.getFunctionReferenceValue(contAndOpStratState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contAndOpStratState, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
        assertEquals(-1d, result.getFunctionReferenceValue(contAndOpStratState, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(3d, result.getFunctionReferenceValue(contAndOpStratState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
    }

    /**
     * A generator (or load, or pure phase-shift) action produces no Woodbury computed element, so it is absent from the
     * action-element map. When such an action is combined in an operator strategy with a branch action that breaks
     * connectivity, {@code ConnectivityBreakAnalysis.computeConnectivityAnalysisResult} used to look every strategy
     * action up in that map and dereference the resulting {@code null} list, throwing a {@link NullPointerException}.
     * The fix keeps only branch actions as connectivity-modifying candidates. Result checked against a plain DC sensi.
     */
    @Test
    void testConnectivityBreakingOperatorStrategyWithGeneratorAction() {
        Network network = NodeBreakerNetworkFactory.create();
        // add a radial load stub in VL2, in the base connected to BBS3 through the closed retained breaker STUB
        network.getVoltageLevel("VL2").getNodeBreakerView().newBreaker().setId("STUB").setNode1(0).setNode2(10).setRetained(true).add();
        network.getVoltageLevel("VL2").getNodeBreakerView().newInternalConnection().setNode1(10).setNode2(11).add();
        network.getVoltageLevel("VL2").newLoad().setId("LD_STUB").setNode(11).setP0(50).setQ0(0).add();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "VL1_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        String monitored = "L2";
        List<Contingency> contingencies = List.of(new Contingency("L1", new BranchContingency("L1")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("G")), network.getBranchStream().toList());
        // operator strategy combines a connectivity-breaking branch action (open STUB isolates the load stub) with a
        // generator action (which has no associated Woodbury element): this used to throw a NullPointerException
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("OS", ContingencyContext.all(),
                new TrueCondition(), List.of("openStub", "genG")));
        List<Action> actions = List.of(
                new SwitchAction("openStub", "STUB", true),
                new GeneratorActionBuilder().withId("genG").withGeneratorId("G").withActivePowerRelativeValue(false).withActivePowerValue(500).build());
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies).setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies).setActions(actions));

        SensitivityState osState = new SensitivityState("L1", "OS");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(osState));

        // reference: physically apply the contingency and both actions on a cloned variant, then a plain DC sensi
        String refVariant = "ref";
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, refVariant);
        network.getVariantManager().setWorkingVariant(refVariant);
        network.getLine("L1").getTerminal1().disconnect();
        network.getLine("L1").getTerminal2().disconnect();
        network.getSwitch("STUB").setOpen(true);
        network.getGenerator("G").setTargetP(500);
        SensitivityAnalysisResult refResult = sensiRunner.run(network, refVariant, factors,
                new SensitivityAnalysisRunParameters().setParameters(createParameters(true, "VL1_0", true)));
        network.getVariantManager().setWorkingVariant(VariantManagerConstants.INITIAL_VARIANT_ID);
        network.getVariantManager().removeVariant(refVariant);

        assertEquals(refResult.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, monitored, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1),
                result.getFunctionReferenceValue(osState, monitored, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        double refSensi = refResult.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "G", monitored,
                SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
        double osSensi = result.getSensitivityValue(osState, "G", monitored,
                SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
        assertEquals(refSensi, osSensi, LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
    }

    /**
     * Reproduces a singular-matrix failure of the permanent-contingency (reconnection) feature for SWITCHES.
     * <p>
     * A busbar {@code BBS_ISO} (carrying a generator) is connected to the rest of the network only through the normally
     * open retained breaker {@code SW}, so in the base case it forms a small isolated component. A remedial action closes
     * {@code SW}, so the switch becomes a reconnectable element and is added to the permanent contingencies: it is kept
     * enabled in the LfNetwork and injected as a Woodbury contingency element in every post-contingency state.
     * <p>
     * In the plain post-contingency state (no operator strategy) the busbar stays isolated, so {@code SW} is a
     * min-impedance element incident to an already-disabled bus and {@code WoodburyEngine.setAlphas} gets a singular
     * interaction matrix and the analysis throws — before any operator strategy is applied. The feature works for
     * reconnectable branches (finite impedance) but not switches; the fix excludes permanent-contingency elements that
     * isolate a still-disconnected bus.
     */
    @Test
    void testPermanentContingencyReconnectionWithSwitchIsSingular() {
        Network network = NodeBreakerNetworkFactory.create();
        // a busbar isolated in the base case, reconnectable only through the normally open retained breaker SW
        network.getVoltageLevel("VL1").getNodeBreakerView().newBusbarSection().setId("BBS_ISO").setNode(10).add();
        network.getVoltageLevel("VL1").getNodeBreakerView().newBreaker().setId("SW").setNode1(1).setNode2(10).setRetained(true).setOpen(true).add();
        network.getVoltageLevel("VL1").getNodeBreakerView().newInternalConnection().setNode1(10).setNode2(11).add();
        network.getVoltageLevel("VL1").newGenerator().setId("G_ISO").setNode(11)
                .setMinP(0.0).setMaxP(1000.0).setLocalTargetV(398).setTargetP(0.0).setLocalTargetQ(0.0)
                .newVoltageRegulation().withMode(RegulationMode.VOLTAGE).add()
                .add();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "VL1_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("G")), network.getBranchStream().toList());
        List<Contingency> contingencies = List.of(new Contingency("L1", new BranchContingency("L1")));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("OS", ContingencyContext.all(),
                new TrueCondition(), List.of("closeSw")));
        List<Action> actions = List.of(new SwitchAction("closeSw", "SW", false));

        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        // without the fix the analysis throws "Matrix is singular"; once fixed, both states must be computed
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(SensitivityState.postContingency("L1")));
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(new SensitivityState("L1", "OS")));
    }

    @Test
    void testPermanentContingencyRadialReconnectionIsSingular() {
        // b5 and b6 are dead-end buses connected to the grid only through l35 and l46, both open at both
        // ends in the base case. Two curative actions close them (open=false), so both branches are added
        // to topoConfig.getBranchIdsToClose() (Actions.addAllBranchesToClose): OLF force-closes them in the
        // LF network and records them as permanent contingencies, then re-opens them on the base network
        // with a Woodbury correction.
        Network network = FourBusNetworkFactory.createWithTwoRadialBusesReconnectableByOneBranchEach();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "b1_vl_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")),
                List.of(network.getBranch("l13"), network.getBranch("l23")));
        List<Contingency> contingencies = List.of(new Contingency("l12", new BranchContingency("l12")));
        List<Action> actions = List.of(new TerminalsConnectionAction("close l35", "l35", false),
                new TerminalsConnectionAction("close l46", "l46", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("reconnect dead-ends",
                ContingencyContext.all(), new TrueCondition(), List.of("close l35", "close l46")));

        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        // without the fix the analysis throws "Matrix is singular"; once fixed, both states must be computed
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(SensitivityState.postContingency("l12")));
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(new SensitivityState("l12", "reconnect dead-ends")));
    }

    @Test
    void testReconnectBranchInOtherConnectedComponent() {
        // permanentContingencyBranchIds (the reconnectable branches) is global to the whole network, while each
        // LfNetwork is a single connected component. A branch to close located in another connected component is not
        // present in the LfNetwork being analysed, so lfNetwork.getBranchById(id) is null. The fast DC connectivity
        // analysis must ignore such an id instead of throwing a NullPointerException.
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCC();
        // l56 belongs to the second connected component (b4, b5, b6); disconnect it so it becomes a branch to close
        network.getLine("l56").getTerminal1().disconnect();
        network.getLine("l56").getTerminal2().disconnect();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        // contingency and factors are in the first connected component (b1, b2, b3)
        List<Contingency> contingencies = List.of(new Contingency("l12", new BranchContingency("l12")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")),
                List.of(network.getBranch("l13"), network.getBranch("l23")));

        // the operator strategy reconnects l56, in the other connected component
        List<Action> actions = List.of(new TerminalsConnectionAction("reclose l56", "l56", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyReclose",
                ContingencyContext.all(), new TrueCondition(), List.of("reclose l56")));

        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(SensitivityState.postContingency("l12")));
    }

    /**
     * A generator (injection setpoint) action in an operator strategy under <em>distributed slack</em>: the slack induced
     * by the injection change must be distributed over the participating elements exactly as in a full DC load flow.
     * The Woodbury flow-state recomputation used to apply the injection delta directly on the target vector, after slack
     * distribution, giving a wrong operator-strategy flow. Verified against a plain DC sensi with the same parameters.
     */
    @Test
    void testGeneratorActionOperatorStrategyWithDistributedSlack() {
        Network network = MetrixTutorialSixBusesFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        sensiParameters.getLoadFlowParameters().setDistributedSlack(true)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P);

        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("SO_G1")), network.getBranchStream().toList());
        List<Action> actions = List.of(new GeneratorActionBuilder().withId("genAction").withGeneratorId("SO_G1")
                .withActivePowerRelativeValue(false).withActivePowerValue(300).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyGen",
                ContingencyContext.all(), new TrueCondition(), List.of("genAction")));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
        var opStratState = new SensitivityState("S_SO_1", "strategyGen");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(opStratState));

        // reference: apply the contingency and the generator setpoint to a cloned variant, then run a plain DC sensi
        String modifiedVariantId = "contingencyAndGen";
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, modifiedVariantId);
        network.getVariantManager().setWorkingVariant(modifiedVariantId);
        network.getLine("S_SO_1").getTerminal1().disconnect();
        network.getLine("S_SO_1").getTerminal2().disconnect();
        network.getGenerator("SO_G1").setTargetP(300);
        SensitivityAnalysisParameters refParams = createParameters(true);
        refParams.getLoadFlowParameters().setDistributedSlack(true).setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P);
        SensitivityAnalysisResult refResult = sensiRunner.run(network, modifiedVariantId, factors,
                new SensitivityAnalysisRunParameters().setParameters(refParams));
        network.getVariantManager().setWorkingVariant(VariantManagerConstants.INITIAL_VARIANT_ID);
        network.getVariantManager().removeVariant(modifiedVariantId);

        // operator-strategy flows must match the physically-applied reference (before the fix the slack was misdistributed)
        boolean anyActionEffect = false;
        for (String branchId : network.getBranchStream().map(Identifiable::getId).toList()) {
            double refFlow = refResult.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            double opStratFlow = result.getFunctionReferenceValue(opStratState, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            double noOsFlow = result.getFunctionReferenceValue(SensitivityState.postContingency("S_SO_1"), branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            if (Double.isNaN(refFlow)) {
                assertTrue(Double.isNaN(opStratFlow), "Branch " + branchId + " flow should be NaN in operator strategy state");
            } else {
                assertEquals(refFlow, opStratFlow, LoadFlowAssert.DELTA_POWER, "Branch " + branchId + " reference flow mismatch");
                anyActionEffect |= Math.abs(opStratFlow - noOsFlow) > LoadFlowAssert.DELTA_POWER;
            }
        }
        // sanity: the generator action really changes the operating point (otherwise the test would be vacuous)
        assertTrue(anyActionEffect, "the generator action must change at least one branch flow");
    }

    @Test
    void testReconnectContingencyLine() {
        Network network = FourBusNetworkFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "b1_vl_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        sensiParameters.getLoadFlowParameters().setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);

        List<Contingency> contingencies = List.of(new Contingency("l23", new BranchContingency("l23")));

        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")),
                network.getBranchStream().toList());

        // the operator strategy is to reconnect the contingency line l23
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("reclose l23",
                                                                                 ContingencyContext.all(),
                                                                                 new TrueCondition(), List.of("reclose l23")));
        List<Action> actions = List.of(new TerminalsConnectionAction("reclose l23", "l23", false));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        assertEquals(5, result.getPreContingencyValues().size());
        assertEquals(5, result.getValues(SensitivityState.postContingency("l23")).size());
        assertEquals(5, result.getValues(new SensitivityState("l23", "reclose l23")).size());

        var contSimpleState = SensitivityState.postContingency("l23");
        var contAndOpStratState = new SensitivityState("l23", "reclose l23");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contSimpleState));
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contAndOpStratState));

        // sensi N
        assertEquals(0.05d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.35d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.25d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.15d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.1d,
            result.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow N
        assertEquals(0.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.25d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.5d,
            result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // sensi N-1
        assertEquals(0.1333d,
            result.getSensitivityValue(contSimpleState, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.6d,
            result.getSensitivityValue(contSimpleState, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0d,
            result.getSensitivityValue(contSimpleState, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.0666d,
            result.getSensitivityValue(contSimpleState, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.0666d,
            result.getSensitivityValue(contSimpleState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow N-1
        assertEquals(0.666d, result.getFunctionReferenceValue(contSimpleState, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1d, result.getFunctionReferenceValue(contSimpleState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contSimpleState, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
        assertEquals(-1.666d, result.getFunctionReferenceValue(contSimpleState, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(2.333d, result.getFunctionReferenceValue(contSimpleState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // as we reconnect the contingency line, sensi and reference values should be the same as in pre-contingency test

        // sensi curative
        assertEquals(0.05d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.35d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.25d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.15d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(-0.1d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
            LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow curative
        assertEquals(0.25d, result.getFunctionReferenceValue(contAndOpStratState, "l14", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.25d, result.getFunctionReferenceValue(contAndOpStratState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.25d, result.getFunctionReferenceValue(contAndOpStratState, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.25d, result.getFunctionReferenceValue(contAndOpStratState, "l34", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.5d, result.getFunctionReferenceValue(contAndOpStratState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testReconnectingSmallComponent() {
        Network network = ConnectedComponentNetworkFactory.createTwoCcLinkedByTwoLinesWithAdditionnalGens();
        network.getLine("l24").disconnect();
        network.getLine("l35").disconnect();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = new SensitivityAnalysisParameters()
                .setLoadFlowParameters(new LoadFlowParameters().setDc(true))
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<Contingency> contingencies = List.of(new Contingency("l23", new BranchContingency("l23")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")),
                network.getBranchStream().toList());

        // the operator strategy is to reconnect the contingency line l35
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("reclose l35",
                ContingencyContext.all(),
                new TrueCondition(), List.of("reclose l35")));
        List<Action> actions = List.of(new TerminalsConnectionAction("reclose l35", "l35", false));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        assertEquals(8, result.getPreContingencyValues().size());
        assertEquals(8, result.getValues(SensitivityState.postContingency("l23")).size());
        assertEquals(8, result.getValues(new SensitivityState("l23", "reclose l35")).size());

        var contSimpleState = SensitivityState.postContingency("l23");
        var contAndOpStratState = new SensitivityState("l23", "reclose l35");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contSimpleState));
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contAndOpStratState));

        // sensi N-1
        assertEquals(-0.4d,
            result.getSensitivityValue(contSimpleState, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1,
                SensitivityVariableType.INJECTION_ACTIVE_POWER), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0.4d,
            result.getSensitivityValue(contSimpleState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1,
                SensitivityVariableType.INJECTION_ACTIVE_POWER), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0d,
            result.getSensitivityValue(contSimpleState, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1,
                SensitivityVariableType.INJECTION_ACTIVE_POWER), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow N-1
        assertEquals(-2.4d, result.getFunctionReferenceValue(contSimpleState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.4d, result.getFunctionReferenceValue(contSimpleState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contSimpleState, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));

        // the small component is reconnected: its injections are back and its generators take part in the slack
        // distribution (values of an analysis of the network with l23 open and l35 reconnected)
        // sensi curative
        assertEquals(-4d / 7d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1,
                SensitivityVariableType.INJECTION_ACTIVE_POWER), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(4d / 7d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1,
                SensitivityVariableType.INJECTION_ACTIVE_POWER), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(0d,
            result.getSensitivityValue(contAndOpStratState, "g2", "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1,
                SensitivityVariableType.INJECTION_ACTIVE_POWER), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);

        // reference flow curative
        assertEquals(-3d, result.getFunctionReferenceValue(contAndOpStratState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(2d, result.getFunctionReferenceValue(contAndOpStratState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contAndOpStratState, "l23", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
    }

    @Test
    void testSwitchAction() {
        Network network = NodeBreakerNetworkFactory.create();
        network.getVoltageLevel("VL1").getNodeBreakerView().newBreaker()
                .setId("B19")
                .setNode1(1)
                .setNode2(9)
                .add();
        network.getVoltageLevel("VL2").getNodeBreakerView().newBreaker()
                .setId("B29")
                .setNode1(0)
                .setNode2(9)
                .add();
        network.newLine()
                .setId("L2_bis")
                .setVoltageLevel1("VL1")
                .setNode1(9)
                .setVoltageLevel2("VL2")
                .setNode2(9)
                .setR(3.0)
                .setX(33.0)
                .setB1(386E-6 / 2)
                .setB2(386E-6 / 2)
                .add();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "VL1_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<Contingency> contingencies = List.of(new Contingency("L2_bis", new BranchContingency("L2_bis")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("G")),
                network.getBranchStream().toList());

        // the operator strategy is to open breaker C
        OperatorStrategy osOpenC = new OperatorStrategy("open C",
                ContingencyContext.all(),
                new TrueCondition(), List.of("open C"));
        OperatorStrategy osCloseC = new OperatorStrategy("close C",
                ContingencyContext.all(),
                new TrueCondition(), List.of("close C"));
        List<OperatorStrategy> operatorStrategies = List.of(osOpenC, osCloseC);
        List<Action> actions = List.of(new SwitchAction("open C", "C", true),
                new SwitchAction("close C", "C", false));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
        var contState = SensitivityState.postContingency("L2_bis");
        var contAndOpenCState = new SensitivityState("L2_bis", "open C");
        var contAndCloseCState = new SensitivityState("L2_bis", "close C");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contState));
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contAndOpenCState));
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contAndCloseCState));

        // reference flow N, 200MW on each
        assertEquals(200d, result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(200d, result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "L2", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(200d, result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "L2_bis", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // reference flow N-K, without L2_bus, 300MW on each remaining lines
        assertEquals(300d, result.getFunctionReferenceValue(contState, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(300d, result.getFunctionReferenceValue(contState, "L2", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contState, "L2_bis", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));

        // reference flow on curative C opened, all the flow goes though L2: 600 MW
        assertEquals(0, result.getFunctionReferenceValue(contAndOpenCState, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(600d, result.getFunctionReferenceValue(contAndOpenCState, "L2", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contAndOpenCState, "L2_bis", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));

        // reference flow on curative C closed, nothing happen same state as on N-K state
        assertEquals(300d, result.getFunctionReferenceValue(contAndCloseCState, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(300d, result.getFunctionReferenceValue(contAndCloseCState, "L2", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertTrue(Double.isNaN(result.getFunctionReferenceValue(contAndCloseCState, "L2_bis", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1)));
    }

    @Test
    void testContingencyAndPhaseShifterPositionOperatorStrategy() {
        // the reference is obtained by running classical sensi on a variant where the contingency and the PST action
        // have been applied beforehand.
        Network network = MetrixTutorialSixBusesFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<SensitivityFactor> factors = createFactorMatrix(
                List.of(network.getGenerator("SO_G1")),
                network.getBranchStream().toList());
        List<Action> actions = List.of(new PhaseTapChangerTapPositionAction("pstChange", "NE_NO_1", false, 1));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyPstChange",
                ContingencyContext.all(),
                new TrueCondition(), List.of("pstChange")));

        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        var opStratState = new SensitivityState("S_SO_1", "strategyPstChange");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(opStratState));

        // build reference: apply contingency and PST action to a cloned variant, then run classical sensi
        String modifiedVariantId = "contingencyAndPst";
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, modifiedVariantId);
        network.getVariantManager().setWorkingVariant(modifiedVariantId);
        network.getLine("S_SO_1").getTerminal1().disconnect();
        network.getLine("S_SO_1").getTerminal2().disconnect();
        network.getTwoWindingsTransformer("NE_NO_1").getPhaseTapChanger().setTapPosition(1);
        SensitivityAnalysisResult refResult = sensiRunner.run(network, modifiedVariantId, factors,
                new SensitivityAnalysisRunParameters().setParameters(createParameters(true)));
        network.getVariantManager().setWorkingVariant(VariantManagerConstants.INITIAL_VARIANT_ID);
        network.getVariantManager().removeVariant(modifiedVariantId);

        // operator strategy results should match classical sensi on the modified variant
        List<String> branchIds = network.getBranchStream().map(Identifiable::getId).toList();
        for (String branchId : branchIds) {
            double refFlow = refResult.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            double opStratFlow = result.getFunctionReferenceValue(opStratState, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            if (Double.isNaN(refFlow)) {
                assertTrue(Double.isNaN(opStratFlow), "Branch " + branchId + " flow should be NaN in operator strategy state");
            } else {
                assertEquals(refFlow, opStratFlow, LoadFlowAssert.DELTA_POWER, "Branch " + branchId + " reference flow mismatch");
            }
            double refSensi = refResult.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "SO_G1", branchId,
                    SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
            double opStratSensi = result.getSensitivityValue(opStratState, "SO_G1", branchId,
                    SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
            assertEquals(refSensi, opStratSensi, LoadFlowAssert.DELTA_SENSITIVITY_VALUE, "Branch " + branchId + " sensitivity mismatch");
        }
    }

    /**
     * The flow states of the contingencies and operator strategies which only change phase shifts, and generations
     * when the slack is distributed on loads, are obtained from reference states plus the states of each change: same
     * results as with a load flow for each state.
     */
    @ParameterizedTest
    @EnumSource(value = LoadFlowParameters.BalanceType.class, names = {"PROPORTIONAL_TO_LOAD", "PROPORTIONAL_TO_GENERATION_P_MAX"})
    void testFlowStatesSuperposition(LoadFlowParameters.BalanceType balanceType) {
        Network network = MetrixTutorialSixBusesFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        sensiParameters.getLoadFlowParameters().setBalanceType(balanceType);
        String otherGeneratorId = network.getGeneratorStream().map(Identifiable::getId).filter(id -> !id.equals("SO_G1")).findFirst().orElseThrow();

        // all the branches, among which the phase shifter itself
        List<Contingency> contingencies = network.getBranchStream()
                .map(branch -> new Contingency(branch.getId(), new BranchContingency(branch.getId())))
                .toList();
        List<SensitivityFactor> factors = createFactorMatrix(
                List.of(network.getGenerator("SO_G1")),
                network.getBranchStream().toList());
        List<Action> actions = List.of(new PhaseTapChangerTapPositionAction("pstTap1", "NE_NO_1", false, 1),
                new PhaseTapChangerTapPositionAction("pstTap30", "NE_NO_1", false, 30),
                new TerminalsConnectionAction("openLine", "S_SO_2", true),
                new GeneratorActionBuilder().withId("generation300").withGeneratorId("SO_G1").withActivePowerRelativeValue(false).withActivePowerValue(300).build(),
                new GeneratorActionBuilder().withId("generationPlus50").withGeneratorId("SO_G1").withActivePowerRelativeValue(true).withActivePowerValue(50).build(),
                new GeneratorActionBuilder().withId("otherGenerationMinus80").withGeneratorId(otherGeneratorId).withActivePowerRelativeValue(true).withActivePowerValue(-80).build());
        List<OperatorStrategy> operatorStrategies = List.of(
                new OperatorStrategy("strategyGeneration", ContingencyContext.all(), new TrueCondition(), List.of("generation300")),
                new OperatorStrategy("strategyGenerations", ContingencyContext.all(), new TrueCondition(), List.of("generation300", "generationPlus50", "otherGenerationMinus80")),
                new OperatorStrategy("strategyGenerationsTap30AndOpenLine", ContingencyContext.all(), new TrueCondition(), List.of("generationPlus50", "otherGenerationMinus80", "pstTap30", "openLine")),
                new OperatorStrategy("strategyTap1", ContingencyContext.all(), new TrueCondition(), List.of("pstTap1")),
                new OperatorStrategy("strategyTap30", ContingencyContext.all(), new TrueCondition(), List.of("pstTap30")),
                new OperatorStrategy("strategyTap30AndOpenLine", ContingencyContext.all(), new TrueCondition(), List.of("pstTap30", "openLine")),
                new OperatorStrategy("strategyOpenLine", ContingencyContext.all(), new TrueCondition(), List.of("openLine")));

        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
        SensitivityAnalysisResult expectedResult;
        DcSensitivityAnalysis.flowStatesSuperposition = false;
        try {
            expectedResult = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                    .setContingencies(contingencies)
                    .setParameters(sensiParameters)
                    .setOperatorStrategies(operatorStrategies)
                    .setActions(actions));
        } finally {
            DcSensitivityAnalysis.flowStatesSuperposition = true;
        }

        List<SensitivityState> states = expectedResult.getStateStatuses().stream().map(SensitivityAnalysisResult.SensitivityStateStatus::getState).toList();
        assertEquals(states, result.getStateStatuses().stream().map(SensitivityAnalysisResult.SensitivityStateStatus::getState).toList());
        assertTrue(states.contains(new SensitivityState("S_SO_1", "strategyTap30AndOpenLine")));
        assertTrue(states.contains(new SensitivityState("NE_NO_1", "strategyTap30")));
        int comparedFlows = 0;
        boolean phaseShiftChangesFlows = false;
        boolean generationChangesFlows = false;
        for (SensitivityState state : states) {
            assertSame(expectedResult.getStateStatus(state), result.getStateStatus(state), state.toString());
            if (expectedResult.getStateStatus(state) != SensitivityAnalysisResult.Status.SUCCESS) {
                continue;
            }
            for (Branch<?> branch : network.getBranches()) {
                double expectedFlow = expectedResult.getFunctionReferenceValue(state, branch.getId(), SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
                double flow = result.getFunctionReferenceValue(state, branch.getId(), SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
                assertEquals(expectedFlow, flow, 1e-9, state + " " + branch.getId());
                double expectedSensi = expectedResult.getSensitivityValue(state, "SO_G1", branch.getId(),
                        SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
                double sensi = result.getSensitivityValue(state, "SO_G1", branch.getId(),
                        SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
                assertEquals(expectedSensi, sensi, 1e-9, state + " " + branch.getId());
                comparedFlows++;
                if ("strategyTap30".equals(state.operatorStrategyId()) && !Double.isNaN(flow)) {
                    double flowWithoutStrategy = result.getFunctionReferenceValue(new SensitivityState(state.contingencyId(), null), branch.getId(), SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
                    phaseShiftChangesFlows |= Math.abs(flow - flowWithoutStrategy) > 1;
                }
                if ("strategyGenerations".equals(state.operatorStrategyId()) && !Double.isNaN(flow)) {
                    double flowWithoutStrategy = result.getFunctionReferenceValue(new SensitivityState(state.contingencyId(), null), branch.getId(), SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
                    generationChangesFlows |= Math.abs(flow - flowWithoutStrategy) > 1;
                }
            }
        }
        assertTrue(comparedFlows > 300);
        assertTrue(phaseShiftChangesFlows);
        assertTrue(generationChangesFlows);
    }

    @Test
    void testNegativeTapPhaseTapChangerPositionOperatorStrategy() {
        // OLF bug: PiModelArray.getModel(int) receives the raw tap position (e.g. -5) and uses it
        // directly as an ArrayList index instead of computing (tapPosition - lowTapPosition).
        // reproduced by shifting NE_NO_1's tap range to [-16, 16] and starting at tap -5.
        Network network = MetrixTutorialSixBusesFactory.create();
        network.getTwoWindingsTransformer("NE_NO_1").getPhaseTapChanger()
                .setLowTapPosition(-16)
                .setTapPosition(-5);
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<SensitivityFactor> factors = createFactorMatrix(
                List.of(network.getGenerator("SO_G1")),
                network.getBranchStream().toList());
        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<Action> actions = List.of(new PhaseTapChangerTapPositionAction("pst-tap-minus-5", "NE_NO_1", false, -5));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy(
                "OS", ContingencyContext.all(), new TrueCondition(), List.of("pst-tap-minus-5")));

        assertDoesNotThrow(() -> sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setParameters(sensiParameters)
                .setContingencies(contingencies)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions)));
    }

    @Test
    void testGeneratorActionInOperatorStrategy() {
        Network network = MetrixTutorialSixBusesFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<SensitivityFactor> factors = createFactorMatrix(
                List.of(network.getGenerator("SO_G1")),
                network.getBranchStream().toList());
        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<Action> actions = List.of(new GeneratorActionBuilder().withId("genAction").withGeneratorId("SO_G1")
                .withActivePowerRelativeValue(false).withActivePowerValue(300).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyGen",
                ContingencyContext.all(), new TrueCondition(), List.of("genAction")));

        assertDoesNotThrow(() -> sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setParameters(sensiParameters)
                .setContingencies(contingencies)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions)));
    }

    @Test
    void testContingencyAndGeneratorOperatorStrategy() {
        // a generator action in an operator strategy should change the reference flow values (the new operating
        // point affects power distribution) but not the sensitivity values (only depend on network
        // topology and admittances in DC, not on the current operating point).
        // the reference is obtained by running classical sensi on a variant where the contingency and the
        // generator action have been applied beforehand.
        Network network = MetrixTutorialSixBusesFactory.create();
        runDcLf(network);

        // distributedSlack=false is required: with distributed slack the Woodbury computation would need to
        // re-run slack distribution after the generator action, which it does not do.
        SensitivityAnalysisParameters sensiParameters = createParameters(true);
        sensiParameters.getLoadFlowParameters().setDistributedSlack(false);
        sensiParameters.setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<SensitivityFactor> factors = createFactorMatrix(
                List.of(network.getGenerator("SO_G1")),
                network.getBranchStream().toList());
        List<Action> actions = List.of(new GeneratorActionBuilder().withId("genAction").withGeneratorId("SO_G1")
                .withActivePowerRelativeValue(false).withActivePowerValue(300).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyGen",
                ContingencyContext.all(), new TrueCondition(), List.of("genAction")));

        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        var opStratState = new SensitivityState("S_SO_1", "strategyGen");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(opStratState));

        // build reference by applying contingency and generator action to a cloned variant, then run classical sensi
        String modifiedVariantId = "contingencyAndGen";
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, modifiedVariantId);
        network.getVariantManager().setWorkingVariant(modifiedVariantId);
        network.getLine("S_SO_1").getTerminal1().disconnect();
        network.getLine("S_SO_1").getTerminal2().disconnect();
        network.getGenerator("SO_G1").setTargetP(300);
        SensitivityAnalysisParameters refParams = createParameters(true);
        refParams.getLoadFlowParameters().setDistributedSlack(false);
        SensitivityAnalysisResult refResult = sensiRunner.run(network, modifiedVariantId, factors,
                new SensitivityAnalysisRunParameters().setParameters(refParams));
        network.getVariantManager().setWorkingVariant(VariantManagerConstants.INITIAL_VARIANT_ID);
        network.getVariantManager().removeVariant(modifiedVariantId);

        List<String> branchIds = network.getBranchStream().map(Identifiable::getId).toList();
        for (String branchId : branchIds) {
            double refFlow = refResult.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            double opStratFlow = result.getFunctionReferenceValue(opStratState, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            if (Double.isNaN(refFlow)) {
                assertTrue(Double.isNaN(opStratFlow), "Branch " + branchId + " flow should be NaN in operator strategy state");
            } else {
                assertEquals(refFlow, opStratFlow, LoadFlowAssert.DELTA_POWER, "Branch " + branchId + " reference flow mismatch");
            }
            double refSensi = refResult.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "SO_G1", branchId,
                    SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
            double opStratSensi = result.getSensitivityValue(opStratState, "SO_G1", branchId,
                    SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
            assertEquals(refSensi, opStratSensi, LoadFlowAssert.DELTA_SENSITIVITY_VALUE, "Branch " + branchId + " sensitivity mismatch");
        }
    }

    @Test
    void testLoadActionInOperatorStrategy() {
        Network network = MetrixTutorialSixBusesFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<SensitivityFactor> factors = createFactorMatrix(
                List.of(network.getGenerator("SO_G1")),
                network.getBranchStream().toList());
        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<Action> actions = List.of(new LoadActionBuilder().withId("loadAction").withLoadId("SO_L")
                .withRelativeValue(false).withActivePowerValue(400).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyLoad",
                ContingencyContext.all(), new TrueCondition(), List.of("loadAction")));

        assertDoesNotThrow(() -> sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setParameters(sensiParameters)
                .setContingencies(contingencies)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions)));
    }

    @Test
    void testContingencyAndLoadOperatorStrategy() {
        // a load action in an operator strategy should change the reference flow values (the new operating
        // point shifts power) but not the sensitivity values (only depend on topology/admittances in DC).
        // the reference is obtained by running classical sensi on a variant where the contingency and the
        // load action have been applied beforehand.
        Network network = MetrixTutorialSixBusesFactory.create();
        runDcLf(network);

        // distributedSlack=false is required: the Woodbury computation does not re-run slack distribution
        // after applying the load action, so both runs must use a fixed slack bus.
        SensitivityAnalysisParameters sensiParameters = createParameters(true);
        sensiParameters.getLoadFlowParameters().setDistributedSlack(false);
        sensiParameters.setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<SensitivityFactor> factors = createFactorMatrix(
                List.of(network.getGenerator("SO_G1")),
                network.getBranchStream().toList());
        List<Action> actions = List.of(new LoadActionBuilder().withId("loadAction").withLoadId("SO_L")
                .withRelativeValue(false).withActivePowerValue(400).build());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyLoad",
                ContingencyContext.all(), new TrueCondition(), List.of("loadAction")));

        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        var opStratState = new SensitivityState("S_SO_1", "strategyLoad");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(opStratState));

        // build reference by applying contingency and load action to a cloned variant, then run classical sensi
        String modifiedVariantId = "contingencyAndLoad";
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, modifiedVariantId);
        network.getVariantManager().setWorkingVariant(modifiedVariantId);
        network.getLine("S_SO_1").getTerminal1().disconnect();
        network.getLine("S_SO_1").getTerminal2().disconnect();
        network.getLoad("SO_L").setP0(400);
        SensitivityAnalysisParameters refParams = createParameters(true);
        refParams.getLoadFlowParameters().setDistributedSlack(false);
        SensitivityAnalysisResult refResult = sensiRunner.run(network, modifiedVariantId, factors,
                new SensitivityAnalysisRunParameters().setParameters(refParams));
        network.getVariantManager().setWorkingVariant(VariantManagerConstants.INITIAL_VARIANT_ID);
        network.getVariantManager().removeVariant(modifiedVariantId);

        List<String> branchIds = network.getBranchStream().map(Identifiable::getId).toList();
        for (String branchId : branchIds) {
            double refFlow = refResult.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            double opStratFlow = result.getFunctionReferenceValue(opStratState, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            if (Double.isNaN(refFlow)) {
                assertTrue(Double.isNaN(opStratFlow), "Branch " + branchId + " flow should be NaN in operator strategy state");
            } else {
                assertEquals(refFlow, opStratFlow, LoadFlowAssert.DELTA_POWER, "Branch " + branchId + " reference flow mismatch");
            }
            double refSensi = refResult.getSensitivityValue(SensitivityState.PRE_CONTINGENCY, "SO_G1", branchId,
                    SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
            double opStratSensi = result.getSensitivityValue(opStratState, "SO_G1", branchId,
                    SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER);
            assertEquals(refSensi, opStratSensi, LoadFlowAssert.DELTA_SENSITIVITY_VALUE, "Branch " + branchId + " sensitivity mismatch");
        }
    }

    /**
     * An action opening a switch which is already open changes nothing, even when another declared action (not used
     * by the operator strategy) may close it: the switch is then kept in the LF network as a permanent contingency,
     * and must not be opened a second time by the action.
     */
    @Test
    void testActionOpeningASwitchAlreadyOpenAndDeclaredAsClosable() {
        Network network = NodeBreakerNetworkFactory.create();
        network.getSwitch("C").setOpen(true);
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "VL1_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("G")),
                network.getBranchStream().toList());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("open C",
                ContingencyContext.none(),
                new TrueCondition(), List.of("open C")));
        var openCState = new SensitivityState(null, "open C");

        for (List<Action> actions : List.of(
                List.<Action>of(new SwitchAction("open C", "C", true)),
                List.<Action>of(new SwitchAction("open C", "C", true), new SwitchAction("close C", "C", false)))) {
            SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                    .setContingencies(Collections.emptyList())
                    .setParameters(sensiParameters)
                    .setOperatorStrategies(operatorStrategies)
                    .setActions(actions));
            assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(openCState));
            // C is open: all the flow goes through L2, with or without the action
            for (SensitivityState state : List.of(SensitivityState.PRE_CONTINGENCY, openCState)) {
                assertEquals(0, result.getFunctionReferenceValue(state, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER, actions.size() + " actions, " + state);
                assertEquals(600d, result.getFunctionReferenceValue(state, "L2", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER, actions.size() + " actions, " + state);
            }
        }
    }

    /**
     * A line which is open at both ends, with actions closing the breaker of each end: the LF network is built with both
     * breakers closed, and they are opened as permanent contingencies. Opening only one of them is enough (and
     * needed) to remove the line: none was opened, as each one is incident to the isolated buses of the line, so that
     * the line was carrying flow in all the states.
     */
    @Test
    void testLineOpenAtBothEndsWithClosableBreakers() {
        Network network = NodeBreakerNetworkFactory.create();
        network.getSwitch("B1").setOpen(true);
        network.getSwitch("B4").setOpen(true);
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "VL1_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("G")),
                network.getBranchStream().toList());
        List<Action> actions = List.of(new SwitchAction("close B1", "B1", false), new SwitchAction("close B4", "B4", false));

        // the actions are declared but not used
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(Collections.emptyList())
                .setParameters(sensiParameters)
                .setActions(actions));
        assertEquals(600d, result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // closing only one end changes nothing, closing both ends puts the line back in service
        List<OperatorStrategy> operatorStrategies = List.of(
                new OperatorStrategy("close one end", ContingencyContext.none(), new TrueCondition(), List.of("close B1")),
                new OperatorStrategy("close both ends", ContingencyContext.none(), new TrueCondition(), List.of("close B1", "close B4")));
        result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(Collections.emptyList())
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
        assertEquals(600d, result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(600d, result.getFunctionReferenceValue(new SensitivityState(null, "close one end"), "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(300d, result.getFunctionReferenceValue(new SensitivityState(null, "close both ends"), "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(300d, result.getFunctionReferenceValue(new SensitivityState(null, "close both ends"), "L2", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
    }

    /**
     * An open coupler with an action closing it: the LF network is built with the coupler closed, and it is opened as a
     * permanent contingency. A contingency which splits the network only because the coupler is open must be seen as
     * such: the connectivity analysis was done as if the coupler were closed, and the flows after this contingency were
     * the ones of a network in one piece.
     */
    @Test
    void testContingencySplittingTheNetworkBecauseOfAnOpenClosableSwitch() {
        Network network = NodeBreakerNetworkFactory.create();
        // the generator and L2 are on one busbar section, L1 on the other one
        network.getSwitch("C").setOpen(true);
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "VL2_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("G")),
                network.getBranchStream().toList());
        // the loss of L2 separates the generator from the load
        List<Contingency> contingencies = List.of(new Contingency("L2", new BranchContingency("L2")), new Contingency("L1", new BranchContingency("L1")));

        SensitivityAnalysisResult expectedResult = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters));

        // the action is declared but not used
        List<Action> actions = List.of(new SwitchAction("close C", "C", false));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setActions(actions));
        for (SensitivityState state : List.of(SensitivityState.PRE_CONTINGENCY, SensitivityState.postContingency("L2"), SensitivityState.postContingency("L1"))) {
            for (String branchId : List.of("L1", "L2")) {
                double expectedFlow = expectedResult.getFunctionReferenceValue(state, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
                double flow = result.getFunctionReferenceValue(state, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
                if (Double.isNaN(expectedFlow)) {
                    assertTrue(Double.isNaN(flow) || Math.abs(flow) < LoadFlowAssert.DELTA_POWER, state + " " + branchId + ": " + flow);
                } else {
                    assertEquals(expectedFlow, flow, LoadFlowAssert.DELTA_POWER, state + " " + branchId);
                }
            }
        }
        // no flow on L1 once L2 is lost: the generator is not connected to it
        assertEquals(0, result.getFunctionReferenceValue(SensitivityState.postContingency("L2"), "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // closing the coupler after the loss of L2 puts the generator back on L1
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("close C after L2",
                ContingencyContext.specificContingency("L2"), new TrueCondition(), List.of("close C")));
        result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
        assertEquals(0, result.getFunctionReferenceValue(SensitivityState.postContingency("L2"), "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(600d, result.getFunctionReferenceValue(new SensitivityState("L2", "close C after L2"), "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testPreventiveAction() {
        Network network = NodeBreakerNetworkFactory.create();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true, "VL1_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<Contingency> contingencies = Collections.emptyList();
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("G")),
                network.getBranchStream().toList());

        // the operator strategy is to open breaker C
        OperatorStrategy osOpenC = new OperatorStrategy("open C",
                ContingencyContext.none(),
                new TrueCondition(), List.of("open C"));
        List<OperatorStrategy> operatorStrategies = List.of(osOpenC);
        List<Action> actions = List.of(new SwitchAction("open C", "C", true));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        var openCState = new SensitivityState(null, "open C");
        assertEquals(1, result.getStateStatuses().size());
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(openCState));

        // reference flow N, 300MW on each
        assertEquals(300d, result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(300d, result.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, "L2", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);

        // reference flow on curative C opened, all the flow goes though L2: 600 MW
        assertEquals(0, result.getFunctionReferenceValue(openCState, "L1", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
        assertEquals(600d, result.getFunctionReferenceValue(openCState, "L2", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testPstActionWithFastRestart() {
        // a cached network loaded for a run without PST action must not be reused for a run operating that PST:
        // its tap changer was not retained (single tap), the PST action was failing with "only one tap in branch"
        NetworkCache.DC_SENSI_INSTANCE.clear();

        Network network = MetrixTutorialSixBusesFactory.create();
        // a non regulating PST is modelled with a single tap unless an action on it is declared when loading
        network.getTwoWindingsTransformer("NE_NO_1").getPhaseTapChanger().setRegulating(false);
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = createParameters(true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        OpenLoadFlowParameters.get(sensiParameters.getLoadFlowParameters())
                .setNetworkCacheEnabled(true);

        List<Contingency> contingencies = List.of(new Contingency("S_SO_1", new BranchContingency("S_SO_1")));
        List<SensitivityFactor> factors = createFactorMatrix(
                List.of(network.getGenerator("SO_G1")),
                network.getBranchStream().toList());

        // first run without any action: creates the cache entry
        SensitivityAnalysisResult resultWithoutAction = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters));
        assertEquals(1, NetworkCache.DC_SENSI_INSTANCE.getEntryCount());
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, resultWithoutAction.getStateStatus(new SensitivityState("S_SO_1", null)));

        // second run with a PST action: the cached networks must be evicted and reloaded with the PST retained
        List<Action> actions = List.of(new PhaseTapChangerTapPositionAction("pstChange", "NE_NO_1", false, 1));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategyPstChange",
                ContingencyContext.all(),
                new TrueCondition(), List.of("pstChange")));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
        assertEquals(1, NetworkCache.DC_SENSI_INSTANCE.getEntryCount());
        var opStratState = new SensitivityState("S_SO_1", "strategyPstChange");
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(opStratState));

        // and the same run again reuses the cache
        var cachedValues = NetworkCache.DC_SENSI_INSTANCE.findEntry(network).orElseThrow().getValues();
        SensitivityAnalysisResult resultAgain = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
        assertEquals(1, NetworkCache.DC_SENSI_INSTANCE.getEntryCount());
        assertSame(cachedValues, NetworkCache.DC_SENSI_INSTANCE.findEntry(network).orElseThrow().getValues());
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, resultAgain.getStateStatus(opStratState));

        // an action with another id operating the same PST leads to the same topo config: the cache is reused too
        List<Action> otherActions = List.of(new PhaseTapChangerTapPositionAction("pstChange2", "NE_NO_1", false, 1));
        List<OperatorStrategy> otherOperatorStrategies = List.of(new OperatorStrategy("strategyPstChange2",
                ContingencyContext.all(),
                new TrueCondition(), List.of("pstChange2")));
        SensitivityAnalysisResult resultOtherId = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(otherOperatorStrategies)
                .setActions(otherActions));
        assertEquals(1, NetworkCache.DC_SENSI_INSTANCE.getEntryCount());
        assertSame(cachedValues, NetworkCache.DC_SENSI_INSTANCE.findEntry(network).orElseThrow().getValues());
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, resultOtherId.getStateStatus(new SensitivityState("S_SO_1", "strategyPstChange2")));

        // build reference: apply contingency and PST action to a cloned variant, then run classical sensi
        String modifiedVariantId = "contingencyAndPst";
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, modifiedVariantId);
        network.getVariantManager().setWorkingVariant(modifiedVariantId);
        network.getLine("S_SO_1").getTerminal1().disconnect();
        network.getLine("S_SO_1").getTerminal2().disconnect();
        network.getTwoWindingsTransformer("NE_NO_1").getPhaseTapChanger().setTapPosition(1);
        SensitivityAnalysisResult refResult = sensiRunner.run(network, modifiedVariantId, factors,
                new SensitivityAnalysisRunParameters().setParameters(createParameters(true)));
        network.getVariantManager().setWorkingVariant(VariantManagerConstants.INITIAL_VARIANT_ID);
        network.getVariantManager().removeVariant(modifiedVariantId);

        for (String branchId : network.getBranchStream().map(Identifiable::getId).toList()) {
            double refFlow = refResult.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
            for (SensitivityAnalysisResult r : List.of(result, resultAgain)) { // resultOtherId has another state id, checked above
                double opStratFlow = r.getFunctionReferenceValue(opStratState, branchId, SensitivityFunctionType.BRANCH_ACTIVE_POWER_1);
                if (Double.isNaN(refFlow)) {
                    assertTrue(Double.isNaN(opStratFlow), "Branch " + branchId + " flow should be NaN in operator strategy state");
                } else {
                    assertEquals(refFlow, opStratFlow, LoadFlowAssert.DELTA_POWER, "Branch " + branchId + " reference flow mismatch");
                }
            }
        }
        NetworkCache.DC_SENSI_INSTANCE.clear();
    }

    @Test
    void testReconnectingSmallComponentWithFastRestart() {
        // with the network cache, the LF network is loaded once and reused: the branches reconnecting a small component
        // must be kept enabled and modelled as permanent contingencies exactly as in the non cached path, otherwise the
        // buses of the small component are disabled and the reclosing action fails ("Row index out of bound")
        NetworkCache.DC_SENSI_INSTANCE.clear();

        Network network = ConnectedComponentNetworkFactory.createTwoCcLinkedByTwoLinesWithAdditionnalGens();
        network.getLine("l24").disconnect();
        network.getLine("l35").disconnect();
        runDcLf(network);

        SensitivityAnalysisParameters sensiParameters = new SensitivityAnalysisParameters()
                .setLoadFlowParameters(new LoadFlowParameters().setDc(true))
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        OpenLoadFlowParameters.create(sensiParameters.getLoadFlowParameters())
                .setNetworkCacheEnabled(true);

        List<Contingency> contingencies = List.of(new Contingency("l23", new BranchContingency("l23")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")),
                network.getBranchStream().toList());
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("reclose l35",
                ContingencyContext.all(),
                new TrueCondition(), List.of("reclose l35")));
        List<Action> actions = List.of(new TerminalsConnectionAction("reclose l35", "l35", false));
        SensitivityAnalysisRunParameters runParameters = new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions);

        // the cache does not create any variant of the network: the LF network is built on a hypothetical topology
        List<String> createdVariants = new ArrayList<>();
        network.addListener(new com.powsybl.iidm.network.NetworkListener() {
            @Override
            public void onVariantCreated(String sourceVariantId, String targetVariantId) {
                createdVariants.add(targetVariantId);
            }
        });
        int variantCount = network.getVariantManager().getVariantIds().size();

        var contSimpleState = SensitivityState.postContingency("l23");
        var contAndOpStratState = new SensitivityState("l23", "reclose l35");
        // first run creates the cache entry, second one reuses it
        for (int run = 0; run < 2; run++) {
            SensitivityAnalysisResult result = sensiRunner.run(network, factors, runParameters);
            assertEquals(1, NetworkCache.DC_SENSI_INSTANCE.getEntryCount());
            assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contSimpleState));
            assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(contAndOpStratState));
            assertEquals(-2.4d, result.getFunctionReferenceValue(contSimpleState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
            assertEquals(1.4d, result.getFunctionReferenceValue(contSimpleState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
            assertEquals(-3d, result.getFunctionReferenceValue(contAndOpStratState, "l12", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
            assertEquals(2d, result.getFunctionReferenceValue(contAndOpStratState, "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1), LoadFlowAssert.DELTA_POWER);
            assertEquals(4d / 7d,
                result.getSensitivityValue(contAndOpStratState, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1,
                    SensitivityVariableType.INJECTION_ACTIVE_POWER), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        }
        assertEquals(List.of(), createdVariants);
        assertEquals(variantCount, network.getVariantManager().getVariantIds().size());
        assertFalse(network.getLine("l35").getTerminal1().isConnected());
        NetworkCache.DC_SENSI_INSTANCE.clear();
    }

    /**
     * An action opening a branch which is already lost by the contingency changes nothing: same results as the
     * contingency alone.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void testActionOpeningTheContingencyBranch(boolean dc) {
        Network network = FourBusNetworkFactory.create();
        SensitivityAnalysisParameters sensiParameters = createParameters(dc, "b1_vl_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        sensiParameters.getLoadFlowParameters().setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);
        List<Contingency> contingencies = List.of(new Contingency("l14", new BranchContingency("l14")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")), network.getBranchStream().toList());
        List<OperatorStrategy> operatorStrategies = List.of(
                new OperatorStrategy("open l14", ContingencyContext.specificContingency("l14"), new TrueCondition(), List.of("open l14")),
                new OperatorStrategy("open l14 and l23", ContingencyContext.specificContingency("l14"), new TrueCondition(), List.of("open l14", "open l23")));
        List<Action> actions = List.of(new TerminalsConnectionAction("open l14", "l14", true), new TerminalsConnectionAction("open l23", "l23", true));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
        // reference: the same action list without the action on the contingency branch
        SensitivityAnalysisResult refResult = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(List.of(new OperatorStrategy("open l23", ContingencyContext.specificContingency("l14"), new TrueCondition(), List.of("open l23"))))
                .setActions(actions));

        SensitivityState contingencyState = SensitivityState.postContingency("l14");
        Map<SensitivityState, SensitivityState> expectedStateByState = Map.of(
                new SensitivityState("l14", "open l14"), contingencyState,
                new SensitivityState("l14", "open l14 and l23"), new SensitivityState("l14", "open l23"));
        expectedStateByState.forEach((state, expectedState) -> {
            SensitivityAnalysisResult expected = expectedState == contingencyState ? result : refResult;
            for (SensitivityFactor factor : factors) {
                assertEquals(expected.getFunctionReferenceValue(expectedState, factor.getFunctionId(), factor.getFunctionType()),
                        result.getFunctionReferenceValue(state, factor.getFunctionId(), factor.getFunctionType()),
                        LoadFlowAssert.DELTA_POWER, state + " " + factor.getFunctionId());
                assertEquals(expected.getSensitivityValue(expectedState, factor.getVariableId(), factor.getFunctionId(), factor.getFunctionType(), factor.getVariableType()),
                        result.getSensitivityValue(state, factor.getVariableId(), factor.getFunctionId(), factor.getFunctionType(), factor.getVariableType()),
                        LoadFlowAssert.DELTA_SENSITIVITY_VALUE, state + " " + factor.getFunctionId());
            }
        });
    }

    /**
     * A sensitivity analysis whose actions may close a branch does not create any variant of the network, and does
     * not modify it: the LF network is built on a hypothetical topology.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void testNoVariantIsCreatedToReconnectABranch(boolean dc) {
        Network network = FourBusNetworkFactory.create();
        network.getLine("l14").disconnect();
        List<String> createdVariants = new ArrayList<>();
        network.addListener(new com.powsybl.iidm.network.NetworkListener() {
            @Override
            public void onVariantCreated(String sourceVariantId, String targetVariantId) {
                createdVariants.add(targetVariantId);
            }
        });
        SensitivityAnalysisParameters sensiParameters = createParameters(dc, "b1_vl_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        sensiParameters.getLoadFlowParameters().setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);
        List<Contingency> contingencies = List.of(new Contingency("l23", new BranchContingency("l23")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")), network.getBranchStream().toList());
        List<OperatorStrategy> operatorStrategies = List.of(
                new OperatorStrategy("close l14", ContingencyContext.specificContingency("l23"), new TrueCondition(), List.of("close l14")),
                new OperatorStrategy("close l14 in base case", ContingencyContext.none(), new TrueCondition(), List.of("close l14")));
        List<Action> actions = List.of(new TerminalsConnectionAction("close l14", "l14", false));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(new SensitivityState("l23", "close l14")));
        assertEquals(List.of(), createdVariants);
        assertEquals(1, network.getVariantManager().getVariantIds().size());
        assertEquals(false, network.getLine("l14").getTerminal1().isConnected());

        // same results as an analysis without action on a network where the line is connected
        Network reference = FourBusNetworkFactory.create();
        SensitivityAnalysisResult expected = sensiRunner.run(reference, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters.setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.NONE)));
        for (SensitivityFactor factor : factors) {
            assertEquals(expected.getFunctionReferenceValue(SensitivityState.postContingency("l23"), factor.getFunctionId(), factor.getFunctionType()),
                    result.getFunctionReferenceValue(new SensitivityState("l23", "close l14"), factor.getFunctionId(), factor.getFunctionType()),
                    dc ? LoadFlowAssert.DELTA_POWER : 1e-2, factor.getFunctionId());
            assertEquals(expected.getFunctionReferenceValue(SensitivityState.PRE_CONTINGENCY, factor.getFunctionId(), factor.getFunctionType()),
                    result.getFunctionReferenceValue(new SensitivityState(null, "close l14 in base case"), factor.getFunctionId(), factor.getFunctionType()),
                    dc ? LoadFlowAssert.DELTA_POWER : 1e-2, "base case " + factor.getFunctionId());
        }
    }

    /**
     * An action closing a branch which is already closed changes nothing: same results as without the action.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void testActionClosingAnAlreadyClosedBranch(boolean dc) {
        Network network = FourBusNetworkFactory.create();
        SensitivityAnalysisParameters sensiParameters = createParameters(dc, "b1_vl_0", true)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        sensiParameters.getLoadFlowParameters().setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);
        List<Contingency> contingencies = List.of(new Contingency("l23", new BranchContingency("l23")));
        List<SensitivityFactor> factors = createFactorMatrix(List.of(network.getGenerator("g2")), network.getBranchStream().toList());
        List<OperatorStrategy> operatorStrategies = List.of(
                new OperatorStrategy("close l14", ContingencyContext.specificContingency("l23"), new TrueCondition(), List.of("close l14")),
                new OperatorStrategy("close l14 in base case", ContingencyContext.none(), new TrueCondition(), List.of("close l14")),
                new OperatorStrategy("close l14 and open l13", ContingencyContext.specificContingency("l23"), new TrueCondition(), List.of("close l14", "open l13")),
                new OperatorStrategy("open l13", ContingencyContext.specificContingency("l23"), new TrueCondition(), List.of("open l13")));
        List<Action> actions = List.of(new TerminalsConnectionAction("close l14", "l14", false), new TerminalsConnectionAction("open l13", "l13", true));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));

        Map<SensitivityState, SensitivityState> expectedStateByState = Map.of(
                new SensitivityState("l23", "close l14"), SensitivityState.postContingency("l23"),
                new SensitivityState(null, "close l14 in base case"), SensitivityState.PRE_CONTINGENCY,
                new SensitivityState("l23", "close l14 and open l13"), new SensitivityState("l23", "open l13"));
        expectedStateByState.forEach((state, expectedState) -> {
            assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(state));
            for (SensitivityFactor factor : factors) {
                assertEquals(result.getFunctionReferenceValue(expectedState, factor.getFunctionId(), factor.getFunctionType()),
                        result.getFunctionReferenceValue(state, factor.getFunctionId(), factor.getFunctionType()),
                        dc ? LoadFlowAssert.DELTA_POWER : 1e-2, state + " " + factor.getFunctionId());
                assertEquals(result.getSensitivityValue(expectedState, factor.getVariableId(), factor.getFunctionId(), factor.getFunctionType(), factor.getVariableType()),
                        result.getSensitivityValue(state, factor.getVariableId(), factor.getFunctionId(), factor.getFunctionType(), factor.getVariableType()),
                        dc ? LoadFlowAssert.DELTA_SENSITIVITY_VALUE : 1e-2, state + " " + factor.getFunctionId());
            }
        });
    }
}
