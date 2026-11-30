/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac.equations;

import com.powsybl.iidm.network.Generator;
import com.powsybl.iidm.network.Line;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.TwoSides;
import com.powsybl.iidm.network.regulation.RegulationMode;
import com.powsybl.openloadflow.equations.Equation;
import com.powsybl.openloadflow.equations.EquationSystem;
import com.powsybl.openloadflow.network.FirstSlackBusSelector;
import com.powsybl.openloadflow.network.GeneratorReactivePowerControl;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfElement;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.LfNetworkParameters;
import com.powsybl.openloadflow.network.VoltageControl;
import com.powsybl.openloadflow.network.impl.LfNetworkLoaderImpl;
import com.powsybl.openloadflow.test.networks.FourBusNetworkFactory;
import com.powsybl.openloadflow.test.networks.VoltageControlNetworkFactory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Check that, for a control shared by several controller elements (generator buses, transformers or shunts),
 * the state (controlling voltage or not) of a controller element only has an impact on its own equations and that
 * equations are always switched by pair:
 * <ul>
 *     <li>at controller element: distribution equation (controlling voltage) or the equation that holds its own
 *     variable (not controlling voltage)</li>
 *     <li>at controlled bus: voltage target equation (at least one controller element controlling voltage) or
 *     distribution zero equation (none of them)</li>
 * </ul>
 *
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
class SharedControlEquationsTest {

    private EquationSystem<AcVariableType, AcEquationType> equationSystem;

    private LfBus b1;
    private LfBus b2;
    private LfBus b3;
    private LfBus b4;

