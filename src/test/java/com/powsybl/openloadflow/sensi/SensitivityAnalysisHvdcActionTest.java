/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sensi;

import com.powsybl.action.Action;
import com.powsybl.action.HvdcActionBuilder;
import com.powsybl.contingency.BranchContingency;
import com.powsybl.contingency.Contingency;
import com.powsybl.contingency.ContingencyContext;
import com.powsybl.contingency.strategy.OperatorStrategy;
import com.powsybl.contingency.strategy.condition.TrueCondition;
import com.powsybl.iidm.network.Branch;
import com.powsybl.iidm.network.HvdcLine;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.extensions.HvdcAngleDroopActivePowerControl;
import com.powsybl.iidm.network.extensions.HvdcAngleDroopActivePowerControlAdder;
import com.powsybl.iidm.serde.NetworkSerDe;
import com.powsybl.openloadflow.CommonTestConfig;
import com.powsybl.openloadflow.network.HvdcNetworkFactory;
import com.powsybl.openloadflow.util.LoadFlowAssert;
import com.powsybl.sensitivity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * HVDC actions in the operator strategies of a sensitivity analysis: the results are compared to the ones of an
 * analysis without operator strategy, run on a network on which the action has been applied.
 *
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
class SensitivityAnalysisHvdcActionTest extends AbstractSensitivityAnalysisTest {

    private static final List<String> BRANCH_IDS = List.of("l12", "l13", "l23", "l25", "l45", "l46", "l56");

    SensitivityAnalysisHvdcActionTest(CommonTestConfig config) {
        super(config);
    }

    private static List<SensitivityFactor> createFactors(Network network) {
        List<Branch> branches = BRANCH_IDS.stream().map(network::getBranch).toList();
        return createFactorMatrix(List.of(network.getGenerator("g1")), branches);
    }

