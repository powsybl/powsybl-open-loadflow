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
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Keys of the metrics set by OpenLoadFlow in {@link com.powsybl.loadflow.LoadFlowResult#getMetrics()} (global metrics)
 * and {@link com.powsybl.loadflow.LoadFlowResult.ComponentResult#getMetrics()} (component metrics),
 * and conversion of the raw statistics into these metrics.
 * <p>
 * Times are given in milliseconds, with a microsecond resolution.
 *
 * @author Damien Jeandemange {@literal <damien.jeandemange at artelys.com>}
 */
public final class OpenLoadFlowMetrics {

    public static final String PREFIX = "na.olf.";
    public static final String GLOBAL_PREFIX = PREFIX + "global.";
    public static final String COMPONENT_PREFIX = PREFIX + "component.";

    // global metrics
    public static final String GLOBAL_NETWORK_LOADING_TIME = GLOBAL_PREFIX + "networkLoadingTime";
    public static final String GLOBAL_ENGINE_TIME = GLOBAL_PREFIX + "engineTime";
    public static final String GLOBAL_NETWORK_UPDATE_TIME = GLOBAL_PREFIX + "networkUpdateTime";
    public static final String GLOBAL_OTHER_TIME = GLOBAL_PREFIX + "otherTime";
    public static final String GLOBAL_TOTAL_TIME = GLOBAL_PREFIX + "totalTime";
    public static final String GLOBAL_NETWORK_CACHE_USED = GLOBAL_PREFIX + "networkCacheUsed";

    // component metrics
    public static final String COMPONENT_SOLVER_TYPE = COMPONENT_PREFIX + "solverType";
    public static final String COMPONENT_SOLVER_STATUS = COMPONENT_PREFIX + "solverStatus";
    public static final String COMPONENT_INITIAL_MISMATCH_NORM = COMPONENT_PREFIX + "initialMismatchNorm";
    public static final String COMPONENT_FINAL_MISMATCH_NORM = COMPONENT_PREFIX + "finalMismatchNorm";
    public static final String COMPONENT_ENGINE_TIME = COMPONENT_PREFIX + "engineTime";
    public static final String COMPONENT_SOLVER_TIME = COMPONENT_PREFIX + "solverTime";
    public static final String COMPONENT_VOLTAGE_INIT_TIME = COMPONENT_PREFIX + "voltageInitTime";
    public static final String COMPONENT_EQUATION_SYSTEM_CREATION_TIME = COMPONENT_PREFIX + "equationSystemCreationTime";
    public static final String COMPONENT_OUTER_LOOP_PREFIX = COMPONENT_PREFIX + "outerLoop.";
    public static final String COMPONENT_OUTER_LOOP_ITERATIONS = COMPONENT_OUTER_LOOP_PREFIX + "iterations";
    public static final String COMPONENT_OUTER_LOOP_LAST_UNSTABLE = COMPONENT_OUTER_LOOP_PREFIX + "lastUnstable";

    private OpenLoadFlowMetrics() {
    }

    public static String componentOuterLoopIterationsKey(String outerLoopName) {
        return COMPONENT_OUTER_LOOP_PREFIX + Objects.requireNonNull(outerLoopName) + ".iterations";
    }

    public static String componentOuterLoopCheckTimeKey(String outerLoopName) {
        return COMPONENT_OUTER_LOOP_PREFIX + Objects.requireNonNull(outerLoopName) + ".checkTime";
    }

    public static String componentOuterLoopSolverTimeKey(String outerLoopName) {
        return COMPONENT_OUTER_LOOP_PREFIX + Objects.requireNonNull(outerLoopName) + ".solverTime";
    }

    private static long micros(Stopwatch stopwatch) {
        return stopwatch.elapsed(TimeUnit.MICROSECONDS);
    }

    private static String formatMillis(long micros) {
        return BigDecimal.valueOf(micros, 3).toPlainString();
    }

    static Map<String, String> buildGlobalMetrics(LoadFlowGlobalStats stats, Stopwatch totalStopwatch) {
        long networkLoading = micros(stats.getNetworkLoadingStopwatch());
        long engine = micros(stats.getEngineStopwatch());
        long networkUpdate = micros(stats.getNetworkUpdateStopwatch());
        long total = micros(totalStopwatch);
        // computed by difference so that total is exactly the sum of the other times
        long other = total - networkLoading - engine - networkUpdate;
        Map<String, String> metrics = new LinkedHashMap<>();
        metrics.put(GLOBAL_NETWORK_LOADING_TIME, formatMillis(networkLoading));
        metrics.put(GLOBAL_ENGINE_TIME, formatMillis(engine));
        metrics.put(GLOBAL_NETWORK_UPDATE_TIME, formatMillis(networkUpdate));
        metrics.put(GLOBAL_OTHER_TIME, formatMillis(other));
        metrics.put(GLOBAL_TOTAL_TIME, formatMillis(total));
        metrics.put(GLOBAL_NETWORK_CACHE_USED, Boolean.toString(stats.isNetworkCacheUsed()));
        return metrics;
    }

    static Map<String, String> buildComponentMetrics(AbstractLoadFlowResult result) {
        LoadFlowStats stats = result.getStats();
        if (!stats.isEngineRun()) {
            // no calculation, or result reused from network cache
            return Collections.emptyMap();
        }
        Map<String, String> metrics = new LinkedHashMap<>();
        stats.getSolverType().ifPresent(solverType -> metrics.put(COMPONENT_SOLVER_TYPE, solverType));
        if (result instanceof AcLoadFlowResult acResult) {
            metrics.put(COMPONENT_SOLVER_STATUS, acResult.getSolverStatus().name());
        }
        if (!Double.isNaN(stats.getInitialMismatchNorm())) {
            metrics.put(COMPONENT_INITIAL_MISMATCH_NORM, Double.toString(stats.getInitialMismatchNorm()));
        }
        if (!Double.isNaN(stats.getFinalMismatchNorm())) {
            metrics.put(COMPONENT_FINAL_MISMATCH_NORM, Double.toString(stats.getFinalMismatchNorm()));
        }
        metrics.put(COMPONENT_ENGINE_TIME, formatMillis(micros(stats.getEngineStopwatch())));
        metrics.put(COMPONENT_SOLVER_TIME, formatMillis(micros(stats.getSolverStopwatch())));
        metrics.put(COMPONENT_VOLTAGE_INIT_TIME, formatMillis(micros(stats.getVoltageInitStopwatch())));
        metrics.put(COMPONENT_EQUATION_SYSTEM_CREATION_TIME, formatMillis(micros(stats.getEquationSystemCreationStopwatch())));
        metrics.put(COMPONENT_OUTER_LOOP_ITERATIONS, Integer.toString(result.getOuterLoopIterations()));
        stats.getLastUnstableOuterLoop().ifPresent(name -> metrics.put(COMPONENT_OUTER_LOOP_LAST_UNSTABLE, name));
        stats.getOuterLoopStats().forEach((name, outerLoopStats) -> {
            metrics.put(componentOuterLoopIterationsKey(name), Integer.toString(outerLoopStats.getIterations()));
            metrics.put(componentOuterLoopCheckTimeKey(name), formatMillis(micros(outerLoopStats.getCheckStopwatch())));
            metrics.put(componentOuterLoopSolverTimeKey(name), formatMillis(micros(outerLoopStats.getSolverStopwatch())));
        });
        return metrics;
    }
}
