/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.reduction;

import com.powsybl.iidm.network.Network;
import com.powsybl.math.matrix.MatrixFactory;

import java.util.*;

/**
 * A network reduction by Ward equivalent.
 *
 * @author Romain Courtier {@literal <romain.courtier at rte-france.com>}
 */
public final class WardReduction {

    private WardReduction() {
    }

    /**
     * Reduce the provided network using Ward equivalent based on specified reduction parameters.
     *
     * @param network the {@link Network} to be reduced
     * @param parameters the {@link WardReductionParameters} specifying the reduction process
     * @return The {@link ReductionEngine.ReductionChanges} applied to the network
     */
    public static ReductionEngine.ReductionChanges reduce(Network network, WardReductionParameters parameters, MatrixFactory matrixFactory) {
        Objects.requireNonNull(network);
        Objects.requireNonNull(parameters);

        // Compute internal, boundary and external zones
        ZoneDecomposition zones = ZoneDecomposition.decompose(network, parameters.getInternalVoltageLevelIds(), parameters.getLoadFlowParameters(), matrixFactory);

        // Calculate the Ward equivalent
        WardEquivalent wardEquivalent = WardEquivalent.calculate(zones, parameters.getEquivalentType(), matrixFactory);

        // Reduce the network with equivalents
        return ReductionEngine.reduce(wardEquivalent, parameters.getEquivalentSuffix());
    }

}
