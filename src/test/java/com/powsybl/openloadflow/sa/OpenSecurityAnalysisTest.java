/*
 * Copyright (c) 2020-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sa;

import com.google.common.collect.ImmutableList;
import com.powsybl.action.Action;
import com.powsybl.action.LoadActionBuilder;
import com.powsybl.action.TerminalsConnectionAction;
import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.commons.test.PowsyblTestReportResourceBundle;
import com.powsybl.commons.test.TestUtil;
import com.powsybl.contingency.*;
import com.powsybl.contingency.strategy.OperatorStrategy;
import com.powsybl.contingency.strategy.condition.TrueCondition;
import com.powsybl.contingency.violations.*;
import com.powsybl.ieeecdf.converter.IeeeCdfNetworkFactory;
import com.powsybl.iidm.criteria.AtLeastOneNominalVoltageCriterion;
import com.powsybl.iidm.criteria.IdentifiableCriterion;
import com.powsybl.iidm.criteria.NetworkElementCriterion;
import com.powsybl.iidm.criteria.NetworkElementIdListCriterion;
import com.powsybl.iidm.criteria.VoltageInterval;
import com.powsybl.iidm.criteria.duration.AllTemporaryDurationCriterion;
import com.powsybl.iidm.criteria.duration.EqualityTemporaryDurationCriterion;
import com.powsybl.iidm.criteria.duration.IntervalTemporaryDurationCriterion;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.extensions.HvdcAngleDroopActivePowerControlAdder;
import com.powsybl.iidm.network.extensions.LoadDetail;
import com.powsybl.iidm.network.extensions.LoadDetailAdder;
import com.powsybl.iidm.network.extensions.StandbyAutomatonAdder;
import com.powsybl.iidm.network.regulation.RegulationMode;
import com.powsybl.iidm.network.test.EurostagTutorialExample1Factory;
import com.powsybl.iidm.network.test.FourSubstationsNodeBreakerFactory;
import com.powsybl.iidm.network.test.SecurityAnalysisTestNetworkFactory;
import com.powsybl.loadflow.LoadFlow;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.loadflow.LoadFlowRunParameters;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.ac.AcLoadFlowResult;
import com.powsybl.openloadflow.ac.outerloop.DistributedSlackOuterLoop;
import com.powsybl.openloadflow.ac.solver.AcSolverStatus;
import com.powsybl.openloadflow.ac.solver.NewtonRaphsonStoppingCriteriaType;
import com.powsybl.openloadflow.lf.PowsyblOpenLoadFlowReportResourceBundle;
import com.powsybl.openloadflow.lf.outerloop.OuterLoopResult;
import com.powsybl.openloadflow.lf.outerloop.OuterLoopStatus;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.network.impl.LfNetworkList;
import com.powsybl.openloadflow.network.impl.Networks;
import com.powsybl.openloadflow.network.impl.OlfBranchResult;
import com.powsybl.openloadflow.network.impl.OlfThreeWindingsTransformerResult;
import com.powsybl.openloadflow.sa.extensions.ContingencyLoadFlowParameters;
import com.powsybl.openloadflow.test.CommonTestConfig;
import com.powsybl.openloadflow.test.LoadFlowAssert;
import com.powsybl.openloadflow.test.networks.*;
import com.powsybl.security.LimitViolationsResult;
import com.powsybl.security.PostContingencyComputationStatus;
import com.powsybl.security.SecurityAnalysisParameters;
import com.powsybl.security.SecurityAnalysisResult;
import com.powsybl.security.comparator.LimitViolationComparator;
import com.powsybl.security.limitscaling.LimitScaling;
import com.powsybl.security.monitor.StateMonitor;
import com.powsybl.security.results.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.StringWriter;
import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.google.common.collect.testing.Helpers.assertEmpty;
import static com.powsybl.openloadflow.test.LoadFlowAssert.*;
import static com.powsybl.openloadflow.test.networks.ZeroImpedanceNetworkFactory.createWith3BusesNonImpedantSubNetwork;
import static com.powsybl.openloadflow.test.networks.ZeroImpedanceNetworkFactory.createWithNonImpedantThreeWindingsTransformer;
import static java.util.Collections.emptySet;
import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
class OpenSecurityAnalysisTest extends AbstractOpenSecurityAnalysisTest {

    private final LimitViolationComparator limitViolationComparator = new LimitViolationComparator();

    OpenSecurityAnalysisTest(CommonTestConfig commonTestConfig) {
        super(commonTestConfig);
    }

    @Test
    void testCurrentLimitViolations() {
        Network network = createNodeBreakerNetwork();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_1");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        List<Contingency> contingencies = Stream.of("L1", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .collect(Collectors.toList());
        contingencies.add(new Contingency("LD", new LoadContingency("LD")));

        contingencies.add(new Contingency("BBS2", new BusbarSectionContingency("BBS2")));

        StateMonitor stateMonitor = new StateMonitor(ContingencyContext.all(), Collections.emptySet(),
                network.getVoltageLevelStream().map(Identifiable::getId).collect(Collectors.toSet()), Collections.emptySet());

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, List.of(stateMonitor), securityAnalysisParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(0, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(2, result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(0, result.getPostContingencyResults().get(0).getConnectivityResult().getDisconnectedLoadActivePower());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(1).getStatus());
        assertEquals(2, result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(0, result.getPostContingencyResults().get(1).getConnectivityResult().getDisconnectedLoadActivePower());
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "LD");
        assertEquals(600, postContingencyResult.getConnectivityResult().getDisconnectedLoadActivePower());
        assertEquals(398.0, postContingencyResult.getNetworkResult().getBusResult("BBS2").getV(), LoadFlowAssert.DELTA_V);

        assertEquals(603.77, getPostContingencyResult(result, "BBS2").getConnectivityResult().getDisconnectedGenerationActivePower());
    }

    @Test
    void testCurrentLimitViolations2() {
        Network network = createNodeBreakerNetwork();
        network.getLine("L1").getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(200));

        List<Contingency> contingencies = List.of(new Contingency("L2", new BranchContingency("L2")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(1, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(1, result.getPostContingencyResults().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(2, result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().size());
    }

    @Test
    void testMultipleSelectedCurrentLimitViolations() {
        Network network = createNodeBreakerNetwork();
        network.getLine("L1").getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(200));
        network.getLine("L1").getOrCreateSelectedOperationalLimitsGroup1("ADDITIONAL_OPERATIONAL_LIMITS_GROUP").newCurrentLimits()
                .setPermanentLimit(300)
                .beginTemporaryLimit()
                .setName("60")
                .setAcceptableDuration(60)
                .setValue(450)
                .endTemporaryLimit()
                .add();
        network.getLine("L1").addSelectedOperationalLimitsGroups(TwoSides.ONE, "DEFAULT"); // also selects DEFAULT operational limits group
        List<Contingency> contingencies = List.of(new Contingency("L2", new BranchContingency("L2")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(2, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        LimitViolation limitViolation0 = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().get(0);
        LimitViolation limitViolation1 = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().get(1);
        assertEquals("ADDITIONAL_OPERATIONAL_LIMITS_GROUP", limitViolation0.getOperationalLimitsGroupId());
        assertEquals("permanent", limitViolation0.getLimitName());
        assertEquals("DEFAULT", limitViolation1.getOperationalLimitsGroupId());
        assertEquals("permanent", limitViolation1.getLimitName());
        assertEquals(1, result.getPostContingencyResults().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(3, result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().size());
        limitViolation0 = result.getPostContingencyResults().getFirst().getLimitViolationsResult().getLimitViolations().get(0);
        limitViolation1 = result.getPostContingencyResults().getFirst().getLimitViolationsResult().getLimitViolations().get(1);
        LimitViolation limitViolation2 = result.getPostContingencyResults().getFirst().getLimitViolationsResult().getLimitViolations().get(2);
        assertEquals("ADDITIONAL_OPERATIONAL_LIMITS_GROUP", limitViolation0.getOperationalLimitsGroupId());
        assertEquals("60", limitViolation0.getLimitName());
        assertEquals("DEFAULT", limitViolation1.getOperationalLimitsGroupId());
        assertEquals("permanent", limitViolation1.getLimitName());
        assertEquals("DEFAULT", limitViolation2.getOperationalLimitsGroupId());
        assertEquals("permanent", limitViolation2.getLimitName());
    }

    @Test
    void testSecurityWithSingleTempLimitIncrease() {
        Network network = EurostagTutorialExample1Factory.createWithMultipleSelectedFixedCurrentLimits();
        String idLine1 = EurostagTutorialExample1Factory.NHV1_NHV2_1;
        String idLine2 = EurostagTutorialExample1Factory.NHV1_NHV2_2;
        network.getLine(idLine1).setSelectedOperationalLimitsGroup1(EurostagTutorialExample1Factory.ACTIVATED_ONE_TWO);
        network.getLine(idLine1).setSelectedOperationalLimitsGroup2(EurostagTutorialExample1Factory.ACTIVATED_TWO_ONE);
        List<Contingency> contingencies = List.of(new Contingency(idLine2, new BranchContingency(idLine2)));
        SecurityAnalysisResult result = runSecurityAnalysis(network,
                contingencies,
                Collections.emptyList(),
                Collections.emptyList(),
                new SecurityAnalysisParameters());

        // WITHOUT LIMIT SCALING
        //
        // Line NHV1_NHV2_1 side ONE
        //     0.5' limit        : 1600 A
        //     ---------------------------- Post-contingency state : 1008.9 A
        //     40' limit       : 700 A
        //     ---------------------------- Pre-contingency state : 456.8 A
        //     permanent limit : 300 A
        //
        // Line NHV1_NHV2_1 side TWO
        //     ---------------------------- Post-contingency state : 1047.8 A
        //     10' limit       : 1000 A
        //     permanent limit : 600 A
        //     ---------------------------- Pre-contingency state : 489.0 A
        List<LimitViolation> postContingencyLimitViolations = result.getPostContingencyResults().getFirst().getLimitViolationsResult().getLimitViolations();
        assertEquals(2, postContingencyLimitViolations.size());
        assertEquals(TwoSides.ONE, postContingencyLimitViolations.getFirst().getSideAsTwoSides());
        assertEquals("40'", postContingencyLimitViolations.getFirst().getLimitName());
        assertEquals(30, postContingencyLimitViolations.getFirst().getAcceptableDuration()); // higher limit is 0.5'
        assertEquals(1008.9, postContingencyLimitViolations.getFirst().getValue(), LoadFlowAssert.DELTA_I);
        assertEquals(TwoSides.TWO, postContingencyLimitViolations.get(1).getSideAsTwoSides());
        assertEquals("10'", postContingencyLimitViolations.get(1).getLimitName());
        assertEquals(0, postContingencyLimitViolations.get(1).getAcceptableDuration()); // no higher limit
        assertEquals(1047.8, postContingencyLimitViolations.get(1).getValue(), LoadFlowAssert.DELTA_I);

        List<LimitScaling> limitScalings = List.of(LimitScaling.builder(LimitType.CURRENT, 1.5)
                .withLimitDurationCriteria(new AllTemporaryDurationCriterion())
                .build());
        result = runSecurityAnalysis(network,
                contingencies,
                Collections.emptyList(),
                limitScalings,
                new SecurityAnalysisParameters());

        // WITH LIMIT SCALING (All temporary limits x 1.5)
        //
        // Line NHV1_NHV2_1 side ONE
        //     0.5' limit (x 1.5)  : 1600 A -> 2400 A
        //     40' limit (x 1.5)   : 700 A  -> 1050 A
        //     ---------------------------- Post-contingency state : 1008.9 A
        //     ---------------------------- Pre-contingency state : 456.8 A
        //     permanent limit : 300 A
        //
        // Line NHV1_NHV2_1 side TWO
        //     10' limit (x 1.5)   : 1000 A -> 1500 A
        //     ---------------------------- Post-contingency state : 1047.8 A
        //     permanent limit     : 600 A
        //     ---------------------------- Pre-contingency state : 489.0 A
        postContingencyLimitViolations = result.getPostContingencyResults().getFirst().getLimitViolationsResult().getLimitViolations();
        assertEquals(2, postContingencyLimitViolations.size());
        assertEquals(TwoSides.ONE, postContingencyLimitViolations.getFirst().getSideAsTwoSides());
        assertEquals("permanent", postContingencyLimitViolations.getFirst().getLimitName());
        assertEquals(2400, postContingencyLimitViolations.getFirst().getAcceptableDuration()); // higher limit is 40'
        assertEquals(1008.9, postContingencyLimitViolations.getFirst().getValue(), LoadFlowAssert.DELTA_I);
        assertEquals(TwoSides.TWO, postContingencyLimitViolations.get(1).getSideAsTwoSides());
        assertEquals("permanent", postContingencyLimitViolations.get(1).getLimitName());
        assertEquals(600, postContingencyLimitViolations.get(1).getAcceptableDuration()); // higher limit is 10'
        assertEquals(1047.8, postContingencyLimitViolations.get(1).getValue(), LoadFlowAssert.DELTA_I);
    }

    @Test
    void testSecurityTempLimitIntervertedWithIncrease() {
        Network network = EurostagTutorialExample1Factory.createWithMultipleSelectedFixedCurrentLimits();
        String idLine1 = EurostagTutorialExample1Factory.NHV1_NHV2_1;
        String idLine2 = EurostagTutorialExample1Factory.NHV1_NHV2_2;
        network.getLine(idLine1).setSelectedOperationalLimitsGroup1(EurostagTutorialExample1Factory.ACTIVATED_ONE_TWO);
        network.getLine(idLine1).setSelectedOperationalLimitsGroup2(EurostagTutorialExample1Factory.ACTIVATED_TWO_ONE);
        List<Contingency> contingencies = List.of(new Contingency(idLine2, new BranchContingency(idLine2)));
        List<LimitScaling> limitScalings = List.of(LimitScaling.builder(LimitType.CURRENT, 1.4)
                        .withLimitDurationCriteria(new EqualityTemporaryDurationCriterion(2400))
                        .build(),
                LimitScaling.builder(LimitType.CURRENT, 0.5)
                        .withLimitDurationCriteria(new EqualityTemporaryDurationCriterion(30))
                        .build());
        SecurityAnalysisResult result = runSecurityAnalysis(network,
                contingencies,
                Collections.emptyList(),
                limitScalings,
                new SecurityAnalysisParameters());

        // AFTER LIMIT SCALING
        //
        // Line NHV1_NHV2_1 side ONE
        //     ---------------------------- Post-contingency state : 1008.9 A
        //     40' limit (x 1.4)  : 700 A  -> 980 A (ignored because duration is higher than limit with value below this limit)
        //     0.5' limit (x 0.5) : 1600 A -> 800 A
        //     ---------------------------- Pre-contingency state : 456.8 A
        //     permanent limit    : 300 A
        //
        // Line NHV1_NHV2_1 side TWO
        //     ---------------------------- Post-contingency state : 1047.8 A
        //     10' limit          : 1000 A
        //     permanent limit    : 600 A
        //     ---------------------------- Pre-contingency state : 489.0 A
        List<LimitViolation> postContingencyLimitViolations = result.getPostContingencyResults().getFirst().getLimitViolationsResult().getLimitViolations();
        assertEquals(2, postContingencyLimitViolations.size());
        assertEquals(TwoSides.ONE, postContingencyLimitViolations.getFirst().getSideAsTwoSides());
        assertEquals("0.5'", postContingencyLimitViolations.getFirst().getLimitName());
        assertEquals(0, postContingencyLimitViolations.getFirst().getAcceptableDuration()); // no higher limit
        assertEquals(1008.9, postContingencyLimitViolations.getFirst().getValue(), LoadFlowAssert.DELTA_I);
        assertEquals(TwoSides.TWO, postContingencyLimitViolations.get(1).getSideAsTwoSides());
        assertEquals("10'", postContingencyLimitViolations.get(1).getLimitName());
        assertEquals(0, postContingencyLimitViolations.get(1).getAcceptableDuration()); // no higher limit
        assertEquals(1047.8, postContingencyLimitViolations.get(1).getValue(), LoadFlowAssert.DELTA_I);
    }

    @Test
    void testLowVoltageLimitViolations() {
        Network network = createNodeBreakerNetwork();
        network.getGenerator("G").setLocalTargetV(393);

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_1");

        List<Contingency> contingencies = Stream.of("L1", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .collect(Collectors.toList());

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, lfParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(0, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(2, result.getPostContingencyResults().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(3, result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().size());

        List<LimitViolation> limitViolations = result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations();
        Optional<LimitViolation> limitViolationL21 = limitViolations.stream()
            .filter(limitViolation -> limitViolation.getSubjectId().equals("L2") && limitViolation.getSideAsTwoSides() == TwoSides.ONE).findFirst();
        assertTrue(limitViolationL21.isPresent());
        assertEquals(0, limitViolationL21.get().getAcceptableDuration());
        assertEquals(950, limitViolationL21.get().getLimit());
        Optional<LimitViolation> limitViolationL22 = limitViolations.stream()
            .filter(limitViolation -> limitViolation.getSubjectId().equals("L2") && limitViolation.getSideAsTwoSides() == TwoSides.TWO).findFirst();
        assertTrue(limitViolationL22.isPresent());
        assertEquals(0, limitViolationL22.get().getAcceptableDuration());
        assertEquals(970, limitViolationL22.get().getLimit());

        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(1).getStatus());
        assertEquals(3, result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().size());

        List<LimitViolation> limitViolations1 = result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations();
        LimitViolation lowViolation = limitViolations1.get(2);
        assertEquals(LimitViolationType.LOW_VOLTAGE, lowViolation.getLimitType());
        assertEquals(370, lowViolation.getLimit());

        Optional<ViolationLocation> vl1ViolationLocation = lowViolation.getViolationLocation();
        assertTrue(vl1ViolationLocation.isPresent());
        assertEquals(ViolationLocation.Type.NODE_BREAKER, vl1ViolationLocation.get().getType());
        assertEquals(List.of(0, 1, 2, 3), ((NodeBreakerViolationLocation) vl1ViolationLocation.get()).getNodes());
    }

    @Test
    void testHighVoltageLimitViolations() {
        Network network = createNodeBreakerNetwork();
        network.getGenerator("G").setLocalTargetV(421);

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_1");

        List<Contingency> contingencies = Stream.of("L1", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .collect(Collectors.toList());

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, lfParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(2, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(2, result.getPostContingencyResults().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());

        assertEquals(0, result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(1).getStatus());
        assertEquals(0, result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().size());

        Optional<ViolationLocation> vl1ViolationLocation = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().get(0).getViolationLocation();
        assertTrue(vl1ViolationLocation.isPresent());
        assertEquals(ViolationLocation.Type.NODE_BREAKER, vl1ViolationLocation.get().getType());
        assertEquals(List.of(0, 5), ((NodeBreakerViolationLocation) vl1ViolationLocation.get()).getNodes());

        Optional<ViolationLocation> vl1ViolationLocation2 = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().get(1).getViolationLocation();
        assertTrue(vl1ViolationLocation2.isPresent());
        assertEquals(ViolationLocation.Type.NODE_BREAKER, vl1ViolationLocation2.get().getType());
        assertEquals(List.of(1, 3, 4), ((NodeBreakerViolationLocation) vl1ViolationLocation2.get()).getNodes());
    }

    @Test
    void testActivePowerLimitViolations() {
        Network network = createNodeBreakerNetwork();
        network.getLine("L1").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits()
               .setPermanentLimit(1.0)
               .beginTemporaryLimit()
               .setName("60")
               .setAcceptableDuration(60)
               .setValue(1.2)
               .endTemporaryLimit()
               .add();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_1");

        List<Contingency> contingencies = Stream.of("L1", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .collect(Collectors.toList());

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, lfParameters);

        assertEquals(1, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(2, result.getPostContingencyResults().size());
        assertEquals(2, result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().size());

        LimitViolation limitViolation0 = result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().get(0);
        assertEquals("L1", limitViolation0.getSubjectId());
        assertEquals(LimitViolationType.ACTIVE_POWER, limitViolation0.getLimitType());
        assertEquals(608.334, limitViolation0.getValue(), 10E-3);

        int activePowerLimitViolationsCount = 0;
        for (PostContingencyResult r : result.getPostContingencyResults()) {
            for (LimitViolation v : r.getLimitViolationsResult().getLimitViolations()) {
                if (v.getLimitType() == LimitViolationType.ACTIVE_POWER) {
                    activePowerLimitViolationsCount++;
                }
            }
        }
        assertEquals(1, activePowerLimitViolationsCount);
    }

    @Test
    void testApparentPowerLimitViolations() {
        Network network = createNodeBreakerNetwork();
        network.getLine("L1").getOrCreateSelectedOperationalLimitsGroup1().newApparentPowerLimits()
               .setPermanentLimit(1.0)
               .beginTemporaryLimit()
               .setName("60")
               .setAcceptableDuration(60)
               .setValue(1.2)
               .endTemporaryLimit()
               .add();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_1");

        List<Contingency> contingencies = Stream.of("L1", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .collect(Collectors.toList());

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, lfParameters);

        assertEquals(1, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(2, result.getPostContingencyResults().size());
        assertEquals(2, result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().size());

        LimitViolation limitViolation0 = result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().get(0);
        assertEquals("L1", limitViolation0.getSubjectId());
        assertEquals(LimitViolationType.APPARENT_POWER, limitViolation0.getLimitType());
        assertEquals(651.796, limitViolation0.getValue(), 10E-3);

        int apparentPowerLimitViolationsCount = 0;
        for (PostContingencyResult r : result.getPostContingencyResults()) {
            for (LimitViolation v : r.getLimitViolationsResult().getLimitViolations()) {
                if (v.getLimitType() == LimitViolationType.APPARENT_POWER) {
                    apparentPowerLimitViolationsCount++;
                }
            }
        }
        assertEquals(1, apparentPowerLimitViolationsCount);
    }

    @Test
    void testFourSubstations() {
        Network network = FourSubstationsNodeBreakerFactory.create();

        // Testing all contingencies at once
        List<Contingency> contingencies = createAllBranchesContingencies(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());

        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);

        result = runSecurityAnalysis(network, contingencies, loadFlowParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
    }

    @Test
    void testNoGenerator() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        network.getGenerator("GEN").getTerminal().disconnect();

        SecurityAnalysisResult result = runSecurityAnalysis(network);
        assertSame(LoadFlowResult.ComponentResult.Status.FAILED, result.getPreContingencyResult().getStatus());
    }

    @Test
    void testNoRemainingGenerator() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());

        List<Contingency> contingencies = List.of(new Contingency("NGEN_NHV1", new BranchContingency("NGEN_NHV1")));

        LoadFlowParameters parameters = new LoadFlowParameters();
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, parameters);

        assertSame(PostContingencyComputationStatus.SOLVER_FAILED, result.getPostContingencyResults().get(0).getStatus());
    }

    @Test
    void testNoRemainingLoad() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());

        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDistributedSlack(true)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);

        List<Contingency> contingencies = List.of(new Contingency("NHV2_NLOAD", new BranchContingency("NHV2_NLOAD")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, lfParameters);

        assertSame(PostContingencyComputationStatus.FAILED, result.getPostContingencyResults().get(0).getStatus());
    }

    @Test
    void testSaWithSeveralConnectedComponents() {
        Network network = ConnectedComponentNetworkFactory.createTwoUnconnectedCC();

        // Testing all contingencies at once
        List<Contingency> contingencies = createAllBranchesContingencies(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
    }

    @Test
    void testSaWithStateMonitor() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());

        // 2 N-1 on the 2 lines
        List<Contingency> contingencies = List.of(
            new Contingency("NHV1_NHV2_1", new BranchContingency("NHV1_NHV2_1")),
            new Contingency("NHV1_NHV2_2", new BranchContingency("NHV1_NHV2_2"))
        );

        // Monitor on branch and step-up transformer for all states
        List<StateMonitor> monitors = List.of(
            new StateMonitor(ContingencyContext.all(), Set.of("NHV1_NHV2_1", "NGEN_NHV1"), Set.of("VLLOAD"), emptySet())
        );

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        List<BusResult> busResults = preContingencyResult.getNetworkResult().getBusResults();
        BusResult expectedBus = new BusResult("VLLOAD", "NLOAD", 147.6, -9.6);
        assertEquals(1, busResults.size());
        assertAlmostEquals(expectedBus, busResults.get(0), 0.1);

        assertEquals(2, preContingencyResult.getNetworkResult().getBranchResults().size());
        assertAlmostEquals(new BranchResult("NHV1_NHV2_1", 302, 99, 457, -300, -137.2, 489),
                           preContingencyResult.getNetworkResult().getBranchResult("NHV1_NHV2_1"), 1);
        assertAlmostEquals(new BranchResult("NGEN_NHV1", 606, 225, 15226, -605, -198, 914),
                           preContingencyResult.getNetworkResult().getBranchResult("NGEN_NHV1"), 1);

        //No result when the branch itself is disconnected
        assertNull(result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("NHV1_NHV2_1"));

        assertAlmostEquals(new BranchResult("NHV1_NHV2_1", 611, 334, 1009, -601, -285, 1048),
                result.getPostContingencyResults().get(1).getNetworkResult().getBranchResult("NHV1_NHV2_1"), 1);
        assertAlmostEquals(new BranchResult("NGEN_NHV1", 611, 368, 16815, -611, -334, 1009),
                           result.getPostContingencyResults().get(1).getNetworkResult().getBranchResult("NGEN_NHV1"), 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testSaWithStateMonitorPreContingency(boolean dcFastMode) {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());

        // 2 N-1 on the 2 lines
        List<Contingency> contingencies = List.of(
                new Contingency("NHV1_NHV2_1", new BranchContingency("NHV1_NHV2_1")),
                new Contingency("NHV1_NHV2_2", new BranchContingency("NHV1_NHV2_2"))
        );

        // Monitor on branch and step-up transformer for all states
        List<StateMonitor> monitors = List.of(
                new StateMonitor(ContingencyContext.none(), Set.of("NHV1_NHV2_1", "NGEN_NHV1"), Set.of("VLLOAD"), emptySet())
        );

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDc(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(2, preContingencyResult.getNetworkResult().getBranchResults().size());
    }

    @Test
    void testSaWithStateMonitorNotExistingBranchBus() {
        Network network = DistributedSlackNetworkFactory.create();

        List<StateMonitor> monitors = List.of(
            new StateMonitor(ContingencyContext.all(), Collections.singleton("l1"), Collections.singleton("bus"), Collections.singleton("three windings"))
        );

        SecurityAnalysisResult result = runSecurityAnalysis(network, createAllBranchesContingencies(network), monitors);

        assertEquals(0, result.getPreContingencyResult().getNetworkResult().getBusResults().size());
        assertEquals(0, result.getPreContingencyResult().getNetworkResult().getBranchResults().size());
    }

    @Test
    void testSaWithStateMonitorDisconnectBranch() {
        Network network = DistributedSlackNetworkFactory.create();
        network.getGenerator("g1").setMaxP(1000);
        network.getGenerator("g2").setMaxP(1000);
        network.getBranch("l34").getTerminal1().disconnect();

        List<StateMonitor> monitors = new ArrayList<>();
        monitors.add(new StateMonitor(ContingencyContext.all(), Collections.singleton("l34"), Collections.singleton("b1_vl"), emptySet()));

        SecurityAnalysisResult result = runSecurityAnalysis(network, Collections.emptyList(), monitors);

        assertEquals(1, result.getPreContingencyResult().getNetworkResult().getBusResults().size());

        assertEquals(new BusResult("b1_vl", "b1", 400, 0.007162421348571367), result.getPreContingencyResult().getNetworkResult().getBusResults().get(0));
        assertEquals(1, result.getPreContingencyResult().getNetworkResult().getBranchResults().size());
        assertEquals(new BranchResult("l34", 0, 0, 0, 0.0, -0.0, 0.0),
                     result.getPreContingencyResult().getNetworkResult().getBranchResults().get(0));

        network = DistributedSlackNetworkFactory.create();
        network.getGenerator("g1").setMaxP(1000);
        network.getGenerator("g2").setMaxP(1000);
        network.getBranch("l34").getTerminal2().disconnect();

        result = runSecurityAnalysis(network, createAllBranchesContingencies(network), monitors);
        assertEquals(0, result.getPreContingencyResult().getNetworkResult().getBranchResults().size());

        network = DistributedSlackNetworkFactory.create();
        network.getGenerator("g1").setMaxP(1000);
        network.getGenerator("g2").setMaxP(1000);
        network.getBranch("l34").getTerminal2().disconnect();
        network.getBranch("l34").getTerminal1().disconnect();

        result = runSecurityAnalysis(network, createAllBranchesContingencies(network), monitors);
        assertEquals(0, result.getPreContingencyResult().getNetworkResult().getBranchResults().size());
    }

    @Test
    void testSaWithStateMonitorBoundaryLine() {
        Network network = BoundaryFactory.createWithLoad();
        List<StateMonitor> monitors = new ArrayList<>();
        monitors.add(new StateMonitor(ContingencyContext.all(), Collections.singleton("bl1"), Collections.singleton("vl1"), emptySet()));
        List<Contingency> contingencies = List.of(new Contingency("contingency", new LoadContingency("load3")));
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setSlackBusPMaxMismatch(0.01);
        securityAnalysisParameters.getLoadFlowParameters().addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters,
                Collections.emptyList(), Collections.emptyList(), ReportNode.NO_OP);
        BranchResult preContingencyBranchResult = result.getPreContingencyResult().getNetworkResult().getBranchResult("bl1");
        assertEquals(Double.NaN, preContingencyBranchResult.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);
        assertEquals(91.294, preContingencyBranchResult.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-91.000, preContingencyBranchResult.getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(260.511, preContingencyBranchResult.getI1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(260.970, preContingencyBranchResult.getI2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(149.751, preContingencyBranchResult.getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-150.000, preContingencyBranchResult.getQ2(), LoadFlowAssert.DELTA_POWER);
        BranchResult postContingencyBranchResult = getPostContingencyResult(result, "contingency").getNetworkResult().getBranchResult("bl1");
        assertEquals(Double.NaN, postContingencyBranchResult.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);
        assertEquals(91.294, postContingencyBranchResult.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-91.000, postContingencyBranchResult.getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(260.488, postContingencyBranchResult.getI1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(260.947, postContingencyBranchResult.getI2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(149.751, postContingencyBranchResult.getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-150.000, postContingencyBranchResult.getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithStateMonitorLfLeg() {
        Network network = T3wtFactory.create();
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();
        parameters.setLoadFlowParameters(new LoadFlowParameters());
        parameters.addExtension(OpenSecurityAnalysisParameters.class, new OpenSecurityAnalysisParameters().setCreateResultExtension(true));
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), emptySet(), emptySet(), Collections.singleton("3wt")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, createAllBranchesContingencies(network), monitors, parameters);
        assertEquals(1, result.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResults().size());
        assertAlmostEquals(new ThreeWindingsTransformerResult("3wt", 161, 82, 258,
                        -161, -74, 435, 0, 0, 0),
                result.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResults().get(0), 1);
        OlfThreeWindingsTransformerResult twtExt =
                result.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResults().get(0).getExtension(OlfThreeWindingsTransformerResult.class);
        assertEquals(405.0, twtExt.getV1(), DELTA_V);
        assertEquals(235.131, twtExt.getV2(), DELTA_V);
        assertEquals(20.834, twtExt.getV3(), DELTA_V);
        assertEquals(0.0, twtExt.getAngle1(), DELTA_ANGLE);
        assertEquals(-2.259241, twtExt.getAngle2(), DELTA_ANGLE);
        assertEquals(-2.721885, twtExt.getAngle3(), DELTA_ANGLE);

        network.getThreeWindingsTransformer("3wt").getLeg3().getTerminal().disconnect();
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, createAllBranchesContingencies(network), monitors, parameters);
        assertEquals(1, result2.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResults().size());
        assertAlmostEquals(new ThreeWindingsTransformerResult("3wt", 161, 82, 258,
                        -161, -74, 435, 0, 0, 0),
                result2.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResults().get(0), 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testSaDcMode(boolean dcFastMode) {
        Network fourBusNetwork = FourBusNetworkFactory.create();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDc(true);
        setSlackBusId(lfParameters, "b1_vl");
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = createAllBranchesContingencies(fourBusNetwork);

        fourBusNetwork.getLine("l14").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.1).add();
        fourBusNetwork.getLine("l12").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.2).add();
        fourBusNetwork.getLine("l23").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.25).add();
        fourBusNetwork.getLine("l34").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.15).add();
        fourBusNetwork.getLine("l13").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.1).add();

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l14", "l12", "l23", "l34", "l13"), Collections.emptySet(), Collections.emptySet()));

        SecurityAnalysisResult result = runSecurityAnalysis(fourBusNetwork, contingencies, monitors, securityAnalysisParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(5, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(5, result.getPostContingencyResults().size());
        assertEquals(2, result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(2, result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(2).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(3).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(4).getLimitViolationsResult().getLimitViolations().size());

        //Branch result for first contingency
        assertEquals(4, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResults().size());

        //Check branch results for flowTransfer computation for contingency on l14
        PostContingencyResult postContl14 = getPostContingencyResult(result, "l14");
        assertEquals("l14", postContl14.getContingency().getId());

        BranchResult brl14l12 = postContl14.getNetworkResult().getBranchResult("l12");
        assertEquals(0.333, brl14l12.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.333, brl14l12.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l23 = postContl14.getNetworkResult().getBranchResult("l23");
        assertEquals(1.333, brl14l23.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.333, brl14l23.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l34 = postContl14.getNetworkResult().getBranchResult("l34");
        assertEquals(-1.0, brl14l34.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.0, brl14l34.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l13 = postContl14.getNetworkResult().getBranchResult("l13");
        assertEquals(1.666, brl14l13.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.666, brl14l13.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testSaDcModeSpecificContingencies(boolean dcFastMode) {
        Network fourBusNetwork = FourBusNetworkFactory.create();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDc(true);
        setSlackBusId(lfParameters, "b1_vl");
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = createAllBranchesContingencies(fourBusNetwork);

        List<StateMonitor> monitors = List.of(
                new StateMonitor(ContingencyContext.all(), Set.of("l14", "l12"), Collections.emptySet(), Collections.emptySet()),
                new StateMonitor(ContingencyContext.specificContingency("l14"), Set.of("l14", "l12", "l23", "l34", "l13"), Collections.emptySet(), Collections.emptySet()));

        SecurityAnalysisResult result = runSecurityAnalysis(fourBusNetwork, contingencies, monitors, securityAnalysisParameters);

        assertEquals(2, result.getPreContingencyResult().getNetworkResult().getBranchResults().size());
        assertEquals("l14", result.getPreContingencyResult().getNetworkResult().getBranchResults().get(0).getBranchId());
        assertEquals("l12", result.getPreContingencyResult().getNetworkResult().getBranchResults().get(1).getBranchId());

        assertEquals(5, result.getPostContingencyResults().size());
        assertEquals(4, getPostContingencyResult(result, "l14").getNetworkResult().getBranchResults().size());
        assertEquals(1, getPostContingencyResult(result, "l12").getNetworkResult().getBranchResults().size());
        assertEquals(2, getPostContingencyResult(result, "l13").getNetworkResult().getBranchResults().size());
        assertEquals(2, getPostContingencyResult(result, "l34").getNetworkResult().getBranchResults().size());
        assertEquals(2, getPostContingencyResult(result, "l23").getNetworkResult().getBranchResults().size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testSaDcModeWithIncreasedParameters(boolean dcFastMode) {
        Network fourBusNetwork = FourBusNetworkFactory.create();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDc(true);
        setSlackBusId(lfParameters, "b1_vl");
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        SecurityAnalysisParameters.IncreasedViolationsParameters increasedViolationsParameters = new SecurityAnalysisParameters.IncreasedViolationsParameters();
        increasedViolationsParameters.setFlowProportionalThreshold(0);
        securityAnalysisParameters.setIncreasedViolationsParameters(increasedViolationsParameters);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = createAllBranchesContingencies(fourBusNetwork);

        fourBusNetwork.getLine("l14").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.1).add();
        fourBusNetwork.getLine("l12").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.2).add();
        fourBusNetwork.getLine("l23").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.25).add();
        fourBusNetwork.getLine("l34").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.15).add();
        fourBusNetwork.getLine("l13").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.1).add();

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l14", "l12", "l23", "l34", "l13"), Collections.emptySet(), Collections.emptySet()));

        SecurityAnalysisResult result = runSecurityAnalysis(fourBusNetwork, contingencies, monitors, securityAnalysisParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(5, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(5, result.getPostContingencyResults().size());
        assertEquals(3, result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(3, result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(2).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(3).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(4).getLimitViolationsResult().getLimitViolations().size());

        //Branch result for first contingency
        assertEquals(4, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResults().size());

        //Check branch results for flowTransfer computation for contingency on l14
        PostContingencyResult postContl14 = getPostContingencyResult(result, "l14");
        assertEquals("l14", postContl14.getContingency().getId());

        BranchResult brl14l12 = postContl14.getNetworkResult().getBranchResult("l12");
        assertEquals(0.333, brl14l12.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.333, brl14l12.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l23 = postContl14.getNetworkResult().getBranchResult("l23");
        assertEquals(1.333, brl14l23.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.333, brl14l23.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l34 = postContl14.getNetworkResult().getBranchResult("l34");
        assertEquals(-1.0, brl14l34.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.0, brl14l34.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l13 = postContl14.getNetworkResult().getBranchResult("l13");
        assertEquals(1.666, brl14l13.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.666, brl14l13.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaModeAcAllBranchMonitoredFlowTransfer() {
        Network network = FourBusNetworkFactory.create();

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);

        assertEquals(5, result.getPostContingencyResults().size());

        for (PostContingencyResult r : result.getPostContingencyResults()) {
            assertEquals(4, r.getNetworkResult().getBranchResults().size());
        }

        //Check branch results for flowTransfer computation for contingency on l14
        PostContingencyResult postContl14 = getPostContingencyResult(result, "l14");
        assertEquals("l14", postContl14.getContingency().getId());

        BranchResult brl14l12 = postContl14.getNetworkResult().getBranchResult("l12");
        assertEquals(0.335, brl14l12.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.336, brl14l12.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l23 = postContl14.getNetworkResult().getBranchResult("l23");
        assertEquals(1.335, brl14l23.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.336, brl14l23.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l34 = postContl14.getNetworkResult().getBranchResult("l34");
        assertEquals(-1.0, brl14l34.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.0, brl14l34.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);

        BranchResult brl14l13 = postContl14.getNetworkResult().getBranchResult("l13");
        assertEquals(1.664, brl14l13.getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.663, brl14l13.getFlowTransfer(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithRemoteSharedControl() {
        Network network = VoltageControlNetworkFactory.createWithIdenticalTransformers();

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(-66.667, preContingencyResult.getNetworkResult().getBranchResult("tr1").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-66.667, preContingencyResult.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-66.667, preContingencyResult.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "tr1");
        assertEquals(-99.999, postContingencyResult.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-99.999, postContingencyResult.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithTransformerRemoteSharedControl() {
        Network network = VoltageControlNetworkFactory.createWithTransformerSharedRemoteControl();

        SecurityAnalysisParameters saParameters = new SecurityAnalysisParameters();
        saParameters.getLoadFlowParameters()
                .setTransformerVoltageControlOn(true);
        saParameters.addExtension(OpenSecurityAnalysisParameters.class, new OpenSecurityAnalysisParameters()
                .setCreateResultExtension(true));

        OpenLoadFlowParameters.create(saParameters.getLoadFlowParameters())
                .setTransformerVoltageControlMode(OpenLoadFlowParameters.TransformerVoltageControlMode.WITH_GENERATOR_VOLTAGE_CONTROL);

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, saParameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(-0.659, preContingencyResult.getNetworkResult().getBranchResult("T2wT2").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-0.659, preContingencyResult.getNetworkResult().getBranchResult("T2wT").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.05, preContingencyResult.getNetworkResult().getBranchResult("T2wT2").getExtension(OlfBranchResult.class).getR1(), 0d);
        assertEquals(134.280, preContingencyResult.getNetworkResult().getBranchResult("T2wT2").getExtension(OlfBranchResult.class).getV1(), DELTA_V);
        assertEquals(33.989, preContingencyResult.getNetworkResult().getBranchResult("T2wT2").getExtension(OlfBranchResult.class).getV2(), DELTA_V);
        assertEquals(0.0, preContingencyResult.getNetworkResult().getBranchResult("T2wT2").getExtension(OlfBranchResult.class).getAngle1(), DELTA_ANGLE);
        assertEquals(-1.195836, preContingencyResult.getNetworkResult().getBranchResult("T2wT2").getExtension(OlfBranchResult.class).getAngle2(), DELTA_ANGLE);
        assertEquals(1.050302, preContingencyResult.getNetworkResult().getBranchResult("T2wT2").getExtension(OlfBranchResult.class).getContinuousR1(), LoadFlowAssert.DELTA_RHO);
        assertEquals(1.05, preContingencyResult.getNetworkResult().getBranchResult("T2wT").getExtension(OlfBranchResult.class).getR1(), 0d);
        assertEquals(1.050302, preContingencyResult.getNetworkResult().getBranchResult("T2wT").getExtension(OlfBranchResult.class).getContinuousR1(), LoadFlowAssert.DELTA_RHO);

        // post-contingency tests
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "T2wT2");
        // this assertion is not so relevant. It is more relevant to look at the logs.
        assertEquals(-0.577, postContingencyResult.getNetworkResult().getBranchResult("T2wT").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.1, postContingencyResult.getNetworkResult().getBranchResult("T2wT").getExtension(OlfBranchResult.class).getR1(), 0d);
        assertEquals(1.088247, postContingencyResult.getNetworkResult().getBranchResult("T2wT").getExtension(OlfBranchResult.class).getContinuousR1(), LoadFlowAssert.DELTA_RHO);
    }

    @Test
    void testSaWithTransformerRemoteSharedControl2() {
        Network network = VoltageControlNetworkFactory.createWithTransformerSharedRemoteControl();

        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setTransformerVoltageControlOn(true);

        List<Contingency> contingencies = List.of(new Contingency("N-2", List.of(new BranchContingency("T2wT"), new BranchContingency("T2wT2"))));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, lfParameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(-6.177, preContingencyResult.getNetworkResult().getBranchResult("LINE_12").getQ2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "N-2");
        assertEquals(-7.499, postContingencyResult.getNetworkResult().getBranchResult("LINE_12").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithShuntRemoteSharedControl() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();

        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setShuntCompensatorVoltageControlOn(true);

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, lfParameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(-100.337, preContingencyResult.getNetworkResult().getBranchResult("tr1").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(50.168, preContingencyResult.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(50.168, preContingencyResult.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult tr2ContingencyResult = getPostContingencyResult(result, "tr2");
        assertEquals(-99.436, tr2ContingencyResult.getNetworkResult().getBranchResult("tr1").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(99.436, tr2ContingencyResult.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testWithPhaseControl() {
        Network network = PhaseControlFactory.createNetworkWithT2wt();

        network.newLine().setId("L3")
                .setConnectableBus1("B1")
                .setBus1("B1")
                .setConnectableBus2("B2")
                .setBus2("B2")
                .setR(4.0)
                .setX(200.0)
                .add();

        network.newLine().setId("L4")
                .setConnectableBus1("B3")
                .setBus1("B3")
                .setConnectableBus2("B2")
                .setBus2("B2")
                .setR(4.0)
                .setX(200.0)
                .add();

        TwoWindingsTransformer ps1 = network.getTwoWindingsTransformer("PS1");
        ps1.getPhaseTapChanger()
                .setRegulationMode(PhaseTapChanger.RegulationMode.ACTIVE_POWER_CONTROL)
                .setTargetDeadband(1)
                .setRegulating(true)
                .setTapPosition(1)
                .setRegulationTerminal(ps1.getTerminal1())
                .setRegulationValue(83);

        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setPhaseShifterRegulationOn(true);

        List<Contingency> contingencies = List.of(new Contingency("PS1", List.of(new BranchContingency("PS1")))); // allBranches(network);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, lfParameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(5.682, preContingencyResult.getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(59.019, preContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(5.682, preContingencyResult.getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(29.509, preContingencyResult.getNetworkResult().getBranchResult("L4").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(88.634, preContingencyResult.getNetworkResult().getBranchResult("PS1").getP1(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult ps1ContingencyResult = getPostContingencyResult(result, "PS1");
        assertEquals(50, ps1ContingencyResult.getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0, ps1ContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER); // because no load on B3
        assertEquals(50, ps1ContingencyResult.getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0, ps1ContingencyResult.getNetworkResult().getBranchResult("L4").getP1(), LoadFlowAssert.DELTA_POWER); // because no load on B3
    }

    @Test
    void testSaWithShuntContingency() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();
        network.getShuntCompensatorStream().forEach(shuntCompensator -> {
            shuntCompensator.setSectionCount(10);
        });

        List<Contingency> contingencies = List.of(new Contingency("SHUNT2", new ShuntCompensatorContingency("SHUNT2")),
                                                  new Contingency("tr3", new BranchContingency("tr3")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(42.131, preContingencyResult.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(42.131, preContingencyResult.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult contingencyResult = getPostContingencyResult(result, "SHUNT2");
        assertEquals(0.0, contingencyResult.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(42.792, contingencyResult.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult tr3ContingencyResult = getPostContingencyResult(result, "tr3");
        assertEquals(42.792, tr3ContingencyResult.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithShuntContingency2() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();
        network.getShuntCompensatorStream().forEach(shuntCompensator -> {
            shuntCompensator.setSectionCount(10);
        });

        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setShuntCompensatorVoltageControlOn(true);

        List<Contingency> contingencies = List.of(new Contingency("SHUNT2", new ShuntCompensatorContingency("SHUNT2")),
                                                  new Contingency("tr3", new BranchContingency("tr3")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        CompletionException exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, lfParameters));
        assertEquals("Shunt compensator 'SHUNT2' with voltage control on: not supported yet", exception.getCause().getMessage());
    }

    @Test
    void testSaWithShuntContingency3() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();
        network.getBusBreakerView().getBus("b2").getVoltageLevel().newShuntCompensator()
                .setId("SHUNT4")
                .setBus("b2")
                .setConnectableBus("b2")
                .setSectionCount(0)
                .newLinearModel()
                .setMaximumSectionCount(50)
                .setBPerSection(-1E-2)
                .setGPerSection(0.0)
                .add()
                .add();
        network.getShuntCompensatorStream().forEach(shuntCompensator -> {
            shuntCompensator.setSectionCount(10);
        });
        network.getGenerator("g1").setMaxP(1000);

        List<Contingency> contingencies = List.of(new Contingency("SHUNT2", new ShuntCompensatorContingency("SHUNT2")),
                new Contingency("SHUNTS", List.of(new ShuntCompensatorContingency("SHUNT2"), new ShuntCompensatorContingency("SHUNT4"))));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(82.342, preContingencyResult.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(41.495, preContingencyResult.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult contingencyResult = getPostContingencyResult(result, "SHUNT2");
        assertEquals(42.131, contingencyResult.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(42.131, contingencyResult.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult contingencyResult2 = getPostContingencyResult(result, "SHUNTS");
        assertEquals(-0.0027, contingencyResult2.getNetworkResult().getBranchResult("tr2").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(42.792, contingencyResult2.getNetworkResult().getBranchResult("tr3").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithShuntContingency4() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();
        network.getShuntCompensatorStream().forEach(shuntCompensator -> {
            shuntCompensator.setSectionCount(10);
        });

        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setShuntCompensatorVoltageControlOn(true);

        List<Contingency> contingencies = List.of(new Contingency("SHUNT4", new ShuntCompensatorContingency("SHUNT4")),
                new Contingency("tr3", new BranchContingency("tr3")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        CompletionException exception = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors, lfParameters));
        assertEquals("Shunt compensator 'SHUNT4' not found in the network", exception.getCause().getMessage());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcSaWithLoadContingency(boolean dcFastMode) {
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDc(true)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = List.of(new Contingency("l2", new LoadContingency("l2")),
                new Contingency("l34", new BranchContingency("l34")),
                new Contingency("l4", new LoadContingency("l4")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(129.411, preContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(64.706, preContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-58.823, preContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult l2ContingencyResult = getPostContingencyResult(result, "l2");
        assertEquals(200.0, l2ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(57.143, l2ContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-71.428, l2ContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult l4ContingencyResult = getPostContingencyResult(result, "l4");
        assertEquals(80.0, l4ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(40.0, l4ContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-100.0, l4ContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcSaWithGeneratorContingency(boolean dcFastMode) {
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();
        network.getGenerator("g2").setLocalTargetV(400).getVoltageRegulation().setRegulating(true);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);
        parameters.setDc(true);

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = List.of(new Contingency("g1", new GeneratorContingency("g1")),
                new Contingency("l34", new BranchContingency("l34")),
                new Contingency("g2", new GeneratorContingency("g2")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(110.0, preContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(40.0, preContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-50.0, preContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult g1ContingencyResult = getPostContingencyResult(result, "g1");
        assertEquals(180.00, g1ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-30.0, g1ContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-50.0, g1ContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult g2ContingencyResult = getPostContingencyResult(result, "g2");
        assertEquals(-60.000, g2ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(210.0, g2ContingencyResult.getNetworkResult().getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-50.0, g2ContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithLoadContingency() {
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);

        List<Contingency> contingencies = List.of(new Contingency("l2", new LoadContingency("l2")),
                new Contingency("l34", new BranchContingency("l34")),
                new Contingency("l4", new LoadContingency("l4")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(129.412, preContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-64.706, preContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(58.823, preContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult l2ContingencyResult = getPostContingencyResult(result, "l2");
        assertEquals(200.000, l2ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-57.142, l2ContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(71.429, l2ContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult l4ContingencyResult = getPostContingencyResult(result, "l4");
        assertEquals(80.003, l4ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-40.002, l4ContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(99.997, l4ContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithDisconnectedLoadContingency() {
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();
        network.getLoad("l2").getTerminal().disconnect();

        List<Contingency> contingencies = List.of(new Contingency("l2", new LoadContingency("l2")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies);

        // load is disconnected, contingency is skipped
        assertFalse(getOptionalPostContingencyResult(result, "l2").isPresent());
    }

    @Test
    void testSaWithLoadDetailContingency() {
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();
        network.getLoad("l2").newExtension(LoadDetailAdder.class).withVariableActivePower(40).withFixedActivePower(20).withVariableReactivePower(40).withFixedActivePower(0).add();
        network.getLoad("l4").newExtension(LoadDetailAdder.class).withVariableActivePower(100).withFixedActivePower(40).withVariableReactivePower(100).withFixedActivePower(0).add();

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_CONFORM_LOAD);

        List<Contingency> contingencies = List.of(new Contingency("l2", new LoadContingency("l2")),
                new Contingency("l34", new BranchContingency("l34")),
                new Contingency("l4", new LoadContingency("l4")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(122.857, preContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-69.999, preContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(50.0, preContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult l2ContingencyResult = getPostContingencyResult(result, "l2");
        assertEquals(200.000, l2ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-70.0, l2ContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(49.999, l2ContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult l4ContingencyResult = getPostContingencyResult(result, "l4");
        assertEquals(-59.982, l4ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-69.999, l4ContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(49.999, l4ContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSaWithGeneratorContingency() {
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();
        network.getGenerator("g2").setLocalTargetV(400).getVoltageRegulation().setRegulating(true);

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);
        parameters.setUseReactiveLimits(false);

        List<Contingency> contingencies = List.of(new Contingency("g1", new GeneratorContingency("g1")),
                new Contingency("l34", new BranchContingency("l34")),
                new Contingency("g2", new GeneratorContingency("g2")));

        List<StateMonitor> monitors = createNetworkMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(110, preContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-40, preContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(50.0, preContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult g1ContingencyResult = getPostContingencyResult(result, "g1");
        assertEquals(180, g1ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(30, g1ContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(50.0, g1ContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(399.855, g1ContingencyResult.getNetworkResult().getBusResult("b1").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(400, g1ContingencyResult.getNetworkResult().getBusResult("b2").getV(), LoadFlowAssert.DELTA_V);

        // post-contingency tests
        PostContingencyResult g2ContingencyResult = getPostContingencyResult(result, "g2");
        assertEquals(-60.000, g2ContingencyResult.getNetworkResult().getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-210.000, g2ContingencyResult.getNetworkResult().getBranchResult("l14").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(50.0, g2ContingencyResult.getNetworkResult().getBranchResult("l34").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(400.0, g2ContingencyResult.getNetworkResult().getBusResult("b1").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(399.891, g2ContingencyResult.getNetworkResult().getBusResult("b2").getV(), LoadFlowAssert.DELTA_V);
    }

    @Test
    void testSaWithGeneratorThatSwitchedPQContingency() {
        // Unit test for a corner case : A generator that switched PV -> PQ during base case situation is lost through a contingency
        // We check that reactive injection (and voltage) are correctly updated (even without ReactiveLimitsOuterLoop during the contingency calculation)
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();
        Generator g2 = network.getGenerator("g2");
        g2.setLocalTargetV(420).getVoltageRegulation().setRegulating(true); // High targetV forces g2 to produce huge amount of reactive pwer
        g2.newMinMaxReactiveLimits()
            .setMinQ(0)
            .setMaxQ(10000) // MaxQ is high but not enough to reach 420 kV, g2 will switch PQ
            .add();
        List<Contingency> contingencies = List.of(new Contingency("g2", new GeneratorContingency("g2")));

        // Contingency parameter to remove ReactiveLimitsOuterLoop during contingency calculation (to avoid it to update the reactive injection)
        ContingencyLoadFlowParameters contLfParams1 = new ContingencyLoadFlowParameters()
                .setOuterLoopNames(List.of(DistributedSlackOuterLoop.NAME));
        contingencies.getFirst().addExtension(ContingencyLoadFlowParameters.class, contLfParams1);

        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(400.0, preContingencyResult.getNetworkResult().getBusResult("b1").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(406.049, preContingencyResult.getNetworkResult().getBusResult("b2").getV(), LoadFlowAssert.DELTA_V);
        // post-contingency tests
        PostContingencyResult g2ContingencyResult = getPostContingencyResult(result, "g2");
        assertEquals(400.0, g2ContingencyResult.getNetworkResult().getBusResult("b1").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(399.891, g2ContingencyResult.getNetworkResult().getBusResult("b2").getV(), LoadFlowAssert.DELTA_V);
    }

    @Test
    void testSaWithTransformerContingency() {
        Network network = VoltageControlNetworkFactory.createNetworkWithT2wt();

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);

        List<Contingency> contingencies = List.of(new Contingency("T2wT", new BranchContingency("T2wT")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(22.111, preContingencyResult.getNetworkResult().getBranchResult("LINE_12").getP1(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult contingencyResult = getPostContingencyResult(result, "T2wT");
        assertEquals(11.228, contingencyResult.getNetworkResult().getBranchResult("LINE_12").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testPostContingencyFiltering() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.createWithFixedCurrentLimits());
        network.getLine("NHV1_NHV2_2").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits()
                .setPermanentLimit(300)
                .add();
        network.getVoltageLevel("VLHV1").setLowVoltageLimit(410);

        List<Contingency> contingencies = List.of(new Contingency("NHV1_NHV2_1", new BranchContingency("NHV1_NHV2_1")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();
        parameters.getIncreasedViolationsParameters().setFlowProportionalThreshold(0.0);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), parameters);

        List<LimitViolation> preContingencyLimitViolationsOnLine = result.getPreContingencyResult().getLimitViolationsResult()
                .getLimitViolations().stream().filter(violation -> violation.getSubjectId().equals("NHV1_NHV2_2") && violation.getSideAsTwoSides().equals(TwoSides.ONE)).toList();
        assertEquals(LimitViolationType.CURRENT, preContingencyLimitViolationsOnLine.get(0).getLimitType());
        assertEquals(456.769, preContingencyLimitViolationsOnLine.get(0).getValue(), LoadFlowAssert.DELTA_I);

        List<LimitViolation> postContingencyLimitViolationsOnLine = result.getPostContingencyResults().get(0).getLimitViolationsResult()
                .getLimitViolations().stream().filter(violation -> violation.getSubjectId().equals("NHV1_NHV2_2") && violation.getSideAsTwoSides().equals(TwoSides.ONE)).toList();
        assertEquals(LimitViolationType.CURRENT, postContingencyLimitViolationsOnLine.get(0).getLimitType());
        assertEquals(1008.928, postContingencyLimitViolationsOnLine.get(0).getValue(), LoadFlowAssert.DELTA_I);

        List<LimitViolation> preContingencyLimitViolationsOnVoltageLevel = result.getPreContingencyResult().getLimitViolationsResult()
                .getLimitViolations().stream().filter(violation -> violation.getSubjectId().equals("VLHV1")).toList();
        assertEquals(LimitViolationType.LOW_VOLTAGE, preContingencyLimitViolationsOnVoltageLevel.get(0).getLimitType());
        assertEquals(402.143, preContingencyLimitViolationsOnVoltageLevel.get(0).getValue(), LoadFlowAssert.DELTA_V);

        List<LimitViolation> postContingencyLimitViolationsOnVoltageLevel = result.getPostContingencyResults().get(0).getLimitViolationsResult()
                .getLimitViolations().stream().filter(violation -> violation.getSubjectId().equals("VLHV1")).toList();
        assertEquals(LimitViolationType.LOW_VOLTAGE, postContingencyLimitViolationsOnVoltageLevel.get(0).getLimitType());
        assertEquals(398.265, postContingencyLimitViolationsOnVoltageLevel.get(0).getValue(), LoadFlowAssert.DELTA_V);

        parameters.getIncreasedViolationsParameters().setFlowProportionalThreshold(1.5);
        parameters.getIncreasedViolationsParameters().setLowVoltageProportionalThreshold(0.1);
        parameters.getIncreasedViolationsParameters().setLowVoltageAbsoluteThreshold(5);
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, Collections.emptyList(), parameters);

        List<LimitViolation> postContingencyLimitViolationsOnLine2 = result2.getPostContingencyResults().get(0).getLimitViolationsResult()
                .getLimitViolations().stream().filter(violation -> violation.getSubjectId().equals("NHV1_NHV2_2") && violation.getSideAsTwoSides().equals(TwoSides.ONE)).toList();
        assertEquals(0, postContingencyLimitViolationsOnLine2.size());

        List<LimitViolation> postContingencyLimitViolationsOnVoltageLevel2 = result2.getPostContingencyResults().get(0).getLimitViolationsResult()
                .getLimitViolations().stream().filter(violation -> violation.getSubjectId().equals("VLHV1")).toList();
        assertEquals(0, postContingencyLimitViolationsOnVoltageLevel2.size());
    }

    @Test
    void testViolationsWeakenedOrEquivalent() {
        LimitViolation violation1 = new LimitViolationBuilder()
                .subject("voltageLevel1")
                .type(LimitViolationType.HIGH_VOLTAGE)
                .limit(420)
                .value(421)
                .build();
        LimitViolation violation2 = new LimitViolationBuilder()
                .subject("voltageLevel1")
                .type(LimitViolationType.HIGH_VOLTAGE)
                .limit(420)
                .value(425.20)
                .build();
        SecurityAnalysisParameters.IncreasedViolationsParameters violationsParameters = new SecurityAnalysisParameters.IncreasedViolationsParameters();
        violationsParameters.setFlowProportionalThreshold(1.5);
        violationsParameters.setHighVoltageProportionalThreshold(0.1);
        violationsParameters.setHighVoltageAbsoluteThreshold(3);
        assertFalse(LimitViolationManager.violationWeakenedOrEquivalent(violation1, violation2, violationsParameters));
        violationsParameters.setHighVoltageProportionalThreshold(0.01); // 4.21 kV
        violationsParameters.setHighVoltageAbsoluteThreshold(5);
        assertTrue(LimitViolationManager.violationWeakenedOrEquivalent(violation1, violation2, violationsParameters));

        LimitViolation violation3 = new LimitViolationBuilder()
                .subject("voltageLevel1")
                .type(LimitViolationType.LOW_VOLTAGE)
                .limit(380)
                .value(375)
                .build();
        LimitViolation violation4 = new LimitViolationBuilder()
                .subject("voltageLevel1")
                .type(LimitViolationType.LOW_VOLTAGE)
                .limit(380)
                .value(371.26)
                .build();
        violationsParameters.setFlowProportionalThreshold(1.5);
        violationsParameters.setLowVoltageProportionalThreshold(0.1);
        violationsParameters.setLowVoltageAbsoluteThreshold(3);
        assertFalse(LimitViolationManager.violationWeakenedOrEquivalent(violation3, violation4, violationsParameters));
        violationsParameters.setLowVoltageProportionalThreshold(0.01); // 3.75 kV
        violationsParameters.setLowVoltageAbsoluteThreshold(5);
        assertTrue(LimitViolationManager.violationWeakenedOrEquivalent(violation3, violation4, violationsParameters));

        assertFalse(LimitViolationManager.violationWeakenedOrEquivalent(violation1, violation4, violationsParameters));
    }

    @Test
    void testViolationOnThreeWindingsTransformersLeg() {
        Network network = T3wtFactory.create();
        network.getThreeWindingsTransformer("3wt").getLeg2().getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits()
                .setPermanentLimit(400.)
                .beginTemporaryLimit()
                .setName("60'")
                .setAcceptableDuration(60)
                .setValue(500.)
                .endTemporaryLimit()
                .add();

        SecurityAnalysisResult result = runSecurityAnalysis(network, List.of(), new LoadFlowParameters());
        assertEquals(1, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        LimitViolation expected = new LimitViolation("3wt", null, "DEFAULT", LimitViolationType.CURRENT, "permanent",
                60, 400., 1.0F, 435.0831773201809, TwoSides.TWO.toThreeSides(), null);
        int compare = limitViolationComparator.compare(expected,
                result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().get(0));
        assertEquals(0, compare);
    }

    @Test
    void testPhaseShifterNecessaryForConnectivity() {
        Network network = PhaseControlFactory.createNetworkWithT2wt();

        // switch PS1 to active power control
        var ps1 = network.getTwoWindingsTransformer("PS1");
        ps1.getPhaseTapChanger()
                .setRegulationMode(PhaseTapChanger.RegulationMode.ACTIVE_POWER_CONTROL)
                .setTargetDeadband(1)
                .setRegulating(true)
                .setRegulationValue(83);

        LoadFlowParameters parameters = new LoadFlowParameters()
                .setPhaseShifterRegulationOn(true);

        // I added L2 and PS1 before to assert there is no impact on L1 contingency
        List<Contingency> contingencies = List.of(Contingency.line("L2"), Contingency.twoWindingsTransformer("PS1"), Contingency.line("L1"));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);
        assertEquals(3, result.getPostContingencyResults().size());
        PostContingencyResult l1ContingencyResult = getPostContingencyResult(result, "L1");
        assertSame(PostContingencyComputationStatus.CONVERGED, l1ContingencyResult.getStatus());
        assertEquals(100.3689, l1ContingencyResult.getNetworkResult().getBranchResult("PS1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-100.1844, l1ContingencyResult.getNetworkResult().getBranchResult("PS1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0, l1ContingencyResult.getChangedPhaseTapChangers().size());
        ChangedPhaseTapChanger changedPhaseTapChanger = result.getPreContingencyResult().getChangedPhaseTapChangers().stream().findFirst().orElseThrow();
        assertEquals("PS1", changedPhaseTapChanger.transformerId());
        assertNull(changedPhaseTapChanger.side());
        assertEquals(1, changedPhaseTapChanger.initialTap());
        assertEquals(0, changedPhaseTapChanger.finalTap());
    }

    @Test
    void testWithNonImpedantLineConnectedToSlackBus() {
        Network network = IeeeCdfNetworkFactory.create14();
        network.getLine("L1-2-1").setR(0).setX(0);
        network.getLine("L4-5-1").setR(0).setX(0);

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        List<StateMonitor> monitors = Collections.emptyList();

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);
        assertEquals(20, result.getPostContingencyResults().size()); // assert there is no contingency simulation failure
    }

    @Test
    void testWithNonImpedantLineConnectedToSlackBusFastDc() {
        Network network = IeeeCdfNetworkFactory.create14();
        network.getLine("L1-2-1").setR(0).setX(0);
        network.getLine("L4-5-1").setR(0).setX(0);

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        List<StateMonitor> monitors = Collections.emptyList();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDc(true);
        OpenLoadFlowParameters.create(lfParameters);
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(true);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(20, result.getPostContingencyResults().size()); // assert there is no contingency simulation failure
    }

    @Test
    void testHvdcAcEmulation() {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        network.getHvdcLine("hvdc34").newExtension(HvdcAngleDroopActivePowerControlAdder.class)
                .withDroop(180)
                .withP0(0.f)
                .withEnabled(true)
                .add();
        network.getGeneratorStream().forEach(generator -> generator.setMaxP(10));

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX)
                .setHvdcAcEmulation(true);
        OpenLoadFlowParameters.create(parameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.MOST_MESHED);

        List<Contingency> contingencies = new ArrayList<>();
        contingencies.add(Contingency.line("l12"));
        contingencies.add(Contingency.line("l46"));
        contingencies.add(Contingency.generator("g1"));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(-1.768, preContingencyResult.getNetworkResult().getBranchResult("l25").getP1(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult g1ContingencyResult = getPostContingencyResult(result, "g1");
        assertEquals(-2.781, g1ContingencyResult.getNetworkResult().getBranchResult("l25").getP1(), LoadFlowAssert.DELTA_POWER);

        List<Contingency> contingencies2 = new ArrayList<>();
        contingencies2.add(Contingency.hvdcLine("hvdc34"));
        contingencies2.add(Contingency.generator("g1"));
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies2, monitors, parameters);

        // post-contingency tests
        PostContingencyResult hvdcContingencyResult = getPostContingencyResult(result2, "hvdc34");
        assertEquals(-2.000, hvdcContingencyResult.getNetworkResult().getBranchResult("l25").getP1(), LoadFlowAssert.DELTA_POWER);

        PostContingencyResult g1ContingencyResult2 = getPostContingencyResult(result, "g1");
        assertEquals(-2.781, g1ContingencyResult2.getNetworkResult().getBranchResult("l25").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testHvdcAcEmulationWarmStart() {
        Network n = HvdcNetworkFactory.createHvdcACEmulationWithHighImpedanceLines();
        LoadFlowParameters params = new LoadFlowParameters();
        params.setHvdcAcEmulation(true);
        params.addExtension(OpenLoadFlowParameters.class,
                new OpenLoadFlowParameters()
                        .setSlackDistributionFailureBehavior(OpenLoadFlowParameters.SlackDistributionFailureBehavior.FAIL));
        LoadFlowResult r = runLoadFlow(n, params);
        assertTrue(r.isFullyConverged());
        assertActivePowerEquals(0.0126, n.getLine("l12").getTerminal1());
        assertActivePowerEquals(628.146, n.getLine("l12big").getTerminal1());
        assertActivePowerEquals(606.357, n.getLine("l34").getTerminal1());
        assertActivePowerEquals(193.642, n.getLine("l14").getTerminal1());

        n.getLine("l12big").disconnect();

        ReportNode report = ReportNode.newRootReportNode().withMessageTemplate("test").build();

        // Run - N-K mode: previous values and start with frozen HVDC
        params.getExtension(OpenLoadFlowParameters.class).setStartWithFrozenACEmulation(true);
        params.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES);

        LoadFlowRunParameters runParameters = new LoadFlowRunParameters()
                .setReportNode(report)
                .setParameters(params)
                .setComputationManager(computationManager);
        r = loadFlowRunner.run(n, n.getVariantManager().getWorkingVariantId(), runParameters);
        assertFalse(r.isFullyConverged());
        assertEquals(LoadFlowResult.ComponentResult.Status.MAX_ITERATION_REACHED, r.getComponentResults().get(0).getStatus());
        assertReportContains("Freezing HVDC hvdc23 at previous active setPoint: 620\\.15[0-9]* MW from station cs2 to station cs3", report);
        n.getLineStream().forEach(l -> {
            System.out.println(l.getId() + " " + l.getTerminal1().getP() + " MW " + l.getTerminal2().getP() + " MW");
        });

        // The same network would converge with a DC init
        params.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.UNIFORM_VALUES);
        params.getExtension(OpenLoadFlowParameters.class).setStartWithFrozenACEmulation(false);
        params.getExtension(OpenLoadFlowParameters.class).setVoltageInitModeOverride(OpenLoadFlowParameters.VoltageInitModeOverride.NONE);
        r = runLoadFlow(n, params);
        assertTrue(r.isFullyConverged());
        assertActivePowerEquals(71.821, n.getLine("l12").getTerminal1());
        assertActivePowerEquals(62.422, n.getLine("l34").getTerminal1());
        assertActivePowerEquals(737.577, n.getLine("l14").getTerminal1());

        // Now test in Security Analysis
        n = HvdcNetworkFactory.createHvdcACEmulationWithHighImpedanceLines();
        report = ReportNode.newRootReportNode().withMessageTemplate("test").build();
        Contingency c = new Contingency("l12big", new LineContingency("l12big"));

        SecurityAnalysisParameters asParams = new SecurityAnalysisParameters();
        asParams.setLoadFlowParameters(params);
        SecurityAnalysisResult result = runSecurityAnalysis(n, List.of(c), Collections.emptyList(), asParams, report);
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(PostContingencyComputationStatus.MAX_ITERATION_REACHED, result.getPostContingencyResults().get(0).getStatus());
        assertReportContains("Freezing HVDC hvdc23 at previous active setPoint: 620\\.15[0-9]* MW from station cs2 to station cs3", report);

        // Test in security analysis with warm start off
        asParams.addExtension(OpenSecurityAnalysisParameters.class, new OpenSecurityAnalysisParameters().setStartWithFrozenACEmulation(false));
        result = runSecurityAnalysis(n, List.of(c), Collections.emptyList(), asParams, report);
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
    }

    @Test
    void testHvdcSetpoint() {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();
        network.getHvdcLine("hvdc34").newExtension(HvdcAngleDroopActivePowerControlAdder.class)
                .withDroop(180)
                .withP0(0.f)
                .withEnabled(true)
                .add();
        network.getGeneratorStream().forEach(generator -> generator.setMaxP(10));

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX)
                .setHvdcAcEmulation(false); // will be operated in set point
        OpenLoadFlowParameters.create(parameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.MOST_MESHED);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        List<Contingency> contingencies = List.of(new Contingency("hvdc34", new HvdcLineContingency("hvdc34")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(-0.021, preContingencyResult.getNetworkResult().getBranchResult("l25").getP1(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult g1ContingencyResult = getPostContingencyResult(result, "hvdc34");
        assertEquals(-1.998, g1ContingencyResult.getNetworkResult().getBranchResult("l25").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testContingencyOnHvdcLcc() {
        Network network = HvdcNetworkFactory.createTwoCcLinkedByAHvdcWithGenerators();

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setSlackBusPMaxMismatch(0.0001);
        parameters.addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);

        List<Contingency> contingencies = List.of(new Contingency("hvdc34", new HvdcLineContingency("hvdc34")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        network.getHvdcLine("hvdc34").getConverterStation1().getTerminal().disconnect();
        network.getHvdcLine("hvdc34").getConverterStation2().getTerminal().disconnect();
        runLoadFlow(network, parameters);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(1.360, preContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-0.360, preContingencyResult.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.596, preContingencyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "hvdc34");
        assertEquals(network.getLine("l12").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l12").getTerminal1().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l12").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l13").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l13").getTerminal1().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l13").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l23").getQ1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testContingencyOnHvdcVsc() {
        Network network = HvdcNetworkFactory.createTwoCcLinkedByAHvdcVscWithGenerators();

        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setSlackBusPMaxMismatch(0.0001);
        parameters.addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);

        List<Contingency> contingencies = List.of(new Contingency("hvdc34", new HvdcLineContingency("hvdc34")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        network.getHvdcLine("hvdc34").getConverterStation1().getTerminal().disconnect();
        network.getHvdcLine("hvdc34").getConverterStation2().getTerminal().disconnect();
        runLoadFlow(network, parameters);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(1.25, preContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-0.228, preContingencyResult.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-1.727, preContingencyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "hvdc34");
        assertEquals(network.getLine("l12").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l12").getTerminal1().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l12").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l13").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l13").getTerminal1().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l13").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l23").getQ1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testEmptyNetwork() {
        Network network = Network.create("empty", "");
        SecurityAnalysisResult result = runSecurityAnalysis(network);
        assertSame(LoadFlowResult.ComponentResult.Status.FAILED, result.getPreContingencyResult().getStatus());
    }

    @Test
    void testDivergenceStatus() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        network.getLine("NHV1_NHV2_1").setR(100).setX(-999);
        network.getLine("NHV1_NHV2_2").setR(100).setX(-999);
        SecurityAnalysisResult result = runSecurityAnalysis(network);
        assertSame(LoadFlowResult.ComponentResult.Status.MAX_ITERATION_REACHED, result.getPreContingencyResult().getStatus());
    }

    @Test
    void testSwitchContingency() {
        Network network = createNodeBreakerNetwork();

        List<Contingency> contingencies = List.of(new Contingency("C", new SwitchContingency("C")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());

        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(301.884, preContingencyResult.getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-300, preContingencyResult.getNetworkResult().getBranchResult("L1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(301.884, preContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-300, preContingencyResult.getNetworkResult().getBranchResult("L2").getP2(), LoadFlowAssert.DELTA_POWER);

        // post-contingency tests
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "C");
        assertEquals(0.099, postContingencyResult.getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-0.083, postContingencyResult.getNetworkResult().getBranchResult("L1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(607.682, postContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-599.918, postContingencyResult.getNetworkResult().getBranchResult("L2").getP2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSwitchContingency2() {
        Network network = BusBreakerNetworkFactory.create();

        List<Contingency> contingencies = List.of(new Contingency("C", new SwitchContingency("C")),
                                                  new Contingency("C2", new LoadContingency("LD")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());

        // post-contingency tests
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "C");
        assertEquals(607.782, postContingencyResult.getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(-600.016, postContingencyResult.getNetworkResult().getBranchResult("L1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0, postContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0163, postContingencyResult.getNetworkResult().getBranchResult("L2").getP2(), LoadFlowAssert.DELTA_POWER);

        PostContingencyResult postContingencyResult2 = getPostContingencyResult(result, "C2");
        assertEquals(0.0180, postContingencyResult2.getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0, postContingencyResult2.getNetworkResult().getBranchResult("L1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0180, postContingencyResult2.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0, postContingencyResult2.getNetworkResult().getBranchResult("L2").getP2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testSwitchContingencyNotFound() {
        Network network = createNodeBreakerNetwork();

        List<Contingency> contingencies = List.of(new Contingency("X", new SwitchContingency("X")));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        var e = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, monitors));
        assertTrue(e.getCause() instanceof PowsyblException);
        assertEquals("Switch 'X' not found in the network", e.getCause().getMessage());
    }

    @Test
    void testSwitchLoopIssue() {
        Network network = SwitchLoopIssueNetworkFactory.create();

        List<Contingency> contingencies = List.of(Contingency.line("L1"));

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        var result = runSecurityAnalysis(network, contingencies, monitors);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(-299.977, preContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(301.862, preContingencyResult.getNetworkResult().getBranchResult("L2").getP2(), LoadFlowAssert.DELTA_POWER);

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "L1");
        assertEquals(-599.882, postContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(608.214, postContingencyResult.getNetworkResult().getBranchResult("L2").getP2(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcPermanentCurrentLimitViolations(boolean dcFastMode) {
        Network network = FourBusNetworkFactory.create();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDc(true);
        setSlackBusId(lfParameters, "b1_vl");
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        network.getLine("l14").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(60.0).add();
        network.getLine("l12").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(120.0).add();
        network.getLine("l23").getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(150.0).add();
        network.getLine("l34").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(90.0).add();
        network.getLine("l13").getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(60.0).add();

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l14", "l12", "l23", "l34", "l13"), Collections.emptySet(), Collections.emptySet()));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(5, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(5, result.getPostContingencyResults().size());
        assertEquals(2, getPostContingencyResult(result, "l14").getLimitViolationsResult().getLimitViolations().size());
        assertEquals(192.450, getPostContingencyResult(result, "l14").getNetworkResult().getBranchResult("l12").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(962.250, getPostContingencyResult(result, "l14").getNetworkResult().getBranchResult("l13").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(2, getPostContingencyResult(result, "l12").getLimitViolationsResult().getLimitViolations().size());
        assertEquals(192.450, getPostContingencyResult(result, "l12").getNetworkResult().getBranchResult("l14").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(962.250, getPostContingencyResult(result, "l12").getNetworkResult().getBranchResult("l13").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(4, getPostContingencyResult(result, "l13").getLimitViolationsResult().getLimitViolations().size());
        assertEquals(577.350, getPostContingencyResult(result, "l13").getNetworkResult().getBranchResult("l12").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(577.350, getPostContingencyResult(result, "l13").getNetworkResult().getBranchResult("l14").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(1154.700, getPostContingencyResult(result, "l13").getNetworkResult().getBranchResult("l23").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(1154.700, getPostContingencyResult(result, "l13").getNetworkResult().getBranchResult("l34").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(4, getPostContingencyResult(result, "l23").getLimitViolationsResult().getLimitViolations().size());
        assertEquals(577.350, getPostContingencyResult(result, "l23").getNetworkResult().getBranchResult("l12").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(384.900, getPostContingencyResult(result, "l23").getNetworkResult().getBranchResult("l14").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(1347.150, getPostContingencyResult(result, "l23").getNetworkResult().getBranchResult("l13").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(962.250, getPostContingencyResult(result, "l23").getNetworkResult().getBranchResult("l34").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(4, getPostContingencyResult(result, "l34").getLimitViolationsResult().getLimitViolations().size());
        assertEquals(384.900, getPostContingencyResult(result, "l34").getNetworkResult().getBranchResult("l12").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(577.350, getPostContingencyResult(result, "l34").getNetworkResult().getBranchResult("l14").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(1347.150, getPostContingencyResult(result, "l34").getNetworkResult().getBranchResult("l13").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(962.250, getPostContingencyResult(result, "l34").getNetworkResult().getBranchResult("l23").getI1(), LoadFlowAssert.DELTA_I);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcTemporaryCurrentLimitViolations(boolean dcFastMode) {
        Network network = FourBusNetworkFactory.create();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDc(true)
                .setDcPowerFactor(Math.tan(0.4));
        setSlackBusId(lfParameters, "b1_vl");
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        network.getLine("l14").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(60.0)
                .beginTemporaryLimit().setName("60").setAcceptableDuration(Integer.MAX_VALUE).setValue(200.0).endTemporaryLimit()
                .beginTemporaryLimit().setName("0").setAcceptableDuration(60).setValue(Double.MAX_VALUE).endTemporaryLimit().add();
        network.getLine("l12").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(120.0)
                .beginTemporaryLimit().setName("60").setAcceptableDuration(Integer.MAX_VALUE).setValue(300.0).endTemporaryLimit()
                .beginTemporaryLimit().setName("0").setAcceptableDuration(60).setValue(Double.MAX_VALUE).endTemporaryLimit().add();
        network.getLine("l23").getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(150.0)
                .beginTemporaryLimit().setName("60").setAcceptableDuration(Integer.MAX_VALUE).setValue(500.0).endTemporaryLimit()
                .beginTemporaryLimit().setName("0").setAcceptableDuration(60).setValue(Double.MAX_VALUE).endTemporaryLimit().add();
        network.getLine("l34").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(90.0)
                .beginTemporaryLimit().setName("60").setAcceptableDuration(Integer.MAX_VALUE).setValue(300.0).endTemporaryLimit()
                .beginTemporaryLimit().setName("0").setAcceptableDuration(60).setValue(Double.MAX_VALUE).endTemporaryLimit().add();
        network.getLine("l13").getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(60.0)
                .beginTemporaryLimit().setName("60").setAcceptableDuration(Integer.MAX_VALUE).setValue(300.0).endTemporaryLimit()
                .beginTemporaryLimit().setName("0").setAcceptableDuration(60).setValue(Double.MAX_VALUE).endTemporaryLimit().add();

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l14", "l12", "l23", "l34", "l13"), Collections.emptySet(), Collections.emptySet()));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(5, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(5, result.getPostContingencyResults().size());
        assertEquals(2, result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(2, result.getPostContingencyResults().get(1).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(2).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(3).getLimitViolationsResult().getLimitViolations().size());
        assertEquals(4, result.getPostContingencyResults().get(4).getLimitViolationsResult().getLimitViolations().size());
    }

    @Test
    void testThreeWindingsTransformerContingency() {
        Network network = VoltageControlNetworkFactory.createNetworkWithT3wt();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        setSlackBusId(parameters, "VL_1");
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        List<Contingency> contingencies = List.of(new Contingency("T3wT", new ThreeWindingsTransformerContingency("T3wT")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        network.getThreeWindingsTransformer("T3wT").getLeg1().getTerminal().disconnect();
        network.getThreeWindingsTransformer("T3wT").getLeg2().getTerminal().disconnect();
        network.getThreeWindingsTransformer("T3wT").getLeg3().getTerminal().disconnect();
        setSlackBusId(parameters, "VL_1");
        loadFlowRunner.run(network, parameters);

        PostContingencyResult contingencyResult = getPostContingencyResult(result, "T3wT");
        assertEquals(network.getLine("LINE_12").getTerminal2().getP(), contingencyResult.getNetworkResult().getBranchResult("LINE_12").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("LINE_12").getTerminal2().getQ(), contingencyResult.getNetworkResult().getBranchResult("LINE_12").getQ2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(Set.of("LOAD_3", "LOAD_4", "T3wT"), contingencyResult.getConnectivityResult().getDisconnectedElements());

        network.getThreeWindingsTransformer("T3wT").getLeg1().getTerminal().connect();
        network.getThreeWindingsTransformer("T3wT").getLeg2().getTerminal().connect();
        network.getThreeWindingsTransformer("T3wT").getLeg3().getTerminal().connect();
        List<Contingency> contingencies2 = List.of(new Contingency("T3wT2", new ThreeWindingsTransformerContingency("T3wT2")));
        var e = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies2, monitors, securityAnalysisParameters));
        assertTrue(e.getCause() instanceof PowsyblException);
        assertEquals("Three windings transformer 'T3wT2' not found in the network", e.getCause().getMessage());
    }

    @Test
    void testIndirectlyDisconnectedElements() {
        Network network = VoltageControlNetworkFactory.createNetworkWithT3wtAndT2wt();
        // Disconnect leg1 so T3wT is only connected to the rest of the network by LINE_36
        // Then simulate a LINE_36 contingency
        network.getThreeWindingsTransformer("T3wT").getLeg1().getTerminal().disconnect();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setDistributedSlack(false);
        setSlackBusId(parameters, "VL_1");
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        List<Contingency> contingencies = List.of(new Contingency("LINE_36", new LineContingency("LINE_36")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        PostContingencyResult contingencyResult = getPostContingencyResult(result, "LINE_36");
        assertEquals(Set.of("LOAD_3", "LOAD_4", "LINE_36", "T3wT"), contingencyResult.getConnectivityResult().getDisconnectedElements());
    }

    @Test
    void testBoundaryLineContingency() {
        Network network = BoundaryFactory.createWithLoad();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        List<Contingency> contingencies = List.of(new Contingency("bl1", new BoundaryLineContingency("bl1")));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(75.18, result.getPreContingencyResult().getNetworkResult().getBranchResult("l1").getP1(), LoadFlowAssert.DELTA_POWER);

        var postContingencyResult = getPostContingencyResult(result, "bl1");
        assertEquals(3.333, postContingencyResult.getNetworkResult().getBranchResult("l1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(Set.of("bl1"), postContingencyResult.getConnectivityResult().getDisconnectedElements());
    }

    @Test
    void reportTest() throws IOException {
        var network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(PowsyblOpenLoadFlowReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("TestSecurityAnalysis")
                .build();

        LoadFlowParameters loadFlowParameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(loadFlowParameters)
                .setMaxRealisticVoltage(1.5);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setLoadFlowParameters(loadFlowParameters);
        runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters, reportNode);

        assertReportEquals("/saReportAC.txt", reportNode);
    }

    @Test
    void reportTestDc() throws IOException {
        var network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());

        List<Contingency> contingencies = createAllBranchesContingencies(network);

        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(PowsyblOpenLoadFlowReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("TestSecurityAnalysis")
                .build();

        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
                .setDc(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setLoadFlowParameters(loadFlowParameters);
        runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters, reportNode);

        assertReportEquals("/saReportDC.txt", reportNode);
    }

    @Test
    void testBranchOpenAtOneSideLoss() {
        var network = ConnectedComponentNetworkFactory.createTwoComponentWithGeneratorAndLoad();
        network.getLine("l46").getTerminal1().disconnect();
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l34")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), new SecurityAnalysisParameters(), ReportNode.NO_OP);
        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
    }

    @Test
    void testStatusConversion() {
        assertEquals(LoadFlowResult.ComponentResult.Status.MAX_ITERATION_REACHED,
                buildTestAcLoadFlowResult(AcSolverStatus.CONVERGED, OuterLoopStatus.UNSTABLE).toComponentResultStatus().status());
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED,
                buildTestAcLoadFlowResult(AcSolverStatus.CONVERGED, OuterLoopStatus.STABLE).toComponentResultStatus().status());
        assertEquals(LoadFlowResult.ComponentResult.Status.MAX_ITERATION_REACHED,
                buildTestAcLoadFlowResult(AcSolverStatus.MAX_ITERATION_REACHED, OuterLoopStatus.STABLE).toComponentResultStatus().status());
        assertEquals(LoadFlowResult.ComponentResult.Status.FAILED,
                buildTestAcLoadFlowResult(AcSolverStatus.SOLVER_FAILED, OuterLoopStatus.STABLE).toComponentResultStatus().status());
        assertEquals(LoadFlowResult.ComponentResult.Status.NO_CALCULATION,
                buildTestAcLoadFlowResult(AcSolverStatus.NO_CALCULATION, OuterLoopStatus.STABLE).toComponentResultStatus().status());
        assertEquals(LoadFlowResult.ComponentResult.Status.FAILED,
                buildTestAcLoadFlowResult(AcSolverStatus.UNREALISTIC_STATE, OuterLoopStatus.STABLE).toComponentResultStatus().status());

        assertEquals(PostContingencyComputationStatus.MAX_ITERATION_REACHED,
                AcSecurityAnalysis.postContingencyStatusFromAcLoadFlowResult(buildTestAcLoadFlowResult(AcSolverStatus.CONVERGED, OuterLoopStatus.UNSTABLE)));
        assertEquals(PostContingencyComputationStatus.CONVERGED,
                AcSecurityAnalysis.postContingencyStatusFromAcLoadFlowResult(buildTestAcLoadFlowResult(AcSolverStatus.CONVERGED, OuterLoopStatus.STABLE)));
        assertEquals(PostContingencyComputationStatus.MAX_ITERATION_REACHED,
                AcSecurityAnalysis.postContingencyStatusFromAcLoadFlowResult(buildTestAcLoadFlowResult(AcSolverStatus.MAX_ITERATION_REACHED, OuterLoopStatus.STABLE)));
        assertEquals(PostContingencyComputationStatus.SOLVER_FAILED,
                AcSecurityAnalysis.postContingencyStatusFromAcLoadFlowResult(buildTestAcLoadFlowResult(AcSolverStatus.SOLVER_FAILED, OuterLoopStatus.STABLE)));
        assertEquals(PostContingencyComputationStatus.NO_IMPACT,
                AcSecurityAnalysis.postContingencyStatusFromAcLoadFlowResult(buildTestAcLoadFlowResult(AcSolverStatus.NO_CALCULATION, OuterLoopStatus.STABLE)));
        assertEquals(PostContingencyComputationStatus.FAILED,
                AcSecurityAnalysis.postContingencyStatusFromAcLoadFlowResult(buildTestAcLoadFlowResult(AcSolverStatus.UNREALISTIC_STATE, OuterLoopStatus.STABLE)));
    }

    private AcLoadFlowResult buildTestAcLoadFlowResult(AcSolverStatus solverStatus, OuterLoopStatus outerLoopStatus) {
        LfNetwork lfNetwork = Mockito.mock(LfNetwork.class);
        return new AcLoadFlowResult(lfNetwork, 0, 0, solverStatus, new OuterLoopResult("", outerLoopStatus), Collections.singletonMap(0, 0d), Collections.singletonMap(0, 0d));
    }

    @Test
    void testConnectivityResultWhenNoSplitAc() {
        Network network = ConnectedComponentNetworkFactory.createTwoComponentWithGeneratorAndLoad();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l12")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        //Test AC
        parameters.getLoadFlowParameters().setDc(false);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, ReportNode.NO_OP);
        var postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(0, postContingencyResult.getConnectivityResult().getCreatedSynchronousComponentCount());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testConnectivityResultWhenNoSplitDc(boolean dcFastMode) {
        Network network = ConnectedComponentNetworkFactory.createTwoComponentWithGeneratorAndLoad();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l12")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        //Test DC
        parameters.getLoadFlowParameters().setDc(true);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        parameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, ReportNode.NO_OP);
        var postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(0, postContingencyResult.getConnectivityResult().getCreatedSynchronousComponentCount());
    }

    @Test
    void testConnectivityResultOnSplitAc() {
        Network network = ConnectedComponentNetworkFactory.createTwoComponentWithGeneratorAndLoad();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l34")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        //Test AC
        parameters.getLoadFlowParameters().setDc(false);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, new SecurityAnalysisParameters(), ReportNode.NO_OP);
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(1, postContingencyResult.getConnectivityResult().getCreatedSynchronousComponentCount());
        assertEquals(3.0, postContingencyResult.getConnectivityResult().getDisconnectedLoadActivePower());
        assertEquals(2.0, postContingencyResult.getConnectivityResult().getDisconnectedGenerationActivePower());
        assertTrue(postContingencyResult.getConnectivityResult().getDisconnectedElements().containsAll(
                List.of("d4", "d5", "g6", "l46", "l34", "l45", "l56")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testConnectivityResultOnSplitDc(boolean dcFastMode) {
        Network network = ConnectedComponentNetworkFactory.createTwoComponentWithGeneratorAndLoad();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l34")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        //Test DC
        parameters.getLoadFlowParameters().setDc(true);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        parameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, ReportNode.NO_OP);
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(1, postContingencyResult.getConnectivityResult().getCreatedSynchronousComponentCount());
        assertEquals(3.0, postContingencyResult.getConnectivityResult().getDisconnectedLoadActivePower());
        assertEquals(2.0, postContingencyResult.getConnectivityResult().getDisconnectedGenerationActivePower());
        assertTrue(postContingencyResult.getConnectivityResult().getDisconnectedElements().containsAll(List.of("d4", "d5", "g6", "l46", "l34", "l45", "l56")));
    }

    @Test
    void testConnectivityResultOnSplitThreeCCAc() {
        Network network = ConnectedComponentNetworkFactory.createThreeCcLinkedByASingleBus();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l34"), new BranchContingency("l45")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        //Test AC
        parameters.getLoadFlowParameters().setDc(false);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, ReportNode.NO_OP);
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(2, postContingencyResult.getConnectivityResult().getCreatedSynchronousComponentCount());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testConnectivityResultOnSplitThreeCCDc(boolean dcFastMode) {
        Network network = ConnectedComponentNetworkFactory.createThreeCcLinkedByASingleBus();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l34"), new BranchContingency("l45")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        //Test DC
        parameters.getLoadFlowParameters().setDc(true);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        parameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, ReportNode.NO_OP);
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(2, postContingencyResult.getConnectivityResult().getCreatedSynchronousComponentCount());
    }

    @Test
    void testDcFastModeInFirstSlackComponentOnly() {
        Network network = ConnectedComponentNetworkFactory.createThreeCcLinkedByASingleBus();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("line", new BranchContingency("l34"), new BranchContingency("l45")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        // Run fast DC security analysis
        parameters.getLoadFlowParameters().setDc(true);
        OpenLoadFlowParameters openLoadFlowParameters = OpenLoadFlowParameters.create(parameters.getLoadFlowParameters())
                .setSlackBusSelectionMode(SlackBusSelectionMode.NAME);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(true);
        parameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<List<String>> slackBusesIdList = List.of(List.of("b3_vl"), List.of("b3_vl", "b7_vl"), List.of("b3_vl", "b7_vl", "b10_vl"));
        // verify that for each list of slacks buses, fast dc sa runs only in component of first slack bus
        slackBusesIdList.forEach(slackBusesId -> {
            openLoadFlowParameters.setSlackBusesIds(slackBusesId)
                    .setMaxSlackBusCount(slackBusesId.size());
            SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, ReportNode.NO_OP);
            PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
            assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());

            // verify only flows in slack component have been computed
            assertEquals(3, postContingencyResult.getNetworkResult().getBranchResults().size());

            // verify flows on the branches
            assertEquals(-1, postContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
            assertEquals(0, postContingencyResult.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
            assertEquals(1, postContingencyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);

            // verify active load and generation of other components have been lost
            assertEquals(6, postContingencyResult.getConnectivityResult().getDisconnectedGenerationActivePower(), LoadFlowAssert.DELTA_POWER);
            assertEquals(7, postContingencyResult.getConnectivityResult().getDisconnectedLoadActivePower(), LoadFlowAssert.DELTA_POWER);
        });
    }

    @Test
    void testStaticVarCompensatorContingency() {
        Network network = VoltageControlNetworkFactory.createWithStaticVarCompensator();
        network.getStaticVarCompensator("svc1").setLocalTargetV(385).getVoltageRegulation().setMode(RegulationMode.VOLTAGE);
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("svc1", new StaticVarCompensatorContingency("svc1")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        // test AC
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, ReportNode.NO_OP);

        // compare with a simple load low
        network.getStaticVarCompensator("svc1").getTerminal().disconnect();
        loadFlowRunner.run(network, parameters.getLoadFlowParameters());

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "svc1");
        assertEquals(network.getLine("l1").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal2().getP(), postContingencyResult.getNetworkResult().getBranchResult("l1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal1().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l1").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal2().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l1").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testStaticVarCompensatorContingencyWithStandByAutomaton() {
        Network network = VoltageControlNetworkFactory.createWithStaticVarCompensator();
        StaticVarCompensator svc1 = network.getStaticVarCompensator("svc1");
        svc1.setLocalTargetV(385).getVoltageRegulation().setMode(RegulationMode.VOLTAGE);
        svc1.newExtension(StandbyAutomatonAdder.class)
                .withHighVoltageThreshold(400)
                .withLowVoltageThreshold(380)
                .withLowVoltageSetpoint(385)
                .withHighVoltageSetpoint(395)
                .withB0(-0.001f)
                .withStandbyStatus(true)
                .add();
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("svc1", new StaticVarCompensatorContingency("svc1")),
                new Contingency("ld1", new LoadContingency("ld1")));
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();

        // test AC
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters, ReportNode.NO_OP);

        // compare with a simple load low
        network.getStaticVarCompensator("svc1").getTerminal().disconnect();
        loadFlowRunner.run(network);

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "svc1");
        assertEquals(network.getLine("l1").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal2().getP(), postContingencyResult.getNetworkResult().getBranchResult("l1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal1().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l1").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal2().getQ(), postContingencyResult.getNetworkResult().getBranchResult("l1").getQ2(), LoadFlowAssert.DELTA_POWER);

        // test restore.
        network.getStaticVarCompensator("svc1").getTerminal().connect();
        network.getLoad("ld1").getTerminal().disconnect();
        loadFlowRunner.run(network);
        PostContingencyResult postContingencyResult2 = getPostContingencyResult(result, "ld1");
        assertEquals(network.getLine("l1").getTerminal1().getP(), postContingencyResult2.getNetworkResult().getBranchResult("l1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal2().getP(), postContingencyResult2.getNetworkResult().getBranchResult("l1").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal1().getQ(), postContingencyResult2.getNetworkResult().getBranchResult("l1").getQ1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l1").getTerminal2().getQ(), postContingencyResult2.getNetworkResult().getBranchResult("l1").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testBusBarSectionContingency() {
        Network network = createNodeBreakerNetwork();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_1");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        List<Contingency> contingencies = Stream.of("BBS1")
                .map(id -> new Contingency(id, new BusbarSectionContingency(id)))
                .collect(Collectors.toList());

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        NetworkResult preContingencyNetworkResult = result.getPreContingencyResult().getNetworkResult();
        assertEquals(446.765, preContingencyNetworkResult.getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(446.765, preContingencyNetworkResult.getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);

        assertEquals(945.514, getPostContingencyResult(result, "BBS1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertNull(getPostContingencyResult(result, "BBS1").getNetworkResult().getBranchResult("L1"));

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setContingencyPropagation(false);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        NetworkResult preContingencyNetworkResult2 = result2.getPreContingencyResult().getNetworkResult();
        assertEquals(446.765, preContingencyNetworkResult2.getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(446.765, preContingencyNetworkResult2.getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);

        assertEquals(915.953, getPostContingencyResult(result2, "BBS1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(84.923, getPostContingencyResult(result2, "BBS1").getNetworkResult().getBranchResult("L1").getI2(), LoadFlowAssert.DELTA_I);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcBusBarSectionContingency(boolean dcFastMode) {
        Network network = createNodeBreakerNetwork();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        lfParameters.setDc(true);
        setSlackBusId(lfParameters, "VL1_1");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        // set dc sa mode
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = Stream.of("BBS1")
                .map(id -> new Contingency(id, new BusbarSectionContingency(id)))
                .collect(Collectors.toList());

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        NetworkResult preContingencyNetworkResult = result.getPreContingencyResult().getNetworkResult();
        assertEquals(433.012, preContingencyNetworkResult.getBranchResult("L1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(433.012, preContingencyNetworkResult.getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);

        assertEquals(866.025, getPostContingencyResult(result, "BBS1").getNetworkResult().getBranchResult("L2").getI1(), LoadFlowAssert.DELTA_I);
    }

    @Test
    void testBusBarSectionContingencyIssue() {
        Network network = NodeBreakerNetworkFactory.create3Bars();
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_0"); // issue with slack bus to be disabled.
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new SwitchContingency("B1"), new SwitchContingency("C1"))));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "contingency");
        assertEquals(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(400.0, postContingencyResult.getNetworkResult().getBusResult("BBS2").getV(), DELTA_V);
        assertEquals(0.0, postContingencyResult.getNetworkResult().getBusResult("BBS2").getAngle(), DELTA_ANGLE);
        assertEquals(400.0, postContingencyResult.getNetworkResult().getBusResult("BBS3").getV(), DELTA_V);
        assertEquals(0.0, postContingencyResult.getNetworkResult().getBusResult("BBS3").getAngle(), DELTA_ANGLE);
        assertEquals(393.577, postContingencyResult.getNetworkResult().getBusResult("BBS4").getV(), DELTA_V);
        assertEquals(-3.561631, postContingencyResult.getNetworkResult().getBusResult("BBS4").getAngle(), DELTA_ANGLE);
    }

    @Test
    void testLoadContingencyNoImpact() {
        Network network = SecurityAnalysisTestNetworkFactory.createWithFixedCurrentLimits();
        List<Contingency> contingencies = List.of(new Contingency("Load contingency", new LoadContingency("LD1")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies);
        assertEquals(1, result.getPostContingencyResults().size());
        contingencies = List.of(new Contingency("Load contingency", new LoadContingency("LD1")),
                                new Contingency("Switch contingency", new SwitchContingency("S1VL1_BBS1_GEN_DISCONNECTOR")));
        result = runSecurityAnalysis(network, contingencies);
        assertEquals(2, result.getPostContingencyResults().size());
    }

    @Test
    void testWithVoltageRemoteControl() {
        Network network = VoltageControlNetworkFactory.createWithSimpleRemoteControl();
        List<Contingency> contingencies = List.of(new Contingency("contingency",
                List.of(new BranchContingency("l12"), new BranchContingency("l31"))));
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "b4_vl");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        assertDoesNotThrow(() -> {
            runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters);
        });
    }

    @Test
    void testWithReactivePowerRemoteControl() {
        Network network = ReactivePowerControlNetworkFactory.createWithGeneratorRemoteControl();
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l14", "l34"), Collections.emptySet(), Collections.emptySet()));
        List<Contingency> contingencies = List.of(
                new Contingency("contingency1", List.of(new BranchContingency("l34"))),
                new Contingency("contingency2", List.of(new GeneratorContingency("g4")))
        );
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        OpenLoadFlowParameters openLoadFlowParameters = OpenLoadFlowParameters.create(lfParameters);
        openLoadFlowParameters.setGeneratorReactivePowerRemoteControl(true)
                .setNewtonRaphsonStoppingCriteriaType(NewtonRaphsonStoppingCriteriaType.PER_EQUATION_TYPE_CRITERIA)
                .setMaxReactivePowerMismatch(DELTA_POWER); // needed to ensure convergence within a DELTA_POWER tolerance in Q for the controlled branch
        LoadFlow.run(network, lfParameters);
        assertReactivePowerEquals(4, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(6.198, network.getLine("l14").getTerminal2());

        network.getGenerator("g4").getTerminal().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertReactivePowerEquals(0.124, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(-0.124, network.getLine("l14").getTerminal2());
        network.getGenerator("g4").getTerminal().connect();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        // pre contingency
        // - l34 is controlled by g4 to have Q2 = 4 MVar
        assertEquals(4, result.getPreContingencyResult().getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(6.198, result.getPreContingencyResult().getNetworkResult().getBranchResult("l14").getQ2(), DELTA_POWER);
        // post contingency 1
        assertEquals(2, result.getPostContingencyResults().size());
        PostContingencyResult postContingencyResult1 = getPostContingencyResult(result, "contingency1");
        assertEquals(0, postContingencyResult1.getNetworkResult().getBranchResult("l14").getQ2(), DELTA_POWER);
        // post contingency 2: generator g4 is off
        // - l34 is no longer controlled by g4, so it must have its Q2 != 4 (pre contingency)
        PostContingencyResult postContingencyResult2 = getPostContingencyResult(result, "contingency2");
        assertEquals(0.124, postContingencyResult2.getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(-0.124, postContingencyResult2.getNetworkResult().getBranchResult("l14").getQ2(), DELTA_POWER);
    }

    @Test
    void testWithReactivePowerRemoteControl2() {
        Network network = ReactivePowerControlNetworkFactory.createWithGeneratorRemoteControl2();
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l12", "l34"), Collections.emptySet(), Collections.emptySet()));
        List<Contingency> contingencies = List.of(
                new Contingency("contingency1", List.of(new BranchContingency("l12"))),
                new Contingency("contingency2", List.of(new GeneratorContingency("g4")))
        );
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        lfParameters.setUseReactiveLimits(true);
        OpenLoadFlowParameters openLoadFlowParameters = OpenLoadFlowParameters.create(lfParameters);
        openLoadFlowParameters.setGeneratorReactivePowerRemoteControl(true)
                .setNewtonRaphsonStoppingCriteriaType(NewtonRaphsonStoppingCriteriaType.PER_EQUATION_TYPE_CRITERIA)
                .setMaxReactivePowerMismatch(DELTA_POWER); // needed to ensure convergence within a DELTA_POWER tolerance in Q for the controlled branch
        LoadFlow.run(network, lfParameters);
        assertReactivePowerEquals(1, network.getLine("l12").getTerminal2());
        assertReactivePowerEquals(4.409, network.getLine("l34").getTerminal2());

        network.getBranch("l12").getTerminal1().disconnect();
        network.getBranch("l12").getTerminal2().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertReactivePowerEquals(0.481, network.getLine("l34").getTerminal2());
        network.getBranch("l12").getTerminal1().connect();
        network.getBranch("l12").getTerminal2().connect();

        network.getGenerator("g4").getTerminal().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertReactivePowerEquals(-0.066, network.getLine("l12").getTerminal2());
        assertReactivePowerEquals(0.125, network.getLine("l34").getTerminal2());
        network.getGenerator("g4").getTerminal().connect();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // pre contingency
        // - l12 is controlled by g4 to have Q2 = 1 MVar
        assertEquals(1, result.getPreContingencyResult().getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
        assertEquals(4.409, result.getPreContingencyResult().getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(2, result.getPostContingencyResults().size());
        // post contingency 1: controlled branch l12 is off
        assertEquals(0.481, getPostContingencyResult(result, "contingency1").getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        // post contingency 2: generator g4 is off
        assertEquals(-0.066, getPostContingencyResult(result, "contingency2").getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
        assertEquals(0.125, getPostContingencyResult(result, "contingency2").getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
    }

    @Test
    void testWithSharedReactivePowerRemoteControl() {
        Network network = ReactivePowerControlNetworkFactory.createWithGeneratorsRemoteControlShared();
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l12", "l34"), Collections.emptySet(), Collections.emptySet()));
        List<Contingency> contingencies = List.of(
                new Contingency("contingency1", List.of(new BranchContingency("l34"))),
                new Contingency("contingency2", List.of(new GeneratorContingency("g1"))),
                new Contingency("contingency3", List.of(new GeneratorContingency("g4"))),
                new Contingency("contingency4", List.of(new GeneratorContingency("g1"), new GeneratorContingency("g1Bis"))),
                new Contingency("contingency5", List.of(new GeneratorContingency("g1"), new GeneratorContingency("g4")))
        );
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        lfParameters.setUseReactiveLimits(true);
        OpenLoadFlowParameters openLoadFlowParameters = OpenLoadFlowParameters.create(lfParameters);
        openLoadFlowParameters.setGeneratorReactivePowerRemoteControl(true)
                .setNewtonRaphsonStoppingCriteriaType(NewtonRaphsonStoppingCriteriaType.PER_EQUATION_TYPE_CRITERIA)
                .setMaxReactivePowerMismatch(DELTA_POWER); // needed to ensure convergence within a DELTA_POWER tolerance in Q for the controlled branch
        LoadFlow.run(network, lfParameters);
        assertReactivePowerEquals(2, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(-2.814, network.getLine("l12").getTerminal2());

        network.getBranch("l34").getTerminal1().disconnect();
        network.getBranch("l34").getTerminal2().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertReactivePowerEquals(0.927, network.getLine("l12").getTerminal2());
        network.getBranch("l34").getTerminal1().connect();
        network.getBranch("l34").getTerminal2().connect();

        network.getGenerator("g1").getTerminal().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertReactivePowerEquals(2, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(-2.126, network.getLine("l12").getTerminal2());
        network.getGenerator("g1").getTerminal().connect();

        network.getGenerator("g4").getTerminal().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertReactivePowerEquals(2, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(-5.960, network.getLine("l12").getTerminal2());
        network.getGenerator("g4").getTerminal().connect();

        network.getGenerator("g1").getTerminal().disconnect();
        network.getGenerator("g1Bis").getTerminal().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertReactivePowerEquals(2, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(-0.927, network.getLine("l12").getTerminal2());
        network.getGenerator("g1").getTerminal().connect();
        network.getGenerator("g1Bis").getTerminal().connect();

        network.getGenerator("g1").getTerminal().disconnect();
        network.getGenerator("g4").getTerminal().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertReactivePowerEquals(2, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(-5.962, network.getLine("l12").getTerminal2());
        network.getGenerator("g1").getTerminal().connect();
        network.getGenerator("g4").getTerminal().connect();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // pre contingency
        // - l34 is controlled by g1, g1Bis and g4 to have Q2 = 2 MVar
        assertEquals(2, result.getPreContingencyResult().getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(-2.814, result.getPreContingencyResult().getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
        assertEquals(5, result.getPostContingencyResults().size());
        // post contingency 1: branch l34 is off
        assertEquals(0.927, getPostContingencyResult(result, "contingency1").getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
        // post contingency 2: g1 is off
        assertEquals(2, getPostContingencyResult(result, "contingency2").getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(-2.126, getPostContingencyResult(result, "contingency2").getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
        // post contingency 3: g4 is off
        assertEquals(2, getPostContingencyResult(result, "contingency3").getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(-5.960, getPostContingencyResult(result, "contingency3").getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
        // post contingency 4: g1 and g1Bis are off
        assertEquals(2, getPostContingencyResult(result, "contingency4").getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(-0.927, getPostContingencyResult(result, "contingency4").getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
        // post contingency 4: g1 and g4 are off
        assertEquals(2, getPostContingencyResult(result, "contingency5").getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(-5.962, getPostContingencyResult(result, "contingency5").getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
    }

    @Test
    void testWithTransformerVoltageControl() {
        Network network = VoltageControlNetworkFactory.createWithTransformerSharedRemoteControl();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new BranchContingency("T2wT2"))));
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL_1");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        lfParameters.setTransformerVoltageControlOn(true);
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setTransformerVoltageControlMode(OpenLoadFlowParameters.TransformerVoltageControlMode.INCREMENTAL_VOLTAGE_CONTROL);
        lfParameters.addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters);
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
    }

    @Test
    void testWithTwoVoltageControls() {
        Network network = VoltageControlNetworkFactory.createWithTwoVoltageControls();
        List<Contingency> contingencies = List.of(new Contingency("contingency",
                List.of(new BranchContingency("l12"), new BranchContingency("l13"))));
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "b5_vl");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        assertDoesNotThrow(() -> {
            runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters);
        });
    }

    @Test
    void testWithShuntAndGeneratorVoltageControls() {
        Network network = VoltageControlNetworkFactory.createWithShuntAndGeneratorVoltageControl();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new BranchContingency("l12"))));
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "b1_vl");
        lfParameters.setShuntCompensatorVoltageControlOn(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Collections.emptySet(), Collections.singleton("b1_vl"), Collections.emptySet()));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(0.99044, result.getPostContingencyResults().get(0).getNetworkResult().getBusResult("b1").getV(), LoadFlowAssert.DELTA_V);
    }

    @Test
    void testWithShuntAndGeneratorVoltageControls2() {
        Network network = VoltageControlNetworkFactory.createNetworkWith2T2wt();
        network.getTwoWindingsTransformer("T2wT1").getRatioTapChanger()
                .setTapPosition(0)
                .getVoltageRegulation()
                    .setTargetDeadband(6.0)
                    .setRegulating(true)
                    .setTerminal(network.getTwoWindingsTransformer("T2wT1").getTerminal1(), 130.0);
        network.getTwoWindingsTransformer("T2wT2").getRatioTapChanger()
                .setTapPosition(0)
                .getVoltageRegulation()
                    .setTargetDeadband(6.0)
                    .setRegulating(true)
                    .setTerminal(network.getTwoWindingsTransformer("T2wT2").getTerminal1(), 130.0);
        Generator gen1 = network.getGenerator("GEN_1");
        gen1.getVoltageRegulation().setTerminal(network.getLine("LINE_12").getTerminal2(), gen1.getRegulatingTargetV());
        network.getVoltageLevel("VL_3").newGenerator()
                .setId("GEN_3")
                .setBus("BUS_3")
                .setMinP(0.0)
                .setMaxP(140)
                .setTargetP(1)
                .setLocalTargetV(33)
                .newVoltageRegulation().withMode(RegulationMode.VOLTAGE).add()
                .add();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new BranchContingency("LINE_12"))));
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL_3");
        lfParameters.setTransformerVoltageControlOn(true);
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setTransformerVoltageControlMode(OpenLoadFlowParameters.TransformerVoltageControlMode.AFTER_GENERATOR_VOLTAGE_CONTROL);
        lfParameters.addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Collections.emptySet(), Collections.singleton("VL_2"), Collections.emptySet()));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(111.761, result.getPostContingencyResults().get(0).getNetworkResult().getBusResult("BUS_2").getV(), LoadFlowAssert.DELTA_V);
    }

    @Test
    void testUpdateReactiveKeysAfterGeneratorContingency() {
        // g1 and g1Bis at b1
        Network network = VoltageControlNetworkFactory.createFourBusNetworkWithSharedVoltageControl();
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l12", "l34"), Set.of("b4_vl"), Collections.emptySet()));
        List<Contingency> contingencies = List.of(new Contingency("g1", List.of(new GeneratorContingency("g1"))));
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        LoadFlow.run(network, lfParameters);
        assertVoltageEquals(1.2, network.getBusBreakerView().getBus("b4"));
        assertReactivePowerEquals(1.372, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(-1.814, network.getLine("l12").getTerminal2());

        network.getGenerator("g1").getTerminal().disconnect();
        LoadFlow.run(network, lfParameters.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES));
        assertVoltageEquals(1.2, network.getBusBreakerView().getBus("b4"));
        assertReactivePowerEquals(1.511, network.getLine("l34").getTerminal2());
        assertReactivePowerEquals(-1.517, network.getLine("l12").getTerminal2());
        network.getGenerator("g1").getTerminal().connect();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // pre contingency
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(1.2, preContingencyResult.getNetworkResult().getBusResult("b4").getV(), DELTA_V);
        assertEquals(1.372, preContingencyResult.getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(-1.814, preContingencyResult.getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
        // post contingency: g1 is off
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "g1");
        assertEquals(1.2, postContingencyResult.getNetworkResult().getBusResult("b4").getV(), DELTA_V);
        assertEquals(1.511, postContingencyResult.getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(-1.517, postContingencyResult.getNetworkResult().getBranchResult("l12").getQ2(), DELTA_POWER);
    }

    @Test
    void testWithTieLineContingency() {
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, new OpenSecurityAnalysisParameters().setCreateResultExtension(true));
        testWithTieLineContingency(securityAnalysisParameters);
    }

    @Test
    void testWithTieLineContingencyAreaInterchangeControl() {
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, new OpenSecurityAnalysisParameters().setCreateResultExtension(true));
        OpenLoadFlowParameters.create(securityAnalysisParameters.getLoadFlowParameters())
                .setAreaInterchangeControl(true);
        testWithTieLineContingency(securityAnalysisParameters);
    }

    void testWithTieLineContingency(SecurityAnalysisParameters securityAnalysisParameters) {
        Network network = BoundaryFactory.createWithTieLine();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new TieLineContingency("t12"))));
        List<StateMonitor> monitors = createNetworkMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(400.0, result.getPostContingencyResults().get(0).getNetworkResult().getBusResult("b4").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(400.0, result.getPostContingencyResults().get(0).getNetworkResult().getBusResult("b3").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(-0.0038, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("l34").getQ2(), LoadFlowAssert.DELTA_POWER);

        OlfBranchResult tieLineResultExt = result.getPreContingencyResult().getNetworkResult().getBranchResult("t12").getExtension(OlfBranchResult.class);
        assertEquals(400.0, tieLineResultExt.getV1(), DELTA_V);
        assertEquals(399.999, tieLineResultExt.getV2(), DELTA_V);
        assertEquals(0.002256, tieLineResultExt.getAngle1(), DELTA_ANGLE);
        assertEquals(0.0, tieLineResultExt.getAngle2(), DELTA_ANGLE);

        Set<String> allBranchIds = network.getBoundaryLineStream(BoundaryLineFilter.PAIRED).map(Identifiable::getId).collect(Collectors.toSet());
        List<StateMonitor> monitors2 = List.of(new StateMonitor(ContingencyContext.all(), allBranchIds, Collections.emptySet(), Collections.emptySet()));
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, monitors2, securityAnalysisParameters);
        BranchResult bl1Result = result2.getPreContingencyResult().getNetworkResult().getBranchResult("h1");
        assertEquals(35.0, bl1Result.getP1(), DELTA_POWER);
        assertEquals(Double.NaN, bl1Result.getP2());
        BranchResult bl2Result = result2.getPreContingencyResult().getNetworkResult().getBranchResult("h2");
        assertEquals(-35.0, bl2Result.getP1(), DELTA_POWER);
        assertEquals(Double.NaN, bl2Result.getP2());
    }

    @Test
    void testDuplicatedNetworkResultsIssueWithTieLineContingency() {
        Network network = BoundaryFactory.createWithTieLine();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, new OpenSecurityAnalysisParameters().setCreateResultExtension(true));
        Set<String> allBranchIds = network.getBoundaryLineStream(BoundaryLineFilter.PAIRED).map(Identifiable::getId).collect(Collectors.toSet());
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), allBranchIds, Collections.emptySet(), Collections.emptySet()));
        List<Contingency> contingencies = List.of(Contingency.branch("l34"));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(List.of("t12", "h1", "h2"), result.getPostContingencyResults().get(0).getNetworkResult().getBranchResults().stream().map(BranchResult::getBranchId).toList());
        Set<String> allBranchIds2 = Set.of("t12", "h1");
        List<StateMonitor> monitors2 = List.of(new StateMonitor(ContingencyContext.all(), allBranchIds2, Collections.emptySet(), Collections.emptySet()));
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, monitors2, securityAnalysisParameters);
        assertEquals(List.of("t12", "h1", "h2"), result2.getPostContingencyResults().get(0).getNetworkResult().getBranchResults().stream().map(BranchResult::getBranchId).toList());
    }

    @Test
    void testWithTieLineContingency2() {
        // using one of the two boundary line ids.
        Network network = BoundaryFactory.createWithTieLine();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new BoundaryLineContingency("h1"))));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(400.0, result.getPostContingencyResults().get(0).getNetworkResult().getBusResult("b4").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(400.0, result.getPostContingencyResults().get(0).getNetworkResult().getBusResult("b3").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(-0.0038, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("l34").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testWithTieLineContingency3() {
        Network network = BoundaryFactory.createWithTieLine();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new GeneratorContingency("g1"))));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(400.0, result.getPostContingencyResults().get(0).getNetworkResult().getBusResult("b4").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(399.875, result.getPostContingencyResults().get(0).getNetworkResult().getBusResult("b3").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(50.006, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("t12").getQ2(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testWithTieLineContingency4(boolean dcFastMode) {
        Network network = BoundaryFactory.createWithTieLine();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new GeneratorContingency("g1"))));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setDc(true);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(-50.0, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("t12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(50.0, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("t12").getP2(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testAcceptableDurations() {
        testAcceptableDurations(new SecurityAnalysisParameters());
    }

    @Test
    void testAcceptableDurationsAreaInterchangeControl() {
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenLoadFlowParameters.create(securityAnalysisParameters.getLoadFlowParameters())
                .setAreaInterchangeControl(true);
        testAcceptableDurations(securityAnalysisParameters);
    }

    void testAcceptableDurations(SecurityAnalysisParameters securityAnalysisParameters) {
        Network network = EurostagTutorialExample1Factory.createWithTieLine();
        network.getGenerator("GEN").setMaxP(4000).setMinP(-4000);

        TieLine line = network.getTieLine("NHV1_NHV2_1");
        line.getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits()
                .setPermanentLimit(900.0)
                .beginTemporaryLimit()
                    .setName("10'")
                    .setAcceptableDuration(600)
                    .setValue(1000.0)
                .endTemporaryLimit()
                .beginTemporaryLimit()
                    .setName("1'")
                    .setAcceptableDuration(60)
                    .setValue(1100.0)
                .endTemporaryLimit()
                .add();
        TieLine line2 = network.getTieLine("NHV1_NHV2_2");
        line2.getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits()
                .setPermanentLimit(900.0)
                .beginTemporaryLimit()
                    .setName("20'")
                    .setAcceptableDuration(1200)
                    .setValue(1000.0)
                .endTemporaryLimit()
                .beginTemporaryLimit()
                    .setName("N/A")
                    .setAcceptableDuration(60)
                    .setValue(1.7976931348623157E308D)
                .endTemporaryLimit()
                .add();
        ContingenciesProvider contingencies = n -> ImmutableList.of(
                new Contingency("contingency1", new BranchContingency("NHV1_NHV2_1")),
                new Contingency("contingency2", new TieLineContingency("NHV1_NHV2_2")),
                new Contingency("contingency3", new BoundaryLineContingency("NHV1_XNODE1")),
                new Contingency("contingency4", new BoundaryLineContingency("XNODE2_NHV2")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies.getContingencies(network), Collections.emptyList(), securityAnalysisParameters);

        LimitViolation violation0 = new LimitViolation("NHV1_NHV2_2", null, "DEFAULT", LimitViolationType.CURRENT, "20'",
                60, 1000.0, 1.0F, 1047.8598237521767, TwoSides.TWO.toThreeSides(), null);
        int compare0 = limitViolationComparator.compare(violation0, result.getPostContingencyResults().get(0)
                .getLimitViolationsResult().getLimitViolations().get(0));
        assertEquals(0, compare0);

        LimitViolation violation1 = new LimitViolation("NHV1_NHV2_1", null, "DEFAULT", LimitViolationType.CURRENT, "10'",
                60, 1000.0, 1.0F, 1047.8598237521767, TwoSides.TWO.toThreeSides(), null);
        int compare1 = limitViolationComparator.compare(violation1, result.getPostContingencyResults().get(1)
                .getLimitViolationsResult().getLimitViolations().get(0));
        assertEquals(0, compare1);

        int compare2 = limitViolationComparator.compare(violation0, result.getPostContingencyResults().get(2)
                .getLimitViolationsResult().getLimitViolations().get(0));
        assertEquals(0, compare2); // FIXME line open at one side

        int compare3 = limitViolationComparator.compare(violation1, result.getPostContingencyResults().get(3)
                .getLimitViolationsResult().getLimitViolations().get(0));
        assertEquals(0, compare3); // FIXME line open at one side

        line.getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(900.0).add();
        line2.getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(900.0).add();
        securityAnalysisParameters.getLoadFlowParameters().setDc(true);
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies.getContingencies(network), Collections.emptyList(), securityAnalysisParameters);

        LimitViolation violation4 = new LimitViolation("NHV1_NHV2_2", null, "DEFAULT", LimitViolationType.CURRENT, "permanent",
                2147483647, 899.9999999999999, 1.0F, 911.6056881941461, TwoSides.ONE.toThreeSides(), null);
        int compare4 = limitViolationComparator.compare(violation4, result2.getPostContingencyResults().get(0)
                .getLimitViolationsResult().getLimitViolations().get(0));
        assertEquals(0, compare4);
        LimitViolation violation5 = new LimitViolation("NHV1_NHV2_2", null, "DEFAULT", LimitViolationType.CURRENT, "permanent",
                1200, 899.9999999999999, 1.0F, 911.6056881941461, TwoSides.TWO.toThreeSides(), null);
        int compare5 = limitViolationComparator.compare(violation5, result2.getPostContingencyResults().get(0)
                .getLimitViolationsResult().getLimitViolations().get(1));
        assertEquals(0, compare5);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(true);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);
        SecurityAnalysisResult result3 = runSecurityAnalysis(network, contingencies.getContingencies(network), Collections.emptyList(), securityAnalysisParameters);
        LimitViolation violation6 = new LimitViolation("NHV1_NHV2_2", null, "DEFAULT", LimitViolationType.CURRENT, "permanent",
                2147483647, 899.9999999999999, 1.0F, 911.6056881941463, TwoSides.ONE.toThreeSides(), null);
        int compare6 = limitViolationComparator.compare(violation6, result3.getPostContingencyResults().get(0)
                .getLimitViolationsResult().getLimitViolations().get(0));
        assertEquals(0, compare6);
        LimitViolation violation7 = new LimitViolation("NHV1_NHV2_2", null, "DEFAULT", LimitViolationType.CURRENT, "permanent",
                1200, 899.9999999999999, 1.0F, 911.6056881941463, TwoSides.TWO.toThreeSides(), null);
        int compare7 = limitViolationComparator.compare(violation7, result3.getPostContingencyResults().get(0)
                .getLimitViolationsResult().getLimitViolations().get(1));
        assertEquals(0, compare7);
    }

    @Test
    void testWithControlledBranchContingency() {
        // PST 'PS1' regulates flow on terminal 1 of line 'L1'. Test contingency of L1.
        Network network = PhaseControlFactory.createNetworkWithT2wt();
        Line line1 = network.getLine("L1");
        network.getTwoWindingsTransformer("PS1").getPhaseTapChanger().setRegulationMode(PhaseTapChanger.RegulationMode.ACTIVE_POWER_CONTROL)
                .setTargetDeadband(1)
                .setRegulating(true)
                .setTapPosition(2)
                .setRegulationTerminal(line1.getTerminal1())
                .setRegulationValue(83);
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new LineContingency("L1"))));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setPhaseShifterRegulationOn(true);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(100.369, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("PS1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(100.184, result.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1, result.getPreContingencyResult().getChangedPhaseTapChangers().size());
        ChangedPhaseTapChanger changedPhaseTapChanger = result.getPreContingencyResult().getChangedPhaseTapChangers().stream().findFirst().orElseThrow();
        assertEquals("PS1", changedPhaseTapChanger.transformerId());
        assertNull(changedPhaseTapChanger.side());
        assertEquals(2, changedPhaseTapChanger.initialTap());
        assertEquals(0, changedPhaseTapChanger.finalTap());
        assertEmpty(result.getPostContingencyResults().get(0).getChangedPhaseTapChangers());

    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testBusContingency(boolean dcFastMode) {
        Network network = EurostagTutorialExample1Factory.createWithFixedCurrentLimits();
        network.getGenerator("GEN").setMaxP(900).setMinP(0);
        network.getGenerator("GEN2").setMaxP(900).setMinP(0);

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(lfParameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
                .setSlackBusesIds(List.of("NGEN"));
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = network.getBusBreakerView().getBusStream()
                .map(bus -> new Contingency(bus.getId(), new BusContingency(bus.getId())))
                .collect(Collectors.toList());

        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        NetworkResult preContingencyNetworkResult = result.getPreContingencyResult().getNetworkResult();
        assertEquals(456.769, preContingencyNetworkResult.getBranchResult("NHV1_NHV2_1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(456.769, preContingencyNetworkResult.getBranchResult("NHV1_NHV2_2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(15225.632, preContingencyNetworkResult.getBranchResult("NGEN_NHV1").getI1(), LoadFlowAssert.DELTA_I);

        assertEquals(91.606, getPostContingencyResult(result, "NLOAD").getNetworkResult().getBranchResult("NHV1_NHV2_1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(91.606, getPostContingencyResult(result, "NLOAD").getNetworkResult().getBranchResult("NHV1_NHV2_2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(3069.452, getPostContingencyResult(result, "NHV2").getNetworkResult().getBranchResult("NGEN_NHV1").getI1(), LoadFlowAssert.DELTA_I);
        // No output for NGEN and NVH1

        lfParameters.setDc(true);
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        NetworkResult preContingencyNetworkResult2 = result2.getPreContingencyResult().getNetworkResult();
        assertEquals(455.803, preContingencyNetworkResult2.getBranchResult("NHV1_NHV2_1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(455.803, preContingencyNetworkResult2.getBranchResult("NHV1_NHV2_2").getI1(), LoadFlowAssert.DELTA_I);

        assertEquals(0.0, getPostContingencyResult(result2, "NLOAD").getNetworkResult().getBranchResult("NHV1_NHV2_1").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(0.0, getPostContingencyResult(result2, "NLOAD").getNetworkResult().getBranchResult("NHV1_NHV2_2").getI1(), LoadFlowAssert.DELTA_I);
        assertEquals(3069.452, getPostContingencyResult(result, "NHV2").getNetworkResult().getBranchResult("NGEN_NHV1").getI1(), LoadFlowAssert.DELTA_I);
        // No output for NGEN and NVH1
    }

    @Test
    void testBusBarSectionBusResults() {
        var network = NodeBreakerNetworkFactory.create3barsAndJustOneVoltageLevel();
        List<Contingency> contingencies = List.of(new Contingency("C1", new SwitchContingency("C1")),
                new Contingency("C2", new SwitchContingency("C2")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setSlackBusSelectionMode(SlackBusSelectionMode.NAME).setSlackBusId("VL1_1");
        securityAnalysisParameters.getLoadFlowParameters().addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, ReportNode.NO_OP);
        assertEquals(3, result.getPreContingencyResult().getNetworkResult().getBusResults().size());
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals("BBS1", preContingencyResult.getNetworkResult().getBusResults().get(0).getBusId());
        assertEquals(400.0, preContingencyResult.getNetworkResult().getBusResult("BBS1").getV(), LoadFlowAssert.DELTA_V);
        assertEquals("BBS2", preContingencyResult.getNetworkResult().getBusResults().get(1).getBusId());
        assertEquals(400.0, preContingencyResult.getNetworkResult().getBusResult("BBS2").getV(), LoadFlowAssert.DELTA_V);
        assertEquals("BBS3", preContingencyResult.getNetworkResult().getBusResults().get(2).getBusId());
        assertEquals(400.0, preContingencyResult.getNetworkResult().getBusResult("BBS3").getV(), LoadFlowAssert.DELTA_V);
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "C1");
        assertNull(postContingencyResult.getNetworkResult().getBusResult("BBS1"));
        assertEquals(400.0, postContingencyResult.getNetworkResult().getBusResult("BBS2").getV(), LoadFlowAssert.DELTA_V);
        assertEquals(400.0, postContingencyResult.getNetworkResult().getBusResult("BBS3").getV(), LoadFlowAssert.DELTA_V);
    }

    @Test
    void testFilteredBusResults() {
        var network = NodeBreakerNetworkFactory.create3barsAndJustOneVoltageLevel();
        List<Contingency> contingencies = List.of(new Contingency("C1", new SwitchContingency("C1")),
                new Contingency("C2", new SwitchContingency("C2")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setModifiedMonitoredElementsParameters(new SecurityAnalysisParameters.ModifiedMonitoredElementsParameters()
                        .setVoltageModificationProportionalThreshold(1e-2));
        OpenLoadFlowParameters openLoadFlowParameters = new OpenLoadFlowParameters();
        openLoadFlowParameters.setSlackBusSelectionMode(SlackBusSelectionMode.NAME).setSlackBusId("VL1_1");
        securityAnalysisParameters.getLoadFlowParameters().addExtension(OpenLoadFlowParameters.class, openLoadFlowParameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, ReportNode.NO_OP);
        assertEquals(3, result.getPreContingencyResult().getNetworkResult().getBusResults().size());
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals("BBS1", preContingencyResult.getNetworkResult().getBusResults().get(0).getBusId());
        assertEquals(400.0, preContingencyResult.getNetworkResult().getBusResult("BBS1").getV(), LoadFlowAssert.DELTA_V);
        assertEquals("BBS2", preContingencyResult.getNetworkResult().getBusResults().get(1).getBusId());
        assertEquals(400.0, preContingencyResult.getNetworkResult().getBusResult("BBS2").getV(), LoadFlowAssert.DELTA_V);
        assertEquals("BBS3", preContingencyResult.getNetworkResult().getBusResults().get(2).getBusId());
        assertEquals(400.0, preContingencyResult.getNetworkResult().getBusResult("BBS3").getV(), LoadFlowAssert.DELTA_V);
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "C1");
        assertEmpty(postContingencyResult.getNetworkResult().getBusResults());
    }

    @Test
    void testWithShuntVoltageControlContingency() {
        Network network = VoltageControlNetworkFactory.createWithShuntSharedRemoteControl();
        network.getGenerator("g1").getVoltageRegulation().setTerminal(network.getLoad("l4").getTerminal(), 390);
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new BranchContingency("tr2"), new BranchContingency("tr3"))));
        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setShuntCompensatorVoltageControlOn(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setLoadFlowParameters(lfParameters);
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(390.0, preContingencyResult.getNetworkResult().getBusResult("b4").getV(), 0.001);
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "contingency");
        assertEquals(390.0, postContingencyResult.getNetworkResult().getBusResult("b4").getV(), 0.001);
    }

    @Test
    void testVoltageAngleLimit() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        Line line = network.getLine("NHV1_NHV2_1");
        network.newVoltageAngleLimit()
                .setId("val")
                .from(line.getTerminal1())
                .to(line.getTerminal2())
                .setHighLimit(7.0)
                .setLowLimit(-7.0)
                .add();
        loadFlowRunner.run(network);
        assertAngleEquals(0.0, line.getTerminal1().getBusView().getBus());
        assertAngleEquals(-3.506358, line.getTerminal2().getBusView().getBus());
        network.getLine("NHV1_NHV2_2").getTerminal1().disconnect();
        network.getLine("NHV1_NHV2_2").getTerminal2().disconnect();
        loadFlowRunner.run(network);
        assertAngleEquals(0.0, line.getTerminal1().getBusView().getBus());
        assertAngleEquals(-7.499212, line.getTerminal2().getBusView().getBus());

        network.getLine("NHV1_NHV2_2").getTerminal1().connect();
        network.getLine("NHV1_NHV2_2").getTerminal2().connect();
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new BranchContingency("NHV1_NHV2_2"))));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), new SecurityAnalysisParameters());
        LimitViolation limit = result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().get(0);
        assertEquals(LimitViolationType.LOW_VOLTAGE_ANGLE, limit.getLimitType());
        assertEquals(-7.499212, limit.getValue(), DELTA_ANGLE);

        network.getVoltageAngleLimit("val").remove();
        network.newVoltageAngleLimit()
                .setId("val")
                .from(line.getTerminal2())
                .to(line.getTerminal1())
                .setHighLimit(7.0)
                .setLowLimit(-7.0)
                .add();
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, Collections.emptyList(), new SecurityAnalysisParameters());
        LimitViolation limit2 = result2.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().get(0);
        assertEquals(LimitViolationType.HIGH_VOLTAGE_ANGLE, limit2.getLimitType());
        assertEquals(7.499212, limit2.getValue(), DELTA_ANGLE);

        network.getVoltageAngleLimit("val").remove();
        network.newVoltageAngleLimit()
                .setId("val")
                .from(line.getTerminal2())
                .to(line.getTerminal1())
                .setLowLimit(-7.0)
                .add();
        SecurityAnalysisResult result3 = runSecurityAnalysis(network, contingencies, Collections.emptyList(), new SecurityAnalysisParameters());
        assertTrue(result3.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations().isEmpty());
    }

    @Test
    void testMultipleVoltageViolationsSameVoltageLevelIssue() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        VoltageLevel vlload = network.getVoltageLevel("VLLOAD");
        vlload.getBusBreakerView().newBus()
                .setId("NLOAD2")
                .add();
        vlload.newLoad()
                .setId("LOAD2")
                .setBus("NLOAD2")
                .setP0(1)
                .setQ0(1)
                .add();
        network.newLine()
                .setId("L")
                .setVoltageLevel1("VLLOAD")
                .setBus1("NLOAD")
                .setVoltageLevel2("VLLOAD")
                .setBus2("NLOAD2")
                .setR(0)
                .setX(0.01)
                .add();
        vlload.setLowVoltageLimit(140)
                .setHighVoltageLimit(150);
        List<Contingency> contingencies = List.of(new Contingency("NHV1_NHV2_2", List.of(new BranchContingency("NHV1_NHV2_2"))));
        List<StateMonitor> stateMonitors = List.of(new StateMonitor(ContingencyContext.all(),
                                                                    Collections.emptySet(),
                                                                    Set.of("VLLOAD"),
                                                                    Collections.emptySet()));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, stateMonitors, new SecurityAnalysisParameters());
        assertEquals(1, result.getPostContingencyResults().size());
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        BusResult nloadResult = postContingencyResult.getNetworkResult().getBusResult("NLOAD");
        BusResult nload2Result = postContingencyResult.getNetworkResult().getBusResult("NLOAD2");
        assertEquals(137.601, nloadResult.getV(), DELTA_V);
        assertEquals(137.601, nload2Result.getV(), DELTA_V);
        assertEquals(2, postContingencyResult.getLimitViolationsResult().getLimitViolations().size());
        assertEquals("VLLOAD", postContingencyResult.getLimitViolationsResult().getLimitViolations().get(0).getSubjectId());
        assertEquals("VLLOAD", postContingencyResult.getLimitViolationsResult().getLimitViolations().get(1).getSubjectId());

        List<LimitViolation> limitViolations = result.getPostContingencyResults().get(0).getLimitViolationsResult().getLimitViolations();
        assertEquals(2, limitViolations.size());
        BusBreakerViolationLocation busBreakerViolationLocation1 = (BusBreakerViolationLocation) limitViolations.get(0).getViolationLocation().get();
        BusBreakerViolationLocation busBreakerViolationLocation2 = (BusBreakerViolationLocation) limitViolations.get(1).getViolationLocation().get();
        assertEquals(busBreakerViolationLocation1.getBusIds(), List.of("NLOAD"));
        assertEquals(busBreakerViolationLocation2.getBusIds(), List.of("NLOAD2"));
    }

    @Test
    void testDoesNotThrowIfSlackDistributionFailure() {
        Network network = DistributedSlackNetworkFactory.create();
        Load l1 = network.getLoad("l1");
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(lfParameters).setSlackDistributionFailureBehavior(OpenLoadFlowParameters.SlackDistributionFailureBehavior.THROW);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setLoadFlowParameters(lfParameters);
        List<Contingency> contingencies = List.of(new Contingency("l1", List.of(new LoadContingency("l1"))));

        LoadFlowResult lfResult = loadFlowRunner.run(network, lfParameters);
        assertTrue(lfResult.isFullyConverged());

        l1.getTerminal().disconnect();
        // l1 is only load, cannot distribute slack due to generators Pmin
        CompletionException thrownLf = assertThrows(CompletionException.class, () -> loadFlowRunner.run(network, lfParameters));
        assertTrue(thrownLf.getCause().getMessage().startsWith("Failed to distribute slack bus active power mismatch, "));

        CompletionException thrownSa = assertThrows(CompletionException.class, () -> runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters));
        assertTrue(thrownSa.getCause().getMessage().startsWith("Failed to distribute slack bus active power mismatch, "));

        // restore the load l1, now try in SA. Basecase is OK, contingency case should not throw and just flag as non converged.
        l1.getTerminal().connect();
        SecurityAnalysisResult saResult = runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters);
        assertEquals(1, saResult.getPostContingencyResults().size());
        PostContingencyResult postContingencyResult = saResult.getPostContingencyResults().get(0);
        assertEquals(PostContingencyComputationStatus.FAILED, postContingencyResult.getStatus());
        assertTrue(postContingencyResult.getConnectivityResult().getDisconnectedElements().contains("l1"));
        assertEquals(600., postContingencyResult.getConnectivityResult().getDisconnectedLoadActivePower(), 1e-6);

        // check OLF parameters weren't modified to reach this
        assertEquals(OpenLoadFlowParameters.SlackDistributionFailureBehavior.THROW, OpenLoadFlowParameters.get(lfParameters).getSlackDistributionFailureBehavior());
    }

    @Test
    void testIncrementalTransformerVoltageControlWithSwitchContingency() {
        Network network = VoltageControlNetworkFactory.createNetworkWith2T2wtAndSwitch();
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setTransformerVoltageControlOn(true);
        parameters.setDistributedSlack(false);
        parameters.setUseReactiveLimits(true);
        OpenLoadFlowParameters.create(parameters)
                .setTransformerVoltageControlMode(OpenLoadFlowParameters.TransformerVoltageControlMode.INCREMENTAL_VOLTAGE_CONTROL);
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        TwoWindingsTransformer t2wt = network.getTwoWindingsTransformer("T2wT");
        t2wt.getRatioTapChanger()
                .setTapPosition(1)
                .getVoltageRegulation()
                    .setTerminal(t2wt.getTerminal2(), 33.0)
                    .setTargetDeadband(2)
                    .setRegulating(true);
        TwoWindingsTransformer t2wt2 = network.getTwoWindingsTransformer("T2wT2");
        t2wt2.getRatioTapChanger()
                .setTapPosition(1)
                .getVoltageRegulation()
                    .setTargetDeadband(2)
                    .setRegulating(true)
                    .setTerminal(t2wt2.getTerminal1(), 33.0);
        network.getGenerator("GEN_5").newMinMaxReactiveLimits().setMinQ(-5.0).setMaxQ(5.0).add();
        List<Contingency> contingencies = List.of(new Contingency("c", new SwitchContingency("SWITCH")));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        // Check a violation location in breaker mode
        assertEquals(1, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        LimitViolation lv = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().get(0);
        assertEquals(LimitViolationType.HIGH_VOLTAGE, lv.getLimitType());
        assertEquals(List.of(network.getBusBreakerView().getBus("BUS_5")), lv.getViolationLocation().map(l -> l.getBusBreakerView(network).getBusStream().toList()).orElse(Collections.emptyList()));

        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "c");
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(33.824, result.getPreContingencyResult().getNetworkResult().getBusResult("BUS_3").getV(), DELTA_V);
        assertEquals(32.605, postContingencyResult.getNetworkResult().getBusResult("BUS_3").getV(), DELTA_V);
    }

    @Test
    void testIncrementalShuntVoltageControlWithSwitchContingency() {
        Network network = ShuntNetworkFactory.createWithGeneratorAndShuntNonImpedant();
        LoadFlowParameters parameters = new LoadFlowParameters();
        parameters.setShuntCompensatorVoltageControlOn(true);
        OpenLoadFlowParameters.create(parameters)
                .setShuntVoltageControlMode(OpenLoadFlowParameters.ShuntVoltageControlMode.INCREMENTAL_VOLTAGE_CONTROL);
        ShuntCompensator shunt = network.getShuntCompensator("SHUNT");
        shunt.getVoltageRegulation().setTargetDeadband(2);
        ShuntCompensator shunt2 = network.getShuntCompensator("SHUNT2");
        Bus b3 = network.getBusBreakerView().getBus("b3");
        Generator g2 = network.getGenerator("g2");
        network.getGenerator("g2").newMinMaxReactiveLimits().setMinQ(-150).setMaxQ(150).add();

        // Generator reactive capability is not enough to hold voltage alone but with shunt it is ok
        shunt.getVoltageRegulation().setRegulating(true);
        shunt2.getVoltageRegulation().setRegulating(true);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertVoltageEquals(393, b3);
        assertEquals(1, shunt.getSolvedSectionCount());
        assertEquals(0, shunt.getSectionCount());
        assertEquals(0, shunt2.getSolvedSectionCount());
        assertEquals(0, shunt2.getSectionCount());
        assertReactivePowerEquals(-134.585, g2.getTerminal());

        // Both shunts are used at generator targetV
        g2.setLocalTargetV(395);
        shunt.setSectionCount(0);
        LoadFlowResult result2 = loadFlowRunner.run(network, parameters);
        assertTrue(result2.isFullyConverged());
        assertVoltageEquals(395, b3);
        assertEquals(1, shunt.getSolvedSectionCount());
        assertEquals(0, shunt.getSectionCount());
        assertEquals(1, shunt2.getSolvedSectionCount());
        assertEquals(0, shunt2.getSectionCount());
        assertReactivePowerEquals(-110.176, g2.getTerminal());

        shunt.setSectionCount(0);
        shunt2.setSectionCount(0);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        Contingency c = new Contingency("c", new SwitchContingency("switch"));
        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisResult saResult = runSecurityAnalysis(network, List.of(c), monitors, securityAnalysisParameters);
        PostContingencyResult postContingencyResult = getPostContingencyResult(saResult, "c");
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        assertEquals(395, saResult.getPreContingencyResult().getNetworkResult().getBusResult("b3").getV());
        assertEquals(393.23, postContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V);
    }

    @Test
    void testPermanentLimitName() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        network.getLine("NHV1_NHV2_1").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits()
                .setPermanentLimit(300)
                .add();
        SecurityAnalysisResult result = runSecurityAnalysis(network);
        List<LimitViolation> limitViolations = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
        assertEquals(1, limitViolations.size());
        assertEquals(LoadingLimits.DEFAULT_PERMANENT_LIMIT_NAME, limitViolations.getFirst().getLimitName());

        String anotherName = "AnotherName";
        network.getLine("NHV1_NHV2_1").getCurrentLimits1().orElseThrow()
                .setPermanentLimitName(anotherName);
        result = runSecurityAnalysis(network);
        limitViolations = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
        assertEquals(1, limitViolations.size());
        assertEquals(anotherName, limitViolations.getFirst().getLimitName());
    }

    /**
     *                   G
     *              C    |
     * BBS1 -------[+]------- BBS2     VL1
     *    NBR [+]       [+] B1
     *         |         |
     *     L1  |         | L2
     *         |         |
     *     B3 [+]       [+] B4
     * BBS3 -----------------          VL2
     *             |
     *             LD
     * @return
     */
    private static Network createNodeBreakerNetworkForTestingLineOpenOneSide() {
        Network network = createNodeBreakerNetwork();
        VoltageLevel vl1 = network.getVoltageLevel("VL1");
        vl1.getNodeBreakerView().removeInternalConnections(0, 5);
        vl1.getNodeBreakerView().newBreaker()
                .setId("NBR")
                .setNode1(0)
                .setNode2(5)
                .setOpen(false)
                .add();
        return network;
    }

    @Test
    void testLineOpenOneSideContingency() {
        Network network = createNodeBreakerNetworkForTestingLineOpenOneSide();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_1");

        Line l1 = network.getLine("L1");
        l1.getTerminal1().disconnect();
        LoadFlowResult lfResult = runLoadFlow(network, lfParameters);
        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, lfResult.getComponentResults().get(0).getStatus());
        double p1 = l1.getTerminal1().getP();
        double q1 = l1.getTerminal1().getQ();
        double p2 = l1.getTerminal2().getP();
        double q2 = l1.getTerminal2().getQ();
        assertEquals(0, p1, 0);
        assertEquals(0, q1, 0);
        assertEquals(0.016, p2, DELTA_POWER);
        assertEquals(-55.873, q2, DELTA_POWER);

        network = createNodeBreakerNetworkForTestingLineOpenOneSide();
        List<Contingency> contingencies = List.of(Contingency.busbarSection("BBS1"));

        List<StateMonitor> stateMonitors = List.of(new StateMonitor(ContingencyContext.all(),
                                                                    Set.of("L1"),
                                                                    Collections.emptySet(),
                                                                    Collections.emptySet()));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, stateMonitors, lfParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(1, result.getPostContingencyResults().size());
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        BranchResult l1Result = postContingencyResult.getNetworkResult().getBranchResult("L1");
        assertNotNull(l1Result);
        assertEquals(0, l1Result.getP1(), DELTA_POWER);
        assertEquals(0, l1Result.getQ1(), DELTA_POWER);
        assertEquals(p2, l1Result.getP2(), DELTA_POWER);
        assertEquals(q2, l1Result.getQ2(), DELTA_POWER);
    }

    @Test
    void testLineOpenOneSideContingencyBusBreaker() {
        Network network = IeeeCdfNetworkFactory.create14();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_0");

        Line l23 = network.getLine("L2-3-1");
        Line l34 = network.getLine("L3-4-1");
        l23.getTerminal2().disconnect();
        l34.getTerminal1().disconnect();
        LoadFlowResult lfResult = runLoadFlow(network, lfParameters);
        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, lfResult.getComponentResults().get(0).getStatus());
        double l23p1 = l23.getTerminal1().getP();
        double l23q1 = l23.getTerminal1().getQ();
        double l23p2 = l23.getTerminal2().getP();
        double l23q2 = l23.getTerminal2().getQ();
        double l34p1 = l34.getTerminal1().getP();
        double l34q1 = l34.getTerminal1().getQ();
        double l34p2 = l34.getTerminal2().getP();
        double l34q2 = l34.getTerminal2().getQ();
        assertEquals(0.002, l23p1, DELTA_POWER);
        assertEquals(-4.793, l23q1, DELTA_POWER);
        assertEquals(0, l23p2, 0);
        assertEquals(0, l23q2, 0);
        assertEquals(0, l34p1, 0);
        assertEquals(0, l34q1, 0);
        assertEquals(0, l34p2, DELTA_POWER);
        assertEquals(-1.335, l34q2, DELTA_POWER);

        l23.getTerminal2().connect();
        l34.getTerminal1().connect();

        List<Contingency> contingencies = List.of(Contingency.bus("B3"));

        List<StateMonitor> stateMonitors = List.of(new StateMonitor(ContingencyContext.all(),
                                                                    Set.of("L2-3-1", "L3-4-1"),
                                                                    Collections.emptySet(),
                                                                    Collections.emptySet()));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, stateMonitors, lfParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(1, result.getPostContingencyResults().size());
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        BranchResult l23Result = postContingencyResult.getNetworkResult().getBranchResult("L2-3-1");
        BranchResult l34Result = postContingencyResult.getNetworkResult().getBranchResult("L3-4-1");
        assertNotNull(l23Result);
        assertNotNull(l34Result);
        assertEquals(l23p1, l23Result.getP1(), DELTA_POWER);
        assertEquals(l23q1, l23Result.getQ1(), DELTA_POWER);
        assertEquals(l23p2, l23Result.getP2(), DELTA_POWER);
        assertEquals(l23q2, l23Result.getQ2(), DELTA_POWER);
        assertEquals(l34p1, l34Result.getP1(), DELTA_POWER);
        assertEquals(l34q1, l34Result.getQ1(), DELTA_POWER);
        assertEquals(l34p2, l34Result.getP2(), DELTA_POWER);
        assertEquals(-1.335, l34Result.getQ2(), DELTA_POWER); // ????
    }

    @Test
    void testBusContingencyWithOpenLinesConnectedToLostBus() {
        Network network = BusContingencyOpenLinesNetworkFactory.create();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "b1");

        LoadFlowResult lfResult = runLoadFlow(network, lfParameters);
        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, lfResult.getComponentResults().get(0).getStatus());

        List<Contingency> contingencies = List.of(Contingency.bus("b3"));

        List<StateMonitor> stateMonitors = Collections.emptyList();

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, stateMonitors, lfParameters);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(1, result.getPostContingencyResults().size());
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
    }

    @Test
    void testIssueWithReactiveTerms() {
        Network network = FourBusNetworkFactory.createWithAdditionalReactiveTerms();
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(lfParameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
                .setSlackBusesIds(List.of("b3"));
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setContingencyPropagation(true);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        List<Contingency> contingencies = new ArrayList<>();
        contingencies.add(new Contingency("b1", new BusContingency("b1")));
        contingencies.add(new Contingency("b2", new BusContingency("b2")));

        List<StateMonitor> monitors = createNetworkMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(0.0858, preContingencyResult.getNetworkResult().getBranchResult("l24").getQ2(), DELTA_POWER);
        assertEquals(-0.0859, preContingencyResult.getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(1, preContingencyResult.getNetworkResult().getBusResult("b4").getV(), DELTA_V);
        assertEquals(1.06, preContingencyResult.getNetworkResult().getBusResult("b2").getV(), DELTA_V);
        assertEquals(1.21, preContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V);
        assertEquals(0.966, preContingencyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V);
        // b1 contingency
        PostContingencyResult b1PostContingencyResult = getPostContingencyResult(result, "b1");
        assertEquals(0.0, b1PostContingencyResult.getNetworkResult().getBranchResult("l24").getQ2(), DELTA_POWER);
        assertEquals(0.0, b1PostContingencyResult.getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(1, b1PostContingencyResult.getNetworkResult().getBusResult("b4").getV(), DELTA_V);
        assertEquals(1.802, b1PostContingencyResult.getNetworkResult().getBusResult("b2").getV(), DELTA_V);
        assertEquals(1.802, b1PostContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V);
        // b2 contingency
        PostContingencyResult b2PostContingencyResult = getPostContingencyResult(result, "b2");
        assertEquals(0.0, b2PostContingencyResult.getNetworkResult().getBranchResult("l24").getQ2(), DELTA_POWER);
        assertEquals(0.0, b2PostContingencyResult.getNetworkResult().getBranchResult("l34").getQ2(), DELTA_POWER);
        assertEquals(1, b2PostContingencyResult.getNetworkResult().getBusResult("b4").getV(), DELTA_V);
        assertEquals(1, b2PostContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V);
        assertEquals(0.795, b2PostContingencyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V);
    }

    /**
     *
     * g0 (regulate b1)                     g4
     * |                                    | t34 (regulate b3)
     * b0 ----- b1 ===== b2 ===== b3 --OO-- b4
     *          |                 |
     *           ------- b5 ------
     *                   |
     *                   ld5
     */
    @Test
    void testTransformerTargetVoltagePrioritiesWithContingency() {
        Network network = ZeroImpedanceNetworkFactory.createWithVoltageControl();

        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
                .setDistributedSlack(false)
                .setTransformerVoltageControlOn(true);
        OpenLoadFlowParameters.create(loadFlowParameters)
                .setTransformerVoltageControlMode(OpenLoadFlowParameters.TransformerVoltageControlMode.WITH_GENERATOR_VOLTAGE_CONTROL)
                .setVoltageTargetPriorities(List.of("TRANSFORMER"));
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setLoadFlowParameters(loadFlowParameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters()
                .setCreateResultExtension(true);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = new ArrayList<>();
        contingencies.add(new Contingency("contingency1", new BranchContingency("l01")));
        contingencies.add(new Contingency("contingency2", new BranchContingency("l23")));

        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // pre-contingency verification
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, preContingencyResult.getStatus());
        assertEquals(1.1, preContingencyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // g0 is controlling voltage of b1 (with tr34 targetV)
        assertEquals(1.1, preContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // ... also b3 through zero impedance network

        // post-contingency verification: l01 contingency disconnects g0
        PostContingencyResult postContingencyResult0 = getPostContingencyResult(result, "contingency1");
        assertEquals(PostContingencyComputationStatus.CONVERGED, postContingencyResult0.getStatus());
        assertEquals(1.131, postContingencyResult0.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // tr34 is controlling voltage of b3
        assertEquals(1.131, postContingencyResult0.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // ... also b1 through zero impedance network
        assertEquals(0.9182049, postContingencyResult0.getNetworkResult().getBranchResult("tr34").getExtension(OlfBranchResult.class).getContinuousR1(), DELTA_RHO);

        // post-contingency verification: l23 contingency breaks the zero impedance network
        PostContingencyResult postContingencyResult1 = getPostContingencyResult(result, "contingency2");
        assertEquals(PostContingencyComputationStatus.CONVERGED, postContingencyResult1.getStatus());
        assertEquals(1.000, postContingencyResult1.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // g0 is controlling voltage of b1
        assertEquals(1.087, postContingencyResult1.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // tr34 is controlling voltage of b3
        assertEquals(0.8755940, postContingencyResult1.getNetworkResult().getBranchResult("tr34").getExtension(OlfBranchResult.class).getContinuousR1(), DELTA_RHO);

        // Verify same results are obtained with l23 initially disconnected and an operator strategy reconnecting it
        network.getLine("l23").disconnect();
        List<Action> actions = List.of(new TerminalsConnectionAction("close_l23", "l23", false),
                                       new TerminalsConnectionAction("close_l01", "l01", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("contingency1"),
            new TrueCondition(), List.of("close_l23", "close_l01")));
        result = runSecurityAnalysis(network, contingencies,
                monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);

        // pre-contingency verification
        preContingencyResult = result.getPreContingencyResult();
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, preContingencyResult.getStatus());
        assertEquals(1.000, preContingencyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // g0 is controlling voltage of b1
        assertEquals(1.087, preContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // tr34 is controlling voltage of b3

        // post-contingency verification: l01 contingency prevents g0 to hold voltage at b1, tr34 holds voltage at b3
        postContingencyResult0 = getPostContingencyResult(result, "contingency1");
        assertEquals(PostContingencyComputationStatus.CONVERGED, postContingencyResult0.getStatus());
        assertEquals(1.043, postContingencyResult0.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // voltage is not held at b1
        assertEquals(1.111, postContingencyResult0.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // tr34 is controlling voltage of b3
        assertEquals(0.9066748, postContingencyResult0.getNetworkResult().getBranchResult("tr34").getExtension(OlfBranchResult.class).getContinuousR1(), DELTA_RHO);

        // post-operator strategy verification: applied action merges the zero impedance networks, target voltage of tr34 is applied.
        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy1");
        assertEquals(PostContingencyComputationStatus.CONVERGED, operatorStrategyResult.getStatus());
        assertEquals(1.1, operatorStrategyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // g0 is controlling voltage of b3
        assertEquals(1.1, operatorStrategyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // with tr34 targetV
        assertEquals(0.9066748, operatorStrategyResult.getNetworkResult().getBranchResult("tr34").getExtension(OlfBranchResult.class).getContinuousR1(), DELTA_RHO);
    }

    /**
     *
     * g0 (regulate b1)                     g4
     * |                                    | t34 (regulate b3)
     * b0 ----- b1 ===== b2 ===== b3 --OO-- b4
     *          |                 |
     *           ------- b5 ------
     *                   |
     *                   ld5
     */
    @Test
    void testDefaultTargetVoltagePrioritiesWithContingency() {
        Network network = ZeroImpedanceNetworkFactory.createWithVoltageControl();

        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
                .setDistributedSlack(false)
                .setTransformerVoltageControlOn(true);
        OpenLoadFlowParameters.create(loadFlowParameters)
                .setTransformerVoltageControlMode(OpenLoadFlowParameters.TransformerVoltageControlMode.WITH_GENERATOR_VOLTAGE_CONTROL);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters()
                .setLoadFlowParameters(loadFlowParameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters()
                .setCreateResultExtension(true);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = new ArrayList<>();
        contingencies.add(new Contingency("contingency1", new BranchContingency("l01")));
        contingencies.add(new Contingency("contingency2", new BranchContingency("l23")));

        List<StateMonitor> monitors = createNetworkMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // pre-contingency verification
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, preContingencyResult.getStatus());
        assertEquals(1.0, preContingencyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // g0 is controlling voltage of b1 (with own targetV)
        assertEquals(1.0, preContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // ... also b3 through zero impedance network

        // post-contingency verification: l01 contingency disconnects g0
        PostContingencyResult postContingencyResult0 = getPostContingencyResult(result, "contingency1");
        assertEquals(PostContingencyComputationStatus.CONVERGED, postContingencyResult0.getStatus());
        assertEquals(1.131, postContingencyResult0.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // tr34 is controlling voltage of b3
        assertEquals(1.131, postContingencyResult0.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // ... also b1 through zero impedance network
        assertEquals(0.9183037, postContingencyResult0.getNetworkResult().getBranchResult("tr34").getExtension(OlfBranchResult.class).getContinuousR1(), DELTA_RHO);

        // post-contingency verification: l23 contingency breaks the zero impedance network
        PostContingencyResult postContingencyResult1 = getPostContingencyResult(result, "contingency2");
        assertEquals(PostContingencyComputationStatus.CONVERGED, postContingencyResult1.getStatus());
        assertEquals(1.000, postContingencyResult1.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // g0 is controlling voltage of b1
        assertEquals(1.087, postContingencyResult1.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // tr34 is controlling voltage of b3
        assertEquals(0.8751061, postContingencyResult1.getNetworkResult().getBranchResult("tr34").getExtension(OlfBranchResult.class).getContinuousR1(), DELTA_RHO);

        // Verify same results are obtained with l23 initially disconnected and an operator strategy reconnecting it
        network.getLine("l23").disconnect();
        List<Action> actions = List.of(new TerminalsConnectionAction("close_l23", "l23", false),
                new TerminalsConnectionAction("close_l01", "l01", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("contingency1"),
            new TrueCondition(), List.of("close_l23", "close_l01")));
        result = runSecurityAnalysis(network, List.of(new Contingency("contingency1", new BranchContingency("l01"))),
                monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);

        // pre-contingency verification
        preContingencyResult = result.getPreContingencyResult();
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, preContingencyResult.getStatus());
        assertEquals(1.000, preContingencyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // g0 is controlling voltage of b1
        assertEquals(1.087, preContingencyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // tr34 is controlling voltage of b3

        // post-contingency verification: l01 contingency prevents g0 to hold voltage at b1, tr34 holds voltage at b3
        postContingencyResult0 = getPostContingencyResult(result, "contingency1");
        assertEquals(PostContingencyComputationStatus.CONVERGED, postContingencyResult0.getStatus());
        assertEquals(1.043, postContingencyResult0.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // voltage is not held at b1
        assertEquals(1.111, postContingencyResult0.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // tr34 is controlling voltage of b3
        assertEquals(0.9066748, postContingencyResult0.getNetworkResult().getBranchResult("tr34").getExtension(OlfBranchResult.class).getContinuousR1(), DELTA_RHO);

        // post-operator strategy verification: applied action merges the zero impedance networks, target voltage of g0 is applied.
        OperatorStrategyResult operatorStrategyResult = getOperatorStrategyResult(result, "strategy1");
        assertEquals(PostContingencyComputationStatus.CONVERGED, operatorStrategyResult.getStatus());
        assertEquals(1.0, operatorStrategyResult.getNetworkResult().getBusResult("b3").getV(), DELTA_V); // g0 is controlling voltage of b3
        assertEquals(1.0, operatorStrategyResult.getNetworkResult().getBusResult("b1").getV(), DELTA_V); // ... also b1 through zero impedance network
        assertEquals(0.9066748, operatorStrategyResult.getNetworkResult().getBranchResult("tr34").getExtension(OlfBranchResult.class).getContinuousR1(), DELTA_RHO);
    }

    @Test
    void testSlackBusRelocation() {
        Network network = createNodeBreakerNetwork();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_0");

        List<Contingency> contingencies = List.of(
            Contingency.busbarSection("BBS1"),
            Contingency.busbarSection("BBS3"),
            Contingency.line("L1")
        );

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, lfParameters);
        assertEquals(3, result.getPostContingencyResults().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(1).getStatus());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(2).getStatus());
    }

    @Test
    void testSlackBusRelocationAndMultipleSlackBuses() {
        // should give the same result as with one slack bus because not supported and forced to one
        Network network = createNodeBreakerNetwork();
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(lfParameters)
                .setMaxSlackBusCount(2);

        List<Contingency> contingencies = List.of(
                Contingency.busbarSection("BBS1"),
                Contingency.busbarSection("BBS3"),
                Contingency.line("L1")
        );

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, lfParameters);
        assertEquals(3, result.getPostContingencyResults().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(1).getStatus());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(2).getStatus());
    }

    @Test
    void testLimitScalings() {
        Network network = createNodeBreakerNetwork();
        List<Contingency> contingencies = List.of(new Contingency("L2", new BranchContingency("L2")));
        List<StateMonitor> monitors = createNetworkMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies);

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(0, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(1, result.getPostContingencyResults().size());
        PostContingencyResult postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        List<LimitViolation> limitViolations = postContingencyResult.getLimitViolationsResult().getLimitViolations();
        assertEquals(2, limitViolations.size());
        assertEquals("L1", limitViolations.get(0).getSubjectId());
        assertEquals("permanent", limitViolations.get(0).getLimitName());
        assertEquals(60, limitViolations.get(0).getAcceptableDuration());
        assertEquals(ThreeSides.ONE, limitViolations.get(0).getSide());
        assertEquals(1., limitViolations.get(0).getLimitScaling(), 0.0001);
        assertEquals(940., limitViolations.get(0).getLimit(), 0.0001);
        assertEquals(945.51416, limitViolations.get(0).getValue(), 0.0001);

        LimitScaling limitScaling1 = LimitScaling.builder(LimitType.CURRENT, 0.9)
                .withNetworkElementCriteria(
                        new IdentifiableCriterion(new AtLeastOneNominalVoltageCriterion(VoltageInterval.between(380., 410., true, true))),
                        new IdentifiableCriterion(new AtLeastOneNominalVoltageCriterion(VoltageInterval.between(220., 240., true, true))))
                .withLimitDurationCriteria(IntervalTemporaryDurationCriterion.between(0, 300, true, false))
                .build();
        LimitScaling limitScaling2 = LimitScaling.builder(LimitType.CURRENT, 0.95)
                .withNetworkElementCriteria(
                        new IdentifiableCriterion(new AtLeastOneNominalVoltageCriterion(VoltageInterval.between(380., 410., true, true))),
                        new IdentifiableCriterion(new AtLeastOneNominalVoltageCriterion(VoltageInterval.between(220., 240., true, true))))
                .withLimitDurationCriteria(IntervalTemporaryDurationCriterion.between(300, 600, true, false))
                .build();
        List<LimitScaling> limitScalings = List.of(limitScaling1, limitScaling2);
        result = runSecurityAnalysis(network, contingencies, monitors, limitScalings, new SecurityAnalysisParameters());

        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(0, result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().size());
        assertEquals(1, result.getPostContingencyResults().size());
        postContingencyResult = result.getPostContingencyResults().get(0);
        assertSame(PostContingencyComputationStatus.CONVERGED, postContingencyResult.getStatus());
        limitViolations = postContingencyResult.getLimitViolationsResult().getLimitViolations();
        assertEquals(2, limitViolations.size());
        assertEquals("L1", limitViolations.get(0).getSubjectId());
        assertEquals("60", limitViolations.get(0).getLimitName());
        assertEquals(0, limitViolations.get(0).getAcceptableDuration());
        assertEquals(ThreeSides.ONE, limitViolations.get(0).getSide());
        assertEquals(0.9, limitViolations.get(0).getLimitScaling(), 0.0001);
        assertEquals(1000., limitViolations.get(0).getLimit(), 0.0001);
        assertEquals(945.51416, limitViolations.get(0).getValue(), 0.0001);
    }

    @Test
    void testLimitScalingOnSelectedOperationalLimitsGroupOnly() {
        Network network = createNodeBreakerNetwork();
        network.getLine("L1").getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(200));
        network.getLine("L1").getOrCreateSelectedOperationalLimitsGroup1("ADDITIONAL_OPERATIONAL_LIMITS_GROUP").newCurrentLimits()
                .setPermanentLimit(300)
                .add();
        network.getLine("L1").addSelectedOperationalLimitsGroups(TwoSides.ONE, "DEFAULT");

        // both groups are violated without scaling
        List<LimitViolation> violations = runSecurityAnalysis(network, List.of()).getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
        assertEquals(Set.of("DEFAULT", "ADDITIONAL_OPERATIONAL_LIMITS_GROUP"), operationalLimitsGroupIdsOf(violations, "L1"));

        // the scaling is applied on the additional group, which is the only monitored group
        LimitScaling limitScaling = LimitScaling.builder(LimitType.CURRENT, 1000.)
                .withOperationalLimitsGroupIdSelection("ADDITIONAL_OPERATIONAL_LIMITS_GROUP")
                .build();
        violations = runSecurityAnalysis(network, List.of(), List.of(), List.of(limitScaling), new SecurityAnalysisParameters())
                .getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
        assertEquals(Set.of(), operationalLimitsGroupIdsOf(violations, "L1"));

        LimitScaling limitScaling2 = LimitScaling.builder(LimitType.CURRENT, 0.5)
                .withOperationalLimitsGroupIdSelection("ADDITIONAL_OPERATIONAL_LIMITS_GROUP")
                .build();
        violations = runSecurityAnalysis(network, List.of(), List.of(), List.of(limitScaling2), new SecurityAnalysisParameters())
                .getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
        assertEquals(Set.of("ADDITIONAL_OPERATIONAL_LIMITS_GROUP"), operationalLimitsGroupIdsOf(violations, "L1"));
        assertEquals(0.5, violations.stream().filter(v -> v.getSubjectId().equals("L1")).findFirst().orElseThrow().getLimitScaling(), 1e-9);
    }

    @Test
    void testLimitScalingOnNetworkElementIdList() {
        Network network = createNodeBreakerNetwork();
        network.getLine("L1").getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(10000));
        network.getLine("L2").getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(10000));
        assertEquals(Set.of(), sidesOf(runWithCurrentLimitScalings(network), "L1"));

        LimitScaling onL1 = LimitScaling.builder(LimitType.CURRENT, 0.001)
                .withNetworkElementCriteria(new NetworkElementIdListCriterion(Set.of("L1")))
                .build();
        List<LimitViolation> violations = runWithCurrentLimitScalings(network, onL1);
        assertFalse(sidesOf(violations, "L1").isEmpty());
        assertEquals(Set.of(), sidesOf(violations, "L2"));
    }

    @Test
    void testLimitScalingOperationalLimitsGroupSelectionDecidesMonitoredGroups() {
        Network network = createNodeBreakerNetwork();
        Line l1 = network.getLine("L1");
        l1.getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(200));
        l1.getOrCreateSelectedOperationalLimitsGroup1("B").newCurrentLimits().setPermanentLimit(300).add();
        l1.addSelectedOperationalLimitsGroups(TwoSides.ONE, "DEFAULT");
        l1.newOperationalLimitsGroup1("NOT_SELECTED").newCurrentLimits().setPermanentLimit(250).add();

        // without scaling, the selected groups are monitored
        assertEquals(Set.of("DEFAULT", "B"), operationalLimitsGroupIdsOf(runWithCurrentLimitScalings(network), "L1"));

        // a group that is not selected is monitored when listed by a scaling, and the other groups are not
        LimitScaling onNotSelected = LimitScaling.builder(LimitType.CURRENT, 1.)
                .withNetworkElementCriteria(new NetworkElementIdListCriterion(Set.of("L1")))
                .withOperationalLimitsGroupIdSelection("NOT_SELECTED")
                .build();
        assertEquals(Set.of("NOT_SELECTED"), operationalLimitsGroupIdsOf(runWithCurrentLimitScalings(network, onNotSelected), "L1"));

        // a scaling that does not apply to the line does not change the monitored groups
        LimitScaling onL2 = LimitScaling.builder(LimitType.CURRENT, 1.)
                .withNetworkElementCriteria(new NetworkElementIdListCriterion(Set.of("L2")))
                .withOperationalLimitsGroupIdSelection("NOT_SELECTED")
                .build();
        assertEquals(Set.of("DEFAULT", "B"), operationalLimitsGroupIdsOf(runWithCurrentLimitScalings(network, onL2), "L1"));
    }

    /**
     * Acceptance test: line NHV1_NHV2_1 is monitored with its operational limits group "A" in N
     * and with its operational limits group "B" in N-1, "A" being the selected group of the line.
     * <pre>
     * Currents on NHV1_NHV2_1 (AC)       side ONE   side TWO
     *   N                                  456.8 A    489.0 A
     *   N-1 (loss of NHV1_NHV2_2)         1008.9 A   1047.8 A
     * Group A limits (permanent)           300 A      600 A
     * Group B limits (permanent)          1200 A      800 A
     * </pre>
     */
    @ParameterizedTest
    @ValueSource(strings = {"AC", "DC", "WOODBURY_DC"})
    void testDifferentOperationalLimitsGroupsInNAndInN1(String mode) {
        Network network = EurostagTutorialExample1Factory.create();
        Line line = network.getLine("NHV1_NHV2_1");
        OperationalLimitsGroup groupA = line.newOperationalLimitsGroup1("A");
        groupA.newCurrentLimits().setPermanentLimit(300).add();
        OperationalLimitsGroup groupA2 = line.newOperationalLimitsGroup2("A");
        groupA2.newCurrentLimits().setPermanentLimit(600).add();
        line.newOperationalLimitsGroup1("B").newCurrentLimits().setPermanentLimit(1200).add();
        line.newOperationalLimitsGroup2("B").newCurrentLimits().setPermanentLimit(800).add();
        line.setSelectedOperationalLimitsGroup1("A");
        line.setSelectedOperationalLimitsGroup2("A");

        List<Contingency> contingencies = List.of(new Contingency("NHV1_NHV2_2", new BranchContingency("NHV1_NHV2_2")));

        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters();
        if (!"AC".equals(mode)) {
            parameters.getLoadFlowParameters().setDc(true);
            parameters.addExtension(OpenSecurityAnalysisParameters.class, new OpenSecurityAnalysisParameters().setDcFastMode("WOODBURY_DC".equals(mode)));
        }

        // without limit scaling, the selected group A is monitored in N and in N-1
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, List.of(), List.of(), parameters);
        assertEquals(Map.of(TwoSides.ONE, Set.of("A")), violationsByGroup(result.getPreContingencyResult().getLimitViolationsResult(), "NHV1_NHV2_1"));
        assertEquals(Map.of(TwoSides.ONE, Set.of("A"), TwoSides.TWO, Set.of("A")),
                violationsByGroup(result.getPostContingencyResults().getFirst().getLimitViolationsResult(), "NHV1_NHV2_1"));

        // group A in N only, group B in N-1 only
        NetworkElementIdListCriterion nhv1nhv2 = new NetworkElementIdListCriterion(Set.of("NHV1_NHV2_1"));
        LimitScaling groupAInN = LimitScaling.builder(LimitType.CURRENT, 1.)
                .withContingencyContext(ContingencyContext.none())
                .withNetworkElementCriteria(nhv1nhv2)
                .withOperationalLimitsGroupIdSelection("A")
                .build();
        LimitScaling groupBInN1 = LimitScaling.builder(LimitType.CURRENT, 1.)
                .withContingencyContext(ContingencyContext.onlyContingencies())
                .withNetworkElementCriteria(nhv1nhv2)
                .withOperationalLimitsGroupIdSelection("B")
                .build();
        result = runSecurityAnalysis(network, contingencies, List.of(), List.of(groupAInN, groupBInN1), parameters);
        assertEquals(Map.of(TwoSides.ONE, Set.of("A")), violationsByGroup(result.getPreContingencyResult().getLimitViolationsResult(), "NHV1_NHV2_1"));
        assertEquals(Map.of(TwoSides.TWO, Set.of("B")),
                violationsByGroup(result.getPostContingencyResults().getFirst().getLimitViolationsResult(), "NHV1_NHV2_1"));

        // reverse: group B in N, group A in N-1
        LimitScaling groupBInN = LimitScaling.builder(LimitType.CURRENT, 1.)
                .withContingencyContext(ContingencyContext.none())
                .withNetworkElementCriteria(nhv1nhv2)
                .withOperationalLimitsGroupIdSelection("B")
                .build();
        LimitScaling groupAInN1 = LimitScaling.builder(LimitType.CURRENT, 1.)
                .withContingencyContext(ContingencyContext.specificContingency("NHV1_NHV2_2"))
                .withNetworkElementCriteria(nhv1nhv2)
                .withOperationalLimitsGroupIdSelection("A")
                .build();
        result = runSecurityAnalysis(network, contingencies, List.of(), List.of(groupBInN, groupAInN1), parameters);
        assertEquals(Map.of(), violationsByGroup(result.getPreContingencyResult().getLimitViolationsResult(), "NHV1_NHV2_1"));
        assertEquals(Map.of(TwoSides.ONE, Set.of("A"), TwoSides.TWO, Set.of("A")),
                violationsByGroup(result.getPostContingencyResults().getFirst().getLimitViolationsResult(), "NHV1_NHV2_1"));
    }

    private static Map<TwoSides, Set<String>> violationsByGroup(LimitViolationsResult limitViolationsResult, String subjectId) {
        return limitViolationsResult.getLimitViolations().stream()
                .filter(violation -> violation.getSubjectId().equals(subjectId))
                .collect(Collectors.groupingBy(LimitViolation::getSideAsTwoSides,
                        Collectors.mapping(LimitViolation::getOperationalLimitsGroupId, Collectors.toSet())));
    }

    @Test
    void testLimitScalingContingencyContexts() {
        Network network = createNodeBreakerNetwork();
        network.getLine("L1").getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(10000));
        network.getLine("L2").getCurrentLimits1().ifPresent(limits -> limits.setPermanentLimit(10000));
        List<Contingency> contingencies = List.of(new Contingency("c1", new BranchContingency("L1")),
                                                  new Contingency("c2", new BranchContingency("L2")));
        NetworkElementIdListCriterion lines = new NetworkElementIdListCriterion(Set.of("L1", "L2"));

        // Expected violated lines in N, in post contingency c1 and in post contingency c2
        assertScalingContext(network, contingencies, ContingencyContext.all(), lines, Set.of("L1", "L2"), Set.of("L2"), Set.of("L1"));
        assertScalingContext(network, contingencies, ContingencyContext.none(), lines, Set.of("L1", "L2"), Set.of(), Set.of());
        assertScalingContext(network, contingencies, ContingencyContext.onlyContingencies(), lines, Set.of(), Set.of("L2"), Set.of("L1"));
        assertScalingContext(network, contingencies, ContingencyContext.specificContingency("c2"), lines, Set.of(), Set.of(), Set.of("L1"));
    }

    private void assertScalingContext(Network network, List<Contingency> contingencies, ContingencyContext context, NetworkElementCriterion criterion,
                                      Set<String> expectedInN, Set<String> expectedInC1, Set<String> expectedInC2) {
        LimitScaling limitScaling = LimitScaling.builder(LimitType.CURRENT, 0.001)
                .withContingencyContext(context)
                .withNetworkElementCriteria(criterion)
                .build();
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, List.of(), List.of(limitScaling), new SecurityAnalysisParameters());
        assertEquals(expectedInN, violatedSubjects(result.getPreContingencyResult().getLimitViolationsResult()));
        assertEquals(expectedInC1, violatedSubjects(result.getPostContingencyResults().get(0).getLimitViolationsResult()));
        assertEquals(expectedInC2, violatedSubjects(result.getPostContingencyResults().get(1).getLimitViolationsResult()));
    }

    private static Set<String> violatedSubjects(LimitViolationsResult limitViolationsResult) {
        return limitViolationsResult.getLimitViolations().stream()
                .filter(violation -> violation.getLimitType() == LimitViolationType.CURRENT && violation.getLimitScaling() == 0.001)
                .map(LimitViolation::getSubjectId)
                .collect(Collectors.toSet());
    }

    private static Set<String> operationalLimitsGroupIdsOf(List<LimitViolation> violations, String subjectId) {
        return violations.stream()
                .filter(violation -> violation.getSubjectId().equals(subjectId))
                .map(LimitViolation::getOperationalLimitsGroupId)
                .collect(Collectors.toSet());
    }

    private List<LimitViolation> runWithCurrentLimitScalings(Network network, LimitScaling... limitScalings) {
        SecurityAnalysisResult result = runSecurityAnalysis(network, List.of(), List.of(), List.of(limitScalings), new SecurityAnalysisParameters());
        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        return result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
    }

    private static Set<ThreeSides> sidesOf(List<LimitViolation> violations, String subjectId) {
        return violations.stream()
                .filter(violation -> violation.getSubjectId().equals(subjectId))
                .peek(violation -> assertEquals(0.001, violation.getLimitScaling(), 1e-9))
                .map(LimitViolation::getSide)
                .collect(Collectors.toSet());
    }

    @Test
    void testLimitScalingsOnThreeWindingsTransformerLegs() {
        Network network = T3wtFactory.create();
        network.getShuntCompensator("sc3").setSectionCount(1); // otherwise no current flows through leg 3
        ThreeWindingsTransformer twt = network.getThreeWindingsTransformer("3wt");
        // Far above the flows, so these limits are only violated once they are scaled.
        twt.getLeg1().getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits().setPermanentLimit(10000).add();
        twt.getLeg2().getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits().setPermanentLimit(10000).add();
        twt.getLeg3().getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits().setPermanentLimit(10000).add();
        assertEquals(Set.of(), sidesOf(runWithCurrentLimitScalings(network), "3wt"));

        LimitScaling onAllLegs = LimitScaling.builder(LimitType.CURRENT, 0.001).build();
        assertEquals(Set.of(ThreeSides.ONE, ThreeSides.TWO, ThreeSides.THREE),
                sidesOf(runWithCurrentLimitScalings(network, onAllLegs), "3wt"));

        // A voltage criterion is compared with the nominal voltage of each leg itself: here 225 kV.
        LimitScaling onLeg2 = LimitScaling.builder(LimitType.CURRENT, 0.001)
                .withNetworkElementCriteria(new IdentifiableCriterion(new AtLeastOneNominalVoltageCriterion(VoltageInterval.between(200., 300., true, true))))
                .build();
        assertEquals(Set.of(ThreeSides.TWO), sidesOf(runWithCurrentLimitScalings(network, onLeg2), "3wt"));
    }

    @Test
    void testLimitScalingsOnTieLines() {
        Network network = BoundaryFactory.createWithTieLine();
        TieLine tieLine = network.getTieLine("t12");
        tieLine.getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(10000).add();
        tieLine.getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(10000).add();
        assertEquals(Set.of(), sidesOf(runWithCurrentLimitScalings(network), "t12"));

        LimitScaling limitScaling = LimitScaling.builder(LimitType.CURRENT, 0.001).build();
        assertEquals(Set.of(ThreeSides.ONE, ThreeSides.TWO),
                sidesOf(runWithCurrentLimitScalings(network, limitScaling), "t12"));
    }

    private static Map<ThreeSides, String> limitNamesBySide(List<LimitViolation> violations, String subjectId) {
        return violations.stream()
                .filter(violation -> violation.getSubjectId().equals(subjectId))
                .peek(violation -> assertEquals(0.001, violation.getLimitScaling(), 1e-9))
                .collect(Collectors.toMap(LimitViolation::getSide, LimitViolation::getLimitName));
    }

    @Test
    void testLimitScalingsOnThreeWindingsTransformerLegsTemporaryLimits() {
        Network network = T3wtFactory.create();
        network.getShuntCompensator("sc3").setSectionCount(1); // otherwise no current flows through leg 3
        ThreeWindingsTransformer twt = network.getThreeWindingsTransformer("3wt");
        // Each leg has its own set of temporary limits, so the scalings must be indexed per leg.
        twt.getLeg1().getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits()
                .setPermanentLimit(5000)
                .beginTemporaryLimit().setName("leg1-600").setAcceptableDuration(600).setValue(10000).endTemporaryLimit()
                .beginTemporaryLimit().setName("leg1-60").setAcceptableDuration(60).setValue(15000).endTemporaryLimit()
                .add();
        twt.getLeg2().getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits()
                .setPermanentLimit(5000)
                .beginTemporaryLimit().setName("leg2-600").setAcceptableDuration(600).setValue(10000).endTemporaryLimit()
                .add();
        twt.getLeg3().getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits()
                .setPermanentLimit(5000)
                .beginTemporaryLimit().setName("leg3-60").setAcceptableDuration(60).setValue(10000).endTemporaryLimit()
                .add();
        assertEquals(Map.of(), limitNamesBySide(runWithCurrentLimitScalings(network), "3wt"));

        // Only the 600 s temporary limits are scaled: leg 1 (as its second temporary limit) and leg 2, not leg 3.
        LimitScaling on600s = LimitScaling.builder(LimitType.CURRENT, 0.001)
                .withLimitDurationCriteria(new EqualityTemporaryDurationCriterion(600))
                .build();
        assertEquals(Map.of(ThreeSides.ONE, "leg1-600", ThreeSides.TWO, "leg2-600"),
                limitNamesBySide(runWithCurrentLimitScalings(network, on600s), "3wt"));

        // Only the 60 s temporary limits are scaled: leg 1 (as its first temporary limit) and leg 3, not leg 2.
        LimitScaling on60s = LimitScaling.builder(LimitType.CURRENT, 0.001)
                .withLimitDurationCriteria(new EqualityTemporaryDurationCriterion(60))
                .build();
        assertEquals(Map.of(ThreeSides.ONE, "leg1-60", ThreeSides.THREE, "leg3-60"),
                limitNamesBySide(runWithCurrentLimitScalings(network, on60s), "3wt"));
    }

    @Test
    void testLimitScalingsOnTieLinesNominalVoltagePerSide() {
        // Side 1 of t12 is in vl1 (380 kV), side 2 in vl3 (400 kV).
        Network network = BoundaryFactory.createWithTieLine();
        TieLine tieLine = network.getTieLine("t12");
        tieLine.getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(10000).add();
        tieLine.getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(10000).add();

        LimitScaling on380kV = LimitScaling.builder(LimitType.CURRENT, 0.001)
                .withNetworkElementCriteria(new IdentifiableCriterion(new AtLeastOneNominalVoltageCriterion(VoltageInterval.between(370., 390., true, true))))
                .build();
        assertEquals(Set.of(ThreeSides.ONE), sidesOf(runWithCurrentLimitScalings(network, on380kV), "t12"));

        LimitScaling on400kV = LimitScaling.builder(LimitType.CURRENT, 0.001)
                .withNetworkElementCriteria(new IdentifiableCriterion(new AtLeastOneNominalVoltageCriterion(VoltageInterval.between(390., 410., true, true))))
                .build();
        assertEquals(Set.of(ThreeSides.TWO), sidesOf(runWithCurrentLimitScalings(network, on400kV), "t12"));
    }

    @Test
    void testLimitScalingsOnBoundaryLines() {
        Network network = BoundaryFactory.create();
        network.getBoundaryLine("bl1").getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits().setPermanentLimit(10000).add();
        assertEquals(Set.of(), sidesOf(runWithCurrentLimitScalings(network), "bl1"));

        LimitScaling limitScaling = LimitScaling.builder(LimitType.CURRENT, 0.001).build();
        assertEquals(Set.of(ThreeSides.ONE), sidesOf(runWithCurrentLimitScalings(network, limitScaling), "bl1"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testPhaseTapChangerContingency(boolean dcFastMode) {
        Network network = PhaseControlFactory.createNetworkWithT2wt();
        TwoWindingsTransformer pst = network.getTwoWindingsTransformer("PS1");
        pst.getPhaseTapChanger().setTapPosition(2);

        network.newLine().setId("L3")
                .setConnectableBus1("B1")
                .setBus1("B1")
                .setConnectableBus2("B2")
                .setBus2("B2")
                .setR(4.0)
                .setX(200.0)
                .add();

        network.newLine().setId("L4")
                .setConnectableBus1("B3")
                .setBus1("B3")
                .setConnectableBus2("B2")
                .setBus2("B2")
                .setR(4.0)
                .setX(200.0)
                .add();

        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDc(true);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<Contingency> contingencies = List.of(Contingency.twoWindingsTransformer("PS1"));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        // pre-contingency tests
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(7.623, preContingencyResult.getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(56.503, preContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(7.623, preContingencyResult.getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(28.252, preContingencyResult.getNetworkResult().getBranchResult("L4").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(84.755, preContingencyResult.getNetworkResult().getBranchResult("PS1").getP1(), LoadFlowAssert.DELTA_POWER);
        // post-contingency tests
        PostContingencyResult ps1ContingencyResult = getPostContingencyResult(result, "PS1");
        assertEquals(50.0, ps1ContingencyResult.getNetworkResult().getBranchResult("L1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0, ps1ContingencyResult.getNetworkResult().getBranchResult("L2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(50.0, ps1ContingencyResult.getNetworkResult().getBranchResult("L3").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.0, ps1ContingencyResult.getNetworkResult().getBranchResult("L4").getP1(), LoadFlowAssert.DELTA_POWER);

        // we compare with a dc load flow
        pst.getTerminal1().disconnect();
        pst.getTerminal2().disconnect();
        LoadFlow.run(network, lfParameters);
        assertActivePowerEquals(50.0, network.getBranch("L1").getTerminal1());
        assertActivePowerEquals(0.0, network.getBranch("L2").getTerminal1());
        assertActivePowerEquals(50.0, network.getBranch("L3").getTerminal1());
        assertActivePowerEquals(0.0, network.getBranch("L4").getTerminal1());
    }

    @Test
    void testMultiThreads() throws IOException {
        Network network = createNodeBreakerNetwork();
        assertFalse(network.getVariantManager().isVariantMultiThreadAccessAllowed());

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        setSlackBusId(lfParameters, "VL1_1");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);
        OpenSecurityAnalysisParameters securityAnalysisParametersExt = new OpenSecurityAnalysisParameters();
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, securityAnalysisParametersExt);

        List<Contingency> contingencies = Stream.of("L1", "L2")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        ReportNode reportNodeOneThread = ReportNode.newRootReportNode()
                .withMessageTemplate("MT_SA_TEST")
                .build();
        SecurityAnalysisResult resultOneThread =
                runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters, reportNodeOneThread);

        securityAnalysisParametersExt.setThreadCount(2);
        ReportNode reportNodeTwoThreads = ReportNode.newRootReportNode()
                .withMessageTemplate("MT_SA_TEST")
                .build();
        SecurityAnalysisResult resultTwoThreads =
                runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters, reportNodeOneThread);

        assertFalse(network.getVariantManager().isVariantMultiThreadAccessAllowed());
        assertEquals(resultOneThread.getPostContingencyResults().size(), resultTwoThreads.getPostContingencyResults().size());
        assertEquals(resultOneThread.getOperatorStrategyResults().size(), resultTwoThreads.getOperatorStrategyResults().size());

        StringWriter swOneThread = new StringWriter();
        reportNodeTwoThreads.print(swOneThread);

        StringWriter swTwoThreads = new StringWriter();
        reportNodeTwoThreads.print(swTwoThreads);

        // The two report nodes should be equals
        assertEquals(swOneThread.toString(), swTwoThreads.toString());

        // test with mt and no report
        securityAnalysisParametersExt.setThreadCount(2);
        runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters, ReportNode.NO_OP);
    }

    @Test
    void testMultiThreadsWhenLessContingenciesThanThreads() {
        Network network = createNodeBreakerNetwork();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenSecurityAnalysisParameters securityAnalysisParametersExt = new OpenSecurityAnalysisParameters()
                .setThreadCount(2);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, securityAnalysisParametersExt);

        List<Contingency> contingencies = Stream.of("L1")
                .map(id -> new Contingency(id, new BranchContingency(id)))
                .toList();

        assertDoesNotThrow(() -> runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters));
    }

    @Test
    void testWithFictitiousLoad() {
        testWithFictitiousLoad(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        testWithFictitiousLoad(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_CONFORM_LOAD);
    }

    private void testWithFictitiousLoad(LoadFlowParameters.BalanceType balanceType) {
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();

        // Add a variable part to each load
        network.getLoadStream().filter(l -> l.getExtension(LoadDetail.class) == null)
                .forEach(l ->
                l.newExtension(LoadDetailAdder.class)
                        .withFixedActivePower(l.getP0())
                        .withVariableActivePower(l.getP0())
                        .add());

        network.getLoad("l1").setFictitious(true); // single load on bus
        network.getLoad("l3").setLoadType(LoadType.FICTITIOUS); // one load amongst many on the bus

        List<Contingency> contingencies = List.of(
                new Contingency("l5", new LoadContingency("l5")),
                new Contingency("l1", new LoadContingency("l1")),
                new Contingency("l3", new LoadContingency("l3")));

        List<StateMonitor> monitors = List.of(
                new StateMonitor(ContingencyContext.all(), Set.of("l14", "l24", "l34"), emptySet(), emptySet())
        );

        LoadFlowParameters parameters = new LoadFlowParameters().setDistributedSlack(true)
                .setBalanceType(balanceType);
        OpenLoadFlowParameters.create(parameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.MOST_MESHED)
                .setNewtonRaphsonStoppingCriteriaType(NewtonRaphsonStoppingCriteriaType.PER_EQUATION_TYPE_CRITERIA)
                .setMaxActivePowerMismatch(1e-3)
                .setMaxReactivePowerMismatch(1e-3);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(3, result.getPostContingencyResults().size());
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(1).getStatus());
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(2).getStatus());

        // contingency 0: normal load (not fictitious)
        network.getLoad("l5").getTerminal().disconnect();
        loadFlowRunner.run(network, parameters);
        NetworkResult networkResultContingency0 = result.getPostContingencyResults().get(0).getNetworkResult();
        assertEquals(network.getLine("l24").getTerminal1().getP(), networkResultContingency0.getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), networkResultContingency0.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), networkResultContingency0.getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        network.getLoad("l5").getTerminal().connect();

        // contingency 1: only fictitious load on bus
        network.getLoad("l1").getTerminal().disconnect();
        loadFlowRunner.run(network, parameters);
        NetworkResult networkResultContingency1 = result.getPostContingencyResults().get(1).getNetworkResult();
        assertEquals(network.getLine("l24").getTerminal1().getP(), networkResultContingency1.getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), networkResultContingency1.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), networkResultContingency1.getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        network.getLoad("l1").getTerminal().connect();

        // contingency 2: only fictitious load amongst many on the bus
        network.getLoad("l3").getTerminal().disconnect();
        loadFlowRunner.run(network, parameters);
        NetworkResult networkResultContingency2 = result.getPostContingencyResults().get(2).getNetworkResult();
        assertEquals(network.getLine("l24").getTerminal1().getP(), networkResultContingency2.getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), networkResultContingency2.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), networkResultContingency2.getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
        network.getLoad("l4").getTerminal().connect();
    }

    @Test
    void testWithFictitiousLoad2() {
        testWithFictitiousLoad2(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        testWithFictitiousLoad2(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_CONFORM_LOAD);
    }

    private void testWithFictitiousLoad2(LoadFlowParameters.BalanceType balanceType) {
        Network network = DistributedSlackNetworkFactory.createNetworkWithLoads();

        // Add a variable part to each load
        network.getLoadStream().filter(l -> l.getExtension(LoadDetail.class) == null)
                .forEach(l ->
                        l.newExtension(LoadDetailAdder.class)
                                .withFixedActivePower(l.getP0())
                                .withVariableActivePower(l.getP0())
                                .add());

        network.getLoad("l4").setLoadType(LoadType.FICTITIOUS); // one load amongst many on the bus

        // contigency on two loads on the same bus: one is fictitious and one is not
        List<Contingency> contingencies = List.of(new Contingency("l4_and_l5", List.of(new LoadContingency("l5"), new LoadContingency("l4"))));

        List<StateMonitor> monitors = List.of(
                new StateMonitor(ContingencyContext.all(), Set.of("l14", "l24", "l34"), emptySet(), emptySet())
        );

        LoadFlowParameters parameters = new LoadFlowParameters().setDistributedSlack(true)
                .setBalanceType(balanceType);
        OpenLoadFlowParameters.create(parameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.MOST_MESHED)
                .setNewtonRaphsonStoppingCriteriaType(NewtonRaphsonStoppingCriteriaType.PER_EQUATION_TYPE_CRITERIA)
                .setMaxActivePowerMismatch(1e-3)
                .setMaxReactivePowerMismatch(1e-3);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(1, result.getPostContingencyResults().size());
        assertEquals(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());

        // contingency 0: lost loads l4 (fictitious) and l5 (not fictitious)
        network.getLoad("l4").getTerminal().disconnect();
        network.getLoad("l5").getTerminal().disconnect();
        loadFlowRunner.run(network, parameters);
        NetworkResult networkResultContingency0 = result.getPostContingencyResults().get(0).getNetworkResult();
        assertEquals(network.getLine("l24").getTerminal1().getP(), networkResultContingency0.getBranchResult("l24").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l14").getTerminal1().getP(), networkResultContingency0.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l34").getTerminal1().getP(), networkResultContingency0.getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void multiComponentSaTest(int threadCount) throws IOException {
        Network network = FourBusNetworkFactory.createWithTwoScs();
        // Add a load on small component
        network.getBusBreakerView().getBus("c1")
                .getVoltageLevel().newLoad()
                .setId("dummyLoad")
                .setBus("c1")
                .setConnectableBus("c1")
                .setP0(1)
                .setQ0(0)
                .add();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenSecurityAnalysisParameters securityAnalysisParametersExt = new OpenSecurityAnalysisParameters()
                .setThreadCount(threadCount);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, securityAnalysisParametersExt);
        securityAnalysisParameters.getLoadFlowParameters().setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED);

        List<Contingency> checkedContingencies = List.of(new Contingency("l13", new BranchContingency("l13")),
                new Contingency("dummyLoad", new LoadContingency("dummyLoad")));

        // Add more contingencies to activate multi thread
        List<Contingency> contingencies = new ArrayList<>(checkedContingencies);
        for (int i = 0; i < 10; i++) {
            contingencies.add(new Contingency("l13_" + i, new BranchContingency("l13")));
            contingencies.add(new Contingency("dummyLoad_" + i, new LoadContingency("dummyLoad")));
        }

        // Monitor branch in both components
        List<StateMonitor> monitors = List.of(
                new StateMonitor(ContingencyContext.all(), Set.of("l14", "l12", "l23", "lc12", "lc12Bis"), emptySet(), emptySet())
        );

        ReportNode testReport = ReportNode.newRootReportNode()
                .withResourceBundles(PowsyblOpenLoadFlowReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("TEST")
                .build();

        SecurityAnalysisResult results = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, testReport);
        NetworkResult preContingencyResults = results.getPreContingencyResult().getNetworkResult();
        NetworkResult postContingencyResultsl13 = results.getPostContingencyResults().stream()
                .filter(r -> r.getContingency().getId().equals("l13"))
                .findAny()
                .map(AbstractContingencyResult::getNetworkResult).orElseThrow();

        NetworkResult postContingencyResultsDummyLoad = results.getPostContingencyResults().stream()
                .filter(r -> r.getContingency().getId().equals("dummyLoad"))
                .findAny()
                .map(AbstractContingencyResult::getNetworkResult).orElseThrow();

        // Result for base case is available for all components
        assertEquals(0.084, preContingencyResults.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.417, preContingencyResults.getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.417, preContingencyResults.getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.493, preContingencyResults.getBranchResult("lc12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.493, preContingencyResults.getBranchResult("lc12Bis").getP1(), LoadFlowAssert.DELTA_POWER);

        // Result for post contingency on l13 is available for part of the network on which the contingency has an impact
        assertEquals(1.021, postContingencyResultsl13.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(2.311, postContingencyResultsl13.getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.310, postContingencyResultsl13.getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);

        // No impact on this component, no results
        assertNull(postContingencyResultsl13.getBranchResult("lc12"));
        assertNull(postContingencyResultsl13.getBranchResult("lc12Bis"));

        // Result for post contingency on dummyLoad is available for part of the network on which the contingency has an impact
        assertEquals(0.498, postContingencyResultsDummyLoad.getBranchResult("lc12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.498, postContingencyResultsDummyLoad.getBranchResult("lc12Bis").getP1(), LoadFlowAssert.DELTA_POWER);

        // Remove Windows EOL
        String reportString = TestUtil.normalizeLineSeparator(reportToString(testReport));

        // The report should be the same with one or two threads
        // Let's just check the size here
        assertEquals(7318, reportString.length());
        // Check also that the preCont report is before the postContResults in the second CC
        String expected =
                """
                              + Network CC1 SC1
                                 + Network info
                                    Network has 2 buses and 2 branches
                                    Network balance: active generation=2 MW, active load=2 MW, reactive generation=0 MVar, reactive load=0 MVar
                                    Angle reference bus: c1_vl_0
                                    Slack bus: c1_vl_0
                                 + Pre-contingency simulation
                                    Voltage initialization with method Uniform Values
                                    Outer loop DistributedSlack
                                    Outer loop ReactiveLimits
                                    AC load flow completed successfully (solverStatus=CONVERGED, outerloopStatus=STABLE)
                        """;
        assertTrue(reportString.contains(expected));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void multiComponentSaTestContingencyBothComponentsAndOperatorStrategy(int threadCount) throws IOException {

        Network network = FourBusNetworkFactory.createWithTwoScs();
        // Add a load on small component
        network.getBusBreakerView().getBus("c1")
                .getVoltageLevel().newLoad()
                .setId("dummyLoad")
                .setBus("c1")
                .setConnectableBus("c1")
                .setP0(1)
                .setQ0(0)
                .add();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenSecurityAnalysisParameters securityAnalysisParametersExt = new OpenSecurityAnalysisParameters()
                .setThreadCount(threadCount);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, securityAnalysisParametersExt);
        securityAnalysisParameters.getLoadFlowParameters().setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED);

        // This contingency should impact both components
        List<Contingency> checkedContingencies = List.of(new Contingency("compositeContingency", List.of(new BranchContingency("l13"), new LoadContingency("dummyLoad"))));

        // Add more contingencies to activate multi thread
        List<Contingency> contingencies = new ArrayList<>(checkedContingencies);
        for (int i = 0; i < 10; i++) {
            contingencies.add(new Contingency("compositeContingency_" + i, List.of(new BranchContingency("l13"), new LoadContingency("dummyLoad"))));
        }

        // Monitor branch in both components
        List<StateMonitor> monitors = List.of(
                new StateMonitor(ContingencyContext.all(), Set.of("l14", "l12", "l23", "lc12", "lc12Bis"), emptySet(), emptySet())
        );

        List<Action> actions = List.of(new TerminalsConnectionAction("open_l13", "l13", true),
                new LoadActionBuilder().withId("dc2").withLoadId("dc2").withRelativeValue(false).withActivePowerValue(1).build());
        List<OperatorStrategy> operatorStrategies = contingencies.stream()
                .map(c -> new OperatorStrategy("strategy_" + c.getId(), ContingencyContext.specificContingency(c.getId()), new TrueCondition(), List.of("open_l13", "dc2")))
                .toList();

        ReportNode reportNode = ReportNode.newRootReportNode()
                .withResourceBundles(PowsyblOpenLoadFlowReportResourceBundle.BASE_NAME, PowsyblTestReportResourceBundle.TEST_BASE_NAME)
                .withMessageTemplate("TEST")
                .build();

        SecurityAnalysisResult results = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, reportNode);
        NetworkResult preContingencyResults = results.getPreContingencyResult().getNetworkResult();

        // Result for base case is available for all components
        assertEquals(0.084, preContingencyResults.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.417, preContingencyResults.getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.417, preContingencyResults.getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.493, preContingencyResults.getBranchResult("lc12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.493, preContingencyResults.getBranchResult("lc12Bis").getP1(), LoadFlowAssert.DELTA_POWER);

        NetworkResult postContingencyResults = results.getPostContingencyResults().stream()
                .filter(r -> r.getContingency().getId().equals("compositeContingency"))
                .findAny()
                .map(AbstractContingencyResult::getNetworkResult)
                .orElseThrow();

        // Because contingency impact both networks, each simulation should output results for its components
        // Results should then be merged in a single post contingency result
        assertEquals(1.021, postContingencyResults.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(2.311, postContingencyResults.getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.310, postContingencyResults.getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.498, postContingencyResults.getBranchResult("lc12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.498, postContingencyResults.getBranchResult("lc12Bis").getP1(), LoadFlowAssert.DELTA_POWER);

        NetworkResult operatorStrategyResult = results.getOperatorStrategyResults().get(0).getNetworkResult();

        // Operator strategy is applied on both network and result should be merged and available
        assertEquals(1.022, operatorStrategyResult.getBranchResult("l14").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(2.311, operatorStrategyResult.getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(1.311, operatorStrategyResult.getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.499, operatorStrategyResult.getBranchResult("lc12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(0.499, operatorStrategyResult.getBranchResult("lc12Bis").getP1(), LoadFlowAssert.DELTA_POWER);

        assertReportEquals("/saMtReport.txt", reportNode);
    }

    /**
     * FIXME Multiple initial components with an action reconnecting a line linking both components is not well supported
     * This test give an example of inconsistent results for this specific case
     */
    @Test
    void multipleComponentTerminalActionReconnect() {

        Network network = FourBusNetworkFactory.createWithTwoScs();

        // Add a line between two components and disconnect it
        Line lB3C1 = network.newLine()
            .setId("LB3C1")
            .setBus1("b3")
            .setConnectableBus1("b3")
            .setBus2("c1")
            .setConnectableBus2("c1")
            .setR(0.0)
            .setX(0.1)
            .add();
        lB3C1.getTerminal1().disconnect();

        // Add a load on small component
        network.getBusBreakerView().getBus("c1")
            .getVoltageLevel().newLoad()
            .setId("dummyLoad")
            .setBus("c1")
            .setConnectableBus("c1")
            .setP0(1)
            .setQ0(0)
            .add();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED);

        // Dummy contingency
        List<Contingency> contingencies = List.of(new Contingency("contingencyLoad", List.of(new LoadContingency("dummyLoad"))));

        // Monitor branch in both components and line between them
        List<StateMonitor> monitors = List.of(
            new StateMonitor(ContingencyContext.all(), Set.of("l14", "l12", "l23", "LB3C1", "lc12", "lc12Bis"), emptySet(), emptySet())
        );

        // This action will reconnect the two islands
        List<Action> actions = List.of(new TerminalsConnectionAction("close_LB3C1", "LB3C1", false));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy1", ContingencyContext.specificContingency("contingencyLoad"), new TrueCondition(), List.of("close_LB3C1")));

        SecurityAnalysisResult results = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters, operatorStrategies, actions, ReportNode.NO_OP);
        NetworkResult preContingencyResults = results.getPreContingencyResult().getNetworkResult();

        // Result for base case is available for all components
        assertNotNull(preContingencyResults.getBranchResult("l14"));
        assertNotNull(preContingencyResults.getBranchResult("lc12"));
        assertNotNull(preContingencyResults.getBranchResult("LB3C1"));

        NetworkResult postContingencyResults = results.getPostContingencyResults().get(0).getNetworkResult();

        // Contingency has no impact on first component, no result available
        assertNull(postContingencyResults.getBranchResult("l14"));

        // LB3C1 is on the second component, so result are available
        assertNotNull(postContingencyResults.getBranchResult("lc12"));

        NetworkResult operatorStrategyResult = results.getOperatorStrategyResults().get(0).getNetworkResult();

        // Operator strategy with action reconnecting both components is not correctly supported
        // No result on first component and results are available for the second
        assertNull(operatorStrategyResult.getBranchResult("l14"));
        assertNotNull(operatorStrategyResult.getBranchResult("lc12"));
        assertNotNull(operatorStrategyResult.getBranchResult("LB3C1"));
    }

    @Test
    void testSlackBusSelectionExcludeBusWithHighestVoltage() {
        Network network = TwoBusNetworkFactory.createWithAThirdBus();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        OpenLoadFlowParameters.create(securityAnalysisParameters.getLoadFlowParameters())
            .setSlackBusSelectionMode(SlackBusSelectionMode.MOST_MESHED);

        // This contingency will cut off bus with the highest voltage level
        List<Contingency> contingencies = List.of(new Contingency("contingency", List.of(new BranchContingency("l23"))));
        assertDoesNotThrow(() -> runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters, Collections.emptyList(), Collections.emptyList(), ReportNode.NO_OP));
    }

    @Test
    void testNoMoreVoltageControlledBusOneBusNetwork() {
        Network network = Network.create("test", "code");
        VoltageLevel vl1 = network.newVoltageLevel()
                .setId("VL1")
                .setNominalV(400.)
                .setTopologyKind(TopologyKind.BUS_BREAKER)
                .add();
        vl1.getBusBreakerView().newBus()
                .setId("B1")
                .add();
        vl1.newGenerator()
                .setId("G1")
                .setMinP(0.)
                .setMaxP(100.)
                .setConnectableBus("B1")
                .setBus("B1")
                .setTargetP(10.)
                .setLocalTargetV(400.)
                .newVoltageRegulation().withMode(RegulationMode.VOLTAGE).add()
                .add();

        List<Contingency> contingencies = List.of(new Contingency("G1", new GeneratorContingency("G1")));

        LoadFlowParameters parameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(parameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, parameters);

        // no more voltage controlled bus in network after contingency
        assertSame(PostContingencyComputationStatus.SOLVER_FAILED, result.getPostContingencyResults().get(0).getStatus());
    }

    @Test
    void testNoMoreVoltageControlledBusTwoBusNetwork() {
        Network network = Network.create("test", "code");
        VoltageLevel vl1 = network.newVoltageLevel()
                .setId("VL1")
                .setNominalV(400.)
                .setTopologyKind(TopologyKind.BUS_BREAKER)
                .add();
        vl1.getBusBreakerView().newBus()
                .setId("B1")
                .add();
        vl1.newGenerator()
                .setId("G1")
                .setMinP(0.)
                .setMaxP(100.)
                .setConnectableBus("B1")
                .setBus("B1")
                .setTargetP(10.)
                .setLocalTargetV(400.)
                .newVoltageRegulation().withMode(RegulationMode.VOLTAGE).add()
                .add();

        VoltageLevel vl2 = network.newVoltageLevel()
                .setId("VL2")
                .setNominalV(400.)
                .setTopologyKind(TopologyKind.BUS_BREAKER)
                .add();
        vl2.getBusBreakerView().newBus()
                .setId("B2")
                .add();
        vl2.newGenerator()
                .setId("G2")
                .setMinP(0.)
                .setMaxP(100.)
                .setConnectableBus("B2")
                .setBus("B2")
                .setTargetP(10.)
                .setLocalTargetV(400.01)
                .newVoltageRegulation().withMode(RegulationMode.VOLTAGE).add()
                .add()
                .newMinMaxReactiveLimits()
                .setMinQ(-300)
                .setMaxQ(300)
                .add();

        network.newLine()
                .setId("l12")
                .setBus1("B1")
                .setConnectableBus1("B1")
                .setBus2("B2")
                .setConnectableBus2("B2")
                .setR(0.01)
                .setX(0.01)
                .add();

        LoadFlowParameters parameters = new LoadFlowParameters();
        LoadFlowResult result = runLoadFlow(network, parameters);
        assertTrue(result.isFullyConverged());
        // G2 is blocked at MinQ limit
        assertReactivePowerEquals(-300, network.getGenerator("G2").getTerminal());

        List<Contingency> contingencies = List.of(new Contingency("G1", new GeneratorContingency("G1")));
        SecurityAnalysisResult asResult = runSecurityAnalysis(network, contingencies, parameters);

        // FIXME: This should  converge like the N case with contingency applied - see further below
        assertEquals(PostContingencyComputationStatus.SOLVER_FAILED, asResult.getPostContingencyResults().get(0).getStatus());

        network.getGenerator("G1").disconnect();
        result = runLoadFlow(network, parameters);
        assertTrue(result.isFullyConverged());
        // G2 within reactive limits
        assertReactivePowerEquals(0.0, network.getGenerator("G2").getTerminal());
        assertVoltageEquals(400.01, network.getBusBreakerView().getBus("B2"));
    }

    @Test
    void testComponentSelectionOneCCtwoSC() {
        // Network has one CC with two SC
        Network network = HvdcNetworkFactory.createVsc();
        LfNetworkList networks = new LfNetworkList(Networks.load(network, new LfNetworkParameters().setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED)));
        assertEquals(2, networks.getList().size());
        assertEquals(0, networks.getList().get(0).getNumCC());
        assertEquals(0, networks.getList().get(0).getSynchronousNetworks().getFirst().getNumSC());
        assertEquals(0, networks.getList().get(1).getNumCC());
        assertEquals(1, networks.getList().get(1).getSynchronousNetworks().getFirst().getNumSC());

        // Main connected component mode and all connected component mode should yield same result
        List<LfNetwork> componentMainConnected = AbstractSecurityAnalysis.getNetworksToSimulate(networks, LoadFlowParameters.ComponentMode.MAIN_CONNECTED);
        assertEquals(2, componentMainConnected.size());
        assertEquals(0, componentMainConnected.get(0).getNumCC());
        assertEquals(0, componentMainConnected.get(0).getSynchronousNetworks().getFirst().getNumSC());
        assertEquals(0, componentMainConnected.get(1).getNumCC());
        assertEquals(1, componentMainConnected.get(1).getSynchronousNetworks().getFirst().getNumSC());

        List<LfNetwork> componentAll = AbstractSecurityAnalysis.getNetworksToSimulate(networks, LoadFlowParameters.ComponentMode.ALL_CONNECTED);
        assertEquals(2, componentAll.size());
        assertEquals(0, componentAll.get(0).getNumCC());
        assertEquals(0, componentAll.get(0).getSynchronousNetworks().getFirst().getNumSC());
        assertEquals(0, componentAll.get(1).getNumCC());
        assertEquals(1, componentAll.get(1).getSynchronousNetworks().getFirst().getNumSC());

        // Main synchronous component mode should return only one component
        List<LfNetwork> componentMainSynchronous = AbstractSecurityAnalysis.getNetworksToSimulate(networks, LoadFlowParameters.ComponentMode.MAIN_SYNCHRONOUS);
        assertEquals(1, componentMainSynchronous.size());
        assertEquals(0, componentMainSynchronous.get(0).getNumCC());
        assertEquals(0, componentMainSynchronous.get(0).getSynchronousNetworks().getFirst().getNumSC());
    }

    @Test
    void testComponentSelectionTwoCC() {
        Network network = FourBusNetworkFactory.createWithTwoScs();
        LfNetworkList networks = new LfNetworkList(Networks.load(network, new LfNetworkParameters().setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED)));
        assertEquals(2, networks.getList().size());

        assertEquals(0, networks.getList().get(0).getNumCC());
        assertEquals(0, networks.getList().get(0).getSynchronousNetworks().getFirst().getNumSC());
        assertEquals(1, networks.getList().get(1).getNumCC());
        assertEquals(1, networks.getList().get(1).getSynchronousNetworks().getFirst().getNumSC());

        // Main connected component mode should only select component associated to main CC
        List<LfNetwork> componentMainConnected = AbstractSecurityAnalysis.getNetworksToSimulate(networks, LoadFlowParameters.ComponentMode.MAIN_CONNECTED);
        assertEquals(1, componentMainConnected.size());
        assertEquals(0, componentMainConnected.get(0).getNumCC());
        assertEquals(0, componentMainConnected.get(0).getSynchronousNetworks().getFirst().getNumSC());

        // Main synchronous component mode returns the same because the main CC has one single SC
        List<LfNetwork> componentMainSynchronous = AbstractSecurityAnalysis.getNetworksToSimulate(networks, LoadFlowParameters.ComponentMode.MAIN_SYNCHRONOUS);
        assertEquals(1, componentMainSynchronous.size());
        assertEquals(0, componentMainSynchronous.get(0).getNumCC());
        assertEquals(0, componentMainSynchronous.get(0).getSynchronousNetworks().getFirst().getNumSC());

        // All connected component mode should select all component
        List<LfNetwork> componentAll = AbstractSecurityAnalysis.getNetworksToSimulate(networks, LoadFlowParameters.ComponentMode.ALL_CONNECTED);
        assertEquals(2, componentAll.size());
        assertEquals(0, componentAll.get(0).getNumCC());
        assertEquals(0, componentAll.get(0).getSynchronousNetworks().getFirst().getNumSC());
        assertEquals(1, componentAll.get(1).getNumCC());
        assertEquals(1, componentAll.get(1).getSynchronousNetworks().getFirst().getNumSC());
    }

    @Test
    void testNoCc0Sc0() {
        Network network = ConnectedComponentNetworkFactory.createNoCc0Sc0();
        var compByBus = network.getBusBreakerView().getBusStream()
            .collect(Collectors.toMap(Identifiable::getId, b -> String.format("CC%d SC%d", b.getConnectedComponent().getNum(), b.getSynchronousComponent().getNum())));
        assertEquals(6, compByBus.size());
        assertEquals("CC0 SC1", compByBus.get("b01"));
        assertEquals("CC0 SC2", compByBus.get("b02"));
        assertEquals("CC0 SC3", compByBus.get("b03"));
        assertEquals("CC0 SC4", compByBus.get("b04"));
        assertEquals("CC1 SC0", compByBus.get("b11"));
        assertEquals("CC1 SC0", compByBus.get("b12"));
        LoadFlowParameters lfParametersAll = new LoadFlowParameters().setComponentMode(LoadFlowParameters.ComponentMode.ALL_CONNECTED);
        LoadFlowParameters lfParametersMainConnected = new LoadFlowParameters().setComponentMode(LoadFlowParameters.ComponentMode.MAIN_CONNECTED);
        LoadFlowParameters lfParametersMainSynchronous = new LoadFlowParameters().setComponentMode(LoadFlowParameters.ComponentMode.MAIN_SYNCHRONOUS);

        var lfResultAll = LoadFlow.run(network, lfParametersAll);
        assertTrue(lfResultAll.isFullyConverged());
        assertEquals(5, lfResultAll.getComponentResults().size()); // 5 SCs
        var saResultAll = runSecurityAnalysis(network, Collections.emptyList(), createNetworkMonitors(network), lfParametersAll);
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, saResultAll.getPreContingencyResult().getStatus());
        assertEquals(6, saResultAll.getPreContingencyResult().getNetworkResult().getBusResults().size()); // 6 buses in total

        var lfResultMainConnected = LoadFlow.run(network, lfParametersMainConnected);
        assertTrue(lfResultMainConnected.isFullyConverged());
        assertEquals(4, lfResultMainConnected.getComponentResults().size()); // 4 SCs in the main CC
        var saResultMainConnected = runSecurityAnalysis(network, Collections.emptyList(), createNetworkMonitors(network), lfParametersMainConnected);
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, saResultMainConnected.getPreContingencyResult().getStatus());
        assertEquals(4, saResultMainConnected.getPreContingencyResult().getNetworkResult().getBusResults().size()); // 4 buses in CC0
        assertEquals(1.0, saResultMainConnected.getPreContingencyResult().getNetworkResult().getBusResult("b01").getV()); // There is a result in a bus of CC0

        var lfResultMainSynchronous = LoadFlow.run(network, lfParametersMainSynchronous);
        assertTrue(lfResultMainSynchronous.isFullyConverged());
        assertEquals(1, lfResultMainSynchronous.getComponentResults().size()); // 1 SC
        var saResultMainSynchronous = runSecurityAnalysis(network, Collections.emptyList(), createNetworkMonitors(network), lfParametersMainSynchronous);
        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, saResultMainSynchronous.getPreContingencyResult().getStatus());
        assertEquals(2, saResultMainSynchronous.getPreContingencyResult().getNetworkResult().getBusResults().size()); // 2 buses in SC0 (that is in CC1)
        assertEquals(1.0, saResultMainSynchronous.getPreContingencyResult().getNetworkResult().getBusResult("b11").getV()); // There is a result in a bus of CC1 SC0
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcSaHvdcLineContingency(boolean dcFastMode) {
        Network network = HvdcNetworkFactory.createNetworkWithGenerators();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setDc(true);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("hvdc34+g1", List.of(new HvdcLineContingency("hvdc34"), new GeneratorContingency("g1"))));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // apply contingency by hand
        network.getHvdcLine("hvdc34").remove();
        network.getGenerator("g1").disconnect();
        // run load flow to compare results
        loadFlowRunner.run(network, securityAnalysisParameters.getLoadFlowParameters());

        // post-contingency tests
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "hvdc34+g1");
        assertEquals(network.getLine("l12").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l13").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l25").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l25").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l45").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l45").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l46").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l46").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l56").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l56").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcSaHvdcLineWithPowerAfterContingency(boolean dcFastMode) {
        Network network = HvdcNetworkFactory.createNetworkWithGenerators2();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setDc(true);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("l25", List.of(new LineContingency("l25"))));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // apply contingency by hand
        network.getLine("l25").disconnect();
        // run load flow to compare results
        loadFlowRunner.run(network, securityAnalysisParameters.getLoadFlowParameters());

        // post-contingency tests
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "l25");
        assertEquals(1, postContingencyResult.getConnectivityResult().getCreatedSynchronousComponentCount());
        assertEquals(3, postContingencyResult.getNetworkResult().getBranchResults().size()); // only branches in main synchronous component
        assertEquals(network.getLine("l12").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l13").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);

    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcSaHvdcLineWithoutPowerAfterContingency(boolean dcFastMode) {
        Network network = HvdcNetworkFactory.createWithHvdcInAcEmulation();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setDc(true);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(new Contingency("l25+l45+l46",
                List.of(new LineContingency("l25"), new LineContingency("l45"), new LineContingency("l46"))));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        loadFlowRunner.run(network, securityAnalysisParameters.getLoadFlowParameters());
        double g5ActivePowerBaseCase = -network.getGenerator("g5").getTerminal().getP();

        // apply contingency by hand
        network.getLine("l25").disconnect();
        network.getLine("l45").disconnect();
        network.getLine("l46").disconnect();
        // run load flow to compare results
        loadFlowRunner.run(network, securityAnalysisParameters.getLoadFlowParameters());

        // post-contingency tests
        PostContingencyResult postContingencyResult = getPostContingencyResult(result, "l25+l45+l46");
        assertEquals(2, postContingencyResult.getConnectivityResult().getCreatedSynchronousComponentCount());
        assertEquals(3, postContingencyResult.getNetworkResult().getBranchResults().size()); // only branches in main synchronous component
        assertEquals(network.getLine("l12").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l13").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l13").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l23").getTerminal1().getP(), postContingencyResult.getNetworkResult().getBranchResult("l23").getP1(), LoadFlowAssert.DELTA_POWER);

        // The disconnected power is the production of g5 in the base case , and g5 is in the disconnected elements list
        assertEquals(g5ActivePowerBaseCase, postContingencyResult.getConnectivityResult().getDisconnectedGenerationActivePower());
        assertTrue(postContingencyResult.getConnectivityResult().getDisconnectedElements().contains("g5"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDcSaHvdcLineInAcEmulationContingency(boolean dcFastMode) {
        Network network = HvdcNetworkFactory.createHvdcInAcEmulationInSymetricNetwork();
        network.newLine()
                .setId("l12_2")
                .setBus1("b1")
                .setConnectableBus1("b1")
                .setBus2("b2")
                .setConnectableBus2("b2")
                .setR(0)
                .setX(0.2f)
                .add();

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.getLoadFlowParameters().setDc(true).setHvdcAcEmulation(true);
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(dcFastMode);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        List<Contingency> contingencies = List.of(Contingency.hvdcLine("hvdc12"));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // apply contingency by hand
        network.getHvdcLine("hvdc12").remove();
        // run load flow to compare results
        loadFlowRunner.run(network, securityAnalysisParameters.getLoadFlowParameters());

        // post-contingency tests
        PostContingencyResult hvdcContingencyResult = getPostContingencyResult(result, "hvdc12");
        assertEquals(network.getLine("l12").getTerminal1().getP(), hvdcContingencyResult.getNetworkResult().getBranchResult("l12").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l12").getTerminal2().getP(), hvdcContingencyResult.getNetworkResult().getBranchResult("l12").getP2(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l12_2").getTerminal1().getP(), hvdcContingencyResult.getNetworkResult().getBranchResult("l12_2").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(network.getLine("l12_2").getTerminal2().getP(), hvdcContingencyResult.getNetworkResult().getBranchResult("l12_2").getP2(), LoadFlowAssert.DELTA_POWER);
    }

    @ParameterizedTest(name = "DC = {0}")
    @ValueSource(booleans = {false, true})
    void testContingencyParameters(boolean isDc) {
        Network network = MultiAreaNetworkFactory.createTwoAreasWithTieLine();

        // Create 3 times the same contingency
        Contingency cont1 = new Contingency("load3_aic_load", new LoadContingency("load3"));
        Contingency cont2 = new Contingency("load3_no_ext", new LoadContingency("load3"));
        Contingency cont3 = new Contingency("load3_slack_gen_p", new LoadContingency("load3"));
        Contingency cont4 = new Contingency("load3_no_slack_no_aic", new LoadContingency("load3"));
        List<Contingency> contingencies = List.of(cont1, cont2, cont3, cont4);

        // Default LF parameters
        LoadFlowParameters parameters = new LoadFlowParameters()
                .setDc(isDc)
                .setDistributedSlack(true)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);

        // Add contingency LF parameters to contingencies 1, 3 and 4
        ContingencyLoadFlowParameters contLfParams1 = new ContingencyLoadFlowParameters()
                .setDistributedSlack(true)
                .setAreaInterchangeControl(true)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD);
        cont1.addExtension(ContingencyLoadFlowParameters.class, contLfParams1);

        ContingencyLoadFlowParameters contLfParams3 = new ContingencyLoadFlowParameters()
                .setDistributedSlack(true)
                .setAreaInterchangeControl(false)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P);
        cont3.addExtension(ContingencyLoadFlowParameters.class, contLfParams3);

        ContingencyLoadFlowParameters contLfParams4 = new ContingencyLoadFlowParameters()
                .setDistributedSlack(false)
                .setAreaInterchangeControl(false);
        cont4.addExtension(ContingencyLoadFlowParameters.class, contLfParams4);

        // Run security analysis
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(parameters);
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);

        // Pre-contingency results -> distributed slack on gens, proportional to Pmax
        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(25, preContingencyResult.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(30, preContingencyResult.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        assertEquals(-50, network.getArea("a1").getInterchangeTarget().getAsDouble());

        // Post-contingency results
        // Contingency 1: AIC, proportional to load
        PostContingencyResult postContingencyResult1 = getPostContingencyResult(result, "load3_aic_load");
        assertEquals(50, postContingencyResult1.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(75, postContingencyResult1.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // Contingency 2: no extension, distributed slack proportional to gen Pmax
        PostContingencyResult postContingencyResult2 = getPostContingencyResult(result, "load3_no_ext");
        assertEquals(15, postContingencyResult2.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(30, postContingencyResult2.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // Contingency 3: distributed slack, proportional to gen P
        PostContingencyResult postContingencyResult3 = getPostContingencyResult(result, "load3_slack_gen_p");
        assertEquals(9.545, postContingencyResult3.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(30, postContingencyResult3.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

        // Contingency params 4: deactivate all active power distribution
        PostContingencyResult postContingencyResult4 = getPostContingencyResult(result, "load3_no_slack_no_aic");
        assertEquals(5, postContingencyResult4.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
        assertEquals(30, postContingencyResult4.getNetworkResult().getBranchResult("l34").getP1(), LoadFlowAssert.DELTA_POWER);

    }

    @Test
    void testContingencyParametersOuterLoopNamesAc() {
        Network network = MultiAreaNetworkFactory.createTwoAreasWithTieLine();

        // Create 3 times the same contingency
        Contingency contingency1 = new Contingency("load3_outerLoopNames", new LoadContingency("load3"));
        Contingency contingency2 = new Contingency("load3_no_outerLoopNames", new LoadContingency("load3"));
        List<Contingency> contingencies = List.of(contingency1, contingency2);

        // Default LF parameters
        LoadFlowParameters parameters1 = new LoadFlowParameters().setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);
        OpenLoadFlowParameters.create(parameters1)
                .setAreaInterchangeControl(true)
                .setOuterLoopNames(List.of("AreaInterchangeControl", "SecondaryVoltageControl", "VoltageMonitoring", "ReactiveLimits"));

        LoadFlowParameters parameters2 = new LoadFlowParameters();
        OpenLoadFlowParameters.create(parameters2)
                .setAreaInterchangeControl(true);

        // Add contingency LF parameters to contingencies
        ContingencyLoadFlowParameters contLfParams1 = new ContingencyLoadFlowParameters()
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD)
                .setOuterLoopNames(List.of("DistributedSlack", "SecondaryVoltageControl", "VoltageMonitoring", "ReactiveLimits"));
        contingency1.addExtension(ContingencyLoadFlowParameters.class, contLfParams1);

        ContingencyLoadFlowParameters contLfParams2 = new ContingencyLoadFlowParameters()
                .setDistributedSlack(false)
                .setAreaInterchangeControl(false);
        contingency2.addExtension(ContingencyLoadFlowParameters.class, contLfParams2);

        // Run security analysis
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters1 = new SecurityAnalysisParameters();
        securityAnalysisParameters1.setLoadFlowParameters(parameters1);
        SecurityAnalysisResult result1 = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters1);

        SecurityAnalysisParameters securityAnalysisParameters2 = new SecurityAnalysisParameters();
        securityAnalysisParameters2.setLoadFlowParameters(parameters2);
        SecurityAnalysisResult result2 = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters2);

        PreContingencyResult preContingencyResult1 = result1.getPreContingencyResult();
        assertEquals(50, preContingencyResult1.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);

        PreContingencyResult preContingencyResult2 = result2.getPreContingencyResult();
        assertEquals(50, preContingencyResult2.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);

        // Contingency parameters will always override initial parameters

        // Base parameters with OuterLoopNames (aic) + contingency parameters with OuterLoopNames (slack) -> slack distribution applied
        PostContingencyResult postContingencyResult1 = getPostContingencyResult(result1, "load3_outerLoopNames");
        assertEquals(36.667, postContingencyResult1.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);

        // Base parameters with OuterLoopNames (aic) + contingency parameters without OuterLoopNames (no active power distrib) -> no active power distrib
        PostContingencyResult postContingencyResult2 = getPostContingencyResult(result1, "load3_no_outerLoopNames");
        assertEquals(30, postContingencyResult2.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);

        // Base parameters without OuterLoopNames (aic) + contingency parameters with OuterLoopNames (slack) -> slack distribution applied
        PostContingencyResult postContingencyResult3 = getPostContingencyResult(result2, "load3_outerLoopNames");
        assertEquals(36.667, postContingencyResult3.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);

        // Base parameters without OuterLoopNames (aic) + contingency parameters without OuterLoopNames (no active power distrib) -> no active power distrib
        PostContingencyResult postContingencyResult4 = getPostContingencyResult(result2, "load3_no_outerLoopNames");
        assertEquals(30, postContingencyResult4.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);

    }

    @Test
    void testContingencyParametersOuterLoopNamesDc() {
        Network network = MultiAreaNetworkFactory.createTwoAreasWithTieLine();

        // Create 3 times the same contingency
        Contingency contingency1 = new Contingency("load3_outerLoopNames", new LoadContingency("load3"));
        List<Contingency> contingencies = List.of(contingency1);

        // Default LF parameters
        LoadFlowParameters parameters1 = new LoadFlowParameters()
                .setDc(true)
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_GENERATION_P_MAX);
        OpenLoadFlowParameters.create(parameters1)
                .setAreaInterchangeControl(true)
                .setOuterLoopNames(List.of("AreaInterchangeControl"));

        // Add contingency LF parameters to contingencies
        ContingencyLoadFlowParameters contLfParams1 = new ContingencyLoadFlowParameters()
                .setBalanceType(LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD)
                .setAreaInterchangeControl(true)
                .setOuterLoopNames(List.of());
        contingency1.addExtension(ContingencyLoadFlowParameters.class, contLfParams1);

        // Run security analysis
        List<StateMonitor> monitors = createAllBranchesMonitors(network);
        SecurityAnalysisParameters securityAnalysisParameters1 = new SecurityAnalysisParameters();
        securityAnalysisParameters1.setLoadFlowParameters(parameters1);
        SecurityAnalysisResult result1 = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters1);

        // Pre contingency computation with aic
        PreContingencyResult preContingencyResult1 = result1.getPreContingencyResult();
        assertEquals(50, preContingencyResult1.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);

        // Base parameters with OuterLoopNames (aic) + contingency parameters with OuterLoopNames (slack) -> slack distribution applied
        PostContingencyResult postContingencyResult1 = getPostContingencyResult(result1, "load3_outerLoopNames");
        assertEquals(36.667, postContingencyResult1.getNetworkResult().getBranchResult("tl1").getP1(), LoadFlowAssert.DELTA_POWER);
    }

    @Test
    void testDcSaNoViolationDetectedOnRemovedBranchOnOneSide() {
        Network network = NodeBreakerNetworkFactory.createWith4Bars();

        // add small limits on disabled lines to verify there is no violation detected
        network.getLine("L3").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(0.1).add();
        network.getLine("L3").getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(0.1).add();
        network.getLine("L4").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(0.1).add();
        network.getLine("L4").getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(0.1).add();

        LoadFlowParameters lfParameters = new LoadFlowParameters();
        lfParameters.setDc(true);
        setSlackBusId(lfParameters, "VL1_0");
        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        // this contingency will disable L4 on side 1 and L5 on side 2
        List<Contingency> contingencies = Stream.of("BBS3")
                .map(id -> new Contingency(id, new BusbarSectionContingency(id)))
                .collect(Collectors.toList());
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult resultDefaultDcSa = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        PostContingencyResult postContingencyResult = getPostContingencyResult(resultDefaultDcSa, "BBS3");
        assertEquals(200.0, postContingencyResult.getNetworkResult().getBranchResult("PS1").getP1(), DELTA_POWER);
        assertEquals(-200.0, postContingencyResult.getNetworkResult().getBranchResult("PS1").getP2(), DELTA_POWER);
        assertEquals(0, postContingencyResult.getLimitViolationsResult().getLimitViolations().size());
        // in default dc mode, branch results with 0 flow are created for disabled branches on one side
        assertEquals(5, postContingencyResult.getNetworkResult().getBranchResults().size());

        // set dc sa mode
        OpenSecurityAnalysisParameters openSecurityAnalysisParameters = new OpenSecurityAnalysisParameters();
        openSecurityAnalysisParameters.setDcFastMode(true);
        securityAnalysisParameters.addExtension(OpenSecurityAnalysisParameters.class, openSecurityAnalysisParameters);

        SecurityAnalysisResult resultFastDcSa = runSecurityAnalysis(network, contingencies, monitors, securityAnalysisParameters);
        postContingencyResult = getPostContingencyResult(resultFastDcSa, "BBS3");
        assertEquals(200.0, postContingencyResult.getNetworkResult().getBranchResult("PS1").getP1(), DELTA_POWER);
        assertEquals(-200.0, postContingencyResult.getNetworkResult().getBranchResult("PS1").getP2(), DELTA_POWER);
        assertEquals(0, postContingencyResult.getLimitViolationsResult().getLimitViolations().size());
        // in fast dc mode, no branch result is created for disabled branches on one side
        assertEquals(1, postContingencyResult.getNetworkResult().getBranchResults().size());
    }

    @Test
    void testHvdcRegularSeparation() {
        Network network = HvdcNetworkFactory.createHvdcLinkedByTwoLinesAndSwitch(HvdcConverterStation.HvdcType.VSC);

        // Move power to the right side
        network.getHvdcLine("hvdc23").setConvertersMode(HvdcLine.ConvertersMode.SIDE_1_RECTIFIER_SIDE_2_INVERTER);

        // Make each side of the network viable
        Bus b4 = network.getBusBreakerView().getBus("b4");
        VscConverterStation cs2 = network.getVscConverterStation("cs2");
        VscConverterStation cs3 = network.getVscConverterStation("cs3");
        Generator g4 = b4.getVoltageLevel().newGenerator()
                .setId("g4")
                .setLocalTargetQ(0)
                .setMaxP(400)
                .setMinP(5)
                .setTargetP(10)
                .setBus("b4")
                .setConnectableBus("b4")
                .add();

        LoadFlowParameters p = new LoadFlowParameters()
                .setHvdcAcEmulation(false);

        p.addExtension(OpenLoadFlowParameters.class, new OpenLoadFlowParameters()
                .setSlackDistributionFailureBehavior(OpenLoadFlowParameters.SlackDistributionFailureBehavior.FAIL));

        SecurityAnalysisParameters sp = new SecurityAnalysisParameters();
        sp.setLoadFlowParameters(p);
        StateMonitor m = new StateMonitor(ContingencyContext.all(), Set.of("l12", "l34"), Collections.emptySet(), Collections.emptySet());
        SecurityAnalysisResult sr = runSecurityAnalysis(network, List.of(new Contingency("l14", new LineContingency("l14"))), List.of(m), sp);

        // Note that no simulation has been run on the separated part of the synchronous component (other side of the HVDC). The simulator "assumes"
        // that the other side is still alive and can deliver the power to the HVDC.

        // Check that the HVDC link still works
        assertEquals(-200, sr.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("l12").getP2(), 1e-2);

        // Check that the reported active lost is that of g4 in the base case, and that it belongs to the disconnected element
        runLoadFlow(network, p);
        assertEquals(-g4.getTerminal().getP(), sr.getPostContingencyResults().getFirst().getConnectivityResult().getDisconnectedGenerationActivePower());
        assertTrue(sr.getPostContingencyResults().getFirst().getConnectivityResult().getDisconnectedElements().contains("g4"));

        // DC
        p.setDc(true);
        sr = runSecurityAnalysis(network, List.of(new Contingency("l14", new LineContingency("l14"))), List.of(m), sp);
        assertEquals(-200, sr.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("l12").getP2(), 1e-2);

        // DC fast mode
        sp.addExtension(OpenSecurityAnalysisParameters.class, new OpenSecurityAnalysisParameters().setDcFastMode(true));
        sr = runSecurityAnalysis(network, List.of(new Contingency("l14", new LineContingency("l14"))), List.of(m), sp);
        assertEquals(-200, sr.getPostContingencyResults().get(0).getNetworkResult().getBranchResult("l12").getP2(), 1e-2);

        LoadFlowResult r = runLoadFlow(network, p);

        assertTrue(r.isFullyConverged());

        // Check the HVDC flow
        assertActivePowerEquals(200, cs2.getTerminal());
        assertActivePowerEquals(-195.600, cs3.getTerminal());
        assertActivePowerEquals(-5, g4.getTerminal());

        // separate the network
        network.getLine("l14").disconnect();
        p.setVoltageInitMode(LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES);
        r = runLoadFlow(network, p);

        assertTrue(r.isFullyConverged());
        // Check the HVDC flow - still on
        assertActivePowerEquals(200.000, cs2.getTerminal());
        assertActivePowerEquals(-195.600, cs3.getTerminal());
        assertActivePowerEquals(-104.400, g4.getTerminal());
    }

    @Test
    void testTwoGeneratorsAtSameBus() {
        Network network = FourBusNetworkFactory.createWithTwoGeneratorsAtBus2();
        network.getBusBreakerView().getBus("b2")
                .getGeneratorStream()
                .forEach(g -> {
                    g.setLocalTargetV(1.5);
                    g.newMinMaxReactiveLimits()
                            .setMinQ(-6.5)
                            .setMaxQ(6.5)
                            .add();
                    g.setLocalTargetQ(1);

                });

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l12", "l23"), Set.of("b2_vl"), Collections.emptySet()));
        List<Contingency> contingencies = List.of(new Contingency("g5", new GeneratorContingency("g5")));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors);
        NetworkResult networkResult = result.getPostContingencyResults().get(0).getNetworkResult();
        double v = networkResult.getBusResult("b2").getV();
        double q = -networkResult.getBranchResult("l12").getQ2() - networkResult.getBranchResult("l23").getQ1();

        // test that G2 has reached its reactive limits
        assertEquals(1.294, v, DELTA_V);
        assertEquals(-6.5, q, 1e-2); // use precision in sync with default OpenLoadFlowParameters

        // The N case is the same
        network.getGenerator("g5").disconnect();
        runLoadFlow(network, new LoadFlowParameters());
        assertVoltageEquals(1.294, network.getBusBreakerView().getBus("b2"));
        assertReactivePowerEquals(-6.5, network.getGenerator("g2").getTerminal());

    }

    @Test
    void testDoubleBus() {
        Network network = DoubleBusNetworkFactory.create();

        Generator g2 = network.getGenerator("g2");
        g2.setLocalTargetQ(1.23);

        List<Contingency> contingencies = network.getVoltageLevel("vl1")
                .getNodeBreakerView()
                .getBusbarSectionStream()
                .map(bbs -> Contingency.busbarSection(bbs.getId())).toList();

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("twg2", "twg2_boundary"), Collections.emptySet(), Collections.emptySet()));

        // The fact that a generators control voltage on a node that is disconneced should no longer trigger an exception
        SecurityAnalysisResult result = assertDoesNotThrow(() -> runSecurityAnalysis(network, contingencies, monitors));

        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());

        // g2 is PQ although supposed to be in voltage control - Q is determined by the sum of Q entering in the two transfomers connected to g2
        assertTrue(g2.isRegulatingWithMode(RegulationMode.VOLTAGE));
        assertEquals(1.23,
                result.getPreContingencyResult().getNetworkResult().getBranchResult("twg2").getQ2() + result.getPreContingencyResult().getNetworkResult().getBranchResult("twg2_boundary").getQ2(),
                DELTA_POWER);

        assertEquals(2, result.getPostContingencyResults().size());

        result.getPostContingencyResults().forEach(r -> {
            assertEquals(PostContingencyComputationStatus.CONVERGED, r.getStatus());
            assertEquals(1.23,
                    r.getNetworkResult().getBranchResult("twg2").getQ2() + r.getNetworkResult().getBranchResult("twg2_boundary").getQ2(),
                    DELTA_POWER);
        });
    }

    @Test
    void testContingencyDisconnectingPqBlockedBus() {
        Network network = VoltageControlNetworkFactory.createThreeBuses();

        // Contingency disconnects/isolates B3 with 1 load, 1 gen blocked PQ, and one fixed shunt.
        List<Contingency> contingencies = List.of(new Contingency("l23", new LineContingency("l23")));

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l12"), Collections.emptySet(), Collections.emptySet()));

        SecurityAnalysisResult result = assertDoesNotThrow(() -> runSecurityAnalysis(network, contingencies, monitors));
        assertEquals(50., result.getPreContingencyResult().getNetworkResult().getBranchResult("l12").getP1(), DELTA_POWER);
        assertEquals(100., result.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l12").getP1(), DELTA_POWER);
    }

    @Test
    void testSaResultsWithZeroImpedanceMode() {
        Network network = createWith3BusesNonImpedantSubNetwork();
        List<Contingency> contingencies = new ArrayList<>();
        contingencies.add(Contingency.line("l34"));
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l23", "l25"), Collections.emptySet(), Collections.emptySet()));
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        OpenLoadFlowParameters olfParameters = new OpenLoadFlowParameters();
        olfParameters.setSlackBusSelectionMode(SlackBusSelectionMode.NAME).setSlackBusId("b6_vl_0");
        lfParameters.addExtension(OpenLoadFlowParameters.class, olfParameters);

        // First test with REPLACE_BY_MIN_IMPEDANCE_LINE mode
        lfParameters.getExtension(OpenLoadFlowParameters.class).setLowImpedanceBranchMode(OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_MIN_IMPEDANCE_LINE);
        runLoadFlow(network, lfParameters);
        assertEquals(-0.331, network.getLine("l23").getTerminal1().getP(), DELTA_POWER);
        assertEquals(-1.656, network.getLine("l25").getTerminal1().getP(), DELTA_POWER);
        assertEquals(1159.55, network.getLine("l25").getTerminal1().getI(), DELTA_I);

        SecurityAnalysisResult saResult = runSecurityAnalysis(network, contingencies, monitors, lfParameters);

        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, saResult.getPreContingencyResult().getStatus());
        assertEquals(-0.331, saResult.getPreContingencyResult().getNetworkResult().getBranchResult("l23").getP1(), DELTA_POWER);
        assertEquals(-1.656, saResult.getPreContingencyResult().getNetworkResult().getBranchResult("l25").getP1(), DELTA_POWER);
        assertEquals(1159.55, saResult.getPreContingencyResult().getNetworkResult().getBranchResult("l25").getI1(), DELTA_I);
        assertEquals(-0.667, saResult.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l23").getP1(), DELTA_POWER);
        assertEquals(-1.333, saResult.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l25").getP1(), DELTA_POWER);
        assertEquals(860.52, saResult.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l25").getI1(), DELTA_I);

        // Then test with REPLACE_BY_ZERO_IMPEDANCE_LINE
        lfParameters.getExtension(OpenLoadFlowParameters.class).setLowImpedanceBranchMode(OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_ZERO_IMPEDANCE_LINE);
        runLoadFlow(network, lfParameters);
        assertEquals(1.0, network.getLine("l23").getTerminal1().getP(), DELTA_POWER);
        assertEquals(-3.0, network.getLine("l25").getTerminal1().getP(), DELTA_POWER);
        assertEquals(2091.29, network.getLine("l25").getTerminal1().getI(), DELTA_I);

        SecurityAnalysisResult saResult2 = runSecurityAnalysis(network, contingencies, monitors, lfParameters);

        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, saResult2.getPreContingencyResult().getStatus());
        assertEquals(1.0, saResult2.getPreContingencyResult().getNetworkResult().getBranchResult("l23").getP1(), DELTA_POWER);
        assertEquals(-3.0, saResult2.getPreContingencyResult().getNetworkResult().getBranchResult("l25").getP1(), DELTA_POWER);
        assertEquals(2091.29, saResult2.getPreContingencyResult().getNetworkResult().getBranchResult("l25").getI1(), DELTA_I);
        assertEquals(0.0, saResult2.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l23").getP1(), DELTA_POWER);
        assertEquals(-2.0, saResult2.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l25").getP1(), DELTA_POWER);
        assertEquals(1284.85, saResult2.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l25").getI1(), DELTA_I);

        // Network flows are not modified after the Security Analysis
        assertEquals(1.0, network.getLine("l23").getTerminal1().getP(), DELTA_POWER);
    }

    @Test
    void testSaResultsWithZeroImpedanceModeAndT3wt() {
        Network network = createWithNonImpedantThreeWindingsTransformer();
        List<Contingency> contingencies = new ArrayList<>();
        contingencies.add(Contingency.line("l34"));
        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Collections.emptySet(), Collections.emptySet(), Set.of("t3wt")));
        LoadFlowParameters lfParameters = new LoadFlowParameters();
        OpenLoadFlowParameters olfParameters = new OpenLoadFlowParameters();
        olfParameters.setSlackBusSelectionMode(SlackBusSelectionMode.NAME).setSlackBusId("b6_vl_0");
        lfParameters.addExtension(OpenLoadFlowParameters.class, olfParameters);

        // First test with REPLACE_BY_MIN_IMPEDANCE_LINE mode
        lfParameters.getExtension(OpenLoadFlowParameters.class).setLowImpedanceBranchMode(OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_MIN_IMPEDANCE_LINE);
        runLoadFlow(network, lfParameters);
        assertEquals(-1.987, network.getThreeWindingsTransformer("t3wt").getTerminal(ThreeSides.ONE).getP(), DELTA_POWER);
        assertEquals(2.980, network.getThreeWindingsTransformer("t3wt").getTerminal(ThreeSides.THREE).getP(), DELTA_POWER);
        assertEquals(2077.01, network.getThreeWindingsTransformer("t3wt").getTerminal(ThreeSides.THREE).getI(), DELTA_I);

        SecurityAnalysisResult saResult = runSecurityAnalysis(network, contingencies, monitors, lfParameters);

        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, saResult.getPreContingencyResult().getStatus());
        assertEquals(-1.987, saResult.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getP1(), DELTA_POWER);
        assertEquals(2.980, saResult.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getP3(), DELTA_POWER);
        assertEquals(2077.01, saResult.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getI3(), DELTA_I);
        assertEquals(-1.988, saResult.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getP1(), DELTA_POWER);
        assertEquals(1.970, saResult.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getP3(), DELTA_POWER);
        assertEquals(1266.21, saResult.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getI3(), DELTA_I);

        // Then test with REPLACE_BY_ZERO_IMPEDANCE_LINE
        lfParameters.getExtension(OpenLoadFlowParameters.class).setLowImpedanceBranchMode(OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_ZERO_IMPEDANCE_LINE);
        runLoadFlow(network, lfParameters);
        assertEquals(-2.0, network.getThreeWindingsTransformer("t3wt").getTerminal(ThreeSides.ONE).getP(), DELTA_POWER);
        assertEquals(-1.0, network.getThreeWindingsTransformer("t3wt").getTerminal(ThreeSides.TWO).getP(), DELTA_POWER);
        assertEquals(3.0, network.getThreeWindingsTransformer("t3wt").getTerminal(ThreeSides.THREE).getP(), DELTA_POWER);
        assertEquals(2091.29, network.getThreeWindingsTransformer("t3wt").getTerminal(ThreeSides.THREE).getI(), DELTA_I);

        SecurityAnalysisResult saResult2 = runSecurityAnalysis(network, contingencies, monitors, lfParameters);

        assertEquals(LoadFlowResult.ComponentResult.Status.CONVERGED, saResult2.getPreContingencyResult().getStatus());
        assertEquals(-2.0, saResult2.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getP1(), DELTA_POWER);
        assertEquals(3.0, saResult2.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getP3(), DELTA_POWER);
        assertEquals(2091.29, saResult2.getPreContingencyResult().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getI3(), DELTA_I);
        assertEquals(-2.0, saResult2.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getP1(), DELTA_POWER);
        assertEquals(2.0, saResult2.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getP3(), DELTA_POWER);
        assertEquals(1284.85, saResult2.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResult("t3wt").getI3(), DELTA_I);

        // Network flows are not modified after the Security Analysis
        assertEquals(-2.0, network.getThreeWindingsTransformer("t3wt").getTerminal(ThreeSides.ONE).getP(), DELTA_POWER);
    }

    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
            dc,    side, expectedL12P1
            false, ONE,  0.336
            true,  ONE,  0.333
            false, TWO,  0.336
            true,  TWO,  0.333
        """)
    void testContingencyDisconnectingZeroImpedanceBranchConnectedOneSide(boolean dc, TwoSides side, double expectedL12P1) {
        Network network = FourBusNetworkFactory.create();

        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
                .setDc(dc);
        OpenLoadFlowParameters.create(loadFlowParameters)
                .setLowImpedanceBranchMode(OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_ZERO_IMPEDANCE_LINE);

        // Zero impedance branch connected at side 1 only, used as contingency
        network.getLine("l14")
                .setR(0.0)
                .setX(0.0)
                .getTerminal(side).disconnect();
        List<Contingency> contingencies = List.of(Contingency.line("l14"));

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l12"), Collections.emptySet(), Collections.emptySet()));

        SecurityAnalysisResult result = assertDoesNotThrow(() -> runSecurityAnalysis(network, contingencies, monitors, loadFlowParameters));
        assertEquals(expectedL12P1, result.getPreContingencyResult().getNetworkResult().getBranchResult("l12").getP1(), DELTA_POWER);
        assertEquals(expectedL12P1, result.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l12").getP1(), DELTA_POWER);
    }

    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
            dc,    side
            false, ONE
            true,  ONE
            false, TWO
            true,  TWO
        """)
    void testMonitoredZeroImpedanceBranchConnectedOneSide(boolean dc, TwoSides side) {
        Network network = FourBusNetworkFactory.create();

        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
                .setDc(dc);
        OpenLoadFlowParameters.create(loadFlowParameters)
                .setLowImpedanceBranchMode(OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_ZERO_IMPEDANCE_LINE);

        Line l14 = network.getLine("l14");
        l14.setR(0.0)
                .setX(0.0)
                .getTerminal(side).disconnect();
        l14.getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(1).add();
        l14.getOrCreateSelectedOperationalLimitsGroup2().newCurrentLimits().setPermanentLimit(1).add();
        List<Contingency> contingencies = List.of(Contingency.line("l12"));

        List<StateMonitor> monitors = List.of(new StateMonitor(ContingencyContext.all(), Set.of("l14"), Collections.emptySet(), Collections.emptySet()));

        SecurityAnalysisResult result = assertDoesNotThrow(() -> runSecurityAnalysis(network, contingencies, monitors, loadFlowParameters));
        BranchResult preContingencyResult = result.getPreContingencyResult().getNetworkResult().getBranchResult("l14");
        BranchResult postContingencyResult = result.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("l14");
        for (BranchResult branchResult : List.of(preContingencyResult, postContingencyResult)) {
            double connectedSideP = side == TwoSides.ONE ? branchResult.getP2() : branchResult.getP1();
            double connectedSideI = side == TwoSides.ONE ? branchResult.getI2() : branchResult.getI1();
            double openSideP = side == TwoSides.ONE ? branchResult.getP1() : branchResult.getP2();
            assertEquals(0, connectedSideP, DELTA_POWER);
            assertEquals(0, connectedSideI, DELTA_I);
            assertTrue(Double.isNaN(openSideP));
        }
        assertTrue(result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().stream().noneMatch(v -> v.getSubjectId().equals("l14")));
        assertTrue(result.getPostContingencyResults().getFirst().getLimitViolationsResult().getLimitViolations().stream().noneMatch(v -> v.getSubjectId().equals("l14")));
    }

    private static LimitViolation assertViolation(List<LimitViolation> violations, String subjectId, LimitViolationType type, ThreeSides side, double expectedValue) {
        LimitViolation violation = violations.stream()
                .filter(v -> v.getSubjectId().equals(subjectId) && v.getLimitType() == type && v.getSide() == side)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No " + type + " violation on " + subjectId + " side " + side));
        assertEquals(expectedValue, violation.getValue(), type == LimitViolationType.CURRENT ? DELTA_I : DELTA_POWER);
        return violation;
    }

    @ParameterizedTest(name = "DC = {0}")
    @ValueSource(booleans = {false, true})
    void testZeroImpedanceBranchViolations(boolean dc) {
        Network network = createWith3BusesNonImpedantSubNetwork();
        // impedant line in parallel of l34: tripping it increases the flow through zero impedance branch l23
        network.newLine()
                .setId("l54")
                .setBus1("b5")
                .setConnectableBus1("b5")
                .setBus2("b4")
                .setConnectableBus2("b4")
                .setR(0)
                .setX(0.1)
                .add();
        network.getLine("l23").getOrCreateSelectedOperationalLimitsGroup1().newActivePowerLimits().setPermanentLimit(0.8).add();
        network.getLine("l25").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(100).add();
        network.getLine("l25").getOrCreateSelectedOperationalLimitsGroup2().newApparentPowerLimits().setPermanentLimit(0.1).add();

        LoadFlowParameters lfParameters = new LoadFlowParameters().setDc(dc);
        OpenLoadFlowParameters.create(lfParameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
                .setSlackBusId("b6_vl_0")
                .setLowImpedanceBranchMode(OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_ZERO_IMPEDANCE_LINE);
        SecurityAnalysisParameters saParameters = new SecurityAnalysisParameters().setLoadFlowParameters(lfParameters);

        List<Contingency> contingencies = List.of(Contingency.line("l54"));
        List<Action> actions = List.of(new TerminalsConnectionAction("open_l12", "l12", true));
        List<OperatorStrategy> operatorStrategies = List.of(new OperatorStrategy("strategy", ContingencyContext.specificContingency("l54"), new TrueCondition(), List.of("open_l12")));

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), saParameters, operatorStrategies, actions, ReportNode.NO_OP);

        // apparent power limits are not checked in DC (no reactive power)
        List<LimitViolation> preViolations = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
        assertEquals(dc ? 1 : 2, preViolations.size());
        assertViolation(preViolations, "l25", LimitViolationType.CURRENT, ThreeSides.ONE, dc ? 1443.376 : 1715.784);
        if (!dc) {
            assertViolation(preViolations, "l25", LimitViolationType.APPARENT_POWER, ThreeSides.TWO, 2.572);
        }

        // all the flow to b4 goes through l23 which is now overloaded
        List<LimitViolation> postViolations = result.getPostContingencyResults().getFirst().getLimitViolationsResult().getLimitViolations();
        assertEquals(dc ? 2 : 3, postViolations.size());
        assertViolation(postViolations, "l23", LimitViolationType.ACTIVE_POWER, ThreeSides.ONE, 1.0);
        assertViolation(postViolations, "l25", LimitViolationType.CURRENT, ThreeSides.ONE, dc ? 1732.051 : 2079.084);
        if (!dc) {
            assertViolation(postViolations, "l25", LimitViolationType.APPARENT_POWER, ThreeSides.TWO, 3.080);
        }

        // opening l12 removes l25 violations, l23 is still overloaded
        List<LimitViolation> postActionViolations = result.getOperatorStrategyResults().getFirst().getLimitViolationsResult().getLimitViolations();
        assertEquals(1, postActionViolations.size());
        assertViolation(postActionViolations, "l23", LimitViolationType.ACTIVE_POWER, ThreeSides.ONE, 1.0);
    }

    @ParameterizedTest(name = "DC = {0}")
    @ValueSource(booleans = {false, true})
    void testZeroImpedanceThreeWindingsTransformerLegViolation(boolean dc) {
        Network network = createWithNonImpedantThreeWindingsTransformer();
        network.getThreeWindingsTransformer("t3wt").getLeg3().getOrCreateSelectedOperationalLimitsGroup().newCurrentLimits().setPermanentLimit(1000).add();

        LoadFlowParameters lfParameters = new LoadFlowParameters().setDc(dc);
        OpenLoadFlowParameters.create(lfParameters)
                .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
                .setSlackBusId("b6_vl_0")
                .setLowImpedanceBranchMode(OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_ZERO_IMPEDANCE_LINE);

        SecurityAnalysisResult result = runSecurityAnalysis(network, List.of(), Collections.emptyList(), lfParameters);

        List<LimitViolation> violations = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
        assertEquals(1, violations.size());
        assertViolation(violations, "t3wt", LimitViolationType.CURRENT, ThreeSides.THREE, dc ? 1732.051 : 2091.290);
    }

    /**
     * l25 is part of a zero impedance subnetwork and l56 is not. Both carry about 2090 A, have a 3000 A limit
     * and get a 0.5 limit scaling, so both must be reported as violated.
     */
    @Test
    void testLimitScalingsOnZeroImpedanceBranch() {
        Network network = createWith3BusesNonImpedantSubNetwork();
        network.getLine("l25").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(3000).add();
        network.getLine("l56").getOrCreateSelectedOperationalLimitsGroup1().newCurrentLimits().setPermanentLimit(3000).add();
        List<LimitScaling> limitScalings = List.of(LimitScaling.builder(LimitType.CURRENT, 0.5).build());

        SecurityAnalysisResult result = runSecurityAnalysis(network, Collections.emptyList(), Collections.emptyList(), limitScalings, new SecurityAnalysisParameters());

        List<LimitViolation> violations = result.getPreContingencyResult().getLimitViolationsResult().getLimitViolations();
        assertEquals(2, violations.size());
        assertEquals(0.5, assertViolation(violations, "l25", LimitViolationType.CURRENT, ThreeSides.ONE, 2091.290).getLimitScaling());
        assertEquals(0.5, assertViolation(violations, "l56", LimitViolationType.CURRENT, ThreeSides.ONE, 2085.417).getLimitScaling());
    }

    @ParameterizedTest(name = "DC = {0}")
    @ValueSource(booleans = {false, true})
    void testZeroFlowTransfer(boolean dc) {
        Network network = FourBusNetworkFactory.create();

        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
                .setDc(dc);
        OpenLoadFlowParameters.create(loadFlowParameters);

        // disconnect l14 on side 2, used as contingency
        Line l14 = network.getLine("l14");
        l14.getTerminal2().disconnect();

        List<Contingency> contingencies = List.of(Contingency.line("l14"));
        List<StateMonitor> monitors = createAllBranchesMonitors(network);

        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, loadFlowParameters);
        NetworkResult networkResult = result.getPostContingencyResults().getFirst().getNetworkResult();
        assertEquals(4, networkResult.getBranchResults().size());
        networkResult.getBranchResults()
            .forEach(br -> assertEquals(0., br.getFlowTransfer(), DELTA_POWER));
    }

    @ParameterizedTest(name = "DC = {0}")
    @ValueSource(booleans = {false, true})
    void testUnsupportedParameters(boolean dc) {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());

        List<Contingency> contingencies = List.of(
                new Contingency("NHV1_NHV2_1", new BranchContingency("NHV1_NHV2_1")),
                new Contingency("NHV1_NHV2_2", new BranchContingency("NHV1_NHV2_2"))
        );

        LoadFlowParameters lfParameters = new LoadFlowParameters()
                .setDc(dc);
        // These parameters are not supported so they are overriden
        OpenLoadFlowParameters.create(lfParameters)
                .setReferenceBusSelectionMode(ReferenceBusSelectionMode.GENERATOR_REFERENCE_PRIORITY)
                .setMaxSlackBusCount(3)
                .setNetworkCacheEnabled(true);

        SecurityAnalysisParameters securityAnalysisParameters = new SecurityAnalysisParameters();
        securityAnalysisParameters.setLoadFlowParameters(lfParameters);

        // No error, (and warning logs should appear)
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), securityAnalysisParameters);
        assertSame(LoadFlowResult.ComponentResult.Status.CONVERGED, result.getPreContingencyResult().getStatus());
        assertEquals(2, result.getPostContingencyResults().size());
        assertSame(PostContingencyComputationStatus.CONVERGED, result.getPostContingencyResults().get(0).getStatus());
        assertEquals(0, result.getPostContingencyResults().get(1).getConnectivityResult().getDisconnectedLoadActivePower());
    }

    @Test
    void testFilteredBranchResults() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());

        List<Contingency> contingencies = List.of(
                new Contingency("NHV1_NHV2_1", new BranchContingency("NHV1_NHV2_1"))
        );

        // Monitor on branch and step-up transformer for all states
        List<StateMonitor> monitors = List.of(
                new StateMonitor(ContingencyContext.all(), Set.of("NGEN_NHV1"), emptySet(), emptySet())
        );
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters()
                .setModifiedMonitoredElementsParameters(new SecurityAnalysisParameters.ModifiedMonitoredElementsParameters()
                        .setPowerModificationThreshold(0.0)); // no filtering
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(1, preContingencyResult.getNetworkResult().getBranchResults().size());
        assertEquals(1, result.getPostContingencyResults().getFirst().getNetworkResult().getBranchResults().size());
        BranchResult preCtg = preContingencyResult.getNetworkResult().getBranchResult("NGEN_NHV1");
        BranchResult postCtg = result.getPostContingencyResults().getFirst().getNetworkResult().getBranchResult("NGEN_NHV1");
        assertEquals(+605.5595, preCtg.getP1(), DELTA_POWER);
        assertEquals(-604.8921, preCtg.getP2(), DELTA_POWER);
        assertEquals(+225.2826, preCtg.getQ1(), DELTA_POWER);
        assertEquals(-197.4804, preCtg.getQ2(), DELTA_POWER);
        assertEquals(+611.3631, postCtg.getP1(), DELTA_POWER);
        assertEquals(-610.5490, postCtg.getP2(), DELTA_POWER);
        assertEquals(+367.9649, postCtg.getQ1(), DELTA_POWER);
        assertEquals(-334.0551, postCtg.getQ2(), DELTA_POWER);

        parameters.getModifiedMonitoredElementsParameters().setPowerModificationThreshold(50); // MW-MVAr, there are larger Q changes
        SecurityAnalysisResult resultFiltered1 = runSecurityAnalysis(network, contingencies, monitors, parameters);
        assertEquals(1, resultFiltered1.getPostContingencyResults().getFirst().getNetworkResult().getBranchResults().size());

        parameters.getModifiedMonitoredElementsParameters().setPowerModificationThreshold(150); // MW-MVAr, this time should filter
        SecurityAnalysisResult resultFiltered2 = runSecurityAnalysis(network, contingencies, monitors, parameters);
        assertEmpty(resultFiltered2.getPostContingencyResults().getFirst().getNetworkResult().getBranchResults());
    }

    @Test
    void testFiltered3wtResults() {
        Network network = T3wtFactory.create();
        network.getShuntCompensator("sc3").setSectionCount(1); // to get some flow on leg 3
        List<Contingency> contingencies = List.of(
                Contingency.load("ld2")
        );

        // Monitor on branch and step-up transformer for all states
        List<StateMonitor> monitors = List.of(
                new StateMonitor(ContingencyContext.all(), emptySet(), emptySet(), Set.of("3wt"))
        );
        SecurityAnalysisParameters parameters = new SecurityAnalysisParameters()
                .setModifiedMonitoredElementsParameters(new SecurityAnalysisParameters.ModifiedMonitoredElementsParameters()
                        .setPowerModificationThreshold(0.0)); // no filtering
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, monitors, parameters);

        PreContingencyResult preContingencyResult = result.getPreContingencyResult();
        assertEquals(1, preContingencyResult.getNetworkResult().getThreeWindingsTransformerResults().size());
        assertEquals(1, result.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResults().size());
        var preCtg = preContingencyResult.getNetworkResult().getThreeWindingsTransformerResult("3wt");
        var postCtg = result.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResult("3wt");
        double tol = 1.0; // DELTA_POWER at 1e-3 would require changing LF options to higher precision but is not useful for the test
        assertEquals(+161., preCtg.getP1(), tol);
        assertEquals(-161., preCtg.getP2(), tol);
        assertEquals(0., preCtg.getP3(), tol);
        assertEquals(+149., preCtg.getQ1(), tol);
        assertEquals(-74., preCtg.getQ2(), tol);
        assertEquals(-59., preCtg.getQ3(), tol);
        assertEquals(+0., postCtg.getP1(), tol);
        assertEquals(0., postCtg.getP2(), tol);
        assertEquals(0., postCtg.getP3(), tol);
        assertEquals(+67., postCtg.getQ1(), tol);
        assertEquals(0., postCtg.getQ2(), tol);
        assertEquals(-62., postCtg.getQ3(), tol);

        parameters.getModifiedMonitoredElementsParameters().setPowerModificationThreshold(50); // MW-MVAr, there are larger p changes
        SecurityAnalysisResult resultFiltered1 = runSecurityAnalysis(network, contingencies, monitors, parameters);
        assertEquals(1, resultFiltered1.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResults().size());

        parameters.getModifiedMonitoredElementsParameters().setPowerModificationThreshold(170); // MW-MVAr, this time should filter
        SecurityAnalysisResult resultFiltered2 = runSecurityAnalysis(network, contingencies, monitors, parameters);
        assertEmpty(resultFiltered2.getPostContingencyResults().getFirst().getNetworkResult().getThreeWindingsTransformerResults());
    }

    @Test
    void testChangedPhaseShifterResults() {
        Network network = PhaseControlFactory.createNetworkWithT2wt();
        network.newLine().setId("L3")
                .setConnectableBus1("B1")
                .setBus1("B1")
                .setConnectableBus2("B2")
                .setBus2("B2")
                .setR(4.0)
                .setX(200.0)
                .add();
        TwoWindingsTransformer ps1 = network.getTwoWindingsTransformer("PS1");
        ps1.getPhaseTapChanger()
                .setRegulationMode(PhaseTapChanger.RegulationMode.ACTIVE_POWER_CONTROL)
                .setTargetDeadband(0)
                .setRegulating(true)
                .setTapPosition(0)
                .setRegulationTerminal(ps1.getTerminal1())
                .setRegulationValue(33);
        LoadFlowParameters loadFlowParameters = new LoadFlowParameters().setPhaseShifterRegulationOn(true);
        List<Contingency> contingencies = List.of(Contingency.line("L1"));
        SecurityAnalysisResult result = runSecurityAnalysis(network, contingencies, Collections.emptyList(), loadFlowParameters);
        // Checking pre-contingency changes
        Collection<ChangedPhaseTapChanger> changedPhaseTapChangers = result.getPreContingencyResult().getChangedPhaseTapChangers();
        assertEquals(1, changedPhaseTapChangers.size());
        ChangedPhaseTapChanger changedPhaseTapChanger = changedPhaseTapChangers.stream().findFirst().orElseThrow();
        assertEquals("PS1", changedPhaseTapChanger.transformerId());
        assertNull(changedPhaseTapChanger.side());
        assertEquals(0, changedPhaseTapChanger.initialTap());
        assertEquals(1, changedPhaseTapChanger.finalTap());
        // Checking post-contingency changes
        changedPhaseTapChangers = result.getPostContingencyResults().getFirst().getChangedPhaseTapChangers();
        assertEquals(1, changedPhaseTapChangers.size());
        changedPhaseTapChanger = changedPhaseTapChangers.stream().findFirst().orElseThrow();
        assertEquals("PS1", changedPhaseTapChanger.transformerId());
        assertNull(changedPhaseTapChanger.side());
        assertEquals(1, changedPhaseTapChanger.initialTap());
        assertEquals(0, changedPhaseTapChanger.finalTap());
    }
}
