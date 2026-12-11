/**
 * Copyright (c) 2026, Artelys (http://www.artelys.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow;

import com.google.common.base.Stopwatch;
import com.powsybl.openloadflow.ac.AcLoadFlowResult;
import com.powsybl.openloadflow.lf.AbstractLoadFlowResult;
import com.powsybl.openloadflow.lf.LoadFlowStats;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Keys of the metrics set by OpenLoadFlow in load flow results, and conversion of the engine statistics into metrics.
 * Times are in milliseconds, with a microsecond resolution.
 *
 * @author Damien Jeandemange {@literal <damien.jeandemange at artelys.com>}
 */
public final class OpenLoadFlowMetrics {

    public static final String GLOBAL_PREFIX = "na.olf.global.";
    public static final String COMPONENT_PREFIX = "na.olf.component.";
    public static final String OUTER_LOOP_PREFIX = COMPONENT_PREFIX + "outerLoop.";

    public static final String GLOBAL_TOTAL_TIME = GLOBAL_PREFIX + "totalTime";

    public static final String SOLVER_TYPE = COMPONENT_PREFIX + "solverType";
    public static final String SOLVER_STATUS = COMPONENT_PREFIX + "solverStatus";
    public static final String INITIAL_MISMATCH_NORM = COMPONENT_PREFIX + "initialMismatchNorm";
    public static final String FINAL_MISMATCH_NORM = COMPONENT_PREFIX + "finalMismatchNorm";
    public static final String ENGINE_TIME = COMPONENT_PREFIX + "engineTime";
    public static final String SOLVER_TIME = COMPONENT_PREFIX + "solverTime";
    public static final String VOLTAGE_INIT_TIME = COMPONENT_PREFIX + "voltageInitTime";
    public static final String OUTER_LOOP_ITERATIONS = OUTER_LOOP_PREFIX + "iterations";
    public static final String OUTER_LOOP_LAST_UNSTABLE = OUTER_LOOP_PREFIX + "lastUnstable";
    // per outer loop: OUTER_LOOP_PREFIX + <outer loop name> + one of the suffixes below
    public static final String ITERATIONS_SUFFIX = ".iterations";
    public static final String CHECK_TIME_SUFFIX = ".checkTime";
    public static final String SOLVER_TIME_SUFFIX = ".solverTime";

    private OpenLoadFlowMetrics() {
    }

    private static String toMillis(Stopwatch stopwatch) {
        return BigDecimal.valueOf(stopwatch.elapsed(TimeUnit.MICROSECONDS), 3).toPlainString();
    }

    static Map<String, String> buildGlobalMetrics(Stopwatch totalStopwatch) {
        return Map.of(GLOBAL_TOTAL_TIME, toMillis(totalStopwatch));
    }

    static Map<String, String> buildComponentMetrics(AbstractLoadFlowResult result) {
        LoadFlowStats stats = result.getStats().orElse(null);
        if (stats == null) { // no engine run: no calculation or network cache reused
            return Collections.emptyMap();
        }
        Map<String, String> metrics = new LinkedHashMap<>();
        if (result instanceof AcLoadFlowResult acResult) {
            metrics.put(SOLVER_TYPE, stats.getSolverType());
            metrics.put(SOLVER_STATUS, acResult.getSolverStatus().name());
            metrics.put(VOLTAGE_INIT_TIME, toMillis(stats.getVoltageInitStopwatch()));
        }
        if (!Double.isNaN(stats.getInitialMismatchNorm())) {
            metrics.put(INITIAL_MISMATCH_NORM, Double.toString(stats.getInitialMismatchNorm()));
        }
        if (!Double.isNaN(stats.getFinalMismatchNorm())) {
            metrics.put(FINAL_MISMATCH_NORM, Double.toString(stats.getFinalMismatchNorm()));
        }
        metrics.put(ENGINE_TIME, toMillis(stats.getEngineStopwatch()));
        metrics.put(SOLVER_TIME, toMillis(stats.getSolverStopwatch()));
        metrics.put(OUTER_LOOP_ITERATIONS, Integer.toString(result.getOuterLoopIterations()));
        if (stats.getLastUnstableOuterLoop() != null) {
            metrics.put(OUTER_LOOP_LAST_UNSTABLE, stats.getLastUnstableOuterLoop());
        }
        stats.getOuterLoopStats().forEach((name, olStats) -> {
            metrics.put(OUTER_LOOP_PREFIX + name + ITERATIONS_SUFFIX, Integer.toString(olStats.getIterations()));
            metrics.put(OUTER_LOOP_PREFIX + name + CHECK_TIME_SUFFIX, toMillis(olStats.getCheckStopwatch()));
            metrics.put(OUTER_LOOP_PREFIX + name + SOLVER_TIME_SUFFIX, toMillis(olStats.getSolverStopwatch()));
        });
        return metrics;
    }
}
