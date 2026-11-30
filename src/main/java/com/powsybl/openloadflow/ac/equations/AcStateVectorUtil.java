/**
 * Copyright (c) 2023, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac.equations;

import com.powsybl.openloadflow.equations.EquationSystem;
import com.powsybl.openloadflow.equations.Variable;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfElement;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.LfShunt;
import com.powsybl.openloadflow.network.VoltageControl;
import com.powsybl.openloadflow.network.util.PreviousValueVoltageInitializer;
import com.powsybl.openloadflow.network.util.VoltageInitializer;

import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public final class AcStateVectorUtil {

    private AcStateVectorUtil() {
    }

    private static double getPreviousValueOrZero(double previousValue, VoltageInitializer initializer) {
        return Double.isNaN(previousValue) || !(initializer instanceof PreviousValueVoltageInitializer) ? 0.0 : previousValue;
    }

    public static void initStateVector(LfNetwork network, EquationSystem<AcVariableType, AcEquationType> equationSystem, VoltageInitializer initializer) {
        double[] x = new double[equationSystem.getIndex().getSortedVariablesToFind().size()];
        for (Variable<AcVariableType> v : equationSystem.getIndex().getSortedVariablesToFind()) {
            switch (v.getType()) {
                case BUS_V:
                    x[v.getRow()] = initializer.getMagnitude(network.getBus(v.getElementNum()));
                    break;

                case BUS_PHI:
                    x[v.getRow()] = initializer.getAngle(network.getBus(v.getElementNum()));
                    break;

                case SHUNT_B:
                    x[v.getRow()] = network.getShunt(v.getElementNum()).getB();
                    break;

                case BRANCH_ALPHA1:
                    x[v.getRow()] = network.getBranch(v.getElementNum()).getPiModel().getA1();
                    break;

                case BRANCH_RHO1:
                    x[v.getRow()] = network.getBranch(v.getElementNum()).getPiModel().getR1();
                    break;

                case BUS_DISTR_RHO:
                    // consistent with the ratio of the controller branches which are controlling voltage
                    x[v.getRow()] = network.getBus(v.getElementNum()).getTransformerVoltageControl()
                            .map(voltageControl -> calculateSharedValue(voltageControl, branch -> branch.getPiModel().getR1()))
                            .orElse(0.0);
                    break;

                case BUS_DISTR_SHUNT_B:
                    // consistent with the susceptance of the controller shunts which are controlling voltage
                    x[v.getRow()] = network.getBus(v.getElementNum()).getShuntVoltageControl()
                            .map(voltageControl -> calculateSharedValue(voltageControl, LfShunt::getB))
                            .orElse(0.0);
                    break;

                case DUMMY_P:
                    x[v.getRow()] = getPreviousValueOrZero(network.getBranch(v.getElementNum()).getDummyP(), initializer);
                    break;

                case DUMMY_Q:
                    x[v.getRow()] = getPreviousValueOrZero(network.getBranch(v.getElementNum()).getDummyQ(), initializer);
                    break;

                case BUS_DISTR_Q, // initialized next, once other variables have been initialized
                     BRANCH_DISTR_Q, // same
                     BUS_PHI_ZERO,
                     BUS_PHI_NEGATIVE:
                    x[v.getRow()] = 0;
                    break;

                case BUS_V_ZERO,
                     BUS_V_NEGATIVE:
                    // when balanced, zero and negative sequence should be zero
                    // v_zero and v_negative initially set to zero will bring a singularity to the Jacobian
                    // We chose to set the initial value to a small one, but different from zero
                    // By construction if the system does not carry any asymmetry in its structure,
                    // the resolution of the system on the three sequences will bring a singularity
                    // Therefore, if the system is balanced by construction, we should run a balanced load flow only
                    x[v.getRow()] = 0.1;
                    break;

                case DC_BUS_V:
                    x[v.getRow()] = initializer.getDcVoltage(network.getDcBus(v.getElementNum()));
                    break;

                case CONV_P_AC:
                    double p = network.getVoltageSourceConverter(v.getElementNum()).getPac();
                    x[v.getRow()] = Double.isNaN(p) || !(initializer instanceof PreviousValueVoltageInitializer) ? 0.0 : p;
                    break;

                case CONV_Q_AC:
                    double q = network.getVoltageSourceConverter(v.getElementNum()).getQac();
                    x[v.getRow()] = Double.isNaN(q) || !(initializer instanceof PreviousValueVoltageInitializer) ? 0.0 : q;
                    break;
                default:
                    throw new IllegalStateException("Unknown variable type " + v.getType());
            }
        }
        equationSystem.getStateVector().set(x);

        // generator controls total reactive power is initialized to be consistent with other variables
        for (Variable<AcVariableType> v : equationSystem.getIndex().getSortedVariablesToFind()) {
            if (v.getType() == AcVariableType.BUS_DISTR_Q) {
                double distributedQ = network.getBus(v.getElementNum()).getGeneratorVoltageControl()
                        .map(voltageControl -> calculateDistributedQ(voltageControl.getMergedControllerElements(), LfBus::isGeneratorVoltageControlEnabled))
                        .orElse(0.0);
                equationSystem.getStateVector().set(v.getRow(), distributedQ);
            } else if (v.getType() == AcVariableType.BRANCH_DISTR_Q) {
                double distributedQ = network.getBranch(v.getElementNum()).getGeneratorReactivePowerControl()
                        .map(reactivePowerControl -> calculateDistributedQ(reactivePowerControl.getControllerBuses(), LfBus::isGeneratorReactivePowerControlEnabled))
                        .orElse(0.0);
                equationSystem.getStateVector().set(v.getRow(), distributedQ);
            }
        }
    }

    /**
     * Calculate the value shared by the controller elements of a voltage control which are controlling voltage, as the
     * average of their current values.
     */
    private static <T extends LfElement> double calculateSharedValue(VoltageControl<T> voltageControl, ToDoubleFunction<T> value) {
        return voltageControl.getMergedControllerElements().stream()
                .filter(controllerElement -> !controllerElement.isDisabled() && voltageControl.isControllerEnabled(controllerElement))
                .mapToDouble(value)
                .average()
                .orElse(0.0);
    }

    /**
     * Calculate, from current state, the total reactive power generated by the controller buses of a generator voltage
     * control or of a generator reactive power control.
     */
    private static double calculateDistributedQ(List<LfBus> controllerBuses, Predicate<LfBus> controlEnabled) {
        double distributedQ = controllerBuses.stream()
                .filter(controllerBus -> !controllerBus.isDisabled() && controlEnabled.test(controllerBus))
                .mapToDouble(controllerBus -> controllerBus.getQ().eval() - controllerBus.getTargetQ())
                .sum();
        return Double.isNaN(distributedQ) ? 0.0 : distributedQ;
    }
}
