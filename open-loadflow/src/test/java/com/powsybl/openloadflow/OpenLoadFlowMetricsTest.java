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
import com.powsybl.openloadflow.ac.outerloop.DistributedSlackOuterLoop;
import com.powsybl.openloadflow.ac.outerloop.ReactiveLimitsOuterLoop;
import com.powsybl.openloadflow.ac.solver.FastDecoupledFactory;
import com.powsybl.openloadflow.ac.solver.NewtonRaphsonFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.Set;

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

    private Map<String, String> runAndGetComponentMetrics(Network network) {
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertEquals(Set.of(GLOBAL_TOTAL_TIME), result.getMetrics().keySet());
        return result.getComponentResults().getFirst().getMetrics();
    }

    @ParameterizedTest
    @ValueSource(strings = {NewtonRaphsonFactory.NAME, FastDecoupledFactory.NAME})
    void testAc(String solverType) {
        Network network = IeeeCdfNetworkFactory.create14();
        // force reactive limits outer loop to switch a generator PV -> PQ
        network.getGenerator("B6-G").newMinMaxReactiveLimits().setMinQ(-1).setMaxQ(1).add();
        parametersExt.setAcSolverType(solverType);
        parameters.setHvdcAcEmulation(false); // not supported by fast decoupled

        Map<String, String> metrics = runAndGetComponentMetrics(network);
        assertEquals(solverType, metrics.get(SOLVER_TYPE));
        assertEquals("CONVERGED", metrics.get(SOLVER_STATUS));
        assertTrue(Double.parseDouble(metrics.get(FINAL_MISMATCH_NORM)) < Double.parseDouble(metrics.get(INITIAL_MISMATCH_NORM)));
        assertTrue(metrics.containsKey(ENGINE_TIME));
        assertTrue(metrics.containsKey(SOLVER_TIME));
        assertTrue(metrics.containsKey(VOLTAGE_INIT_TIME));
        int reactiveLimitsIterations = Integer.parseInt(metrics.get(OUTER_LOOP_PREFIX + ReactiveLimitsOuterLoop.NAME + ITERATIONS_SUFFIX));
        int distributedSlackIterations = Integer.parseInt(metrics.get(OUTER_LOOP_PREFIX + DistributedSlackOuterLoop.NAME + ITERATIONS_SUFFIX));
        assertTrue(reactiveLimitsIterations > 0);
        assertEquals(Integer.parseInt(metrics.get(OUTER_LOOP_ITERATIONS)), reactiveLimitsIterations + distributedSlackIterations);
        assertNotNull(metrics.get(OUTER_LOOP_LAST_UNSTABLE));
        assertTrue(metrics.containsKey(OUTER_LOOP_PREFIX + ReactiveLimitsOuterLoop.NAME + CHECK_TIME_SUFFIX));
        assertTrue(metrics.containsKey(OUTER_LOOP_PREFIX + ReactiveLimitsOuterLoop.NAME + SOLVER_TIME_SUFFIX));
    }

    @Test
    void testDc() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        parameters.setDc(true);

        Map<String, String> metrics = runAndGetComponentMetrics(network);
        assertEquals(Set.of(ENGINE_TIME, SOLVER_TIME, OUTER_LOOP_ITERATIONS), metrics.keySet());
        assertEquals("0", metrics.get(OUTER_LOOP_ITERATIONS));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testNetworkCacheWithoutModification(boolean dc) {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        parameters.setDc(dc);
        parametersExt.setNetworkCacheEnabled(true);

        assertFalse(runAndGetComponentMetrics(network).isEmpty());
        // no modification: result reused from cache without engine run
        assertTrue(runAndGetComponentMetrics(network).isEmpty());
    }
}
