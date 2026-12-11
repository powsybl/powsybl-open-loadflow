/**
 * Copyright (c) 2019, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac.solver;

import java.util.Map;
import java.util.Objects;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class AcSolverResult {

    private final int iterations;

    private final AcSolverStatus status;

    private final Map<Integer, Double> slackBusActivePowerMismatch;

    private final double initialMismatchNorm;

    private final double finalMismatchNorm;

    public AcSolverResult(AcSolverStatus status, int iterations, Map<Integer, Double> slackBusActivePowerMismatch) {
        this(status, iterations, slackBusActivePowerMismatch, Double.NaN, Double.NaN);
    }

    /**
     * @param initialMismatchNorm equations mismatch norm before the first iteration, NaN if not available
     * @param finalMismatchNorm equations mismatch norm after the last iteration, NaN if not available
     */
    public AcSolverResult(AcSolverStatus status, int iterations, Map<Integer, Double> slackBusActivePowerMismatch,
                          double initialMismatchNorm, double finalMismatchNorm) {
        if (iterations < 0) {
            throw new IllegalArgumentException("Invalid iteration value: " + iterations);
        }
        this.status = Objects.requireNonNull(status);
        this.iterations = iterations;
        this.slackBusActivePowerMismatch = slackBusActivePowerMismatch;
        this.initialMismatchNorm = initialMismatchNorm;
        this.finalMismatchNorm = finalMismatchNorm;
    }

    public AcSolverStatus getStatus() {
        return status;
    }

    public int getIterations() {
        return iterations;
    }

    public Map<Integer, Double> getSlackBusActivePowerMismatch() {
        return slackBusActivePowerMismatch;
    }

    public double getInitialMismatchNorm() {
        return initialMismatchNorm;
    }

    public double getFinalMismatchNorm() {
        return finalMismatchNorm;
    }
}
