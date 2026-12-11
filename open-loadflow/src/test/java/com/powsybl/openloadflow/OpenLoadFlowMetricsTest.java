/**
 * Copyright (c) 2026, Artelys (http://www.artelys.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow;

import com.powsybl.ieeecdf.converter.IeeeCdfNetworkFactory;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.test.EurostagTutorialExample1Factory;
import com.powsybl.loadflow.LoadFlow;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.na.test.CommonTestConfig;
import com.powsybl.na.test.ServiceParameterResolver;
import com.powsybl.na.test.networks.EurostagFactory;
import com.powsybl.openloadflow.ac.outerloop.ReactiveLimitsOuterLoop;
import com.powsybl.openloadflow.ac.solver.FastDecoupledFactory;
import com.powsybl.openloadflow.ac.solver.NewtonRaphsonFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.Map;

import static com.powsybl.openloadflow.OpenLoadFlowMetrics.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Damien Jeandemange {@literal <damien.jeandemange at artelys.com>}
 */
@ExtendWith(ServiceParameterResolver.class)
class OpenLoadFlowMetricsTest {

    private final CommonTestConfig commonTestConfig;

    private LoadFlow.Runner loadFlowRunner;

    private LoadFlowParameters parameters;

    private OpenLoadFlowParameters parametersExt;

    OpenLoadFlowMetricsTest(CommonTestConfig commonTestConfig) {
        this.commonTestConfig = commonTestConfig;
    }

    @BeforeEach
    void setUp() {
        loadFlowRunner = new LoadFlow.Runner(new OpenLoadFlowProvider(commonTestConfig.matrixFactory()));
        parameters = new LoadFlowParameters();
        parametersExt = OpenLoadFlowParameters.create(parameters);
        NetworkCache.AC_LF_INSTANCE.clear();
        NetworkCache.DC_LF_INSTANCE.clear();
    }

    private static BigDecimal time(Map<String, String> metrics, String key) {
        String value = metrics.get(key);
        assertNotNull(value, "Missing metric " + key);
        BigDecimal time = new BigDecimal(value);
        assertTrue(time.signum() >= 0, "Negative time " + key + "=" + value);
        return time;
    }

    private static void assertGlobalMetrics(LoadFlowResult result, boolean networkCacheUsed) {
        Map<String, String> metrics = result.getMetrics();
        BigDecimal sum = time(metrics, GLOBAL_NETWORK_LOADING_TIME)
                .add(time(metrics, GLOBAL_ENGINE_TIME))
                .add(time(metrics, GLOBAL_NETWORK_UPDATE_TIME))
                .add(time(metrics, GLOBAL_OTHER_TIME));
        assertEquals(0, time(metrics, GLOBAL_TOTAL_TIME).compareTo(sum));
        assertEquals(Boolean.toString(networkCacheUsed), metrics.get(GLOBAL_NETWORK_CACHE_USED));
        assertEquals(6, metrics.size());
    }

    private static void assertComponentTimesAndIterations(LoadFlowResult.ComponentResult componentResult) {
        Map<String, String> metrics = componentResult.getMetrics();
        BigDecimal engineTime = time(metrics, COMPONENT_ENGINE_TIME);
        BigDecimal solverTime = time(metrics, COMPONENT_SOLVER_TIME);
        assertTrue(solverTime.compareTo(engineTime) <= 0);

        int outerLoopIterations = Integer.parseInt(metrics.get(COMPONENT_OUTER_LOOP_ITERATIONS));
        int sumOuterLoopIterations = 0;
        BigDecimal sumOuterLoopSolverTime = BigDecimal.ZERO;
        BigDecimal sumOuterLoopCheckTime = BigDecimal.ZERO;
        for (String key : metrics.keySet()) {
            if (key.startsWith(COMPONENT_OUTER_LOOP_PREFIX) && key.endsWith(".iterations") && !key.equals(COMPONENT_OUTER_LOOP_ITERATIONS)) {
                String name = key.substring(COMPONENT_OUTER_LOOP_PREFIX.length(), key.length() - ".iterations".length());
                sumOuterLoopIterations += Integer.parseInt(metrics.get(key));
                sumOuterLoopCheckTime = sumOuterLoopCheckTime.add(time(metrics, componentOuterLoopCheckTimeKey(name)));
                sumOuterLoopSolverTime = sumOuterLoopSolverTime.add(time(metrics, componentOuterLoopSolverTimeKey(name)));
            }
        }
        assertEquals(outerLoopIterations, sumOuterLoopIterations);
        assertTrue(sumOuterLoopSolverTime.compareTo(solverTime) <= 0);
        BigDecimal voltageInitTime = time(metrics, COMPONENT_VOLTAGE_INIT_TIME);
        BigDecimal equationSystemCreationTime = time(metrics, COMPONENT_EQUATION_SYSTEM_CREATION_TIME);
        assertTrue(solverTime.add(sumOuterLoopCheckTime).add(voltageInitTime).add(equationSystemCreationTime).compareTo(engineTime) <= 0);
        assertEquals(outerLoopIterations > 0, metrics.containsKey(COMPONENT_OUTER_LOOP_LAST_UNSTABLE));
    }

