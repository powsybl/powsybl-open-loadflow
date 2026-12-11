/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow;

import com.powsybl.commons.report.ReportNode;
import com.powsybl.iidm.network.Network;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.na.network.LfNetwork;
import com.powsybl.na.network.LfTopoConfig;
import com.powsybl.na.network.impl.LfNetworkList;
import com.powsybl.na.network.impl.Networks;
import com.powsybl.openloadflow.ac.AcLoadFlowContext;
import com.powsybl.openloadflow.ac.AcLoadFlowEngine;
import com.powsybl.openloadflow.ac.AcLoadFlowParameters;
import com.powsybl.openloadflow.ac.AcLoadFlowResult;
import com.powsybl.openloadflow.ac.solver.AcSolverStatus;
import com.powsybl.openloadflow.lf.outerloop.OuterLoopResult;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class AcLoadFlowFromCache extends AbstractLoadFlowFromCache<AcLoadFlowParameters> {

    public AcLoadFlowFromCache(Network network, LoadFlowParameters parameters, OpenLoadFlowParameters parametersExt,
                               AcLoadFlowParameters acParameters, ReportNode reportNode) {
        super(network, parameters, parametersExt, acParameters, reportNode);
    }

    private List<NetworkCache.AcLfValue> initValues(NetworkCache.Entry<NetworkCache.LfInput, NetworkCache.AcLfValue> entry) {
        List<NetworkCache.AcLfValue> values;
        LfTopoConfig topoConfig = new LfTopoConfig();
        configureTopoConfig(topoConfig);

        // Because of caching, we only need to switch back to working variant but not to remove the variant, thus
        // WorkingVariantReverter is used instead of DefaultVariantCleaner
        try (LfNetworkList lfNetworkList = Networks.loadWithReconnectableElements(network, topoConfig, acOrDcParameters.getNetworkParameters(),
                new LfNetworkList.VariantCloner(network), LfNetworkList.WorkingVariantReverter::new, reportNode)) {
            values = lfNetworkList.getList()
                    .stream()
                    .map(n -> new NetworkCache.AcLfValue(new AcLoadFlowContext(n, acOrDcParameters)))
                    .toList();
            entry.setValues(values);
            LfNetworkList.VariantCleaner variantCleaner = lfNetworkList.getVariantCleaner();
            if (variantCleaner != null) {
                entry.setVariantCleaner(new LfNetworkList.DefaultVariantCleaner(network, entry.getWorkingVariantId(), variantCleaner.getTmpVariantId()));
            }
        }
        return values;
    }

    private static AcLoadFlowResult run(NetworkCache.AcLfValue value) {
        if (value.getNetwork().getValidity() != LfNetwork.Validity.VALID) {
            return AcLoadFlowResult.createNoCalculationResult(value.getNetwork());
        }
        if (value.isNetworkUpdated()) {
            AcLoadFlowResult result = new AcLoadFlowEngine(value.getContext())
                    .run();
            value.setNetworkUpdated(false);
            if (value.isTopologyUpdated()) {
                value.getNetwork().getConnectivity().undoTemporaryChanges();
                value.setTopologyUpdated(false);
            }
            return result;
        }

        Map<Integer, Double> slackBusActivePowerMismatch = new TreeMap<>();
        Map<Integer, Double> distributedActivePower = new TreeMap<>();
        value.getNetwork().getSynchronousNetworks().forEach(lfScNetwork -> {
            slackBusActivePowerMismatch.put(lfScNetwork.getNumSC(), 0d);
            distributedActivePower.put(lfScNetwork.getNumSC(), 0d);
        });
        return new AcLoadFlowResult(value.getNetwork(), 0, 0, AcSolverStatus.CONVERGED, OuterLoopResult.stable(), slackBusActivePowerMismatch, distributedActivePower);
    }

    List<AcLoadFlowResult> run(LoadFlowGlobalStats globalStats) {
        globalStats.getNetworkLoadingStopwatch().start();
        List<NetworkCache.AcLfValue> values;
        try {
            NetworkCache.Entry<NetworkCache.LfInput, NetworkCache.AcLfValue> entry = NetworkCache.AC_LF_INSTANCE.get(network, new NetworkCache.LfInput(parameters));
            values = entry.getValues();
            globalStats.setNetworkCacheUsed(values != null);
            if (values == null) {
                values = initValues(entry);
            }
        } finally {
            globalStats.getNetworkLoadingStopwatch().stop();
        }
        globalStats.getEngineStopwatch().start();
        try {
            return values.stream()
                    .map(AcLoadFlowFromCache::run)
                    .collect(Collectors.toList());
        } finally {
            globalStats.getEngineStopwatch().stop();
        }
    }
}
