/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation.solver;

import com.powsybl.math.matrix.Matrix;

/**
 * The gain matrix {@code G = H^T W H} at one state, factorized so that systems {@code G x = b} can
 * be solved. A solver uses it for the step of an iteration, and the estimator for the accuracy of
 * the result.
 *
 * <p>When the gain matrix is singular, a {@code MatrixException} is thrown, either by
 * {@link Factory#factorize} or by the first call to {@link #solve}.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public interface GainFactorization extends AutoCloseable {

    @FunctionalInterface
    interface Factory {

        /**
         * @param scaledJacobian the matrix {@code W^(1/2) H^T} built by {@link WlsProblem#scaleJacobian}.
         *                       The gain matrix is this matrix times its transpose
         * @return the factorization, which the caller must close
         */
        GainFactorization factorize(Matrix scaledJacobian);
    }

    /** Solves {@code G x = b} in place. */
    void solve(double[] b);

    Matrix getGainMatrix();

    @Override
    void close();
}
