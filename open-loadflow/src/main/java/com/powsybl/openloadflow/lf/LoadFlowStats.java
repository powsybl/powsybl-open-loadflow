/**
 * Copyright (c) 2026, Artelys (http://www.artelys.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.lf;

import com.google.common.base.Stopwatch;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Raw statistics collected by a load flow engine run on one {@link com.powsybl.na.network.LfNetwork}.
 * Only counters and {@link Stopwatch}es: cheap enough to be always collected, including in security and sensitivity
 * analyses which simply ignore them. Conversion to user-facing metrics is done by the load flow provider only.
 *
 * @author Damien Jeandemange {@literal <damien.jeandemange at artelys.com>}
 */
public class LoadFlowStats {

    /**
     * Statistics of one outer loop.
     */
    public static final class OuterLoopStats {

        private int iterations = 0;

        private final Stopwatch checkStopwatch = Stopwatch.createUnstarted();

        private final Stopwatch solverStopwatch = Stopwatch.createUnstarted();

        public int getIterations() {
            return iterations;
        }

        public void incrementIterations() {
            iterations++;
        }

        public Stopwatch getCheckStopwatch() {
            return checkStopwatch;
        }

        public Stopwatch getSolverStopwatch() {
            return solverStopwatch;
        }
    }

    private boolean engineRun = false;

    private String solverType;

    private final Stopwatch engineStopwatch = Stopwatch.createUnstarted();

    private final Stopwatch solverStopwatch = Stopwatch.createUnstarted();

    private final Stopwatch voltageInitStopwatch = Stopwatch.createUnstarted();

    private final Stopwatch equationSystemCreationStopwatch = Stopwatch.createUnstarted();

    private final Map<String, OuterLoopStats> outerLoopStats = new LinkedHashMap<>();

    private String lastUnstableOuterLoop;

    private double initialMismatchNorm = Double.NaN;

    private double finalMismatchNorm = Double.NaN;

    /**
     * @return true if statistics have been collected by an engine run, false if the result was built without running
     * the engine (no calculation, network cache unchanged...).
     */
    public boolean isEngineRun() {
        return engineRun;
    }

    public void setEngineRun(boolean engineRun) {
        this.engineRun = engineRun;
    }

    public Optional<String> getSolverType() {
        return Optional.ofNullable(solverType);
    }

    public void setSolverType(String solverType) {
        this.solverType = solverType;
    }

    /**
     * Stopwatch measuring the whole engine run.
     */
    public Stopwatch getEngineStopwatch() {
        return engineStopwatch;
    }

    /**
     * Stopwatch measuring all solver runs (initial run and outer loops re-runs).
     */
    public Stopwatch getSolverStopwatch() {
        return solverStopwatch;
    }

    /**
     * Stopwatch measuring the voltage initialization preparing the initial state of the first solver run.
     */
    public Stopwatch getVoltageInitStopwatch() {
        return voltageInitStopwatch;
    }

    /**
     * Stopwatch measuring the creation of the equation system and related vectors and matrix objects.
     * Close to 0 when the load flow context, and thus its equation system, is reused.
     */
    public Stopwatch getEquationSystemCreationStopwatch() {
        return equationSystemCreationStopwatch;
    }

    /**
     * Get or create statistics of an outer loop. Outer loops are kept in insertion order.
     */
    public OuterLoopStats getOrCreateOuterLoopStats(String outerLoopName) {
        Objects.requireNonNull(outerLoopName);
        return outerLoopStats.computeIfAbsent(outerLoopName, k -> new OuterLoopStats());
    }

    public Map<String, OuterLoopStats> getOuterLoopStats() {
        return Collections.unmodifiableMap(outerLoopStats);
    }

    public Optional<String> getLastUnstableOuterLoop() {
        return Optional.ofNullable(lastUnstableOuterLoop);
    }

    public void setLastUnstableOuterLoop(String lastUnstableOuterLoop) {
        this.lastUnstableOuterLoop = lastUnstableOuterLoop;
    }

    /**
     * Mismatch norm at the first iteration of the first solver run, NaN if not available.
     */
    public double getInitialMismatchNorm() {
        return initialMismatchNorm;
    }

    public void setInitialMismatchNorm(double initialMismatchNorm) {
        this.initialMismatchNorm = initialMismatchNorm;
    }

    /**
     * Mismatch norm at the last iteration of the last solver run, NaN if not available.
     */
    public double getFinalMismatchNorm() {
        return finalMismatchNorm;
    }

    public void setFinalMismatchNorm(double finalMismatchNorm) {
        this.finalMismatchNorm = finalMismatchNorm;
    }
}
