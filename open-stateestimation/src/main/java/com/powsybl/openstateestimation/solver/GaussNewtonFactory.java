/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation.solver;

import com.powsybl.na.equations.JacobianMatrix;
import com.powsybl.na.equations.ac.AcEquationType;
import com.powsybl.na.equations.ac.AcVariableType;

import java.util.Objects;

/**
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public class GaussNewtonFactory implements WlsSolverFactory {

    public static final String NAME = "GAUSS_NEWTON";

    private final GainFactorization.Factory gainFactorizationFactory;

    public GaussNewtonFactory() {
        this(LuGainFactorization::new);
    }

    public GaussNewtonFactory(GainFactorization.Factory gainFactorizationFactory) {
        this.gainFactorizationFactory = Objects.requireNonNull(gainFactorizationFactory);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public WlsSolver create(WlsProblem problem, JacobianMatrix<AcVariableType, AcEquationType> jacobian, WlsParameters parameters) {
        return new GaussNewton(problem, jacobian, parameters, gainFactorizationFactory);
    }
}
