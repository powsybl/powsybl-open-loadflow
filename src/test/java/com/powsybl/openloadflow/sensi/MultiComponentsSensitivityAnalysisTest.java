/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sensi;

import com.powsybl.action.Action;
import com.powsybl.action.GeneratorActionBuilder;
import com.powsybl.action.TerminalsConnectionAction;
import com.powsybl.contingency.BranchContingency;
import com.powsybl.contingency.Contingency;
import com.powsybl.contingency.ContingencyContext;
import com.powsybl.contingency.strategy.OperatorStrategy;
import com.powsybl.contingency.strategy.condition.TrueCondition;
import com.powsybl.iidm.network.Line;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.TwoSides;
import com.powsybl.loadflow.LoadFlowParameters.ComponentMode;
import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.openloadflow.NetworkCache;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.test.CommonTestConfig;
import com.powsybl.openloadflow.test.LoadFlowAssert;
import com.powsybl.openloadflow.test.networks.ConnectedComponentNetworkFactory;
import com.powsybl.openloadflow.test.networks.FourBusNetworkFactory;
import com.powsybl.openloadflow.test.networks.HvdcNetworkFactory;
import com.powsybl.sensitivity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Multi components sensitivity analysis test in AC and DC
 * @author Bertrand Rix {@literal <bertrand.rix at artelys.com>}
 */
class MultiComponentsSensitivityAnalysisTest extends AbstractSensitivityAnalysisTest {

    private static final List<String> MAIN_LINES = List.of("l12", "l13", "l23", "l17", "l37");
    private static final List<String> SECOND_LINES = List.of("l45", "l46", "l56");
    private static final List<String> ALL_LINES = Stream.concat(MAIN_LINES.stream(), SECOND_LINES.stream()).toList();

    private static final LoadFlowResult.ComponentResult.Status CONVERGED = LoadFlowResult.ComponentResult.Status.CONVERGED;
    private static final LoadFlowResult.ComponentResult.Status NO_CALCULATION = LoadFlowResult.ComponentResult.Status.NO_CALCULATION;
    private static final LoadFlowResult.ComponentResult.Status MAX_ITERATION_REACHED = LoadFlowResult.ComponentResult.Status.MAX_ITERATION_REACHED;

    MultiComponentsSensitivityAnalysisTest(CommonTestConfig commonTestConfig) {
        super(commonTestConfig);
    }

    // ------------------------------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------------------------------

    private static SensitivityAnalysisParameters createParameters(boolean dc, ComponentMode componentMode) {
        SensitivityAnalysisParameters parameters = createParameters(dc);
        parameters.getLoadFlowParameters().setComponentMode(componentMode);
        return parameters;
    }

    private static List<SensitivityFactor> createFactors(List<String> variableIds, List<String> functionIds) {
        return variableIds.stream()
                .flatMap(variableId -> functionIds.stream().map(functionId -> createBranchFlowPerInjectionIncrease(functionId, variableId)))
                .toList();
    }

    private SensitivityAnalysisResult run(Network network, List<SensitivityFactor> factors, SensitivityAnalysisParameters parameters,
                                          List<Contingency> contingencies) {
        return run(network, factors, parameters, contingencies, Collections.emptyList(), Collections.emptyList());
    }