    private void setUpGenerators() {
        // g1, g2 and g3, respectively connected to b1, b2 and b3, are controlling voltage of b4
        Network network = VoltageControlNetworkFactory.createWithGeneratorRemoteControl();
        LfNetworkParameters parameters = new LfNetworkParameters()
                .setSlackBusSelector(new FirstSlackBusSelector())
                .setGeneratorVoltageRemoteControl(true);
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), parameters).get(0);
        equationSystem = new AcEquationSystemCreator(lfNetwork).create();
        b1 = lfNetwork.getBusById("vl1_0");
        b2 = lfNetwork.getBusById("vl2_0");
        b3 = lfNetwork.getBusById("vl3_0");
        b4 = lfNetwork.getBusById("vl4_0");
    }

    private boolean isActive(LfBus bus, AcEquationType type) {
        return equationSystem.getEquation(bus.getNum(), type).map(Equation::isActive).orElseThrow();
    }

    private void assertControllerBusEquations(LfBus controllerBus, boolean voltageControlEnabled) {
        assertEquals(voltageControlEnabled, isActive(controllerBus, AcEquationType.DISTR_Q), controllerBus.getId());
        assertEquals(!voltageControlEnabled, isActive(controllerBus, AcEquationType.BUS_TARGET_Q), controllerBus.getId());
    }

    private void assertControlledBusEquations(boolean voltageControlled) {
        assertEquals(voltageControlled, isActive(b4, AcEquationType.BUS_TARGET_V));
        assertEquals(!voltageControlled, isActive(b4, AcEquationType.DISTR_Q_ZERO));
        // the reactive power balance of the controlled bus is always active
        assertTrue(isActive(b4, AcEquationType.BUS_TARGET_Q));
    }

    private int getColumnCount() {
        return equationSystem.getIndex().getColumnCount();
    }

    @Test
    void testGenerators() {
        setUpGenerators();
        // all the controller buses have the same equations: there is no specific role for the first one
        assertControllerBusEquations(b1, true);
        assertControllerBusEquations(b2, true);
        assertControllerBusEquations(b3, true);
        assertControlledBusEquations(true);
        int columnCount = getColumnCount();
        assertEquals(columnCount, equationSystem.getIndex().getRowCount());

        // first controller bus is switched to PQ: equations of the other controller buses are not impacted
        b1.setGeneratorVoltageControlEnabledAndRecomputeTargetQ(false);
        assertControllerBusEquations(b1, false);
        assertControllerBusEquations(b2, true);
        assertControllerBusEquations(b3, true);
        assertControlledBusEquations(true);
        assertEquals(columnCount, getColumnCount());

        b3.setGeneratorVoltageControlEnabledAndRecomputeTargetQ(false);
        assertControllerBusEquations(b1, false);
        assertControllerBusEquations(b2, true);
        assertControllerBusEquations(b3, false);
        assertControlledBusEquations(true);
        assertEquals(columnCount, getColumnCount());

        // all the controller buses are PQ: voltage target equation is replaced by the zero total reactive power one
        b2.setGeneratorVoltageControlEnabledAndRecomputeTargetQ(false);
        assertControllerBusEquations(b1, false);
        assertControllerBusEquations(b2, false);
        assertControllerBusEquations(b3, false);
        assertControlledBusEquations(false);
        assertEquals(columnCount, getColumnCount());
        assertEquals(columnCount, equationSystem.getIndex().getRowCount());

        // and back to PV
        b1.setGeneratorVoltageControlEnabledAndRecomputeTargetQ(true);
        assertControllerBusEquations(b1, true);
        assertControllerBusEquations(b2, false);
        assertControllerBusEquations(b3, false);
        assertControlledBusEquations(true);
        assertEquals(columnCount, getColumnCount());
    }

    private boolean isActive(LfElement element, AcEquationType type) {
        return equationSystem.getEquation(element.getNum(), type).map(Equation::isActive).orElseThrow();
    }

    /**
     * Switch controller elements one by one and check equations after each switch.
     */
    private <T extends LfElement> void testSharedValue(VoltageControl<T> voltageControl, AcEquationType distrEqType,
                                                       AcEquationType ctrlEqType, AcEquationType distrZeroEqType) {
        LfBus controlledBus = voltageControl.getControlledBus();
        List<T> controllerElements = voltageControl.getMergedControllerElements();
        assertTrue(controllerElements.size() > 1);

        controllerElements.forEach(controllerElement -> controllerElement.setVoltageControlEnabled(true));
        int columnCount = getColumnCount();
        assertEquals(columnCount, equationSystem.getIndex().getRowCount());

        Runnable check = () -> {
            for (T controllerElement : controllerElements) {
                // there is no specific role for the first controller element
                boolean enabled = voltageControl.isControllerEnabled(controllerElement);
                assertEquals(enabled, isActive(controllerElement, distrEqType), controllerElement.getId());
                assertEquals(!enabled, isActive(controllerElement, ctrlEqType), controllerElement.getId());
            }
            boolean voltageControlled = controllerElements.stream().anyMatch(voltageControl::isControllerEnabled);
            assertEquals(voltageControlled, isActive(controlledBus, AcEquationType.BUS_TARGET_V));
            assertEquals(!voltageControlled, isActive(controlledBus, distrZeroEqType));
            assertEquals(columnCount, getColumnCount());
            assertEquals(columnCount, equationSystem.getIndex().getRowCount());
        };

        check.run();
        for (T controllerElement : controllerElements) {
            controllerElement.setVoltageControlEnabled(false);
            check.run();
        }
        for (T controllerElement : controllerElements) {
            controllerElement.setVoltageControlEnabled(true);
            check.run();
        }
    }

    private LfNetwork load(Network network) {
        LfNetworkParameters parameters = new LfNetworkParameters()
                .setSlackBusSelector(new FirstSlackBusSelector())
                .setTransformerVoltageControl(true)
                .setShuntVoltageControl(true);
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), parameters).get(0);
        equationSystem = new AcEquationSystemCreator(lfNetwork).create();
        return lfNetwork;
    }

    @Test
    void testTransformers() {
        LfNetwork lfNetwork = load(VoltageControlNetworkFactory.createWithTransformerSharedRemoteControl());
        var voltageControl = lfNetwork.getBuses().stream()
                .flatMap(bus -> bus.getTransformerVoltageControl().stream())
                .findFirst().orElseThrow();
        testSharedValue(voltageControl, AcEquationType.DISTR_RHO, AcEquationType.BRANCH_TARGET_RHO1, AcEquationType.DISTR_RHO_ZERO);
    }

    @Test
    void testShunts() {
        LfNetwork lfNetwork = load(VoltageControlNetworkFactory.createWithShuntSharedRemoteControl());
        var voltageControl = lfNetwork.getBuses().stream()
                .flatMap(bus -> bus.getShuntVoltageControl().stream())
                .findFirst().orElseThrow();
        testSharedValue(voltageControl, AcEquationType.DISTR_SHUNT_B, AcEquationType.SHUNT_TARGET_B, AcEquationType.DISTR_SHUNT_B_ZERO);
    }

    @Test
    void testGeneratorReactivePowerControl() {
        // g1 and g4 are both controlling reactive power of line l34
        Network network = FourBusNetworkFactory.createBaseNetwork();
        Line l34 = network.getLine("l34");
        for (String generatorId : List.of("g1", "g4")) {
            Generator g = network.getGenerator(generatorId);
            g.setLocalTargetQ(0).getVoltageRegulation().setRegulating(false);
            g.newVoltageRegulation()
                    .withMode(RegulationMode.REACTIVE_POWER)
                    .withTargetValue(1.0)
                    .withTerminal(l34.getTerminal(TwoSides.TWO))
                    .build();
        }
        LfNetworkParameters parameters = new LfNetworkParameters()
                .setSlackBusSelector(new FirstSlackBusSelector())
                .setGeneratorReactivePowerRemoteControl(true);
        LfNetwork lfNetwork = LfNetwork.load(network, new LfNetworkLoaderImpl(), parameters).get(0);
        equationSystem = new AcEquationSystemCreator(lfNetwork).create();

        LfBranch controlledBranch = lfNetwork.getBranchById("l34");
        GeneratorReactivePowerControl control = controlledBranch.getGeneratorReactivePowerControl().orElseThrow();
        List<LfBus> controllerBuses = control.getControllerBuses();
        assertEquals(2, controllerBuses.size());
        AcEquationType targetQEqType = AcEquationType.branchTargetQ(control.getControlledSide());

        controllerBuses.forEach(controllerBus -> controllerBus.setGeneratorReactivePowerControlEnabled(true));
        int columnCount = getColumnCount();
        assertEquals(columnCount, equationSystem.getIndex().getRowCount());

        Runnable check = () -> {
            for (LfBus controllerBus : controllerBuses) {
                // there is no specific role for the first controller bus
                boolean enabled = controllerBus.isGeneratorReactivePowerControlEnabled();
                assertEquals(enabled, isActive(controllerBus, AcEquationType.DISTR_Q), controllerBus.getId());
                assertEquals(!enabled, isActive(controllerBus, AcEquationType.BUS_TARGET_Q), controllerBus.getId());
            }
            boolean controlled = controllerBuses.stream().anyMatch(LfBus::isGeneratorReactivePowerControlEnabled);
            assertEquals(controlled, isActive(controlledBranch, targetQEqType));
            assertEquals(!controlled, isActive(controlledBranch, AcEquationType.BRANCH_DISTR_Q_ZERO));
            assertEquals(columnCount, getColumnCount());
            assertEquals(columnCount, equationSystem.getIndex().getRowCount());
        };

        check.run();
        for (LfBus controllerBus : controllerBuses) {
            controllerBus.setGeneratorReactivePowerControlEnabled(false);
            check.run();
        }
        for (LfBus controllerBus : controllerBuses) {
            controllerBus.setGeneratorReactivePowerControlEnabled(true);
            check.run();
        }
    }
}
