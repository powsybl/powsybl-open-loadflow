/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow;

import com.powsybl.commons.report.ReportNode;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.extensions.StandbyAutomatonAdder;
import com.powsybl.iidm.network.regulation.RegulationMode;
import com.powsybl.loadflow.LoadFlow;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.openloadflow.ac.AcLoadFlowParameters;
import com.powsybl.openloadflow.graph.dtree.DTreeGraphConnectivityFactory;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.network.impl.LfNetworkList;
import com.powsybl.openloadflow.network.impl.Networks;
import com.powsybl.openloadflow.test.CommonTestConfig;
import com.powsybl.openloadflow.test.ServiceParameterResolver;
import com.powsybl.openloadflow.test.networks.AbstractLoadFlowNetworkFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static com.powsybl.openloadflow.test.LoadFlowAssert.assertActivePowerEquals;
import static com.powsybl.openloadflow.test.LoadFlowAssert.assertReactivePowerEquals;
import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Luma Zamarreño {@literal <zamarrenolm at aia.es>}
 * @author José Antonio Marqués {@literal <marquesja at aia.es>}
 */
@ExtendWith(ServiceParameterResolver.class)
class ZeroImpedanceFlowsTest extends AbstractLoadFlowNetworkFactory {

    private final CommonTestConfig commonTestConfig;

    ZeroImpedanceFlowsTest(CommonTestConfig commonTestConfig) {
        this.commonTestConfig = commonTestConfig;
    }

    private LoadFlow.Runner loadFlowRunner;

    private LoadFlowParameters parameters;

    private OpenLoadFlowParameters parametersExt;

    @BeforeEach
    void setUp() {
        loadFlowRunner = new LoadFlow.Runner(new OpenLoadFlowProvider(commonTestConfig.matrixFactory()));
        parameters = new LoadFlowParameters();
        parametersExt = OpenLoadFlowParameters.create(parameters);
    }

