/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.na.equations.ac;

import com.powsybl.commons.PowsyblException;
import com.powsybl.na.equations.*;
import com.powsybl.na.network.*;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import java.util.function.Consumer;

import static com.powsybl.na.equations.ac.AcEquationType.*;

/**
 * @author Gautier Bureau {@literal <gautier.bureau at rte-france.com>}
 */
public final class AcVariablePairing implements VariablePairing<AcVariableType, AcEquationType> {

    private final LfNetwork network;

    private boolean pairingValid = false;

    private EquationSystem<AcVariableType, AcEquationType> equationSystem;

    private final Map<Variable<AcVariableType>, Set<Pair<AcEquationType, Integer>>> alternativeEquationsMap = new TreeMap<>();

    public AcVariablePairing(LfNetwork network) {
        this.network = Objects.requireNonNull(network);
    }

    public void setEquationSystem(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        this.equationSystem = equationSystem;
    }

    @Override
    public void invalidatePairing() {
        pairingValid = false;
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
            default -> Collections.emptyList();
        };
    }

    private record EquationInfo(AcEquationType equationType, int elementNum) {
    }

    public void buildVariablePairings() {
        Set<Pair<AcEquationType, Integer>> activeEquationInfos = new HashSet<>();
        Set<Pair<AcEquationType, Integer>> inactiveEquationInfos = new HashSet<>();
        alternativeEquationsMap.clear();
        for (SingleEquation<AcVariableType, AcEquationType> eq : equationSystem.getEquations()) {
            (eq.isActive() ? activeEquationInfos : inactiveEquationInfos).add(Pair.of(eq.getType(), eq.getElementNum()));
        }
        for (EquationArray<AcVariableType, AcEquationType> eqArray : equationSystem.getEquationArrays()) {
            for (int elementNum = 0; elementNum < eqArray.getElementCount(); elementNum++) {
                (eqArray.isElementActive(elementNum) ? activeEquationInfos : inactiveEquationInfos).add(Pair.of(eqArray.getType(), elementNum));
            }
        }
        VariableSet<AcVariableType> variableSet = equationSystem.getVariableSet();
        for (Pair<AcEquationType, Integer> activeEq : activeEquationInfos) {
            Variable<AcVariableType> variable = variableSet.getVariable(activeEq.getRight(), variableType(activeEq.getLeft()));
            Set<Pair<AcEquationType, Integer>> alternatives = alternativeEquationsMap.computeIfAbsent(variable, v -> new HashSet<>());
            alternatives.add(activeEq);
            System.out.println("Paired variable " + variable + " with active equation " + activeEq);
        }
        boolean everyVariableHasOneEquation = alternativeEquationsMap.values().stream().allMatch(s -> s.size() == 1);
        if (!everyVariableHasOneEquation) {
            alternativeEquationsMap.entrySet().stream()
                    .filter(e -> e.getValue().size() != 1)
                    .forEach(e -> System.out.println(e.getKey() + " is paired with " + e.getValue().size() + " active equation(s) :\n" + e.getValue().toString()));
            throw new PowsyblException("Error when pairing variables with equations");
        }
        for (Pair<AcEquationType, Integer> inactiveEq : inactiveEquationInfos) {
            Variable<AcVariableType> variable = variableSet.getVariable(inactiveEq.getRight(), variableType(inactiveEq.getLeft()));
            Set<Pair<AcEquationType, Integer>> alternatives = alternativeEquationsMap.get(variable);
            if (alternatives == null) { // If variable is inactive
                // TO DO handle
                alternativeEquationsMap.put(variable, new HashSet<>());
                alternatives = alternativeEquationsMap.get(variable);
            }
            alternatives.add(inactiveEq);
            System.out.println("Paired variable " + variable + " with inactive equation " + inactiveEq);
        }
        pairingValid = true;
    }

    @Override
    public List<AcVariableType> getVariablesToSortInBlockIndexing() {
        return List.of(AcVariableType.BUS_PHI, AcVariableType.BUS_V);
    }

    @Override
    public Set<Pair<AcEquationType, Integer>> getAlternativeEquations(Variable<AcVariableType> v) {
        if (!pairingValid) {
            buildVariablePairings();
        }
        return alternativeEquationsMap.getOrDefault(v, Collections.emptySet());
    }

    public boolean fixesVariable(AcEquationType equationType) {
        return switch (equationType) {
            case BUS_TARGET_P, BUS_TARGET_Q, BRANCH_TARGET_P1, BRANCH_TARGET_P2, ZERO_PHI, ZERO_V -> false;
            default -> true;
        };
    }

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
