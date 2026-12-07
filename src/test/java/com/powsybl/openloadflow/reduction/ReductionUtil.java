/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.reduction;

import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.regulation.RegulationMode;

import java.util.Set;

/**
 * @author Romain Courtier {@literal <romain.courtier at rte-france.com>}
 */
final class ReductionUtil {

    private ReductionUtil() {
    }

    public static Set<String> getIEEE118InternalVlIds() {
        return Set.of(
            "VL39", "VL40", "VL41", "VL42", "VL44", "VL45", "VL46", "VL47", "VL48", "VL49",
            "VL50", "VL51", "VL52", "VL53", "VL54", "VL55", "VL56", "VL57", "VL58", "VL59", "VL60", "VL61", "VL62",
            "VL63", "VL64", "VL66", "VL67", "VL68", "VL69", "VL70", "VL71", "VL72", "VL73", "VL74", "VL75",
            "VL76", "VL77", "VL78", "VL79", "VL80", "VL81", "VL82", "VL83", "VL84", "VL85", "VL86", "VL87", "VL88",
            "VL89", "VL90", "VL91", "VL92", "VL93", "VL94", "VL95", "VL96", "VL97", "VL98", "VL99", "VL100", "VL101",
            "VL102", "VL103", "VL104", "VL105", "VL106", "VL107", "VL108", "VL109", "VL110", "VL111", "VL112", "VL116",
            "VL118"
        );
    }

    public static Set<String> getIEEE118BoundaryBuses() {
        return Set.of("VL24_0", "VL37_0", "VL43_0", "VL65_0");
    }

    public static Set<String> getIEEE300InternalVlIds() {
        return Set.of(
            "VL1", "VL2", "VL3", "VL4", "VL5", "VL6", "VL7", "VL8", "VL9", "VL10", "VL11", "VL12", "VL13", "VL14",
            "VL15", "VL16", "VL17", "VL19", "VL20", "VL21", "VL22", "VL23", "VL24", "VL25", "VL26", "VL27", "VL33",
            "VL34", "VL35", "VL36", "VL37", "VL38", "VL39", "VL40", "VL41", "VL42", "VL43", "VL44", "VL45", "VL46",
            "VL47", "VL48", "VL49", "VL51", "VL52", "VL53", "VL54", "VL55", "VL57", "VL58", "VL59", "VL60", "VL61",
            "VL62", "VL63", "VL64", "VL69", "VL70", "VL71", "VL72", "VL73", "VL74", "VL76", "VL77", "VL78", "VL79",
            "VL80", "VL81", "VL84", "VL85", "VL86", "VL87", "VL88", "VL89", "VL90", "VL91", "VL92", "VL94", "VL97",
            "VL98", "VL99", "VL100", "VL102", "VL103", "VL104", "VL105", "VL107", "VL108", "VL109", "VL110", "VL112",
            "VL113", "VL114", "VL319", "VL320", "VL322", "VL323", "VL324", "VL526", "VL528", "VL531", "VL552", "VL562",
            "VL609", "VL7001", "VL7011", "VL7017", "VL7023", "VL7039", "VL7044", "VL7049", "VL7055", "VL7057", "VL7061",
            "VL7071", "VL9002", "VL9003", "VL9004", "VL9005", "VL9006", "VL9007", "VL9021", "VL9022", "VL9023", "VL9024",
            "VL9025", "VL9031", "VL9036", "VL9041", "VL9043", "VL9044", "VL9051", "VL9071", "VL9121", "VL9533"
            );
    }

    public static Set<String> getIEEE300BoundaryBuses() {
        return Set.of("VL130_1", "VL130_2", "VL143_1", "VL194_0", "VL195_0", "VL201_0", "VL207_0", "VL211_0");
    }