    @Test
    void threeBusesZeroImpedanceLineTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceLine", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.00, 0.5);
        createLoad(b3, "l2", 0.99, 0.5);
        createLine(network, b1, b2, "l12", 0.1);
        Line l23 = createLine(network, b2, b3, "l23", 0.0);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(1.99, 1, l23.getTerminal1(), -1.99, -1, l23.getTerminal2());
    }

    @Test
    void threeBusesZeroImpedanceLineWithFixedShuntTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceLineFixedShunt", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.00, 0.5);
        createLoad(b3, "l2", 0.99, 0.5);
        createFixedShuntCompensator(b3, "sh1", 0.2, 0.3);
        Line l12 = createLine(network, b1, b2, "l12", 0.1);
        Line l23 = createLine(network, b2, b3, "l23", 0.0);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(-l12.getTerminal2().getP(), -l12.getTerminal2().getQ(), l23.getTerminal1(), l12.getTerminal2().getP(), l12.getTerminal2().getQ(), l23.getTerminal2());
    }

    @Test
    void threeBusesZeroImpedanceLineWithShuntCompensatorTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceLineShuntCompensator", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.00, 0.5);
        createLoad(b3, "l2", 0.99, 0.5);
        createShuntCompensator(b3, "sh1", 0.2, 0.3, 1.0, true);
        Line l12 = createLine(network, b1, b2, "l12", 0.1);
        Line l23 = createLine(network, b2, b3, "l23", 0.0);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        parameters.setShuntCompensatorVoltageControlOn(true);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(-l12.getTerminal2().getP(), -l12.getTerminal2().getQ(), l23.getTerminal1(), l12.getTerminal2().getP(), l12.getTerminal2().getQ(), l23.getTerminal2());
    }

    @Test
    void threeBusesZeroImpedanceLineWithStandByAutomatonTest() {
        Network network = Network.create("threeBusesZeroImpedanceLineWithStandByAutomatonTest", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.00, 0.5);
        createLoad(b3, "l2", 0.99, 0.5);
        createStaticVarCompensator(b3, "svc1", 0.3, 0.97, RegulationMode.VOLTAGE);
        network.getStaticVarCompensator("svc1")
                .newExtension(StandbyAutomatonAdder.class)
                .withHighVoltageThreshold(1.2)
                .withLowVoltageThreshold(0.8)
                .withLowVoltageSetpoint(0.90)
                .withHighVoltageSetpoint(1.10)
                .withB0(-0.005f)
                .withStandbyStatus(true)
                .add();
        Line l12 = createLine(network, b1, b2, "l12", 0.1);
        Line l23 = createLine(network, b2, b3, "l23", 0.0);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(-l12.getTerminal2().getP(), -l12.getTerminal2().getQ(), l23.getTerminal1(), l12.getTerminal2().getP(), l12.getTerminal2().getQ(), l23.getTerminal2());
    }

    @Test
    void threeBusesZeroImpedanceParallelLinesTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceParallelLines", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.99, 1);
        createLine(network, b1, b2, "l12", 0.1);
        Line l23 = createLine(network, b2, b3, "l23", 0.0);
        Line l23p = createLine(network, b2, b3, "l23p", 0.0);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(1.99, 1, l23.getTerminal1(), -1.99, -1, l23.getTerminal2());
        checkFlows(0.0, 0.0, l23p.getTerminal1(), 0.0, 0.0, l23p.getTerminal2());
    }

    /**
     *   g1             --- b4
     *   |            /     |
     *  b1 --- b2--- b3     |
     *                \     |
     *                  --- b5
     */
    @Test
    void fiveBusesZeroImpedanceLineTest() {
        Network network = createFiveBusesWithZeroImpedanceLineNetwork();
        Line l34 = network.getLine("l34");
        assertNotNull(l34);
        Line l35 = network.getLine("l35");
        assertNotNull(l35);
        Line l45 = network.getLine("l45");
        assertNotNull(l45);

        parametersExt.setSlackBusId("b1_vl_0")
                .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
                .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(1.4, 0.4, l34.getTerminal1(), -1.4, -0.4, l34.getTerminal2());
        checkFlows(1.5, 0.5, l35.getTerminal1(), -1.5, -0.5, l35.getTerminal2());
        checkFlows(0.0, 0.0, l45.getTerminal1(), 0.0, 0.0, l45.getTerminal2());
    }

    /**
     * The test network contains a zero-impedance loop with three branches.
     * The test progressively adds limits of different types, with increasingly restrictive values,
     * to each of the three branches in sequence. After each calculation,
     * it checks that the branch with the most restrictive limit is always the one that receives a flow.
     */
    @Test
    void fiveBusesZeroImpedanceLineWithWeightsTest() {
        Network network = createFiveBusesWithZeroImpedanceLineNetwork();
        Line l34 = network.getLine("l34");
        assertNotNull(l34);
        Line l35 = network.getLine("l35");
        assertNotNull(l35);
        Line l45 = network.getLine("l45");
        assertNotNull(l45);

        parametersExt.setSlackBusId("b1_vl_0")
                .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
                .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertLineZeroImpedanceHasZeroFlow(l45);

        assertZeroImpedanceLoop(network, l34, l35, l45, LimitType.APPARENT_POWER, 2000.0);
        assertZeroImpedanceLoop(network, l34, l35, l45, LimitType.ACTIVE_POWER, 1000.0);
        assertZeroImpedanceLoop(network, l34, l35, l45, LimitType.CURRENT, 500.0);
    }

    @Test
    void fiveBusesZeroImpedanceLineCornerCaseTest() {
        Network network = createFiveBusesWithZeroImpedanceLineNetwork();
        Line l45 = network.getLine("l45");
        assertNotNull(l45);

        parametersExt.setSlackBusId("b1_vl_0")
                .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
                .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        assertLineZeroImpedanceHasZeroFlow(l45);

        // only loadingLimits > 0.0 are considered
        setDefaultLoadingLimit(l45, TwoSides.ONE, LimitType.APPARENT_POWER, 0.0);
        result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertLineZeroImpedanceHasZeroFlow(l45);
    }

    private void assertZeroImpedanceLoop(Network network, Line l34, Line l35, Line l45, LimitType limitType, double value) {
        setDefaultLoadingLimit(l45, TwoSides.ONE, limitType, value);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertLineZeroImpedanceHasZeroFlow(l35);

        setDefaultLoadingLimit(l35, TwoSides.ONE, limitType, value * 0.99);
        result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertLineZeroImpedanceHasZeroFlow(l34);

        setDefaultLoadingLimit(l34, TwoSides.ONE, limitType, value * 0.98);
        result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertLineZeroImpedanceHasZeroFlow(l45);

        setDefaultLoadingLimit(l45, TwoSides.TWO, limitType, value * 0.97);
        result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertLineZeroImpedanceHasZeroFlow(l35);

        setDefaultLoadingLimit(l35, TwoSides.TWO, limitType, value * 0.96);
        result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertLineZeroImpedanceHasZeroFlow(l34);

        setDefaultLoadingLimit(l34, TwoSides.TWO, limitType, value * 0.95);
        result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());
        assertLineZeroImpedanceHasZeroFlow(l45);
    }

    private static Network createFiveBusesWithZeroImpedanceLineNetwork() {
        Network network = Network.create("FiveBusesWithZeroImpedanceLine", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        Bus b4 = createBus(network, "b4");
        Bus b5 = createBus(network, "b5");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.0, 1);
        createLoad(b4, "l2", 1.4, 0.4);
        createLoad(b5, "l3", 1.5, 0.5);
        createLine(network, b1, b2, "l12", 0.01);
        createLine(network, b2, b3, "l23", 0.01);
        createLine(network, b3, b4, "l34", 0.0);
        createLine(network, b3, b5, "l35", 0.0);
        createLine(network, b4, b5, "l45", 0.0);

        return network;
    }

    private static void setDefaultLoadingLimit(Line line, TwoSides side, LimitType type, double value) {
        OperationalLimitsGroup group = (side == TwoSides.ONE)
                ? line.getOrCreateSelectedOperationalLimitsGroup1()
                : line.getOrCreateSelectedOperationalLimitsGroup2();
        setOrCreatePermanentLimit(group, type, value);
    }

    private static void setOrCreatePermanentLimit(OperationalLimitsGroup group, LimitType type, double value) {
        switch (type) {
            case APPARENT_POWER -> group.getApparentPowerLimits().ifPresentOrElse(
                    limits -> limits.setPermanentLimit(value),
                    () -> group.newApparentPowerLimits().setPermanentLimit(value).add());
            case ACTIVE_POWER -> group.getActivePowerLimits().ifPresentOrElse(
                    limits -> limits.setPermanentLimit(value),
                    () -> group.newActivePowerLimits().setPermanentLimit(value).add());
            case CURRENT -> group.getCurrentLimits().ifPresentOrElse(
                    limits -> limits.setPermanentLimit(value),
                    () -> group.newCurrentLimits().setPermanentLimit(value).add());
            default -> throw new IllegalArgumentException("Unexpected LimitType: " + type);
        }
    }

    private static void assertLineZeroImpedanceHasZeroFlow(Line line) {
        assertEquals(0.0, line.getTerminal1().getP());
        assertEquals(0.0, line.getTerminal1().getQ());
    }

    @Test
    void threeBusesZeroImpedanceTwoWindingsTransformerTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceTwoWindingsTransformer", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "s", "b2");
        Bus b3 = createBus(network, "s", "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.99, 1);
        createLine(network, b1, b2, "l12", 0.1);
        TwoWindingsTransformer t23 = createTransformer(network, "s", b2, b3, "t23", 0, 1.1);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(1.99, 1, t23.getTerminal1(), -1.99, -1, t23.getTerminal2());
    }

    @Test
    void fiveBusesZeroImpedanceTwoWindingsTransformerTest() {
        Network network = Network.create("FiveBusesWithZeroImpedanceTwoWindingsTransformer", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "s", "b3");
        Bus b4 = createBus(network, "s", "b4");
        Bus b5 = createBus(network, "s", "b5");
        createGenerator(b1, "g1", 4.5, 1);
        createLoad(b3, "l1", 1.5, 1);
        createLoad(b4, "l2", 1.4, 0.4);
        createLoad(b5, "l3", 1.5, 0.5);
        createLine(network, b1, b2, "l12", 0.01);
        createLine(network, b2, b3, "l23", 0.01);
        TwoWindingsTransformer t34 = createTransformer(network, "s", b3, b4, "t34", 0, 1.1);
        TwoWindingsTransformer t35 = createTransformer(network, "s", b3, b5, "t35", 0, 1.1);
        TwoWindingsTransformer t45 = createTransformer(network, "s", b4, b5, "t45", 0, 1.1);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(1.4, 0.4, t34.getTerminal1(), -1.4, -0.4, t34.getTerminal2());
        checkFlows(1.5, 0.5, t35.getTerminal1(), -1.5, -0.5, t35.getTerminal2());
        checkFlows(0.0, 0.0, t45.getTerminal1(), 0.0, 0.0, t45.getTerminal2());
    }

    @Test
    void fourBusesZeroImpedanceThreeWindingsTransformerTest() {
        Network network = Network.create("FourBusesWithZeroImpedanceThreeWindingsTransformer", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "s", "b2");
        Bus b3 = createBus(network, "s", "b3");
        Bus b4 = createBus(network, "s", "b4");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.9, 1);
        createLoad(b4, "l2", 1.0, 0.5);
        createLine(network, b1, b2, "l12", 0.01);
        ThreeWindingsTransformer t234 = createThreeWindingsTransformer(network, "s", b2, b3, b4, "t234", 0.0, 1.1, 0.0, 1.02, 0.0, 1.01);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(2.9, 1.5, t234.getLeg1().getTerminal(), -1.9, -1, t234.getLeg2().getTerminal(), -1.0, -0.5, t234.getLeg3().getTerminal());
    }

    @Test
    void fourBusesZeroImpedanceLeg23ThreeWindingsTransformerTest() {
        Network network = Network.create("FourBusesWithZeroImpedanceLeg23ThreeWindingsTransformer", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "s", "b2");
        Bus b3 = createBus(network, "s", "b3");
        Bus b4 = createBus(network, "s", "b4");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.9, 1);
        createLoad(b4, "l2", 1.0, 0.5);
        createLine(network, b1, b2, "l12", 0.01);
        ThreeWindingsTransformer t234 = createThreeWindingsTransformer(network, "s", b2, b3, b4, "t234", 0.01, 1.1, 0.0, 1.02, 0.0, 1.01);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(2.9, 1.639, t234.getLeg1().getTerminal(), -1.9, -1, t234.getLeg2().getTerminal(), -1.0, -0.5, t234.getLeg3().getTerminal());
    }

    @Test
    void fourBusesZeroImpedanceLeg3ThreeWindingsTransformerTest() {
        Network network = Network.create("FourBusesWithZeroImpedanceLeg3ThreeWindingsTransformer", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "s", "b2");
        Bus b3 = createBus(network, "s", "b3");
        Bus b4 = createBus(network, "s", "b4");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.9, 1);
        createLoad(b4, "l2", 1.0, 0.5);
        createLine(network, b1, b2, "l12", 0.01);
        ThreeWindingsTransformer t234 = createThreeWindingsTransformer(network, "s", b2, b3, b4, "t234", 0.01, 1.1, 0.02, 1.02, 0.0, 1.01);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(2.9, 1.7732, t234.getLeg1().getTerminal(), -1.9, -1, t234.getLeg2().getTerminal(), -1.0, -0.5, t234.getLeg3().getTerminal());
    }

    @Test
    void threeBusesZeroImpedanceBoundaryLineTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceBoundaryLine", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.9, 1);
        createLine(network, b1, b2, "l12", 0.01);
        createLine(network, b2, b3, "l23", 0.01);
        BoundaryLine dl3 = createBoundaryLine(b3, "d3", 0.0, 1.5, 0.5);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        assertActivePowerEquals(1.5, dl3.getTerminal());
        assertReactivePowerEquals(0.5, dl3.getTerminal());
    }

    @Test
    void nineBusesZeroImpedanceLineTest() {
        Network network = Network.create("NineBusesWithZeroImpedanceLine", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        Bus b4 = createBus(network, "b4");
        Bus b5 = createBus(network, "b5");
        Bus b6 = createBus(network, "b6");
        Bus b7 = createBus(network, "b7");
        Bus b8 = createBus(network, "b8");
        Bus b9 = createBus(network, "b9");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 0.5, 0.1);
        createLoad(b4, "l2", 0.6, 0.2);
        createLoad(b7, "l3", 0.7, 0.3);
        createLoad(b8, "l4", 0.8, 0.4);
        createLoad(b9, "l5", 0.9, 0.5);
        createLine(network, b1, b2, "l12", 0.01);
        createLine(network, b2, b3, "l23", 0.01);
        Line l34 = createLine(network, b3, b4, "l34", 0.0);
        Line l35 = createLine(network, b3, b5, "l35", 0.0);
        Line l45 = createLine(network, b4, b5, "l45", 0.0);
        Line l46 = createLine(network, b4, b6, "l46", 0.0);
        Line l47 = createLine(network, b4, b7, "l47", 0.0);
        Line l67 = createLine(network, b6, b7, "l67", 0.0);
        Line l68 = createLine(network, b6, b8, "l68", 0.0);
        Line l69 = createLine(network, b6, b9, "l69", 0.0);
        Line l89 = createLine(network, b8, b9, "l89", 0.0);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(3.0, 1.4, l34.getTerminal1(), -3.0, -1.4, l34.getTerminal2());
        checkFlows(0.0, 0.0, l35.getTerminal1(), 0.0, 0.0, l35.getTerminal2());
        checkFlows(0.0, 0.0, l45.getTerminal1(), 0.0, 0.0, l45.getTerminal2());

        checkFlows(1.7, 0.9, l46.getTerminal1(), -1.7, -0.9, l46.getTerminal2());
        checkFlows(0.7, 0.3, l47.getTerminal1(), -0.7, -0.3, l47.getTerminal2());
        checkFlows(0.0, 0.0, l67.getTerminal1(), 0.0, 0.0, l67.getTerminal2());

        checkFlows(0.8, 0.4, l68.getTerminal1(), -0.8, -0.4, l68.getTerminal2());
        checkFlows(0.9, 0.5, l69.getTerminal1(), -0.9, -0.5, l69.getTerminal2());
        checkFlows(0.0, 0.0, l89.getTerminal1(), 0.0, 0.0, l89.getTerminal2());
    }

    @Test
    void threeBusesZeroImpedanceLineDcTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceLineDc", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.99, 1);
        createLine(network, b1, b2, "l12", 0.1);
        Line l23 = createLine(network, b2, b3, "l23", 0.0);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        parameters.setDc(true);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(1.99, l23.getTerminal1(), -1.99, l23.getTerminal2());
    }

    @Test
    void threeBusesZeroImpedanceTwoWindingsTransformerDcTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceTwoWindingsTransformerDc", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "s", "b2");
        Bus b3 = createBus(network, "s", "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.99, 1);
        createLine(network, b1, b2, "l12", 0.1);
        TwoWindingsTransformer t23 = createTransformer(network, "s", b2, b3, "t23", 0, 1.1);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        parameters.setDc(true);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(1.99, t23.getTerminal1(), -1.99, t23.getTerminal2());
    }

    @Test
    void fourBusesZeroImpedanceThreeWindingsTransformerDcTest() {
        Network network = Network.create("FourBusesWithZeroImpedanceThreeWindingsTransformerDc", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "s", "b2");
        Bus b3 = createBus(network, "s", "b3");
        Bus b4 = createBus(network, "s", "b4");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.9, 1);
        createLoad(b4, "l2", 1.0, 0.5);
        createLine(network, b1, b2, "l12", 0.01);
        ThreeWindingsTransformer t234 = createThreeWindingsTransformer(network, "s", b2, b3, b4, "t234", 0.0, 1.1, 0.0, 1.02, 0.0, 1.01);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        parameters.setDc(true);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(2.9, t234.getLeg1().getTerminal(), -1.9, t234.getLeg2().getTerminal(), -1.0, t234.getLeg3().getTerminal());
    }

    @Test
    void threeBusesZeroImpedanceBoundaryLineDcTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceBoundaryLineDc", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.9, 1);
        createLine(network, b1, b2, "l12", 0.01);
        createLine(network, b2, b3, "l23", 0.01);
        BoundaryLine dl3 = createBoundaryLine(b3, "d3", 0.0, 1.5, 0.5);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        parameters.setDc(true);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        assertActivePowerEquals(1.5, dl3.getTerminal());
        assertTrue(Double.isNaN(dl3.getTerminal().getQ()));
    }

    @Test
    void threeBusesZeroImpedanceLineWithFixedShuntDcTest() {
        Network network = Network.create("ThreeBusesWithZeroImpedanceLineWithFixedShuntDc", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b3, "l1", 1.9, 1);
        createLoad(b3, "l2", 1.0, 0.5);
        createFixedShuntCompensator(b3, "sh1", 0.2, 0.3);
        Line l12 = createLine(network, b1, b2, "l12", 0.01);
        Line l23 = createLine(network, b2, b3, "l23", 0.0);

        parametersExt.setSlackBusId("b1_vl_0")
            .setSlackBusSelectionMode(SlackBusSelectionMode.NAME)
            .setNewtonRaphsonConvEpsPerEq(0.000001);
        parameters.setDc(true);
        LoadFlowResult result = loadFlowRunner.run(network, parameters);
        assertTrue(result.isFullyConverged());

        checkFlows(-l12.getTerminal2().getP(), -l12.getTerminal2().getQ(), l23.getTerminal1(), l12.getTerminal2().getP(), l12.getTerminal2().getQ(), l23.getTerminal2());
    }

    /**
     *               l14
     *   ---------------------------
     *  |                          |
     *  b1 ----- b2 ===== b3 ----- b4
     *  |   l12   |  l23      l34  |
     *  g1       l2                g4
     * (-> b2)                   (-> b3)
     */
    @Test
    void testUpdateVoltageControlStatus() {
        Network network = Network.create("updateVoltageControlStatus", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        Bus b4 = createBus(network, "b4");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b2, "l2", 2, 1);
        createGenerator(b4, "g4", 1, 1);
        createLine(network, b1, b2, "l12", 0.01);
        createLine(network, b2, b3, "l23", 0.0);
        createLine(network, b3, b4, "l34", 0.01);
        createLine(network, b1, b4, "l14", 0.01);
        network.getGenerator("g1").getVoltageRegulation().setTerminal(network.getLine("l12").getTerminal2(),
                network.getGenerator("g1").getRegulatingTargetV()); // remote control g1 -> b2
        network.getGenerator("g4").getVoltageRegulation().setTerminal(network.getLine("l34").getTerminal1(),
                network.getGenerator("g4").getRegulatingTargetV()); // remote control g4 -> b3
        AcLoadFlowParameters acParameters = OpenLoadFlowParameters.createAcParameters(network,
                new LoadFlowParameters(), new OpenLoadFlowParameters(), commonTestConfig.matrixFactory(), new DTreeGraphConnectivityFactory<>(), true, false);
        try (LfNetworkList lfNetworks = Networks.loadWithReconnectableElements(network, new LfTopoConfig(), acParameters.getNetworkParameters(), ReportNode.NO_OP)) {
            LfNetwork lfNetwork = lfNetworks.getLargest().orElseThrow();
            assertTrue(lfNetwork.getBranchById("l23").isSpanningTreeEdge(LoadFlowModel.AC));
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b1").getVoltageControls().get(0).getMergeStatus());
            assertEquals(VoltageControl.MergeStatus.DEPENDENT, lfNetwork.getBusById("b3").getVoltageControls().get(0).getMergeStatus());
            lfNetwork.getBranchById("l23").setDisabled(true);
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b1").getVoltageControls().get(0).getMergeStatus());
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b3").getVoltageControls().get(0).getMergeStatus());
            lfNetwork.getBranchById("l23").setDisabled(false);
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b1").getVoltageControls().get(0).getMergeStatus());
            assertEquals(VoltageControl.MergeStatus.DEPENDENT, lfNetwork.getBusById("b3").getVoltageControls().get(0).getMergeStatus());
        }
    }

    /**
     *               l14
     *   ---------------------------
     *  |                          |
     *  b1 ----- b2 ===== b3 ----- b4
     *  |   l12   |  l23  |   l34
     *  g1       l2       g3
     * (-> b2)           (-> b4)
     */
    @Test
    void testUpdateVoltageControlStatus2() {
        Network network = Network.create("updateVoltageControlStatus2", "code");
        Bus b1 = createBus(network, "b1");
        Bus b2 = createBus(network, "b2");
        Bus b3 = createBus(network, "b3");
        Bus b4 = createBus(network, "b4");
        createGenerator(b1, "g1", 2, 1);
        createLoad(b2, "l2", 2, 1);
        createGenerator(b3, "g3", 1, 1);
        createLine(network, b1, b2, "l12", 0.01);
        createLine(network, b2, b3, "l23", 0.0);
        createLine(network, b3, b4, "l34", 0.01);
        createLine(network, b1, b4, "l14", 0.01);
        network.getGenerator("g1").getVoltageRegulation().setTerminal(network.getLine("l12").getTerminal2(),
                network.getGenerator("g1").getRegulatingTargetV()); // remote control g1 -> b2
        network.getGenerator("g3").getVoltageRegulation().setTerminal(network.getLine("l34").getTerminal2(),
                network.getGenerator("g3").getRegulatingTargetV()); // remote control g4 -> b3
        AcLoadFlowParameters acParameters = OpenLoadFlowParameters.createAcParameters(network,
                new LoadFlowParameters(), new OpenLoadFlowParameters(), commonTestConfig.matrixFactory(), new DTreeGraphConnectivityFactory<>(), true, false);
        try (LfNetworkList lfNetworks = Networks.loadWithReconnectableElements(network, new LfTopoConfig(), acParameters.getNetworkParameters(), ReportNode.NO_OP)) {
            LfNetwork lfNetwork = lfNetworks.getLargest().orElseThrow();
            assertTrue(lfNetwork.getBranchById("l23").isSpanningTreeEdge(LoadFlowModel.AC));
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b1").getVoltageControls().get(0).getMergeStatus());
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b3").getVoltageControls().get(0).getMergeStatus());
            lfNetwork.getBranchById("l23").setDisabled(true);
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b1").getVoltageControls().get(0).getMergeStatus());
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b3").getVoltageControls().get(0).getMergeStatus());
            lfNetwork.getBranchById("l23").setDisabled(false);
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b1").getVoltageControls().get(0).getMergeStatus());
            assertEquals(VoltageControl.MergeStatus.MAIN, lfNetwork.getBusById("b3").getVoltageControls().get(0).getMergeStatus());
        }
    }

    private static void checkFlows(double p1, double q1, Terminal t1, double p2, double q2, Terminal t2) {
        assertActivePowerEquals(p1, t1);
        assertReactivePowerEquals(q1, t1);
        assertActivePowerEquals(p2, t2);
        assertReactivePowerEquals(q2, t2);
    }

    private static void checkFlows(double p1, Terminal t1, double p2, Terminal t2) {
        assertActivePowerEquals(p1, t1);
        assertTrue(Double.isNaN(t1.getQ()));
        assertActivePowerEquals(p2, t2);
        assertTrue(Double.isNaN(t2.getQ()));
    }

    private static void checkFlows(double p1, double q1, Terminal t1, double p2, double q2, Terminal t2, double p3, double q3, Terminal t3) {
        assertActivePowerEquals(p1, t1);
        assertReactivePowerEquals(q1, t1);
        assertActivePowerEquals(p2, t2);
        assertReactivePowerEquals(q2, t2);
        assertActivePowerEquals(p3, t3);
        assertReactivePowerEquals(q3, t3);
    }

    private static void checkFlows(double p1, Terminal t1, double p2, Terminal t2, double p3, Terminal t3) {
        assertActivePowerEquals(p1, t1);
        assertTrue(Double.isNaN(t1.getQ()));
        assertActivePowerEquals(p2, t2);
        assertTrue(Double.isNaN(t2.getQ()));
        assertActivePowerEquals(p3, t3);
        assertTrue(Double.isNaN(t3.getQ()));
    }
}