    @ParameterizedTest
    @ValueSource(strings = {NewtonRaphsonFactory.NAME, FastDecoupledFactory.NAME})
    void testAc(String solverType) {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        parametersExt.setAcSolverType(solverType);
        parameters.setHvdcAcEmulation(false); // not supported by fast decoupled
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertGlobalMetrics(result, false);

        LoadFlowResult.ComponentResult componentResult = result.getComponentResults().getFirst();
        Map<String, String> metrics = componentResult.getMetrics();
        assertEquals(solverType, metrics.get(COMPONENT_SOLVER_TYPE));
        assertEquals("CONVERGED", metrics.get(COMPONENT_SOLVER_STATUS));
        double initialNorm = Double.parseDouble(metrics.get(COMPONENT_INITIAL_MISMATCH_NORM));
        double finalNorm = Double.parseDouble(metrics.get(COMPONENT_FINAL_MISMATCH_NORM));
        assertTrue(finalNorm < initialNorm);
        assertTrue(metrics.containsKey(componentOuterLoopIterationsKey(ReactiveLimitsOuterLoop.NAME)));
        assertComponentTimesAndIterations(componentResult);
    }

    @Test
    void testAcWithOuterLoopIterations() {
        Network network = IeeeCdfNetworkFactory.create14();
        // force reactive limits outer loop to switch a generator PV -> PQ
        network.getGenerator("B6-G").newMinMaxReactiveLimits().setMinQ(-1).setMaxQ(1).add();
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        Map<String, String> metrics = result.getComponentResults().getFirst().getMetrics();
        assertTrue(Integer.parseInt(metrics.get(componentOuterLoopIterationsKey(ReactiveLimitsOuterLoop.NAME))) > 0);
        assertNotNull(metrics.get(COMPONENT_OUTER_LOOP_LAST_UNSTABLE));
        assertComponentTimesAndIterations(result.getComponentResults().getFirst());
    }

    @Test
    void testDc() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        parameters.setDc(true);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertGlobalMetrics(result, false);

        LoadFlowResult.ComponentResult componentResult = result.getComponentResults().getFirst();
        Map<String, String> metrics = componentResult.getMetrics();
        assertFalse(metrics.containsKey(COMPONENT_SOLVER_TYPE));
        assertFalse(metrics.containsKey(COMPONENT_SOLVER_STATUS));
        assertFalse(metrics.containsKey(COMPONENT_INITIAL_MISMATCH_NORM));
        assertFalse(metrics.containsKey(COMPONENT_FINAL_MISMATCH_NORM));
        assertComponentTimesAndIterations(componentResult);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testNetworkCache(boolean dc) {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        parameters.setDc(dc);
        parametersExt.setNetworkCacheEnabled(true);

        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertGlobalMetrics(result, false);
        assertFalse(result.getComponentResults().getFirst().getMetrics().isEmpty());

        // modification: networks taken from cache, engine run
        network.getLoad("LOAD").setP0(610);
        result = loadFlowRunner.run(network, parameters);
        assertGlobalMetrics(result, true);
        assertComponentTimesAndIterations(result.getComponentResults().getFirst());

        // no modification: result reused from cache without engine run
        result = loadFlowRunner.run(network, parameters);
        assertGlobalMetrics(result, true);
        assertTrue(result.getComponentResults().getFirst().getMetrics().isEmpty());
    }
}