    private void checkActionIsEquivalentToModifiedNetwork(Network network, Network modifiedNetwork, Action action, SensitivityAnalysisParameters sensiParameters) {
        List<SensitivityFactor> factors = createFactors(network);
        List<Contingency> contingencies = List.of(new Contingency("l12", new BranchContingency("l12")));
        SensitivityAnalysisParameters osParameters = sensiParameters
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.ONLY_OPERATOR_STRATEGIES);
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(osParameters)
                .setOperatorStrategies(List.of(
                        new OperatorStrategy("os", ContingencyContext.none(), new TrueCondition(), List.of(action.getId())),
                        new OperatorStrategy("os-l12", ContingencyContext.specificContingency("l12"), new TrueCondition(), List.of(action.getId()))))
                .setActions(List.of(action)));
        SensitivityAnalysisResult expected = sensiRunner.run(modifiedNetwork, createFactors(modifiedNetwork), new SensitivityAnalysisRunParameters()
                .setContingencies(contingencies)
                .setParameters(sensiParameters.setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.NONE)));

        // in AC, both analyses do not reach the state after the action through the same load flows: the results are
        // equal up to the convergence accuracy of the load flow
        double powerAccuracy = sensiParameters.getLoadFlowParameters().isDc() ? LoadFlowAssert.DELTA_POWER : 1e-2;
        check(result, new SensitivityState(null, "os"), expected, SensitivityState.PRE_CONTINGENCY, factors, powerAccuracy);
        check(result, new SensitivityState("l12", "os-l12"), expected, SensitivityState.postContingency("l12"), factors, powerAccuracy);
    }

    private static void check(SensitivityAnalysisResult result, SensitivityState state, SensitivityAnalysisResult expected, SensitivityState expectedState,
                              List<SensitivityFactor> factors, double powerAccuracy) {
        assertSame(SensitivityAnalysisResult.Status.SUCCESS, result.getStateStatus(state));
        for (SensitivityFactor factor : factors) {
            assertEquals(expected.getFunctionReferenceValue(expectedState, factor.getFunctionId(), factor.getFunctionType()),
                    result.getFunctionReferenceValue(state, factor.getFunctionId(), factor.getFunctionType()),
                    powerAccuracy, state + " " + factor.getFunctionId());
            assertEquals(expected.getSensitivityValue(expectedState, factor.getVariableId(), factor.getFunctionId(), factor.getFunctionType(), factor.getVariableType()),
                    result.getSensitivityValue(state, factor.getVariableId(), factor.getFunctionId(), factor.getFunctionType(), factor.getVariableType()),
                    powerAccuracy, state + " " + factor.getFunctionId());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void testActivePowerSetPoint(boolean dc) {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        network.getHvdcLine("hvdc34").removeExtension(HvdcAngleDroopActivePowerControl.class);
        Network modifiedNetwork = NetworkSerDe.copy(network);
        HvdcLine modifiedLine = modifiedNetwork.getHvdcLine("hvdc34");
        double newSetPoint = modifiedLine.getActivePowerSetpoint() + 1;
        modifiedLine.setActivePowerSetpoint(newSetPoint);
        Action action = new HvdcActionBuilder().withId("setpoint").withHvdcId("hvdc34").withActivePowerSetpoint(newSetPoint).withRelativeValue(false).build();
        checkActionIsEquivalentToModifiedNetwork(network, modifiedNetwork, action, createParameters(dc, "b1_vl_0", dc));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void testActivePowerSetPointAndConvertersMode(boolean dc) {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        network.getHvdcLine("hvdc34").removeExtension(HvdcAngleDroopActivePowerControl.class);
        Network modifiedNetwork = NetworkSerDe.copy(network);
        HvdcLine modifiedLine = modifiedNetwork.getHvdcLine("hvdc34");
        HvdcLine.ConvertersMode newMode = modifiedLine.getConvertersMode() == HvdcLine.ConvertersMode.SIDE_1_RECTIFIER_SIDE_2_INVERTER
                ? HvdcLine.ConvertersMode.SIDE_1_INVERTER_SIDE_2_RECTIFIER : HvdcLine.ConvertersMode.SIDE_1_RECTIFIER_SIDE_2_INVERTER;
        modifiedLine.setActivePowerSetpoint(1.5);
        modifiedLine.setConvertersMode(newMode);
        Action action = new HvdcActionBuilder().withId("setpoint").withHvdcId("hvdc34").withActivePowerSetpoint(1.5).withRelativeValue(false).withConverterMode(newMode).build();
        checkActionIsEquivalentToModifiedNetwork(network, modifiedNetwork, action, createParameters(dc, "b1_vl_0", dc));
    }

    @Test
    void testDisablingAcEmulationWithActivePowerSetPointInAc() {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        HvdcLine hvdcLine = network.getHvdcLine("hvdc34");
        hvdcLine.setMaxP(1000);
        hvdcLine.newExtension(HvdcAngleDroopActivePowerControlAdder.class).withDroop(180).withP0(0f).withEnabled(true).add();
        Network modifiedNetwork = NetworkSerDe.copy(network);
        HvdcLine modifiedLine = modifiedNetwork.getHvdcLine("hvdc34");
        modifiedLine.getExtension(HvdcAngleDroopActivePowerControl.class).setEnabled(false);
        modifiedLine.setActivePowerSetpoint(1.5);
        Action action = new HvdcActionBuilder().withId("setpoint").withHvdcId("hvdc34").withAcEmulationEnabled(false)
                .withActivePowerSetpoint(1.5).withRelativeValue(false).withConverterMode(modifiedLine.getConvertersMode()).build();
        SensitivityAnalysisParameters sensiParameters = createParameters(false, "b1_vl_0", false);
        sensiParameters.getLoadFlowParameters().setHvdcAcEmulation(true);
        checkActionIsEquivalentToModifiedNetwork(network, modifiedNetwork, action, sensiParameters);
    }

    /**
     * The sensitivity to the active power set point of a line operated in AC emulation is accepted when an action
     * disables the AC emulation: it is the one of the network on which the AC emulation is disabled.
     */
    @Test
    void testSensitivityToSetPointWhenDisablingAcEmulationInAc() {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        HvdcLine hvdcLine = network.getHvdcLine("hvdc34");
        hvdcLine.setMaxP(1000);
        hvdcLine.newExtension(HvdcAngleDroopActivePowerControlAdder.class).withDroop(180).withP0(0f).withEnabled(true).add();
        Network modifiedNetwork = NetworkSerDe.copy(network);
        HvdcLine modifiedLine = modifiedNetwork.getHvdcLine("hvdc34");
        modifiedLine.getExtension(HvdcAngleDroopActivePowerControl.class).setEnabled(false);
        modifiedLine.setActivePowerSetpoint(1.5);
        Action action = new HvdcActionBuilder().withId("setpoint").withHvdcId("hvdc34").withAcEmulationEnabled(false)
                .withActivePowerSetpoint(1.5).withRelativeValue(false).withConverterMode(modifiedLine.getConvertersMode()).build();
        SensitivityAnalysisParameters sensiParameters = createParameters(false, "b1_vl_0", false);
        sensiParameters.getLoadFlowParameters().setHvdcAcEmulation(true);
        List<SensitivityFactor> factors = SensitivityFactor.createMatrix(SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, BRANCH_IDS,
                SensitivityVariableType.HVDC_LINE_ACTIVE_POWER, List.of("hvdc34"), false, ContingencyContext.all());

        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setParameters(sensiParameters.setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.ONLY_OPERATOR_STRATEGIES))
                .setOperatorStrategies(List.of(new OperatorStrategy("os", ContingencyContext.none(), new TrueCondition(), List.of(action.getId()))))
                .setActions(List.of(action)));
        SensitivityAnalysisResult expected = sensiRunner.run(modifiedNetwork, factors, new SensitivityAnalysisRunParameters()
                .setParameters(sensiParameters.setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.NONE)));
        check(result, new SensitivityState(null, "os"), expected, SensitivityState.PRE_CONTINGENCY, factors, 1e-2);
    }
}
