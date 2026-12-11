/**
 * Copyright (c) 2026, Artelys (http://www.artelys.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.lf;

import com.google.common.base.Stopwatch;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Raw statistics collected by a load flow engine run. Converted to metrics by the load flow provider only.
 *
 * @author Damien Jeandemange {@literal <damien.jeandemange at artelys.com>}
 */
public class LoadFlowStats {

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

    private String solverType;

    private final Stopwatch engineStopwatch = Stopwatch.createUnstarted();

    private final Stopwatch solverStopwatch = Stopwatch.createUnstarted();

    private final Stopwatch voltageInitStopwatch = Stopwatch.createUnstarted();

    private final Map<String, OuterLoopStats> outerLoopStats = new LinkedHashMap<>();

    private String lastUnstableOuterLoop;

    private double initialMismatchNorm = Double.NaN;

    private double finalMismatchNorm = Double.NaN;

    public String getSolverType() {
        return solverType;
    }

    public void setSolverType(String solverType) {
        this.solverType = solverType;
    }

    public Stopwatch getEngineStopwatch() {
        return engineStopwatch;
    }

    public Stopwatch getSolverStopwatch() {
        return solverStopwatch;
    }

    public Stopwatch getVoltageInitStopwatch() {
        return voltageInitStopwatch;
    }

    public OuterLoopStats getOuterLoopStats(String outerLoopName) {
        return outerLoopStats.computeIfAbsent(outerLoopName, k -> new OuterLoopStats());
    }

    public Map<String, OuterLoopStats> getOuterLoopStats() {
        return outerLoopStats;
    }

    public String getLastUnstableOuterLoop() {
        return lastUnstableOuterLoop;
    }

    public void setLastUnstableOuterLoop(String lastUnstableOuterLoop) {
        this.lastUnstableOuterLoop = lastUnstableOuterLoop;
    }

    public double getInitialMismatchNorm() {
        return initialMismatchNorm;
    }

    public double getFinalMismatchNorm() {
        return finalMismatchNorm;
    }

    /**
     * To be called after each solver run: initial norm is kept from the first run, final norm from the last one.
     */
    public void updateMismatchNorms(double runInitialMismatchNorm, double runFinalMismatchNorm) {
        if (Double.isNaN(initialMismatchNorm)) {
            initialMismatchNorm = runInitialMismatchNorm;
        }
        finalMismatchNorm = runFinalMismatchNorm;
    }
}
