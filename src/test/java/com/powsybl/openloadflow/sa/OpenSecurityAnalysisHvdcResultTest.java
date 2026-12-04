/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sa;

import com.powsybl.contingency.Contingency;
import com.powsybl.contingency.ContingencyContext;
import com.powsybl.iidm.network.HvdcLine;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.extensions.HvdcAngleDroopActivePowerControlAdder;
import com.powsybl.loadflow.LoadFlow;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.openloadflow.CommonTestConfig;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.network.HvdcNetworkFactory;
import com.powsybl.openloadflow.network.SlackBusSelectionMode;
import com.powsybl.security.SecurityAnalysisResult;
import com.powsybl.security.monitor.StateMonitor;
import com.powsybl.security.results.HvdcResult;
import com.powsybl.security.results.PostContingencyResult;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The active power of a monitored HVDC line in AC emulation given by a security analysis must be the one a load flow
 * writes in the network, in the base case and after each contingency.
 *
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
class OpenSecurityAnalysisHvdcResultTest extends AbstractOpenSecurityAnalysisTest {

    OpenSecurityAnalysisHvdcResultTest(CommonTestConfig commonTestConfig) {
        super(commonTestConfig);
    }

    private static Network createNetwork() {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        network.getHvdcLine("hvdc34").newExtension(HvdcAngleDroopActivePowerControlAdder.class)
                .withDroop(180)
                .withP0(0.f)
                .withEnabled(true)
                .add();
        network.getGeneratorStream().forEach(generator -> generator.setMaxP(10));
        return network;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testHvdcResults(boolean dc) {
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDc(dc)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX)
                .setHvdcAcEmulation(true);
        OpenLoadFlowParameters.create(parameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.MOST_MESHED);

        List<Contingency> contingencies = List.of(Contingency.line("l12"), Contingency.line("l46"), Contingency.generator("g1"));
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of(), Set.of(), Set.of(), Set.of("hvdc34")));

        // in AC the security analysis and the load flow do not start from the same point: they only agree up to the
        // convergence tolerance of the Newton-Raphson (the same difference is observed on the flows of the lines)
        double tolerance = dc ? 1e-6 : 2e-2;

        Network network = createNetwork();
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        // base case
        Network reference = createNetwork();
        assertTrue(LoadFlow.find("OpenLoadFlow").run(reference, parameters).isFullyConverged());
        assertSameAsNetwork(reference, result.getPreContingencyResult().getNetworkResult().getHvdcResult("hvdc34"), tolerance);
        double baseCaseP1 = reference.getHvdcLine("hvdc34").getConverterStation1().getTerminal().getP();
        assertTrue(Math.abs(baseCaseP1) > 1e-3, "the HVDC line must carry power for the test to be meaningful");

        // after each contingency: same as a load flow on the network on which the contingency is applied
        for (Contingency contingency : contingencies) {
            Network modified = createNetwork();
            contingency.toModification().apply(modified);
            assertTrue(LoadFlow.find("OpenLoadFlow").run(modified, parameters).isFullyConverged());
            PostContingencyResult postContingencyResult = getPostContingencyResult(result, contingency.getId());
            assertSameAsNetwork(modified, postContingencyResult.getNetworkResult().getHvdcResult("hvdc34"), tolerance);
        }
    }

    private static void assertSameAsNetwork(Network network, HvdcResult hvdcResult, double tolerance) {
        assertNotNull(hvdcResult);
        HvdcLine hvdcLine = network.getHvdcLine("hvdc34");
        assertEquals(hvdcLine.getConverterStation1().getTerminal().getP(), hvdcResult.getP1(), tolerance);
        assertEquals(hvdcLine.getConverterStation2().getTerminal().getP(), hvdcResult.getP2(), tolerance);
    }
}
