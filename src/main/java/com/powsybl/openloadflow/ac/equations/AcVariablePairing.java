/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac.equations;

import com.powsybl.openloadflow.equations.Equation;
import com.powsybl.openloadflow.equations.EquationSystem;
import com.powsybl.openloadflow.equations.Variable;
import com.powsybl.openloadflow.equations.VariablePairing;
import com.powsybl.openloadflow.network.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import static com.powsybl.openloadflow.ac.equations.AcEquationType.*;

/**
 * @author Gautier Bureau {@literal <gautier.bureau at rte-france.com>}
 */
public final class AcVariablePairing implements VariablePairing<AcVariableType, AcEquationType> {

    private final LfNetwork network;

    private EquationSystem<AcVariableType, AcEquationType> equationSystem;

    private Map<Variable<AcVariableType>, List<Equation<AcVariableType, AcEquationType>>> alternativeEquationsMap;

    public AcVariablePairing(LfNetwork network) {
        this.network = Objects.requireNonNull(network);
    }

    public void setEquationSystem(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        this.equationSystem = equationSystem;
    }

    @Override
    public AcVariableType variableType(AcEquationType equationType) {
        return switch (equationType) {
            case BUS_TARGET_P, BUS_TARGET_PHI, BUS_DISTR_SLACK_P -> AcVariableType.BUS_PHI;
            case BUS_TARGET_Q, BUS_TARGET_V, DISTR_Q -> AcVariableType.BUS_V;
            case SHUNT_TARGET_B, DISTR_SHUNT_B -> AcVariableType.SHUNT_B;
            case BRANCH_TARGET_ALPHA1, BRANCH_TARGET_P1, BRANCH_TARGET_P2 -> AcVariableType.BRANCH_ALPHA1;
            case BRANCH_TARGET_RHO1, DISTR_RHO -> AcVariableType.BRANCH_RHO1;
            case DUMMY_TARGET_P, ZERO_PHI -> AcVariableType.DUMMY_P;
            case DUMMY_TARGET_Q, ZERO_V -> AcVariableType.DUMMY_Q;
            default -> null;
        };
    }

    @Override
    public ElementType getBlockIndexingElementType() {
        return ElementType.BUS;
    }

    public List<AcEquationType> equationTypes(AcVariableType variableType) {
        return switch (variableType) {
            case AcVariableType.BUS_PHI -> List.of(BUS_TARGET_P, BUS_TARGET_PHI, BUS_DISTR_SLACK_P);
            case AcVariableType.BUS_V -> List.of(BUS_TARGET_Q, BUS_TARGET_V, DISTR_Q);
            case AcVariableType.DUMMY_P -> List.of(DUMMY_TARGET_P, ZERO_PHI);
            case AcVariableType.DUMMY_Q -> List.of(DUMMY_TARGET_Q, ZERO_V);
            default -> null;
        };
    }

    @Override
    public List<AcVariableType> getVariablesToSortInBlockIndexing() {
        return List.of(AcVariableType.BUS_PHI, AcVariableType.BUS_V);
    }

    @Override
    public List<Equation<AcVariableType, AcEquationType>> getAlternativeEquations(Variable<AcVariableType> v) {
        int elementNum = v.getElementNum();
        List<Equation<AcVariableType, AcEquationType>> allAlternatives = new ArrayList<>();
        for (AcEquationType eqType : Objects.requireNonNull(equationTypes(v.getType()))) {
            var equation = equationSystem.getEquation(elementNum, eqType);
            equation.ifPresent(allAlternatives::add);
        }
        return allAlternatives;
    }

    @Override
    public boolean fixesVariable(AcEquationType equationType) {
        return switch (equationType) {
            case BUS_TARGET_P, BUS_TARGET_Q, BRANCH_TARGET_P1, BRANCH_TARGET_P2, ZERO_PHI, ZERO_V -> false;
            default -> true;
        };
    }

    @Override
    public void forEachControllerVariable(ControllerVariableConsumer<AcVariableType, AcEquationType> consumer) {
        for (LfBus bus : network.getBuses()) {
            for (VoltageControl<?> voltageControl : bus.getVoltageControls()) {
                if (voltageControl.getControlledBus() == bus) {
                    forEachController(voltageControl, controller -> {
                        AcVariableType variableType = controlVariableType(controller);
                        if (variableType != null) {
                            consumer.accept(BUS_TARGET_Q, bus.getNum(), variableType, controller.getNum());
                        }
                    });
                }
            }
        }
        for (LfBranch branch : network.getBranches()) {
            branch.getGeneratorReactivePowerControl().ifPresent(control -> control.getControllerBuses().forEach(controller ->
                    acceptBothSides(consumer, AcEquationType.BRANCH_TARGET_Q1, AcEquationType.BRANCH_TARGET_Q2,
                            control.getControlledBranch(), AcVariableType.BUS_V, controller)));
            branch.getTransformerReactivePowerControl().ifPresent(control ->
                    acceptBothSides(consumer, AcEquationType.BRANCH_TARGET_Q1, AcEquationType.BRANCH_TARGET_Q2,
                            control.getControlledBranch(), AcVariableType.BRANCH_RHO1, control.getControllerBranch()));
            branch.getPhaseControl().ifPresent(control ->
                    acceptBothSides(consumer, AcEquationType.BRANCH_TARGET_P1, AcEquationType.BRANCH_TARGET_P2,
                            control.getControlledBranch(), AcVariableType.BRANCH_ALPHA1, control.getControllerBranch()));
        }
    }

    /** The controllers of a voltage control, and those of the controls it is merged with through zero impedance branches. */
    private static <T extends LfElement> void forEachController(VoltageControl<T> voltageControl, Consumer<LfElement> consumer) {
        voltageControl.getControllerElements().forEach(consumer);
        VoltageControl<T> main = voltageControl.getMainVoltageControl();
        if (main != null) {
            main.getMergedControllerElements().forEach(consumer);
        }
    }

    /** The variable a controller frees when it controls: the voltage of a generator bus, a tap, a susceptance. */
    private static AcVariableType controlVariableType(LfElement controller) {
        return switch (controller.getType()) {
            case BUS -> AcVariableType.BUS_V;
            case BRANCH -> AcVariableType.BRANCH_RHO1;
            case SHUNT_COMPENSATOR -> AcVariableType.SHUNT_B;
            default -> null;
        };
    }

    private static void acceptBothSides(ControllerVariableConsumer<AcVariableType, AcEquationType> consumer, AcEquationType side1,
                                        AcEquationType side2, LfBranch controlled, AcVariableType variableType, LfElement controller) {
        consumer.accept(side1, controlled.getNum(), variableType, controller.getNum());
        consumer.accept(side2, controlled.getNum(), variableType, controller.getNum());
    }
}