    private SensitivityAnalysisResult run(Network network, List<SensitivityFactor> factors, SensitivityAnalysisParameters parameters,
                                          List<Contingency> contingencies, List<OperatorStrategy> operatorStrategies, List<Action> actions) {
        return sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setParameters(parameters)
                .setContingencies(contingencies)
                .setOperatorStrategies(operatorStrategies)
                .setActions(actions));
    }

    private void assertStatusEqual(SensitivityStateStatus.ComponentStatus resultStatus, int numCC, int numSC, LoadFlowResult.ComponentResult.Status status) {
        assertEquals(numCC, resultStatus.connectedComponentNum());
        assertEquals(numSC, resultStatus.synchronousComponentNum());
        assertEquals(status, resultStatus.status());
    }

    private static SensitivityState stateOf(SensitivityAnalysisResult result, SensitivityValue value) {
        String contingencyId = value.getContingencyIndex() < 0 ? null : result.getContingencyIds().get(value.getContingencyIndex());
        String operatorStrategyId = value.getOperatorStrategyIndex() < 0 ? null : result.getOperatorStrategyIds().get(value.getOperatorStrategyIndex());
        return new SensitivityState(contingencyId, operatorStrategyId);
    }

    /**
     * Checks that every value of the expected result is found, with the same sensitivity and function reference, in
     * the actual result.
     */
    private static void assertContainsSameValues(SensitivityAnalysisResult expected, SensitivityAnalysisResult actual) {
        assertContainsSameValues(expected, actual, UnaryOperator.identity(), functionId -> true);
    }

    private static void assertContainsSameValues(SensitivityAnalysisResult expected, SensitivityAnalysisResult actual,
                                                 Predicate<String> functionIdFilter) {
        assertContainsSameValues(expected, actual, UnaryOperator.identity(), functionIdFilter);
    }

    /**
     * Same as {@link #assertContainsSameValues(SensitivityAnalysisResult, SensitivityAnalysisResult)}, a value of the
     * expected result in a state being compared to the value of the actual result in the mapped state.
     */
    private static void assertContainsSameValues(SensitivityAnalysisResult expected, SensitivityAnalysisResult actual,
                                                 UnaryOperator<SensitivityState> stateMapper, Predicate<String> functionIdFilter) {
        Map<String, SensitivityValue> actualValues = indexValues(actual);
        int checked = 0;
        for (SensitivityValue value : expected.getValues()) {
            SensitivityFactor factor = expected.getFactors().get(value.getFactorIndex());
            if (!functionIdFilter.test(factor.getFunctionId())) {
                continue;
            }
            SensitivityState actualState = stateMapper.apply(stateOf(expected, value));
            String message = "factor " + factor.getVariableId() + " -> " + factor.getFunctionId() + " in " + actualState;
            SensitivityValue actualValue = actualValues.get(key(factor, actualState));
            assertNotNull(actualValue, "missing value for " + message);
            assertEquals(value.getValue(), actualValue.getValue(), LoadFlowAssert.DELTA_SENSITIVITY_VALUE, "sensitivity of " + message);
            assertEquals(value.getFunctionReference(), actualValue.getFunctionReference(), LoadFlowAssert.DELTA_POWER, "function reference of " + message);
            checked++;
        }
        assertTrue(checked > 0, "no value compared");
    }

    private static String key(SensitivityFactor factor, SensitivityState state) {
        return factor.getFunctionType() + "/" + factor.getFunctionId() + "/" + factor.getVariableType() + "/" + factor.getVariableId()
                + "/" + factor.isVariableSet() + "@" + state.contingencyId() + "/" + state.operatorStrategyId();
    }

    private static Map<String, SensitivityValue> indexValues(SensitivityAnalysisResult result) {
        Map<String, SensitivityValue> values = new HashMap<>();
        for (SensitivityValue value : result.getValues()) {
            values.put(key(result.getFactors().get(value.getFactorIndex()), stateOf(result, value)), value);
        }
        return values;
    }

    /**
     * The value of the injection to branch active power factor, unambiguous even when several factors share a function.
     */
    private static SensitivityValue valueOf(SensitivityAnalysisResult result, SensitivityState state, String variableId, String functionId) {
        SensitivityValue value = indexValues(result).get(key(createBranchFlowPerInjectionIncrease(functionId, variableId), state));
        assertNotNull(value, "missing value for factor " + variableId + " -> " + functionId + " in " + state);
        return value;
    }

    /**
     * Checks that in the given state, the values of the factors on the given functions are the pre-contingency ones:
     * the state has no impact on the component of these functions.
     */
    private static void assertSameValuesAsPreContingency(SensitivityAnalysisResult result, SensitivityState state, List<String> functionIds) {
        Map<String, SensitivityValue> values = indexValues(result);
        int checked = 0;
        for (SensitivityValue preContingencyValue : result.getValues()) {
            SensitivityFactor factor = result.getFactors().get(preContingencyValue.getFactorIndex());
            if (!stateOf(result, preContingencyValue).equals(SensitivityState.PRE_CONTINGENCY) || !functionIds.contains(factor.getFunctionId())) {
                continue;
            }
            String message = "factor " + factor.getVariableId() + " -> " + factor.getFunctionId() + " in " + state;
            SensitivityValue value = values.get(key(factor, state));
            assertNotNull(value, "missing value for " + message);
            assertEquals(preContingencyValue.getValue(), value.getValue(), LoadFlowAssert.DELTA_SENSITIVITY_VALUE, "sensitivity of " + message);
            assertEquals(preContingencyValue.getFunctionReference(), value.getFunctionReference(), LoadFlowAssert.DELTA_POWER, "function reference of " + message);
            checked++;
        }
        assertTrue(checked > 0, "no value compared");
    }

    /**
     * Checks that each factor has at most one value per state.
     */
    private static void assertAtMostOneValuePerFactorAndState(SensitivityAnalysisResult result) {
        Set<String> keys = new HashSet<>();
        for (SensitivityValue value : result.getValues()) {
            String key = value.getFactorIndex() + "/" + value.getContingencyIndex() + "/" + value.getOperatorStrategyIndex();
            assertTrue(keys.add(key), "duplicated value " + key);
        }
    }

    private static boolean hasValue(SensitivityAnalysisResult result, SensitivityState state, String functionId) {
        return result.getValues().stream()
                .anyMatch(v -> stateOf(result, v).equals(state) && result.getFactors().get(v.getFactorIndex()).getFunctionId().equals(functionId));
    }

    // ------------------------------------------------------------------------------------------------------------
    // 1. Which components are computed
    // ------------------------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testComponentModes(boolean dc) {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        List<SensitivityFactor> factors = createFactors(List.of("g2", "g6"), ALL_LINES);

        SensitivityAnalysisResult mainConnected = run(network, factors, createParameters(dc, ComponentMode.MAIN_CONNECTED), List.of());
        SensitivityAnalysisResult mainSynchronous = run(network, factors, createParameters(dc, ComponentMode.MAIN_SYNCHRONOUS), List.of());
        SensitivityAnalysisResult allConnected = run(network, factors, createParameters(dc, ComponentMode.ALL_CONNECTED), List.of());

        // every factor is written once, whatever the number of components computed
        for (SensitivityAnalysisResult result : List.of(mainConnected, mainSynchronous, allConnected)) {
            assertEquals(factors.size(), result.getValues().size());
            assertAtMostOneValuePerFactorAndState(result);
        }

        assertStatusEqual(mainConnected.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(mainSynchronous.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(allConnected.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(allConnected.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getLast(), 1, 1, CONVERGED);

        // the main component is computed the same way in every mode, as if it were alone
        SensitivityAnalysisResult mainAlone = run(ConnectedComponentNetworkFactory.createMainComponentOfTwoUnconnectedCc(), createFactors(List.of("g2"), MAIN_LINES),
                createParameters(dc, ComponentMode.ALL_CONNECTED), List.of());
        assertContainsSameValues(mainAlone, mainConnected);
        assertContainsSameValues(mainAlone, mainSynchronous);
        assertContainsSameValues(mainAlone, allConnected);

        // the second component is only computed in ALL_CONNECTED mode
        SensitivityAnalysisResult secondAlone = run(ConnectedComponentNetworkFactory.createSecondComponentOfTwoUnconnectedCc(), createFactors(List.of("g6"), SECOND_LINES),
                createParameters(dc, ComponentMode.ALL_CONNECTED), List.of());
        assertContainsSameValues(secondAlone, allConnected);

        SensitivityState pre = SensitivityState.PRE_CONTINGENCY;
        double l12Reference = valueOf(mainAlone, pre, "g2", "l12").getFunctionReference();
        double l45Reference = valueOf(secondAlone, pre, "g6", "l45").getFunctionReference();
        for (SensitivityAnalysisResult result : List.of(mainConnected, mainSynchronous)) {
            // variable computed, function outside: sensitivity is zero, function reference is unknown
            assertEquals(0d, valueOf(result, pre, "g2", "l45").getValue(), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
            assertTrue(Double.isNaN(valueOf(result, pre, "g2", "l45").getFunctionReference()));
            // function computed, variable outside: sensitivity is zero, function reference is known
            assertEquals(0d, valueOf(result, pre, "g6", "l12").getValue(), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
            assertEquals(l12Reference, valueOf(result, pre, "g6", "l12").getFunctionReference(), LoadFlowAssert.DELTA_POWER);
            // variable and function outside: skipped
            assertTrue(Double.isNaN(valueOf(result, pre, "g6", "l45").getValue()));
            assertTrue(Double.isNaN(valueOf(result, pre, "g6", "l45").getFunctionReference()));
        }

        // variable and function in different computed components: sensitivity is zero, function reference is known
        assertEquals(0d, valueOf(allConnected, pre, "g2", "l45").getValue(), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(l45Reference, valueOf(allConnected, pre, "g2", "l45").getFunctionReference(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0d, valueOf(allConnected, pre, "g6", "l12").getValue(), LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(l12Reference, valueOf(allConnected, pre, "g6", "l12").getFunctionReference(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testSynchronousComponentsLinkedByHvdc(boolean dc) {
        // b1, b2, b3 and b4, b5, b6 are two synchronous components of the same connected component, linked by hvdc34
        Network network = HvdcNetworkFactory.createTwoCcLinkedByAHvdcWithGenerators();
        List<SensitivityFactor> factors = List.of(
                createBranchFlowPerInjectionIncrease("l12", "g1"),
                createHvdcInjection("l12", "hvdc34", TwoSides.ONE),
                createHvdcInjection("l45", "hvdc34", TwoSides.ONE));

        // g6 is the only generator of the second synchronous component and cannot absorb the whole slack: in AC, the
        // slack distribution fails with the default FAIL behavior
        SensitivityAnalysisParameters mainConnectedParameters = createParameters(dc, ComponentMode.MAIN_CONNECTED);
        SensitivityAnalysisParameters mainSynchronousParameters = createParameters(dc, ComponentMode.MAIN_SYNCHRONOUS);
        for (SensitivityAnalysisParameters parameters : List.of(mainConnectedParameters, mainSynchronousParameters)) {
            OpenLoadFlowParameters.get(parameters.getLoadFlowParameters())
                    .setSlackDistributionFailureBehavior(OpenLoadFlowParameters.SlackDistributionFailureBehavior.LEAVE_ON_SLACK_BUS);
        }
        SensitivityAnalysisResult mainConnected = run(network, factors, mainConnectedParameters, List.of());
        SensitivityAnalysisResult mainSynchronous = run(network, factors, mainSynchronousParameters, List.of());

        // MAIN_CONNECTED computes both synchronous components of the main connected component
        assertStatusEqual(mainConnected.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(mainConnected.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getLast(), 0, 1, CONVERGED);
        assertStatusEqual(mainSynchronous.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertEquals(factors.size(), mainConnected.getValues().size());
        assertEquals(factors.size(), mainSynchronous.getValues().size());

        // the main synchronous component is computed the same way in both modes
        assertContainsSameValues(mainSynchronous, mainConnected, "l12"::equals);

        // each side of the HVDC line is computed by its own synchronous component
        double hvdcOnL45 = mainConnected.getSensitivityValue("hvdc34", "l45", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.HVDC_LINE_ACTIVE_POWER);
        assertFalse(Double.isNaN(hvdcOnL45));
        assertNotEquals(0d, hvdcOnL45, LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertFalse(Double.isNaN(mainConnected.getBranchFlow1FunctionReferenceValue("l45")));
        // in MAIN_SYNCHRONOUS mode, l45 is outside the computed component
        assertEquals(0d, mainSynchronous.getSensitivityValue("hvdc34", "l45", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.HVDC_LINE_ACTIVE_POWER),
                LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertTrue(Double.isNaN(mainSynchronous.getBranchFlow1FunctionReferenceValue("l45")));
    }

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testDefaultComponentModeComputesAllSynchronousComponentsOfMainComponent(boolean dc) {
        // the default component mode is MAIN_CONNECTED: before multi-component support, sensitivity analysis was
        // forced to MAIN_SYNCHRONOUS, the synchronous component on the other side of hvdc23 is now also computed
        Network network = HvdcNetworkFactory.createLccWithBiggerComponents();
        SensitivityAnalysisParameters defaultParameters = createParameters(dc);
        assertEquals(ComponentMode.MAIN_CONNECTED, defaultParameters.getLoadFlowParameters().getComponentMode());

        List<SensitivityFactor> factors = List.of(
                createBranchFlowPerInjectionIncrease("l12", "g1"),
                createBranchFlowPerInjectionIncrease("l56", "g6"));

        SensitivityAnalysisResult byDefault = run(network, factors, defaultParameters, List.of());
        SensitivityAnalysisResult mainSynchronous = run(network, factors, createParameters(dc, ComponentMode.MAIN_SYNCHRONOUS), List.of());

        assertStatusEqual(byDefault.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(byDefault.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getLast(), 0, 1, CONVERGED);
        assertStatusEqual(mainSynchronous.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertContainsSameValues(mainSynchronous, byDefault, "l12"::equals);
        assertFalse(Double.isNaN(byDefault.getBranchFlow1FunctionReferenceValue("l56")));
        assertTrue(Double.isNaN(mainSynchronous.getBranchFlow1FunctionReferenceValue("l56")));
    }

    // ------------------------------------------------------------------------------------------------------------
    // 2. Contingencies
    // ------------------------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testContingencyInEachComponent(boolean dc) {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        SensitivityAnalysisParameters parameters = createParameters(dc, ComponentMode.ALL_CONNECTED);
        SensitivityAnalysisResult result = run(network, createFactors(List.of("g2", "g6"), ALL_LINES), parameters,
                List.of(new Contingency("l12", new BranchContingency("l12")), new Contingency("l45", new BranchContingency("l45"))));

        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.postContingency("l12")).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.postContingency("l12")).getLast(), 1, 1, NO_CALCULATION);
        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.postContingency("l45")).getFirst(), 0, 0, NO_CALCULATION);
        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.postContingency("l45")).getLast(), 1, 1, CONVERGED);
        assertAtMostOneValuePerFactorAndState(result);

        // the component losing the line is computed as if it were alone
        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createMainComponentOfTwoUnconnectedCc(),
                createFactors(List.of("g2"), MAIN_LINES), parameters,
                List.of(new Contingency("l12", new BranchContingency("l12")))), result);
        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createSecondComponentOfTwoUnconnectedCc(),
                createFactors(List.of("g6"), SECOND_LINES), parameters,
                List.of(new Contingency("l45", new BranchContingency("l45")))), result);

        // the other component is not impacted
        assertSameValuesAsPreContingency(result, SensitivityState.postContingency("l45"), MAIN_LINES);
        assertSameValuesAsPreContingency(result, SensitivityState.postContingency("l12"), SECOND_LINES);
    }

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testContingencySpanningBothComponents(boolean dc) {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        SensitivityAnalysisParameters parameters = createParameters(dc, ComponentMode.ALL_CONNECTED);
        String contingencyId = "l12+l45";
        List<Contingency> contingencies = List.of(new Contingency(contingencyId, new BranchContingency("l12"), new BranchContingency("l45")));
        SensitivityAnalysisResult result = run(network, createFactors(List.of("g2", "g6"), ALL_LINES), parameters, contingencies);

        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.postContingency(contingencyId)).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.postContingency(contingencyId)).getLast(), 1, 1, CONVERGED);

        // each component applies its own part of the contingency
        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createMainComponentOfTwoUnconnectedCc(), createFactors(List.of("g2"), MAIN_LINES), parameters,
                List.of(new Contingency(contingencyId, new BranchContingency("l12")))), result);
        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createSecondComponentOfTwoUnconnectedCc(), createFactors(List.of("g6"), SECOND_LINES), parameters,
                List.of(new Contingency(contingencyId, new BranchContingency("l45")))), result);
    }

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testSpecificContingencyContextInOtherComponent(boolean dc) {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        List<SensitivityFactor> factors = List.of(
                createBranchFlowPerInjectionIncrease("l13", "g2", "l45"), // factor in main component, contingency in second one
                createBranchFlowPerInjectionIncrease("l46", "g6", "l12"), // factor in second component, contingency in main one
                createBranchFlowPerInjectionIncrease("l13", "g2"),
                createBranchFlowPerInjectionIncrease("l46", "g6"));
        SensitivityAnalysisResult result = run(network, factors, createParameters(dc, ComponentMode.ALL_CONNECTED),
                List.of(new Contingency("l12", new BranchContingency("l12")), new Contingency("l45", new BranchContingency("l45"))));

        assertAtMostOneValuePerFactorAndState(result);
        // a factor with a specific contingency context has exactly one value, in the state of its contingency
        assertEquals(1, result.getValues().stream().filter(v -> v.getFactorIndex() == 0).count());
        assertEquals(1, result.getValues().stream().filter(v -> v.getFactorIndex() == 1).count());

        // the contingency has no impact on the component of the factor: same values as pre-contingency
        SensitivityState l45 = SensitivityState.postContingency("l45");
        SensitivityState l12 = SensitivityState.postContingency("l12");
        assertEquals(result.getBranchFlow1SensitivityValue("g2", "l13", SensitivityVariableType.INJECTION_ACTIVE_POWER),
                result.getSensitivityValue(l45, "g2", "l13", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
                LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(result.getBranchFlow1SensitivityValue("g6", "l46", SensitivityVariableType.INJECTION_ACTIVE_POWER),
                result.getSensitivityValue(l12, "g6", "l46", SensitivityFunctionType.BRANCH_ACTIVE_POWER_1, SensitivityVariableType.INJECTION_ACTIVE_POWER),
                LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
    }

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testContingencyOutsideComputedComponents(boolean dc) {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        // l45 is in the second component, which is not computed in MAIN_CONNECTED mode
        SensitivityAnalysisResult result = run(network, createFactors(List.of("g2"), MAIN_LINES),
                createParameters(dc, ComponentMode.MAIN_CONNECTED), List.of(new Contingency("l45", new BranchContingency("l45"))));

        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.postContingency("l45")).getFirst(), 0, 0, NO_CALCULATION);
        assertEquals(2 * MAIN_LINES.size(), result.getValues().size());
        assertSameValuesAsPreContingency(result, SensitivityState.postContingency("l45"), MAIN_LINES);
    }

    // ------------------------------------------------------------------------------------------------------------
    // 3. Factors and variables
    // ------------------------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testGlskAcrossComponents(boolean dc) {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        // one injection of the GLSK in each component
        List<SensitivityVariableSet> variableSets = List.of(new SensitivityVariableSet("glsk",
                List.of(new WeightedSensitivityVariable("g2", 1f), new WeightedSensitivityVariable("g6", 3f))));
        List<SensitivityFactor> factors = List.of(
                createBranchFlowPerLinearGlsk("l13", "glsk"),
                createBranchFlowPerLinearGlsk("l46", "glsk"),
                createBranchFlowPerInjectionIncrease("l13", "g2"),
                createBranchFlowPerInjectionIncrease("l46", "g6"));
        SensitivityAnalysisResult result = sensiRunner.run(network, factors, new SensitivityAnalysisRunParameters()
                .setParameters(createParameters(dc, ComponentMode.ALL_CONNECTED))
                .setVariableSets(variableSets));

        assertEquals(factors.size(), result.getValues().size());
        // each component only sees its own part of the GLSK, renormalized: here a single injection
        assertEquals(result.getBranchFlow1SensitivityValue("g2", "l13", SensitivityVariableType.INJECTION_ACTIVE_POWER),
                result.getBranchFlow1SensitivityValue("glsk", "l13", SensitivityVariableType.INJECTION_ACTIVE_POWER),
                LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
        assertEquals(result.getBranchFlow1SensitivityValue("g6", "l46", SensitivityVariableType.INJECTION_ACTIVE_POWER),
                result.getBranchFlow1SensitivityValue("glsk", "l46", SensitivityVariableType.INJECTION_ACTIVE_POWER),
                LoadFlowAssert.DELTA_SENSITIVITY_VALUE);
    }

    @Test
    void testBusVoltageInSecondComponent() {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        SensitivityAnalysisParameters parameters = createParameters(false, ComponentMode.ALL_CONNECTED);
        List<SensitivityFactor> factors = List.of(
                createBusVoltagePerTargetV("b5", "g6"),
                createBusVoltagePerTargetV("b5", "g4"),
                createBusVoltagePerTargetV("b1", "g2"),
                createBusVoltagePerTargetV("b1", "g6")); // variable and function in different components
        SensitivityAnalysisResult result = run(network, factors, parameters, List.of());

        assertEquals(factors.size(), result.getValues().size());
        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createSecondComponentOfTwoUnconnectedCc(), factors.subList(0, 2), parameters, List.of()), result);
        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createMainComponentOfTwoUnconnectedCc(), factors.subList(2, 3), parameters, List.of()), result);
        assertEquals(0d, result.getBusVoltageSensitivityValue("g6", "b1", SensitivityVariableType.BUS_TARGET_VOLTAGE), LoadFlowAssert.DELTA_V);
    }

    // ------------------------------------------------------------------------------------------------------------
    // 4. Operator strategies
    // ------------------------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testPreventiveOperatorStrategyInSecondComponent(boolean dc) {
        SensitivityAnalysisParameters parameters = createParameters(dc, ComponentMode.ALL_CONNECTED)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        List<Action> actions = List.of(new TerminalsConnectionAction("open l46", "l46", true));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("os", ContingencyContext.none(), new TrueCondition(), List.of("open l46")));
        SensitivityAnalysisResult result = run(ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent(), createFactors(List.of("g2", "g6"), ALL_LINES), parameters,
                List.of(), operatorStrategies, actions);

        SensitivityState osState = new SensitivityState(null, "os");
        assertAtMostOneValuePerFactorAndState(result);

        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createSecondComponentOfTwoUnconnectedCc(), createFactors(List.of("g6"), SECOND_LINES), parameters,
                List.of(), operatorStrategies, actions), result);
        assertSameValuesAsPreContingency(result, osState, MAIN_LINES);

        // the operator strategy has no action in the main component
        assertStatusEqual(result.getStateComponentStatuses(osState).getFirst(), 0, 0, NO_CALCULATION);
        assertStatusEqual(result.getStateComponentStatuses(osState).getLast(), 1, 1, CONVERGED);
    }

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testCurativeOperatorStrategyInSecondComponent(boolean dc) {
        Network n = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        SensitivityAnalysisParameters parameters = createParameters(dc, ComponentMode.ALL_CONNECTED)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);

        List<Action> actions = List.of(new GeneratorActionBuilder().withId("g6 up").withGeneratorId("g6")
                .withActivePowerRelativeValue(true).withActivePowerValue(1).build());

        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("os", ContingencyContext.specificContingency("l45"),
                new TrueCondition(), List.of("g6 up")));

        List<Contingency> contingencies = List.of(new Contingency("l45", new BranchContingency("l45")));
        SensitivityAnalysisResult result = run(n, createFactors(List.of("g2", "g6"), ALL_LINES), parameters,
                contingencies, operatorStrategies, actions);

        SensitivityState osState = new SensitivityState("l45", "os");
        assertAtMostOneValuePerFactorAndState(result);

        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createSecondComponentOfTwoUnconnectedCc(), createFactors(List.of("g6"), SECOND_LINES), parameters,
                contingencies, operatorStrategies, actions), result);
        assertSameValuesAsPreContingency(result, osState, MAIN_LINES);

        // neither the contingency nor the operator strategy has an element in the main component
        assertStatusEqual(result.getStateComponentStatuses(osState).getFirst(), 0, 0, NO_CALCULATION);
        assertStatusEqual(result.getStateComponentStatuses(osState).getLast(), 1, 1, CONVERGED);
    }

    @ParameterizedTest(name = "dc={0}")
    @ValueSource(booleans = {false, true})
    void testOperatorStrategyReconnectingDisabledBranchInSecondComponent(boolean dc) {
        // l46 is disconnected in the network and reconnected by the operator strategy: in AC, the second component keeps
        // the factors on l46 although they are invalid in the base case
        SensitivityAnalysisParameters parameters = createParameters(dc, ComponentMode.ALL_CONNECTED)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        List<Action> actions = List.of(new TerminalsConnectionAction("close l46", "l46", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("os", ContingencyContext.none(), new TrueCondition(), List.of("close l46")));

        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        disconnect(network.getLine("l46"));
        List<SensitivityFactor> factors = createFactors(List.of("g2", "g6"), ALL_LINES);
        SensitivityAnalysisResult result = run(network, factors, parameters, List.of(), operatorStrategies, actions);

        SensitivityState osState = new SensitivityState(null, "os");
        // every factor is written once in each state, even the ones on l46 that are invalid in the base case
        assertAtMostOneValuePerFactorAndState(result);
        assertEquals(2 * factors.size(), result.getValues().size());

        Network secondComponent = ConnectedComponentNetworkFactory.createSecondComponentOfTwoUnconnectedCc();
        disconnect(secondComponent.getLine("l46"));
        assertContainsSameValues(run(secondComponent, createFactors(List.of("g6"), SECOND_LINES), parameters,
                List.of(), operatorStrategies, actions), result);
        assertSameValuesAsPreContingency(result, osState, MAIN_LINES);

        // once reconnected, l46 is computed as in a network where it is connected
        assertContainsSameValues(run(ConnectedComponentNetworkFactory.createSecondComponentOfTwoUnconnectedCc(), createFactors(List.of("g6"), SECOND_LINES), parameters, List.of()),
                result, s -> osState, SECOND_LINES::contains);

        // the operator strategy has no action in the main component
        assertStatusEqual(result.getStateComponentStatuses(osState).getFirst(), 0, 0, NO_CALCULATION);
        assertStatusEqual(result.getStateComponentStatuses(osState).getLast(), 1, 1, CONVERGED);
    }

    private static void disconnect(Line line) {
        line.getTerminal1().disconnect();
        line.getTerminal2().disconnect();
    }

    // ------------------------------------------------------------------------------------------------------------
    // 5. Failures
    // ------------------------------------------------------------------------------------------------------------

    @Test
    void testBaseCaseFailureInOneComponent() {
        // without lc12, the AC load flow of the second component (c1, c2) does not converge
        Network network = FourBusNetworkFactory.createWithTwoScs();
        disconnect(network.getLine("lc12"));
        List<String> mainBranches = List.of("l14", "l12", "l23", "l34", "l13");
        List<SensitivityFactor> factors = createFactors(List.of("g1", "g4", "gc1"), Stream.concat(mainBranches.stream(), Stream.of("lc12Bis")).toList());

        SensitivityAnalysisResult result = run(network, factors, createParameters(false, ComponentMode.ALL_CONNECTED), List.of());

        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(result.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getLast(), 1, 1, MAX_ITERATION_REACHED);
        // the main component is not impacted by the failure of the second one
        assertContainsSameValues(run(network, factors, createParameters(false, ComponentMode.MAIN_CONNECTED), List.of()), result, mainBranches::contains);
        // TODO issue 4 (end-of-PR checklist): no value is currently written for the factors of the failed component.
        //  Update this assertion if NaN values are written instead.
        assertFalse(hasValue(result, SensitivityState.PRE_CONTINGENCY, "lc12Bis"));
    }

    @Test
    void testPostContingencyFailureInOneComponent() {
        // without lc12, the AC load flow of the second component (c1, c2) does not converge
        Network network = FourBusNetworkFactory.createWithTwoScs();
        List<String> mainBranches = List.of("l14", "l12", "l23", "l34", "l13");
        List<SensitivityFactor> factors = createFactors(List.of("g1", "gc1"), Stream.concat(mainBranches.stream(), Stream.of("lc12Bis")).toList());

        SensitivityAnalysisResult result = run(network, factors, createParameters(false, ComponentMode.ALL_CONNECTED),
                List.of(new Contingency("lc12", new BranchContingency("lc12"))));

        SensitivityState lc12 = SensitivityState.postContingency("lc12");
        assertStatusEqual(result.getStateComponentStatuses(lc12).getFirst(), 0, 0, NO_CALCULATION);
        assertStatusEqual(result.getStateComponentStatuses(lc12).getLast(), 1, 1, MAX_ITERATION_REACHED);
        assertSameValuesAsPreContingency(result, lc12, mainBranches);
        assertFalse(hasValue(result, lc12, "lc12Bis"));
        assertTrue(hasValue(result, SensitivityState.PRE_CONTINGENCY, "lc12Bis"));
    }

    // ------------------------------------------------------------------------------------------------------------
    // 6. Execution paths
    // ------------------------------------------------------------------------------------------------------------

    @Test
    void testMultiThreading() {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        List<Contingency> contingencies = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            for (String lineId : ALL_LINES) {
                contingencies.add(new Contingency(lineId + "-" + i, new BranchContingency(lineId)));
            }
        }
        List<SensitivityFactor> factors = createFactors(List.of("g2", "g6"), ALL_LINES);

        SensitivityAnalysisParameters parameters = createParameters(false, ComponentMode.ALL_CONNECTED);
        SensitivityAnalysisResult singleThread = run(network, factors, parameters, contingencies);

        SensitivityAnalysisParameters mtParameters = createParameters(false, ComponentMode.ALL_CONNECTED);
        mtParameters.addExtension(OpenSensitivityAnalysisParameters.class,
                OpenSensitivityAnalysisParameters.getOrDefault(mtParameters).setThreadCount(2));
        SensitivityAnalysisResult multiThread = run(network, factors, mtParameters, contingencies);

        // pre-contingency status written once per component, although every thread computes the base case
        assertStatusEqual(multiThread.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(multiThread.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getLast(), 1, 1, CONVERGED);
        assertEquals(contingencies.size() + 1, multiThread.getStateStatuses().size());
        for (Contingency contingency : contingencies) {
            assertEquals(2, multiThread.getStateComponentStatuses(SensitivityState.postContingency(contingency.getId())).size());
        }
        assertAtMostOneValuePerFactorAndState(multiThread);
        assertEquals(singleThread.getValues().size(), multiThread.getValues().size());
        assertContainsSameValues(singleThread, multiThread);
    }

    @Test
    void testDcNetworkCache() {
        NetworkCache.DC_SENSI_INSTANCE.clear();
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCcWithMainComponent();
        List<SensitivityFactor> factors = createFactors(List.of("g2", "g6"), ALL_LINES);
        List<Contingency> contingencies = Arrays.stream(new String[]{"l12", "l45"}).map(id -> new Contingency(id, new BranchContingency(id))).toList();

        SensitivityAnalysisResult withoutCache = run(network, factors, createParameters(true, ComponentMode.ALL_CONNECTED), contingencies);

        SensitivityAnalysisParameters cacheParameters = createParameters(true, ComponentMode.ALL_CONNECTED);
        OpenLoadFlowParameters.get(cacheParameters.getLoadFlowParameters()).setNetworkCacheEnabled(true);
        SensitivityAnalysisResult firstRun = run(network, factors, cacheParameters, contingencies);
        SensitivityAnalysisResult secondRun = run(network, factors, cacheParameters, contingencies);
        assertEquals(1, NetworkCache.DC_SENSI_INSTANCE.getEntryCount());

        for (SensitivityAnalysisResult result : List.of(firstRun, secondRun)) {
            assertEquals(withoutCache.getValues().size(), result.getValues().size());
            assertContainsSameValues(withoutCache, result);
            for (SensitivityState state : List.of(SensitivityState.PRE_CONTINGENCY, SensitivityState.postContingency("l12"), SensitivityState.postContingency("l45"))) {
                List<SensitivityStateStatus.ComponentStatus> expectedStatuses = withoutCache.getStateComponentStatuses(state);
                List<SensitivityStateStatus.ComponentStatus> actualStatuses = result.getStateComponentStatuses(state);
                assertEquals(expectedStatuses.size(), actualStatuses.size());
                for (int i = 0; i < expectedStatuses.size(); i++) {
                    SensitivityStateStatus.ComponentStatus expectedStatus = expectedStatuses.get(i);
                    assertStatusEqual(actualStatuses.get(i), expectedStatus.connectedComponentNum(), expectedStatus.synchronousComponentNum(), expectedStatus.status());
                }
            }
        }
        NetworkCache.DC_SENSI_INSTANCE.clear();
    }

    @Test
    void testDcNetworkCacheWithReconnectableBranches() {
        // l35 and l46 are disconnected and reconnected by an operator strategy: they are kept in the cached network
        // and modeled as permanent contingencies. Each component must use the permanent contingencies of its own.
        NetworkCache.DC_SENSI_INSTANCE.clear();
        Network network = FourBusNetworkFactory.createWithTwoRadialBusesReconnectableByOneBranchEach();
        ConnectedComponentNetworkFactory.addIsolatedComponent(network, "x");

        List<SensitivityFactor> factors = List.of(
                createBranchFlowPerInjectionIncrease("l13", "g2"),
                createBranchFlowPerInjectionIncrease("l23", "g2"),
                createBranchFlowPerInjectionIncrease("xl12", "xd2"));
        List<Contingency> contingencies = Arrays.stream(new String[]{"l12", "xl12"}).map(id -> new Contingency(id, new BranchContingency(id))).toList();
        List<Action> actions = List.of(new TerminalsConnectionAction("close l35", "l35", false),
                new TerminalsConnectionAction("close l46", "l46", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("os",
                ContingencyContext.all(), new TrueCondition(), List.of("close l35", "close l46")));

        SensitivityAnalysisParameters parameters = createParameters(true, ComponentMode.ALL_CONNECTED)
                .setOperatorStrategiesCalculationMode(SensitivityOperatorStrategiesCalculationMode.CONTINGENCIES_AND_OPERATOR_STRATEGIES);
        SensitivityAnalysisResult withoutCache = run(network, factors, parameters,
                contingencies, operatorStrategies, actions);

        OpenLoadFlowParameters.get(parameters.getLoadFlowParameters()).setNetworkCacheEnabled(true);
        SensitivityAnalysisResult firstRun = run(network, factors, parameters, contingencies, operatorStrategies, actions);
        SensitivityAnalysisResult secondRun = run(network, factors, parameters, contingencies, operatorStrategies, actions);

        for (SensitivityAnalysisResult result : List.of(firstRun, secondRun)) {
            assertEquals(withoutCache.getValues().size(), result.getValues().size());
            assertContainsSameValues(withoutCache, result);
        }
        // the isolated component is computed
        assertStatusEqual(withoutCache.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getFirst(), 0, 0, CONVERGED);
        assertStatusEqual(withoutCache.getStateComponentStatuses(SensitivityState.PRE_CONTINGENCY).getLast(), 1, 1, CONVERGED);
        NetworkCache.DC_SENSI_INSTANCE.clear();
    }
}
