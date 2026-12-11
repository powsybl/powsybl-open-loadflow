/**
 * Copyright (c) 2019, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.dc;

import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.na.commons.PerUnit;
import com.powsybl.na.network.LfNetwork;
import com.powsybl.openloadflow.lf.AbstractLoadFlowResult;
import com.powsybl.openloadflow.lf.LoadFlowStats;
import com.powsybl.openloadflow.lf.outerloop.OuterLoopResult;
import com.powsybl.openloadflow.lf.outerloop.OuterLoopStatus;

import java.util.Collections;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class DcLoadFlowResult extends AbstractLoadFlowResult {

    private final boolean solverSuccess;

    public static DcLoadFlowResult createNoCalculationResult(LfNetwork network) {
        return new DcLoadFlowResult(network, 0, false, OuterLoopResult.stable(), Double.NaN, Double.NaN);
    }

    public DcLoadFlowResult(LfNetwork network, int outerLoopIterations, boolean solverSuccess, OuterLoopResult outerLoopResult, double slackBusActivePowerMismatch, double distributedActivePower) {
        this(network, outerLoopIterations, solverSuccess, outerLoopResult, slackBusActivePowerMismatch, distributedActivePower, new LoadFlowStats());
    }

    public DcLoadFlowResult(LfNetwork network, int outerLoopIterations, boolean solverSuccess, OuterLoopResult outerLoopResult,
                            double slackBusActivePowerMismatch, double distributedActivePower, LoadFlowStats stats) {
        super(network,
                // DC load flow does not support AC-DC network. Thus, there is only one synchronous network in the LfNetwork
                Collections.singletonMap(network.getSynchronousNetworks().getFirst().getNumSC(), slackBusActivePowerMismatch),
                outerLoopIterations,
                outerLoopResult,
                Collections.singletonMap(network.getSynchronousNetworks().getFirst().getNumSC(), distributedActivePower),
                stats
        );
        this.solverSuccess = solverSuccess;
    }

    @Override
    public boolean isSuccess() {
        return solverSuccess && getOuterLoopResult().status() == OuterLoopStatus.STABLE;
    }

    @Override
    public Status toComponentResultStatus() {
        if (network.getValidity() != LfNetwork.Validity.VALID) {
            return new Status(LoadFlowResult.ComponentResult.Status.NO_CALCULATION, network.getValidity().toString());
        }
        if (getOuterLoopResult().status() == OuterLoopStatus.UNSTABLE) {
            return new Status(LoadFlowResult.ComponentResult.Status.MAX_ITERATION_REACHED, "Reached outer loop max iterations limit. Last outer loop name: " + getOuterLoopResult().outerLoopName());
        } else if (getOuterLoopResult().status() == OuterLoopStatus.FAILED) {
            return new Status(LoadFlowResult.ComponentResult.Status.FAILED, "Outer loop '" + getOuterLoopResult().outerLoopName() + "' failed: " + getOuterLoopResult().statusText());
        }
        if (solverSuccess) {
            return new Status(LoadFlowResult.ComponentResult.Status.CONVERGED, "Converged");
        }
        return new Status(LoadFlowResult.ComponentResult.Status.FAILED, "Solver Failed");
    }

    @Override
    public String toString() {
        return "DcLoadFlowResult(outerLoopIterations=" + outerLoopIterations
                + ", solverSuccess=" + solverSuccess
                + ", outerLoopStatus=" + outerLoopResult.status()
                // DC load flow does not support AC-DC network. Thus, there is only one synchronous network in the LfNetwork
                + ", slackBusActivePowerMismatch=" + slackBusActivePowerMismatch.get(network.getSynchronousNetworks().getFirst().getNumSC()) * PerUnit.SB
                + ", distributedActivePower=" + distributedActivePower.get(network.getSynchronousNetworks().getFirst().getNumSC()) * PerUnit.SB
                + ")";
    }
}
