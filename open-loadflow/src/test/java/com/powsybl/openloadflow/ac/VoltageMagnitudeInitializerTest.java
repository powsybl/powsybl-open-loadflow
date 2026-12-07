/**
 * Copyright (c) 2021, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac;

import com.powsybl.commons.datasource.ResourceDataSource;
import com.powsybl.commons.datasource.ResourceSet;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.ieeecdf.converter.IeeeCdfNetworkFactory;
import com.powsybl.iidm.network.Importers;
import com.powsybl.iidm.network.Line;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.regulation.RegulationMode;
import com.powsybl.iidm.network.test.EurostagTutorialExample1Factory;
import com.powsybl.na.network.*;
import com.powsybl.na.network.impl.LfNetworkLoaderImpl;
import com.powsybl.na.network.util.VoltageInitializer;
import com.powsybl.na.test.CommonTestConfig;
import com.powsybl.na.test.ServiceParameterResolver;
import com.powsybl.na.test.networks.EurostagFactory;
import com.powsybl.na.test.networks.LinesWithDifferentNominalVoltagesNetworkFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
@ExtendWith(ServiceParameterResolver.class)
public class VoltageMagnitudeInitializerTest {

    private final CommonTestConfig commonTestConfig;

    VoltageMagnitudeInitializerTest(CommonTestConfig commonTestConfig) {
        this.commonTestConfig = commonTestConfig;
    }

    private LfNetworkParameters networkParameters;

    @BeforeEach
    void setUp() {
        networkParameters = new LfNetworkParameters()
                .setSlackBusSelector(new FirstSlackBusSelector());
    }

    public static void assertBusVoltage(LfNetwork network, VoltageInitializer initializer, String busId, double vRef, double angleRef) {
        LfBus bus = network.getBusById(busId);
        double v = initializer.getMagnitude(bus);
        double angle = initializer.getAngle(bus);
        assertNotNull(bus);
        assertEquals(vRef, v, 1E-6d);
        assertEquals(angleRef, angle, 1E-2d);
    }

    @Test
    void testEsgTuto1() {
        Network network = EurostagFactory.fix(EurostagTutorialExample1Factory.create());
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "VLGEN_0", 1.020833, 0);
        assertBusVoltage(lfNetwork, initializer, "VLHV1_0", 1.074561, 0);
        assertBusVoltage(lfNetwork, initializer, "VLHV2_0", 1.074561, 0);
        assertBusVoltage(lfNetwork, initializer, "VLLOAD_0", 1.075994, 0);
    }

    @ParameterizedTest
    @EnumSource(LinePerUnitMode.class)
    void testIeee14(LinePerUnitMode linePerUnitMode) {
        // lines between voltage levels of different nominal voltages: the result must not depend on the line per-unit mode
        Network network = IeeeCdfNetworkFactory.create14();
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters.setLinePerUnitMode(linePerUnitMode)).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "VL1_0", 1.06, 0);
        assertBusVoltage(lfNetwork, initializer, "VL2_0", 1.045, 0);
        assertBusVoltage(lfNetwork, initializer, "VL3_0", 1.01, 0);
        assertBusVoltage(lfNetwork, initializer, "VL4_0", 1.034916, 0);
        assertBusVoltage(lfNetwork, initializer, "VL5_0", 1.035179, 0);
        assertBusVoltage(lfNetwork, initializer, "VL6_0", 1.07, 0);
        assertBusVoltage(lfNetwork, initializer, "VL7_0", 1.073841, 0);
        assertBusVoltage(lfNetwork, initializer, "VL8_0", 1.09, 0);
        assertBusVoltage(lfNetwork, initializer, "VL9_0", 1.072164, 0);
        assertBusVoltage(lfNetwork, initializer, "VL10_0", 1.071780, 0);
        assertBusVoltage(lfNetwork, initializer, "VL11_0", 1.070905, 0);
        assertBusVoltage(lfNetwork, initializer, "VL12_0", 1.070171, 0);
        assertBusVoltage(lfNetwork, initializer, "VL13_0", 1.070305, 0);
        assertBusVoltage(lfNetwork, initializer, "VL14_0", 1.071351, 0);
    }

    @Test
    void testZeroImpedanceBranch() {
        Network network = IeeeCdfNetworkFactory.create14();
        network.getLine("L9-14-1").setX(0);
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "VL1_0", 1.06, 0);
        assertBusVoltage(lfNetwork, initializer, "VL2_0", 1.045, 0);
        assertBusVoltage(lfNetwork, initializer, "VL3_0", 1.01, 0);
        assertBusVoltage(lfNetwork, initializer, "VL4_0", 1.034890, 0);
        assertBusVoltage(lfNetwork, initializer, "VL5_0", 1.035163, 0);
        assertBusVoltage(lfNetwork, initializer, "VL6_0", 1.07, 0);
        assertBusVoltage(lfNetwork, initializer, "VL7_0", 1.073754, 0);
        assertBusVoltage(lfNetwork, initializer, "VL8_0", 1.09, 0);
        assertBusVoltage(lfNetwork, initializer, "VL9_0", 1.071991, 0); // equals VL14_0
        assertBusVoltage(lfNetwork, initializer, "VL10_0", 1.071637, 0);
        assertBusVoltage(lfNetwork, initializer, "VL11_0", 1.070833, 0);
        assertBusVoltage(lfNetwork, initializer, "VL12_0", 1.070252, 0);
        assertBusVoltage(lfNetwork, initializer, "VL13_0", 1.070449, 0);
        assertBusVoltage(lfNetwork, initializer, "VL14_0", 1.071991, 0); // equals VL9_0
    }

    @Test
    void testZeroImpedanceBranchConnectedToPvBus() {
        Network network = IeeeCdfNetworkFactory.create14();
        network.getLine("L6-11-1").setX(0);
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "VL1_0", 1.06, 0);
        assertBusVoltage(lfNetwork, initializer, "VL2_0", 1.045, 0);
        assertBusVoltage(lfNetwork, initializer, "VL3_0", 1.01, 0);
        assertBusVoltage(lfNetwork, initializer, "VL4_0", 1.034871, 0);
        assertBusVoltage(lfNetwork, initializer, "VL5_0", 1.035151, 0);
        assertBusVoltage(lfNetwork, initializer, "VL6_0", 1.07, 0); // equals target
        assertBusVoltage(lfNetwork, initializer, "VL7_0", 1.073693, 0);
        assertBusVoltage(lfNetwork, initializer, "VL8_0", 1.09, 0);
        assertBusVoltage(lfNetwork, initializer, "VL9_0", 1.071869, 0);
        assertBusVoltage(lfNetwork, initializer, "VL10_0", 1.071298, 0);
        assertBusVoltage(lfNetwork, initializer, "VL11_0", 1.07, 0); // equals VL6_0
        assertBusVoltage(lfNetwork, initializer, "VL12_0", 1.070148, 0);
        assertBusVoltage(lfNetwork, initializer, "VL13_0", 1.070263, 0);
        assertBusVoltage(lfNetwork, initializer, "VL14_0", 1.071167, 0);
    }

    @Test
    void testParallelBranch() {
        Network network = IeeeCdfNetworkFactory.create14();
        Line l9101 = network.getLine("L9-10-1");
        double newX = l9101.getX() * 2; // so that result is the same as initial case when doubling line
        l9101.setX(newX);
        network.newLine()
                .setId("L9-10-2")
                .setConnectableBus1("B9")
                .setBus1("B9")
                .setConnectableBus2("B10")
                .setBus2("B10")
                .setR(0)
                .setX(newX)
                .add();
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "VL1_0", 1.06, 0);
        assertBusVoltage(lfNetwork, initializer, "VL2_0", 1.045, 0);
        assertBusVoltage(lfNetwork, initializer, "VL3_0", 1.01, 0);
        assertBusVoltage(lfNetwork, initializer, "VL4_0", 1.034916, 0);
        assertBusVoltage(lfNetwork, initializer, "VL5_0", 1.035179, 0);
        assertBusVoltage(lfNetwork, initializer, "VL6_0", 1.07, 0);
        assertBusVoltage(lfNetwork, initializer, "VL7_0", 1.073841, 0);
        assertBusVoltage(lfNetwork, initializer, "VL8_0", 1.09, 0);
        assertBusVoltage(lfNetwork, initializer, "VL9_0", 1.072164, 0);
        assertBusVoltage(lfNetwork, initializer, "VL10_0", 1.071780, 0);
        assertBusVoltage(lfNetwork, initializer, "VL11_0", 1.070905, 0);
        assertBusVoltage(lfNetwork, initializer, "VL12_0", 1.070171, 0);
        assertBusVoltage(lfNetwork, initializer, "VL13_0", 1.070305, 0);
        assertBusVoltage(lfNetwork, initializer, "VL14_0", 1.071351, 0);
    }

    @Test
    void testZeroImpedanceLoop() {
        Network network = Importers.importData("XIIDM", new ResourceDataSource("init_v_zero_imp_loop", new ResourceSet("/", "init_v_zero_imp_loop.xiidm")), null);
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "B_0", 0.982309, 0);
        assertBusVoltage(lfNetwork, initializer, "D_0", 0.982309, 0);
        assertBusVoltage(lfNetwork, initializer, "F_0", 0.982306, 0);
        assertBusVoltage(lfNetwork, initializer, "H_0", 0.975, 0);
        assertBusVoltage(lfNetwork, initializer, "K_0", 0.953682, 0);
        assertBusVoltage(lfNetwork, initializer, "N_0", 0.978241, 0);
        assertBusVoltage(lfNetwork, initializer, "P_0", 0.982309, 0);
        assertBusVoltage(lfNetwork, initializer, "R_0", 0.982309, 0);
    }

    @Test
    void testWithTransformerVoltageControl() {
        Network network = IeeeCdfNetworkFactory.create14();
        var twt49 = network.getTwoWindingsTransformer("T4-9-1");
        twt49.newRatioTapChanger()
                .beginStep()
                    .setRho(1)
                .endStep()
                .setTapPosition(0)
                .setLoadTapChangingCapabilities(true)
                .newVoltageRegulation()
                    .withMode(RegulationMode.VOLTAGE)
                    .withTerminal(twt49.getTerminal2())
                    .withTargetValue(1.1 * twt49.getTerminal2().getVoltageLevel().getNominalV())
                    .withTargetDeadband(0)
                    .add()
                .add();
        networkParameters.setTransformerVoltageControl(true);
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(true, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "VL1_0", 1.06, 0);
        assertBusVoltage(lfNetwork, initializer, "VL2_0", 1.045, 0);
        assertBusVoltage(lfNetwork, initializer, "VL3_0", 1.01, 0);
        assertBusVoltage(lfNetwork, initializer, "VL4_0", 1.039201, 0);
        assertBusVoltage(lfNetwork, initializer, "VL5_0", 1.037840, 0);
        assertBusVoltage(lfNetwork, initializer, "VL6_0", 1.07, 0);
        assertBusVoltage(lfNetwork, initializer, "VL7_0", 1.087803, 0);
        assertBusVoltage(lfNetwork, initializer, "VL8_0", 1.09, 0);
        assertBusVoltage(lfNetwork, initializer, "VL9_0", 1.1, 0); // this is tha transformer voltage control target!
        assertBusVoltage(lfNetwork, initializer, "VL10_0", 1.094668, 0);
        assertBusVoltage(lfNetwork, initializer, "VL11_0", 1.082549, 0);
        assertBusVoltage(lfNetwork, initializer, "VL12_0", 1.07237, 0);
        assertBusVoltage(lfNetwork, initializer, "VL13_0", 1.074222, 0);
        assertBusVoltage(lfNetwork, initializer, "VL14_0", 1.088729, 0);
    }

    @ParameterizedTest
    @EnumSource(LinePerUnitMode.class)
    void testIeee30(LinePerUnitMode linePerUnitMode) {
        // lines between voltage levels of different nominal voltages: the result must not depend on the line per-unit mode
        Network network = IeeeCdfNetworkFactory.create30();
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters.setLinePerUnitMode(linePerUnitMode)).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "VL1_0", 1.060000, 0);
        assertBusVoltage(lfNetwork, initializer, "VL2_0", 1.045000, 0);
        assertBusVoltage(lfNetwork, initializer, "VL3_0", 1.034472, 0);
        assertBusVoltage(lfNetwork, initializer, "VL4_0", 1.028616, 0);
        assertBusVoltage(lfNetwork, initializer, "VL5_0", 1.010000, 0);
        assertBusVoltage(lfNetwork, initializer, "VL6_0", 1.022407, 0);
        assertBusVoltage(lfNetwork, initializer, "VL7_0", 1.017269, 0);
        assertBusVoltage(lfNetwork, initializer, "VL8_0", 1.010000, 0);
        assertBusVoltage(lfNetwork, initializer, "VL9_0", 1.065217, 0);
        assertBusVoltage(lfNetwork, initializer, "VL10_0", 1.067054, 0);
        assertBusVoltage(lfNetwork, initializer, "VL11_0", 1.082000, 0);
        assertBusVoltage(lfNetwork, initializer, "VL12_0", 1.078351, 0);
        assertBusVoltage(lfNetwork, initializer, "VL13_0", 1.071000, 0);
        assertBusVoltage(lfNetwork, initializer, "VL14_0", 1.076653, 0);
        assertBusVoltage(lfNetwork, initializer, "VL15_0", 1.075327, 0);
        assertBusVoltage(lfNetwork, initializer, "VL16_0", 1.073630, 0);
        assertBusVoltage(lfNetwork, initializer, "VL17_0", 1.069062, 0);
        assertBusVoltage(lfNetwork, initializer, "VL18_0", 1.072433, 0);
        assertBusVoltage(lfNetwork, initializer, "VL19_0", 1.070722, 0);
        assertBusVoltage(lfNetwork, initializer, "VL20_0", 1.069822, 0);
        assertBusVoltage(lfNetwork, initializer, "VL21_0", 1.067138, 0);
        assertBusVoltage(lfNetwork, initializer, "VL22_0", 1.067165, 0);
        assertBusVoltage(lfNetwork, initializer, "VL23_0", 1.071976, 0);
        assertBusVoltage(lfNetwork, initializer, "VL24_0", 1.067498, 0);
        assertBusVoltage(lfNetwork, initializer, "VL25_0", 1.062650, 0);
        assertBusVoltage(lfNetwork, initializer, "VL26_0", 1.062650, 0);
        assertBusVoltage(lfNetwork, initializer, "VL27_0", 1.059576, 0);
        assertBusVoltage(lfNetwork, initializer, "VL28_0", 1.020205, 0);
        assertBusVoltage(lfNetwork, initializer, "VL29_0", 1.059576, 0);
        assertBusVoltage(lfNetwork, initializer, "VL30_0", 1.059576, 0);
    }

    @ParameterizedTest
    @EnumSource(LinePerUnitMode.class)
    void testLinesWithDifferentNominalVoltages(LinePerUnitMode linePerUnitMode) {
        // physical lines between voltage levels whose nominal voltages differ, with small symmetrical shunts:
        // the voltage in kV is (almost) the same at both ends, whatever the line per-unit mode and the line orientation
        Network network = LinesWithDifferentNominalVoltagesNetworkFactory.create();
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters.setLinePerUnitMode(linePerUnitMode)).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "b225g_vl_0", 1, 0);
        assertBusVoltage(lfNetwork, initializer, "b225l_vl_0", 1, 0);
        assertBusVoltage(lfNetwork, initializer, "b220A_vl_0", 225.0 / 220, 0);
        assertBusVoltage(lfNetwork, initializer, "b230A_vl_0", 225.0 / 230, 0);
        assertBusVoltage(lfNetwork, initializer, "b220B_vl_0", 225.0 / 220, 0);
        assertBusVoltage(lfNetwork, initializer, "b230B_vl_0", 225.0 / 230, 0);
    }

    /**
     * Same voltage transformation modelled by a transformer ratio or by the impedance and shunts of a line:
     * the no-load voltage at the 63 kV end is 1 p.u., whatever the transformation model and the line per-unit mode.
     */
    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
             equivalentLine, linePerUnitMode
             # transformer: the voltage transformation is its ratio, the line per-unit mode does not apply
             false,          RATIO
             false,          IMPEDANCE
             # line, ratio mode: the per-unit ratio of the line is 225 / 63, compensated by its shunts
             # (a ratio ignoring the shunts would give 225 / 63 = 3.57 p.u. at the 63 kV end)
             true,           RATIO
             # line, impedance mode: the per-unit ratio of the line is 1, the transformation is carried by its impedance and shunts
             true,           IMPEDANCE
             """
    )
    void testVoltageTransformation(boolean equivalentLine, LinePerUnitMode linePerUnitMode) {
        Network network = LinesWithDifferentNominalVoltagesNetworkFactory.createWithVoltageTransformation(equivalentLine);
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), networkParameters.setLinePerUnitMode(linePerUnitMode)).get(0);
        VoltageMagnitudeInitializer initializer = new VoltageMagnitudeInitializer(false, commonTestConfig.matrixFactory(), LfNetworkParameters.LOW_IMPEDANCE_THRESHOLD_DEFAULT_VALUE);
        initializer.prepare(lfNetwork, ReportNode.NO_OP);
        assertBusVoltage(lfNetwork, initializer, "b225_vl_0", 1, 0);
        assertBusVoltage(lfNetwork, initializer, "b63_vl_0", 1, 0);
    }
}