    public static Network create4BusNetwork() {
        Network network = NetworkFactory.findDefault().createNetwork("network", "test");

        createSubstation(network, 1);
        createSubstation(network, 2);
        createSubstation(network, 3);
        createSubstation(network, 4);

        createGenerator(network);
        createLoad(network, 4);

        createLine(network, 1, 2, 0.012, -0.12);
        createLine(network, 1, 3, 0.013, -0.13);
        createLine(network, 2, 3, 0.023, -0.23);
        createLine(network, 2, 4, 0.024, -0.24);
        createLine(network, 3, 4, 0.034, -0.34);

        return network;
    }

    private static void createSubstation(Network network, int num) {
        Substation substation = network.newSubstation()
            .setId("ST" + num)
            .add();
        VoltageLevel voltageLevel = substation.newVoltageLevel()
            .setId("VL" + num)
            .setNominalV(100.0)
            .setTopologyKind(TopologyKind.BUS_BREAKER)
            .add();
        voltageLevel.getBusBreakerView().newBus()
            .setId("BUS" + num)
            .add();
    }

    private static void createGenerator(Network network) {
        network.getVoltageLevel("VL1")
            .newGenerator()
            .setId("GEN1")
            .setBus("BUS1")
            .setTargetP(100.0)
            .setLocalTargetQ(10.0)
            .setMinP(0.0)
            .setMaxP(200.0)
            .setLocalTargetV(network.getVoltageLevel("VL1").getNominalV())
            .newVoltageRegulation()
            .withMode(RegulationMode.VOLTAGE)
            .add()
            .add();
    }

    private static void createLoad(Network network, int num) {
        network.getVoltageLevel("VL" + num).newLoad()
            .setId("LOAD" + num)
            .setBus("BUS" + num)
            .setP0(100.0)
            .setQ0(10.0)
            .add();
    }

    private static void createLine(Network network, int from, int to, double g, double b) {
        double ySquare = g * g + b * b;
        network.newLine()
            .setId("L-" + from + to)
            .setR(g / ySquare)
            .setX(-b / ySquare)
            .setG1(1E-5 * g)
            .setB1(1E-5 * b)
            .setG2(2E-5 * g)
            .setB2(2E-5 * b)
            .setVoltageLevel1("VL" + from)
            .setVoltageLevel2("VL" + to)
            .setBus1("BUS" + from)
            .setBus2("BUS" + to)
            .add();
    }

    public static Network create3wTransformerNetwork() {
        Network network = NetworkFactory.findDefault().createNetwork("network", "test");

        createSubstation(network, 1);
        createSubstation(network, 2);
        createSubstation(network, 3);

        VoltageLevel vl21 = network.getSubstation("ST2")
            .newVoltageLevel()
            .setId("VL21")
            .setNominalV(100.0)
            .setTopologyKind(TopologyKind.BUS_BREAKER)
            .add();
        vl21.getBusBreakerView().newBus()
            .setId("BUS21")
            .add();

        VoltageLevel vl23 = network.getSubstation("ST2")
            .newVoltageLevel()
            .setId("VL23")
            .setNominalV(100.0)
            .setTopologyKind(TopologyKind.BUS_BREAKER)
            .add();
        vl23.getBusBreakerView().newBus()
            .setId("BUS23")
            .add();

        network.getSubstation("ST2")
            .newThreeWindingsTransformer()
            .setId("T")
            .newLeg1()
                .setVoltageLevel("VL23")
                .setBus("BUS23")
                .setRatedU(100.0)
                .setR(0.1)
                .setX(1.0)
                .add()
            .newLeg2()
                .setVoltageLevel("VL2")
                .setBus("BUS2")
                .setRatedU(100.0)
                .setR(0.1)
                .setX(1.0)
                .add()
            .newLeg3()
                .setVoltageLevel("VL21")
                .setBus("BUS21")
                .setRatedU(100.0)
                .setR(0.1)
                .setX(1.0)
                .add()
            .add();

        createLine(network, 1, 21, 0.012, -0.12);
        createLine(network, 23, 3, 0.023, -0.23);

        createGenerator(network);
        createLoad(network, 3);

        return network;
    }

}
