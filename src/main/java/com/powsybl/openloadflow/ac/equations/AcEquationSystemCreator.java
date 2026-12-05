/**
 * Copyright (c) 2019, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac.equations;

import com.powsybl.commons.PowsyblException;
import com.powsybl.iidm.network.TwoSides;
import com.powsybl.openloadflow.ac.equations.dcnetwork.*;
import com.powsybl.openloadflow.equations.*;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.network.TransformerPhaseControl.Mode;
import com.powsybl.openloadflow.util.Evaluable;
import com.powsybl.openloadflow.util.EvaluableConstants;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static com.powsybl.openloadflow.equations.EquationTerm.setActive;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class AcEquationSystemCreator {

    protected final LfNetwork network;

    protected final AcEquationSystemCreationParameters creationParameters;

    public AcEquationSystemCreator(LfNetwork network) {
        this(network, new AcEquationSystemCreationParameters());
    }

    public AcEquationSystemCreator(LfNetwork network, AcEquationSystemCreationParameters creationParameters) {
        this.network = Objects.requireNonNull(network);
        this.creationParameters = Objects.requireNonNull(creationParameters);
    }

    protected void createBusEquation(LfBus bus,
                                     EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        var p = equationSystem.createEquation(bus, AcEquationType.BUS_TARGET_P);
        bus.setP(p);
        var q = equationSystem.createEquation(bus, AcEquationType.BUS_TARGET_Q);
        bus.setQ(q);

        if (bus.isReference()) {
            equationSystem.createEquation(bus, AcEquationType.BUS_TARGET_PHI)
                    .addTerm(equationSystem.getVariable(bus.getNum(), AcVariableType.BUS_PHI)
                            .createTerm());
        }
        if (bus.isSlack()) {
            p.setActive(false);
        }

        // maybe to fix later, but there is so part of OLF (like sensitivity) that needs a voltage target equation
        // deactivated
        EquationTerm<AcVariableType, AcEquationType> vTerm = equationSystem.getVariable(bus.getNum(), AcVariableType.BUS_V).createTerm();
        equationSystem.createEquation(bus, AcEquationType.BUS_TARGET_V)
                .addTerm(vTerm)
                .setActive(false);
        bus.setCalculatedV(vTerm);

        createShuntEquations(bus, equationSystem);
        createLoadEquations(bus, equationSystem);
    }

    protected void createDcBusEquation(LfDcBus dcBus,
                                       EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        if (dcBus.isGrounded()) {
            equationSystem.createEquation(dcBus, AcEquationType.DC_BUS_GROUND)
                    .addTerm(equationSystem.getVariable(dcBus.getNum(), AcVariableType.DC_BUS_V)
                            .createTerm());
        } else {
            equationSystem.createEquation(dcBus, AcEquationType.DC_BUS_TARGET_I);
        }
    }

    private void createLoadEquations(LfBus bus, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        for (LfLoad load : bus.getLoads()) {
            load.getLoadModel().ifPresent(loadModel -> {
                var p = new LoadModelActiveFlowEquationTerm(bus, load, loadModel, equationSystem.getVariableSet());
                equationSystem.createEquation(bus, AcEquationType.BUS_TARGET_P)
                        .addTerm(p);
                load.setP(p);
                var q = new LoadModelReactiveFlowEquationTerm(bus, load, loadModel, equationSystem.getVariableSet());
                equationSystem.createEquation(bus, AcEquationType.BUS_TARGET_Q)
                        .addTerm(q);
                load.setQ(q);
            });
        }
    }

    private void createVoltageControlEquations(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        for (LfBus bus : network.getBuses()) {
            createGeneratorVoltageControlEquations(bus, equationSystem);
            createTransformerVoltageControlEquations(bus, equationSystem);
            createShuntVoltageControlEquations(bus, equationSystem);
        }
    }

    private void createBusesEquations(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        for (LfBus bus : network.getBuses()) {
            createBusEquation(bus, equationSystem);
        }
    }

    private void createDcBusesEquations(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        for (LfDcBus dcBus : network.getDcBuses()) {
            createDcBusEquation(dcBus, equationSystem);
        }
    }

    private void createGeneratorVoltageControlEquations(LfBus bus,
                                                        EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        bus.getGeneratorVoltageControl()
                .filter(voltageControl -> voltageControl.getMergeStatus() == VoltageControl.MergeStatus.MAIN)
                .ifPresent(voltageControl -> {
                    if (bus.isGeneratorVoltageControlled()) {
                        if (voltageControl.isLocalControl()) {
                            createGeneratorLocalVoltageControlEquation(bus, equationSystem);
                        } else {
                            // create reactive power distribution equations at voltage controller buses
                            createGeneratorVoltageControlReactivePowerDistributionEquations(voltageControl, equationSystem, creationParameters);
                        }
                        updateGeneratorVoltageControl(voltageControl, equationSystem);
                    }
                });
    }

    private void createGeneratorLocalVoltageControlEquation(LfBus bus,
                                                            EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        if (bus.hasGeneratorsWithSlope()) {
            // take first generator with slope: network loading ensures that there's only one generator with slope
            double slope = bus.getGeneratorsControllingVoltageWithSlope().get(0).getSlope();

            // we only support one generator controlling voltage with a non zero slope at a bus.
            // equation is: V + slope * qSVC = targetV
            // which is modeled here with: V + slope * (sum_branch qBranch) = TargetV - slope * qLoads + slope * qGenerators
            equationSystem.getEquation(bus.getNum(), AcEquationType.BUS_TARGET_V).orElseThrow()
                    .addTerms(createReactiveTerms(bus, equationSystem.getVariableSet(), creationParameters)
                            .stream()
                            .map(term -> term.multiply(slope))
                            .collect(Collectors.toList()));
            // to update open/close terms activation
            for (LfBranch branch : bus.getBranches()) {
                updateBranchEquations(branch);
            }
        }
    }

    protected void createGeneratorReactivePowerControlBranchEquation(LfBranch branch, LfBus bus1, LfBus bus2, EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                     boolean deriveA1, boolean deriveR1) {
        if (bus1 != null && bus2 != null) {
            branch.getGeneratorReactivePowerControl().ifPresent(rpc -> {
                EquationTerm<AcVariableType, AcEquationType> q = rpc.getControlledSide() == TwoSides.ONE
                        ? new ClosedBranchSide1ReactiveFlowEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1)
                        : new ClosedBranchSide2ReactiveFlowEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1);
                equationSystem.createEquation(branch, AcEquationType.branchTargetQ(rpc.getControlledSide()))
                        .addTerm(q);
                createGeneratorReactivePowerDistributionEquations(rpc, equationSystem, creationParameters);
                updateGeneratorReactivePowerControlBranchEquations(rpc, equationSystem);
            });
        }
    }

    public static void updateGeneratorReactivePowerControlBranchEquations(GeneratorReactivePowerControl generatorReactivePowerControl, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        LfBranch controlledBranch = generatorReactivePowerControl.getControlledBranch();
        List<LfBus> controllerBuses = generatorReactivePowerControl.getControllerBuses()
                .stream()
                .filter(b -> !b.isDisabled()) // discard disabled controller elements
                .toList();
        Equation<AcVariableType, AcEquationType> qEq = equationSystem.getEquation(controlledBranch.getNum(), AcEquationType.branchTargetQ(generatorReactivePowerControl.getControlledSide()))
                .orElseThrow();

        if (controlledBranch.isDisabled()) {
            qEq.setActive(false);
            for (LfBus controllerBus : controllerBuses) {
                equationSystem.getEquation(controllerBus.getNum(), AcEquationType.DISTR_Q)
                        .ifPresent(eq -> eq.setActive(false));
                equationSystem.getEquation(controllerBus.getNum(), AcEquationType.BUS_TARGET_Q)
                        .orElseThrow()
                        .setActive(true);
            }
        } else {
            List<LfBus> enabledControllerBuses = controllerBuses.stream()
                    .filter(LfBus::isGeneratorReactivePowerControlEnabled).toList();
            List<LfBus> disabledControllerBuses = controllerBuses.stream()
                    .filter(Predicate.not(LfBus::isGeneratorReactivePowerControlEnabled)).toList();

            // reactive keys must be updated in case of disabled controllers.
            generatorReactivePowerControl.updateReactiveKeys();

            // activate reactive power control at controlled bus only if at least one controller element is enabled
            qEq.setActive(!enabledControllerBuses.isEmpty());

            for (LfBus controllerElement : disabledControllerBuses) {
                equationSystem.getEquation(controllerElement.getNum(), AcEquationType.DISTR_Q)
                        .ifPresent(eq -> eq.setActive(false));
                equationSystem.getEquation(controllerElement.getNum(), AcEquationType.BUS_TARGET_Q)
                        .orElseThrow()
                        .setActive(true);
            }

            // activate distribution equation and deactivate control equation at all enabled controller buses
            for (LfBus controllerElement : enabledControllerBuses) {
                equationSystem.getEquation(controllerElement.getNum(), AcEquationType.DISTR_Q)
                        .ifPresent(eq -> eq.setActive(true));
                equationSystem.getEquation(controllerElement.getNum(), AcEquationType.BUS_TARGET_Q)
                        .orElseThrow()
                        .setActive(false);
            }
        }

        // total reactive power is set to zero if there is not any more controller bus sharing it
        equationSystem.getEquation(controlledBranch.getNum(), AcEquationType.BRANCH_DISTR_Q_ZERO).ifPresent(zeroEq -> {
            boolean distributed = generatorReactivePowerControl.getControllerBuses().stream()
                    .anyMatch(controllerBus -> equationSystem.getEquation(controllerBus.getNum(), AcEquationType.DISTR_Q)
                            .map(Equation::isActive)
                            .orElse(false));
            zeroEq.setActive(!distributed && !controlledBranch.isDisabled());
        });
    }

    private static void createShuntEquation(LfShunt shunt, LfBus bus, EquationSystem<AcVariableType, AcEquationType> equationSystem, boolean deriveB) {
        ShuntCompensatorReactiveFlowEquationTerm q = new ShuntCompensatorReactiveFlowEquationTerm(shunt, bus, equationSystem.getVariableSet(), deriveB);
        equationSystem.createEquation(bus, AcEquationType.BUS_TARGET_Q).addTerm(q);
        shunt.setQ(q);
        ShuntCompensatorActiveFlowEquationTerm p = new ShuntCompensatorActiveFlowEquationTerm(shunt, bus, equationSystem.getVariableSet());
        equationSystem.createEquation(bus, AcEquationType.BUS_TARGET_P).addTerm(p);
        shunt.setP(p);
    }

    private static void createShuntEquations(LfBus bus, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        bus.getShunt().ifPresent(shunt -> createShuntEquation(shunt, bus, equationSystem, false));
        bus.getControllerShunt().ifPresent(shunt -> createShuntEquation(shunt, bus, equationSystem, shunt.hasVoltageControlCapability()));
        bus.getSvcShunt().ifPresent(shunt -> createShuntEquation(shunt, bus, equationSystem, false));
    }

    /**
     * Reactive power distribution of a generator voltage control or of a generator reactive power control, modeled
     * with one additional variable per control: the total reactive power generated by all the controller buses
     * (totalQ), which is attached to the controlled element (bus or branch).
     * <ul>
     *     <li>At each controller bus i, the distribution equation is the reactive power balance of the bus, where
     *     the generated reactive power is a share of totalQ: {@code q_i - qPercent_i * totalQ = targetQ_i}. It is
     *     always paired with the reactive power balance equation of the same bus: one is active when the bus is
     *     controlling, the other one when it is not (PQ switch).</li>
     *     <li>At controlled element, the zero equation {@code totalQ = 0} is paired with the control target equation:
     *     it is active when none of the controller buses is controlling.</li>
     * </ul>
     * Compared to equations that directly link the reactive power of controller buses together, the state of a
     * controller bus does not have any impact on the equations of the other controller buses.
     */
    private static void createReactivePowerDistributionEquations(List<LfBus> controllerBuses, LfElement controlledElement,
                                                                 AcVariableType totalQVarType, AcEquationType distrZeroEqType,
                                                                 EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                 AcEquationSystemCreationParameters creationParameters) {
        Variable<AcVariableType> totalQ = equationSystem.getVariable(controlledElement.getNum(), totalQVarType);
        for (LfBus controllerBus : controllerBuses) {
            // reactive power generated at controller bus i (supposing this control is enabled)
            // q_i - targetQ_i = qPercent_i * totalQ
            equationSystem.createEquation(controllerBus, AcEquationType.DISTR_Q)
                    .addTerms(createReactiveTerms(controllerBus, equationSystem.getVariableSet(), creationParameters))
                    .addTerm(totalQ.<AcEquationType>createTerm()
                            .multiply(() -> -controllerBus.getRemoteControlReactivePercent()));
            // to update open/close terms activation
            for (LfBranch branch : controllerBus.getBranches()) {
                updateBranchEquations(branch);
            }
        }
        equationSystem.createEquation(controlledElement, distrZeroEqType)
                .addTerm(totalQ.createTerm())
                .setActive(false);
    }

    private static void createGeneratorVoltageControlReactivePowerDistributionEquations(GeneratorVoltageControl voltageControl,
                                                                                        EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                                        AcEquationSystemCreationParameters creationParameters) {
        createReactivePowerDistributionEquations(voltageControl.getMergedControllerElements(), voltageControl.getControlledBus(),
                AcVariableType.BUS_DISTR_Q, AcEquationType.DISTR_Q_ZERO, equationSystem, creationParameters);
    }

    private static void createGeneratorReactivePowerDistributionEquations(GeneratorReactivePowerControl generatorReactivePowerControl,
                                                                          EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                          AcEquationSystemCreationParameters creationParameters) {
        createReactivePowerDistributionEquations(generatorReactivePowerControl.getControllerBuses(), generatorReactivePowerControl.getControlledBranch(),
                AcVariableType.BRANCH_DISTR_Q, AcEquationType.BRANCH_DISTR_Q_ZERO, equationSystem, creationParameters);
    }

    private static void removeEquationAndCleanElement(LfNetwork network, EquationSystem<AcVariableType, AcEquationType> equationSystem, int elementNum, AcEquationType equationType) {
        var removedEq = equationSystem.removeEquation(elementNum, equationType);
        if (removedEq != null) {
            for (var term : removedEq.getLeafTerms()) {
                LfElement element = network.getElement(term.getElementType(), term.getElementNum());
                element.removeEvaluable(term);
            }
        }
    }

    public static void recreateReactivePowerDistributionEquations(LfNetwork network, GeneratorVoltageControl voltageControl,
                                                                  EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                  AcEquationSystemCreationParameters parameters) {
        removeDistributionEquations(network, voltageControl, equationSystem, AcEquationType.DISTR_Q, AcEquationType.DISTR_Q_ZERO);
        if (!voltageControl.isLocalControl()) {
            createGeneratorVoltageControlReactivePowerDistributionEquations(voltageControl, equationSystem, parameters);
        }
        updateGeneratorVoltageControl(voltageControl, equationSystem);
    }

    /**
     * Update the activation of the equations of a voltage control, which are always switched by pair:
     * <ul>
     *     <li>At each controller element, the distribution equation is active when the element controls voltage, else
     *     the control equation is active (the one that holds the controller variable constant).</li>
     *     <li>At controlled bus, the voltage target equation is active when at least one controller element controls
     *     voltage, else the distribution zero equation is active (the one that holds the shared variable to zero).</li>
     * </ul>
     */
    static <T extends LfElement> void updateRemoteVoltageControlEquations(VoltageControl<T> voltageControl,
                                                                          EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                          AcEquationType distrEqType, AcEquationType ctrlEqType,
                                                                          AcEquationType distrZeroEqType) {
        checkNotDependentVoltageControl(voltageControl);

        LfBus controlledBus = voltageControl.getControlledBus();

        List<T> controllerElements = voltageControl.getMergedControllerElements()
                .stream()
                .filter(b -> !b.isDisabled()) // discard disabled controller elements
                .toList();

        Equation<AcVariableType, AcEquationType> vEq = equationSystem.getEquation(controlledBus.getNum(), AcEquationType.BUS_TARGET_V)
                .orElseThrow();

        List<Equation<AcVariableType, AcEquationType>> vEqMergedList = voltageControl.getMergedDependentVoltageControls().stream()
                .map(vc -> equationSystem.getEquation(vc.getControlledBus().getNum(), AcEquationType.BUS_TARGET_V).orElseThrow())
                .toList();

        if (voltageControl.isHidden()) {
            voltageControl.findMainVisibleControlledBus().ifPresentOrElse(mainVisibleControlledBus -> {
                if (mainVisibleControlledBus != voltageControl.getControlledBus()) {
                    vEq.setActive(false);
                }
            }, () -> vEq.setActive(false));
            for (T controllerElement : controllerElements) {
                equationSystem.getEquation(controllerElement.getNum(), distrEqType)
                        .ifPresent(eq -> eq.setActive(false));
                equationSystem.getEquation(controllerElement.getNum(), ctrlEqType)
                        .orElseThrow()
                        .setActive(true);
            }
        } else {
            List<T> enabledControllerElements = controllerElements.stream()
                    .filter(voltageControl::isControllerEnabled).toList();
            List<T> disabledControllerElements = controllerElements.stream()
                    .filter(Predicate.not(voltageControl::isControllerEnabled)).toList();

            // activate voltage control at controlled bus only if at least one controller element is enabled
            vEq.setActive(!enabledControllerElements.isEmpty());

            // deactivate voltage control for merged controlled buses
            for (var vEqMerged : vEqMergedList) {
                vEqMerged.setActive(false);
            }

            // deactivate distribution equations and reactivate control equations
            for (T controllerElement : disabledControllerElements) {
                equationSystem.getEquation(controllerElement.getNum(), distrEqType)
                        .ifPresent(eq -> eq.setActive(false));
                equationSystem.getEquation(controllerElement.getNum(), ctrlEqType)
                        .orElseThrow()
                        .setActive(true);
            }

            // activate distribution equation and deactivate control equation at all enabled controller elements
            for (T controllerElement : enabledControllerElements) {
                equationSystem.getEquation(controllerElement.getNum(), distrEqType)
                        .ifPresent(eq -> eq.setActive(true));
                equationSystem.getEquation(controllerElement.getNum(), ctrlEqType)
                        .orElseThrow()
                        .setActive(false);
            }
        }

        // shared variable is set to zero if there is not any more controller element sharing it
        equationSystem.getEquation(controlledBus.getNum(), distrZeroEqType).ifPresent(zeroEq -> {
            boolean distributed = voltageControl.getMergedControllerElements().stream()
                    .anyMatch(controllerElement -> equationSystem.getEquation(controllerElement.getNum(), distrEqType)
                            .map(Equation::isActive)
                            .orElse(false));
            zeroEq.setActive(!distributed && !controlledBus.isDisabled());
        });
    }

    /**
     * Distribution of a voltage control between controller elements that have to keep the same value of their
     * controller variable (ratio of a transformer, susceptance of a shunt), modeled with one additional variable per
     * voltage control: the shared value.
     * <ul>
     *     <li>At each controller element i, the distribution equation is {@code x_i - shared = 0}.</li>
     *     <li>At controlled bus, the zero equation is {@code shared = 0}.</li>
     * </ul>
     * See {@link #updateRemoteVoltageControlEquations} for the activation of these equations.
     */
    private static <T extends LfElement> void createSharedValueDistributionEquations(VoltageControl<T> voltageControl,
                                                                                     EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                                     AcVariableType controllerVarType, AcVariableType sharedVarType,
                                                                                     AcEquationType distrEqType, AcEquationType distrZeroEqType) {
        LfBus controlledBus = voltageControl.getControlledBus();
        Variable<AcVariableType> shared = equationSystem.getVariable(controlledBus.getNum(), sharedVarType);
        for (T controllerElement : voltageControl.getMergedControllerElements()) {
            equationSystem.createEquation(controllerElement, distrEqType)
                    .addTerm(equationSystem.getVariable(controllerElement.getNum(), controllerVarType).createTerm())
                    .addTerm(shared.<AcEquationType>createTerm().minus());
        }
        equationSystem.createEquation(controlledBus, distrZeroEqType)
                .addTerm(shared.createTerm())
                .setActive(false);
    }

    private static <T extends LfElement> void removeDistributionEquations(LfNetwork network, VoltageControl<T> voltageControl,
                                                                          EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                          AcEquationType distrEqType, AcEquationType distrZeroEqType) {
        for (T controllerElement : voltageControl.getMergedControllerElements()) {
            removeEquationAndCleanElement(network, equationSystem, controllerElement.getNum(), distrEqType);
        }
        for (LfBus controlledBus : voltageControl.getMergedControlledBuses()) {
            removeEquationAndCleanElement(network, equationSystem, controlledBus.getNum(), distrZeroEqType);
        }
    }

    private static List<EquationTerm<AcVariableType, AcEquationType>> createReactiveTerms(LfBus controllerBus,
                                                                                          VariableSet<AcVariableType> variableSet,
                                                                                          AcEquationSystemCreationParameters creationParameters) {
        List<EquationTerm<AcVariableType, AcEquationType>> terms = new ArrayList<>();
        for (LfBranch branch : controllerBus.getBranches()) {
            EquationTerm<AcVariableType, AcEquationType> q;
            EquationTerm<AcVariableType, AcEquationType> openQ = null;
            if (branch.isZeroImpedance(LoadFlowModel.AC)) {
                if (!branch.isSpanningTreeEdge(LoadFlowModel.AC)) {
                    continue;
                }
                if (branch.getBus1() == controllerBus) {
                    q = variableSet.getVariable(branch.getNum(), AcVariableType.DUMMY_Q).createTerm();
                } else {
                    q = variableSet.getVariable(branch.getNum(), AcVariableType.DUMMY_Q).<AcEquationType>createTerm()
                            .minus();
                }
            } else {
                boolean deriveA1 = isDeriveA1(branch, creationParameters);
                boolean deriveR1 = isDeriveR1(branch);
                if (branch.getBus1() == controllerBus) {
                    LfBus otherSideBus = branch.getBus2();
                    if (otherSideBus != null) {
                        q = new ClosedBranchSide1ReactiveFlowEquationTerm(branch, controllerBus, otherSideBus, variableSet, deriveA1, deriveR1);
                        branch.addAdditionalClosedQ1(q);
                        if (branch.isDisconnectionAllowedSide2()) {
                            openQ = new OpenBranchSide2ReactiveFlowEquationTerm(branch, controllerBus, variableSet);
                            branch.addAdditionalOpenQ1(openQ);
                        }
                    } else {
                        q = new OpenBranchSide2ReactiveFlowEquationTerm(branch, controllerBus, variableSet);
                        branch.addAdditionalOpenQ1(q);
                    }
                } else {
                    LfBus otherSideBus = branch.getBus1();
                    if (otherSideBus != null) {
                        q = new ClosedBranchSide2ReactiveFlowEquationTerm(branch, otherSideBus, controllerBus, variableSet, deriveA1, deriveR1);
                        branch.addAdditionalClosedQ2(q);
                        if (branch.isDisconnectionAllowedSide1()) {
                            openQ = new OpenBranchSide1ReactiveFlowEquationTerm(branch, controllerBus, variableSet);
                            branch.addAdditionalOpenQ2(openQ);
                        }
                    } else {
                        q = new OpenBranchSide1ReactiveFlowEquationTerm(branch, controllerBus, variableSet);
                        branch.addAdditionalOpenQ2(q);
                    }
                }
            }
            terms.add(q);
            if (openQ != null) {
                terms.add(openQ);
            }
        }
        controllerBus.getShunt().ifPresent(shunt -> {
            ShuntCompensatorReactiveFlowEquationTerm q = new ShuntCompensatorReactiveFlowEquationTerm(shunt, controllerBus, variableSet, false);
            terms.add(q);
        });
        controllerBus.getControllerShunt().ifPresent(shunt -> {
            ShuntCompensatorReactiveFlowEquationTerm q = new ShuntCompensatorReactiveFlowEquationTerm(shunt, controllerBus, variableSet, false);
            terms.add(q);
        });
        return terms;
    }

    public static void updateGeneratorVoltageControl(GeneratorVoltageControl voltageControl, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        checkNotDependentVoltageControl(voltageControl);

        // ensure reactive keys are up-to-date
        voltageControl.updateReactiveKeys();

        updateRemoteVoltageControlEquations(voltageControl, equationSystem, AcEquationType.DISTR_Q, AcEquationType.BUS_TARGET_Q, AcEquationType.DISTR_Q_ZERO);
    }

    private static <T extends LfElement> void checkNotDependentVoltageControl(VoltageControl<T> voltageControl) {
        if (voltageControl.getMergeStatus() == VoltageControl.MergeStatus.DEPENDENT) {
            throw new IllegalArgumentException("Cannot update a merged dependent voltage control");
        }
    }

    private static void createNonImpedantBranch(LfBranch branch, LfBus bus1, LfBus bus2,
                                                EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                boolean spanningTreeEdge) {
        if (bus1 != null && bus2 != null) {
            Optional<Equation<AcVariableType, AcEquationType>> v1 = equationSystem.getEquation(bus1.getNum(), AcEquationType.BUS_TARGET_V);
            Optional<Equation<AcVariableType, AcEquationType>> v2 = equationSystem.getEquation(bus2.getNum(), AcEquationType.BUS_TARGET_V);
            boolean hasV1 = v1.isPresent() && v1.get().isActive(); // may be inactive if the equation has been created for sensitivity
            boolean hasV2 = v2.isPresent() && v2.get().isActive(); // may be inactive if the equation has been created for sensitivity
            boolean enabled = !branch.isDisabled() && spanningTreeEdge;
            if (!(hasV1 && hasV2)) {
                // create voltage magnitude coupling equation
                // 0 = v1 - v2 * rho
                PiModel piModel = branch.getPiModel();
                double rho = PiModel.R2 / piModel.getR1();
                EquationTerm<AcVariableType, AcEquationType> vTerm = equationSystem.getVariable(bus1.getNum(), AcVariableType.BUS_V)
                        .createTerm();
                EquationTerm<AcVariableType, AcEquationType> bus2vTerm = equationSystem.getVariable(bus2.getNum(), AcVariableType.BUS_V)
                        .createTerm();
                equationSystem.createEquation(branch, AcEquationType.ZERO_V)
                        .addTerm(vTerm)
                        .addTerm(bus2vTerm.multiply(-rho))
                        .setActive(enabled);

                // add a dummy reactive power variable to both sides of the non impedant branch and with an opposite sign
                // to ensure we have the same number of equation and variables
                var dummyQ = equationSystem.getVariable(branch.getNum(), AcVariableType.DUMMY_Q);
                equationSystem.getEquation(bus1.getNum(), AcEquationType.BUS_TARGET_Q)
                        .orElseThrow()
                        .addTerm(dummyQ.createTerm());

                equationSystem.getEquation(bus2.getNum(), AcEquationType.BUS_TARGET_Q)
                        .orElseThrow()
                        .addTerm(dummyQ.<AcEquationType>createTerm()
                                .minus());

                // create an inactive dummy reactive power target equation set to zero that could be activated
                // on case of switch opening
                equationSystem.createEquation(branch, AcEquationType.DUMMY_TARGET_Q)
                        .addTerm(dummyQ.createTerm())
                        .setActive(!enabled); // inverted logic
            } else {
                // nothing to do in case of v1 and v2 are found, we just have to ensure
                // target v are equals.
            }

            boolean hasPhi1 = equationSystem.hasEquation(bus1.getNum(), AcEquationType.BUS_TARGET_PHI);
            boolean hasPhi2 = equationSystem.hasEquation(bus2.getNum(), AcEquationType.BUS_TARGET_PHI);
            if (!(hasPhi1 && hasPhi2)) {
                // create voltage angle coupling equation
                // alpha = phi1 - phi2
                equationSystem.createEquation(branch, AcEquationType.ZERO_PHI)
                        .addTerm(equationSystem.getVariable(bus1.getNum(), AcVariableType.BUS_PHI).createTerm())
                        .addTerm(equationSystem.getVariable(bus2.getNum(), AcVariableType.BUS_PHI).<AcEquationType>createTerm()
                                .minus())
                        .setActive(enabled);

                // add a dummy active power variable to both sides of the non impedant branch and with an opposite sign
                // to ensure we have the same number of equation and variables
                var dummyP = equationSystem.getVariable(branch.getNum(), AcVariableType.DUMMY_P);
                equationSystem.getEquation(bus1.getNum(), AcEquationType.BUS_TARGET_P)
                        .orElseThrow()
                        .addTerm(dummyP.createTerm());

                equationSystem.getEquation(bus2.getNum(), AcEquationType.BUS_TARGET_P)
                        .orElseThrow()
                        .addTerm(dummyP.<AcEquationType>createTerm()
                                .minus());

                // create an inactive dummy active power target equation set to zero that could be activated
                // on case of switch opening
                equationSystem.createEquation(branch, AcEquationType.DUMMY_TARGET_P)
                        .addTerm(dummyP.createTerm())
                        .setActive(!enabled); // inverted logic
            } else {
                throw new IllegalStateException("Cannot happen because only there is one slack bus per model");
            }
        }
    }

    protected static void createTransformerPhaseControlEquations(LfBranch branch, LfBus bus1, LfBus bus2, EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                                 boolean deriveA1, boolean deriveR1) {
        if (deriveA1) {
            EquationTerm<AcVariableType, AcEquationType> a1 = equationSystem.getVariable(branch.getNum(), AcVariableType.BRANCH_ALPHA1)
                    .createTerm();
            branch.setA1(a1);
            equationSystem.createEquation(branch, AcEquationType.BRANCH_TARGET_ALPHA1)
                    .addTerm(a1);
        }

        if (branch.isPhaseControlled()) {
            TransformerPhaseControl phaseControl = branch.getPhaseControl().orElseThrow();
            if (phaseControl.getMode() == Mode.CONTROLLER) {
                if (phaseControl.getUnit() == TransformerPhaseControl.Unit.A) {
                    throw new PowsyblException("Phase control in A is not yet supported");
                }

                EquationTerm<AcVariableType, AcEquationType> p = phaseControl.getControlledSide() == TwoSides.ONE
                        ? new ClosedBranchSide1ActiveFlowEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1)
                        : new ClosedBranchSide2ActiveFlowEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1);
                equationSystem.createEquation(branch, AcEquationType.branchTargetP(phaseControl.getControlledSide()))
                        .addTerm(p)
                        .setActive(false); // by default BRANCH_TARGET_ALPHA1 is active and the branch active power target inactive
            }
        }
    }

    protected static void createTransformerReactivePowerControlEquations(LfBranch branch, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        if (branch.isTransformerReactivePowerController()) {
            // constant R1 equation for sensitivities only
            EquationTerm<AcVariableType, AcEquationType> r1 = equationSystem.getVariable(branch.getNum(), AcVariableType.BRANCH_RHO1)
                    .createTerm();
            equationSystem.createEquation(branch, AcEquationType.BRANCH_TARGET_RHO1)
                    .addTerm(r1);
        }
    }

    public static void updateTransformerPhaseControlEquations(TransformerPhaseControl phaseControl, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        LfBranch controllerBranch = phaseControl.getControllerBranch();
        LfBranch controlledBranch = phaseControl.getControlledBranch();

        if (phaseControl.getMode() == Mode.CONTROLLER) {
            boolean controlEnabled = !controllerBranch.isDisabled() && !controlledBranch.isDisabled() && controllerBranch.isPhaseControlEnabled();

            // activate/de-activate phase control equation
            equationSystem.getEquation(controlledBranch.getNum(), AcEquationType.branchTargetP(phaseControl.getControlledSide()))
                    .orElseThrow()
                    .setActive(controlEnabled);

            // de-activate/activate constant A1 equation
            equationSystem.getEquation(controllerBranch.getNum(), AcEquationType.BRANCH_TARGET_ALPHA1)
                    .orElseThrow()
                    .setActive(!controlEnabled && !controllerBranch.isDisabled());
        } else {
            equationSystem.getEquation(controllerBranch.getNum(), AcEquationType.BRANCH_TARGET_ALPHA1)
                    .orElseThrow()
                    .setActive(!controllerBranch.isDisabled());
        }
    }

    private static void createTransformerVoltageControlEquations(LfBus bus, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        bus.getTransformerVoltageControl()
                .filter(voltageControl -> voltageControl.getMergeStatus() == VoltageControl.MergeStatus.MAIN)
                .ifPresent(voltageControl -> {
                    // add transformer ratio distribution equations
                    createR1DistributionEquations(voltageControl, equationSystem);

                    // we also create an equation per controller that will be used later to maintain R1 variable constant
                    for (LfBranch controllerBranch : voltageControl.getMergedControllerElements()) {
                        equationSystem.createEquation(controllerBranch, AcEquationType.BRANCH_TARGET_RHO1)
                                .addTerm(equationSystem.getVariable(controllerBranch.getNum(), AcVariableType.BRANCH_RHO1).createTerm());
                    }

                    updateTransformerVoltageControlEquations(voltageControl, equationSystem);
                });
    }

    public static void createR1DistributionEquations(TransformerVoltageControl voltageControl,
                                                     EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        // all the controller branches which are controlling voltage have the same r1
        createSharedValueDistributionEquations(voltageControl, equationSystem, AcVariableType.BRANCH_RHO1, AcVariableType.BUS_DISTR_RHO,
                AcEquationType.DISTR_RHO, AcEquationType.DISTR_RHO_ZERO);
    }

    static void updateTransformerVoltageControlEquations(TransformerVoltageControl voltageControl, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        updateRemoteVoltageControlEquations(voltageControl, equationSystem, AcEquationType.DISTR_RHO, AcEquationType.BRANCH_TARGET_RHO1, AcEquationType.DISTR_RHO_ZERO);
    }

    public static void recreateR1DistributionEquations(LfNetwork network, TransformerVoltageControl voltageControl,
                                                       EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        removeDistributionEquations(network, voltageControl, equationSystem, AcEquationType.DISTR_RHO, AcEquationType.DISTR_RHO_ZERO);
        createR1DistributionEquations(voltageControl, equationSystem);
        updateTransformerVoltageControlEquations(voltageControl, equationSystem);
    }

    private static void createShuntVoltageControlEquations(LfBus bus, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        bus.getShuntVoltageControl()
                .filter(voltageControl -> voltageControl.getMergeStatus() == VoltageControl.MergeStatus.MAIN)
                .ifPresent(voltageControl -> {
                    // add shunt distribution equations
                    createShuntSusceptanceDistributionEquations(voltageControl, equationSystem);

                    for (LfShunt controllerShunt : voltageControl.getMergedControllerElements()) {
                        // we also create an equation that will be used later to maintain B variable constant
                        // this equation is now inactive
                        equationSystem.createEquation(controllerShunt, AcEquationType.SHUNT_TARGET_B)
                                .addTerm(equationSystem.getVariable(controllerShunt.getNum(), AcVariableType.SHUNT_B).createTerm());
                    }

                    updateShuntVoltageControlEquations(voltageControl, equationSystem);
                });
    }

    public static void createShuntSusceptanceDistributionEquations(ShuntVoltageControl voltageControl,
                                                                   EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        // all the controller shunts which are controlling voltage have the same b
        createSharedValueDistributionEquations(voltageControl, equationSystem, AcVariableType.SHUNT_B, AcVariableType.BUS_DISTR_SHUNT_B,
                AcEquationType.DISTR_SHUNT_B, AcEquationType.DISTR_SHUNT_B_ZERO);
    }

    static void updateShuntVoltageControlEquations(ShuntVoltageControl voltageControl, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        updateRemoteVoltageControlEquations(voltageControl, equationSystem, AcEquationType.DISTR_SHUNT_B, AcEquationType.SHUNT_TARGET_B, AcEquationType.DISTR_SHUNT_B_ZERO);
    }

    public static void recreateShuntSusceptanceDistributionEquations(LfNetwork network, ShuntVoltageControl voltageControl,
                                                                     EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        removeDistributionEquations(network, voltageControl, equationSystem, AcEquationType.DISTR_SHUNT_B, AcEquationType.DISTR_SHUNT_B_ZERO);
        createShuntSusceptanceDistributionEquations(voltageControl, equationSystem);
        updateShuntVoltageControlEquations(voltageControl, equationSystem);
    }

    public static boolean isDeriveA1(LfBranch branch, AcEquationSystemCreationParameters creationParameters) {
        return branch.isPhaseController()
                || creationParameters.isForceA1Var() && branch.hasPhaseControllerCapability() && branch.isConnectedAtBothSides();
    }

    public static boolean isDeriveR1(LfBranch branch) {
        return branch.isVoltageController() || branch.isTransformerReactivePowerController();
    }

    protected void createImpedantBranch(LfBranch branch, LfBus bus1, LfBus bus2,
                                        EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        // effective equations, could be closed one or open one
        Evaluable p1 = null;
        Evaluable q1 = null;
        Evaluable p2 = null;
        Evaluable q2 = null;
        Evaluable i1 = null;
        Evaluable i2 = null;

        // closed equations, could be null because line already open on base case
        EquationTerm<AcVariableType, AcEquationType> closedP1 = null;
        EquationTerm<AcVariableType, AcEquationType> closedQ1 = null;
        SingleEquationTerm<AcVariableType, AcEquationType> closedI1 = null;
        EquationTerm<AcVariableType, AcEquationType> closedP2 = null;
        EquationTerm<AcVariableType, AcEquationType> closedQ2 = null;
        SingleEquationTerm<AcVariableType, AcEquationType> closedI2 = null;

        // open equations, could be null because only necessary if already open and never closed, or open during simulation
        EquationTerm<AcVariableType, AcEquationType> openP1 = null;
        EquationTerm<AcVariableType, AcEquationType> openQ1 = null;
        SingleEquationTerm<AcVariableType, AcEquationType> openI1 = null;
        EquationTerm<AcVariableType, AcEquationType> openP2 = null;
        EquationTerm<AcVariableType, AcEquationType> openQ2 = null;
        SingleEquationTerm<AcVariableType, AcEquationType> openI2 = null;

        boolean deriveA1 = isDeriveA1(branch, creationParameters);
        boolean deriveR1 = isDeriveR1(branch);
        if (bus1 != null && bus2 != null) {
            closedP1 = createClosedBranchSide1ActiveFlowEquationTerm(branch, bus1, bus2, deriveA1, deriveR1, equationSystem);
            closedQ1 = createClosedBranchSide1ReactiveFlowEquationTerm(branch, bus1, bus2, deriveA1, deriveR1, equationSystem);
            closedP2 = createClosedBranchSide2ActiveFlowEquationTerm(branch, bus1, bus2, deriveA1, deriveR1, equationSystem);
            closedQ2 = createClosedBranchSide2ReactiveFlowEquationTerm(branch, bus1, bus2, deriveA1, deriveR1, equationSystem);
            closedI1 = createClosedBranchSide1CurrentMagnitudeEquationTerm(branch, bus1, bus2, deriveA1, deriveR1, equationSystem);
            closedI2 = createClosedBranchSide2CurrentMagnitudeEquationTerm(branch, bus1, bus2, deriveA1, deriveR1, equationSystem);
            if (branch.isDisconnectionAllowedSide1()) {
                openP2 = new OpenBranchSide1ActiveFlowEquationTerm(branch, bus2, equationSystem.getVariableSet());
                openQ2 = new OpenBranchSide1ReactiveFlowEquationTerm(branch, bus2, equationSystem.getVariableSet());
                openI2 = new OpenBranchSide1CurrentMagnitudeEquationTerm(branch, bus2, equationSystem.getVariableSet());
            }
            if (branch.isDisconnectionAllowedSide2()) {
                openP1 = new OpenBranchSide2ActiveFlowEquationTerm(branch, bus1, equationSystem.getVariableSet());
                openQ1 = new OpenBranchSide2ReactiveFlowEquationTerm(branch, bus1, equationSystem.getVariableSet());
                openI1 = new OpenBranchSide2CurrentMagnitudeEquationTerm(branch, bus1, equationSystem.getVariableSet(), deriveR1);
            }
            p1 = closedP1;
            q1 = closedQ1;
            i1 = closedI1;
            p2 = closedP2;
            q2 = closedQ2;
            i2 = closedI2;
        } else if (bus1 != null) {
            openP1 = new OpenBranchSide2ActiveFlowEquationTerm(branch, bus1, equationSystem.getVariableSet());
            openQ1 = new OpenBranchSide2ReactiveFlowEquationTerm(branch, bus1, equationSystem.getVariableSet());
            openI1 = new OpenBranchSide2CurrentMagnitudeEquationTerm(branch, bus1, equationSystem.getVariableSet(), deriveR1);
            p1 = openP1;
            q1 = openQ1;
            i1 = openI1;
            p2 = EvaluableConstants.ZERO;
            q2 = EvaluableConstants.ZERO;
            i2 = EvaluableConstants.ZERO;
        } else if (bus2 != null) {
            openP2 = new OpenBranchSide1ActiveFlowEquationTerm(branch, bus2, equationSystem.getVariableSet());
            openQ2 = new OpenBranchSide1ReactiveFlowEquationTerm(branch, bus2, equationSystem.getVariableSet());
            openI2 = new OpenBranchSide1CurrentMagnitudeEquationTerm(branch, bus2, equationSystem.getVariableSet());
            p1 = EvaluableConstants.ZERO;
            q1 = EvaluableConstants.ZERO;
            i1 = EvaluableConstants.ZERO;
            p2 = openP2;
            q2 = openQ2;
            i2 = openI2;
        }

        createImpedantBranchEquations(branch, bus1, bus2, equationSystem,
                p1, q1, i1,
                p2, q2, i2,
                closedP1, closedQ1, closedI1,
                closedP2, closedQ2, closedI2,
                openP1, openQ1, openI1,
                openP2, openQ2, openI2);

        createGeneratorReactivePowerControlBranchEquation(branch, bus1, bus2, equationSystem, deriveA1, deriveR1);

        createTransformerPhaseControlEquations(branch, bus1, bus2, equationSystem, deriveA1, deriveR1);

        updateBranchEquations(branch);

        createTransformerReactivePowerControlEquations(branch, equationSystem);
    }

    protected void createDcBranchEquations(LfDcBranch dcBranch, LfDcBus dcBus1, LfDcBus dcBus2, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        // effective equations, could be closed one or open one (EvaluableConstants.ZERO)
        Evaluable p1 = null;
        Evaluable p2 = null;
        Evaluable i1 = null;
        Evaluable i2 = null;

        // We keep the same construction as impedant branch equations, we will implement equation updating later
        SingleEquationTerm<AcVariableType, AcEquationType> closedP1 = null;
        SingleEquationTerm<AcVariableType, AcEquationType> closedI1 = null;
        SingleEquationTerm<AcVariableType, AcEquationType> closedP2 = null;
        SingleEquationTerm<AcVariableType, AcEquationType> closedI2 = null;

        if (dcBus1 != null && dcBus2 != null) {
            if (!dcBus1.isGrounded()) {
                closedP1 = new ClosedDcBranchSide1PowerEquationTerm(dcBranch, dcBus1, dcBus2, equationSystem.getVariableSet());
                closedI1 = new ClosedDcBranchSide1CurrentEquationTerm(dcBranch, dcBus1, dcBus2, equationSystem.getVariableSet());

            }
            if (!dcBus2.isGrounded()) {
                closedP2 = new ClosedDcBranchSide2PowerEquationTerm(dcBranch, dcBus1, dcBus2, equationSystem.getVariableSet());
                closedI2 = new ClosedDcBranchSide2CurrentEquationTerm(dcBranch, dcBus1, dcBus2, equationSystem.getVariableSet());
            }
            p1 = closedP1;
            i1 = closedI1;
            p2 = closedP2;
            i2 = closedI2;
        } else {
            p1 = EvaluableConstants.ZERO;
            i1 = EvaluableConstants.ZERO;
            p2 = EvaluableConstants.ZERO;
            i2 = EvaluableConstants.ZERO;
        }

        createDcBranchEquations(dcBranch, dcBus1, dcBus2, equationSystem,
                p1, i1,
                p2, i2,
                closedP1, closedI1,
                closedP2, closedI2
        );
    }

    protected EquationTerm<AcVariableType, AcEquationType> createClosedBranchSide1ActiveFlowEquationTerm(LfBranch branch, LfBus bus1, LfBus bus2,
                                                                                                         boolean deriveA1, boolean deriveR1,
                                                                                                         EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        return new ClosedBranchSide1ActiveFlowEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1);
    }

    protected EquationTerm<AcVariableType, AcEquationType> createClosedBranchSide1ReactiveFlowEquationTerm(LfBranch branch, LfBus bus1, LfBus bus2,
                                                                                                           boolean deriveA1, boolean deriveR1,
                                                                                                           EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        return new ClosedBranchSide1ReactiveFlowEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1);
    }

    protected SingleEquationTerm<AcVariableType, AcEquationType> createClosedBranchSide1CurrentMagnitudeEquationTerm(LfBranch branch, LfBus bus1, LfBus bus2,
                                                                                                                     boolean deriveA1, boolean deriveR1,
                                                                                                                     EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        return new ClosedBranchSide1CurrentMagnitudeEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1);
    }

    protected EquationTerm<AcVariableType, AcEquationType> createClosedBranchSide2ActiveFlowEquationTerm(LfBranch branch, LfBus bus1, LfBus bus2,
                                                                                                         boolean deriveA1, boolean deriveR1,
                                                                                                         EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        return new ClosedBranchSide2ActiveFlowEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1);
    }

    protected EquationTerm<AcVariableType, AcEquationType> createClosedBranchSide2ReactiveFlowEquationTerm(LfBranch branch, LfBus bus1, LfBus bus2,
                                                                                                           boolean deriveA1, boolean deriveR1,
                                                                                                           EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        return new ClosedBranchSide2ReactiveFlowEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1);
    }

    protected SingleEquationTerm<AcVariableType, AcEquationType> createClosedBranchSide2CurrentMagnitudeEquationTerm(LfBranch branch, LfBus bus1, LfBus bus2,
                                                                                                                     boolean deriveA1, boolean deriveR1,
                                                                                                                     EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        return new ClosedBranchSide2CurrentMagnitudeEquationTerm(branch, bus1, bus2, equationSystem.getVariableSet(), deriveA1, deriveR1);
    }

    protected void createImpedantBranchEquations(LfBranch branch, LfBus bus1, LfBus bus2, EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                 Evaluable p1, Evaluable q1, Evaluable i1,
                                                 Evaluable p2, Evaluable q2, Evaluable i2,
                                                 EquationTerm<AcVariableType, AcEquationType> closedP1, EquationTerm<AcVariableType, AcEquationType> closedQ1,
                                                 SingleEquationTerm<AcVariableType, AcEquationType> closedI1,
                                                 EquationTerm<AcVariableType, AcEquationType> closedP2, EquationTerm<AcVariableType, AcEquationType> closedQ2,
                                                 SingleEquationTerm<AcVariableType, AcEquationType> closedI2,
                                                 EquationTerm<AcVariableType, AcEquationType> openP1, EquationTerm<AcVariableType, AcEquationType> openQ1,
                                                 SingleEquationTerm<AcVariableType, AcEquationType> openI1,
                                                 EquationTerm<AcVariableType, AcEquationType> openP2, EquationTerm<AcVariableType, AcEquationType> openQ2,
                                                 SingleEquationTerm<AcVariableType, AcEquationType> openI2) {
        if (closedP1 != null) {
            equationSystem.getEquation(bus1.getNum(), AcEquationType.BUS_TARGET_P).orElseThrow()
                    .addTerm(closedP1);
            branch.setClosedP1(closedP1);
        }
        if (openP1 != null) {
            equationSystem.getEquation(bus1.getNum(), AcEquationType.BUS_TARGET_P).orElseThrow()
                    .addTerm(openP1);
            branch.setOpenP1(openP1);
        }
        if (p1 != null) {
            branch.setP1(p1);
        }
        if (closedQ1 != null) {
            equationSystem.getEquation(bus1.getNum(), AcEquationType.BUS_TARGET_Q).orElseThrow()
                    .addTerm(closedQ1);
            branch.setClosedQ1(closedQ1);
        }
        if (openQ1 != null) {
            equationSystem.getEquation(bus1.getNum(), AcEquationType.BUS_TARGET_Q).orElseThrow()
                    .addTerm(openQ1);
            branch.setOpenQ1(openQ1);
        }
        if (q1 != null) {
            branch.setQ1(q1);
        }
        if (closedP2 != null) {
            equationSystem.getEquation(bus2.getNum(), AcEquationType.BUS_TARGET_P).orElseThrow()
                    .addTerm(closedP2);
            branch.setClosedP2(closedP2);
        }
        if (openP2 != null) {
            equationSystem.getEquation(bus2.getNum(), AcEquationType.BUS_TARGET_P).orElseThrow()
                    .addTerm(openP2);
            branch.setOpenP2(openP2);
        }
        if (p2 != null) {
            branch.setP2(p2);
        }
        if (closedQ2 != null) {
            equationSystem.getEquation(bus2.getNum(), AcEquationType.BUS_TARGET_Q).orElseThrow()
                    .addTerm(closedQ2);
            branch.setClosedQ2(closedQ2);
        }
        if (openQ2 != null) {
            equationSystem.getEquation(bus2.getNum(), AcEquationType.BUS_TARGET_Q).orElseThrow()
                    .addTerm(openQ2);
            branch.setOpenQ2(openQ2);
        }
        if (q2 != null) {
            branch.setQ2(q2);
        }

        if (closedI1 != null) {
            equationSystem.attach(closedI1);
            branch.setClosedI1(closedI1);
        }
        if (openI1 != null) {
            equationSystem.attach(openI1);
            branch.setOpenI1(openI1);
        }
        if (i1 != null) {
            branch.setI1(i1);
        }

        if (closedI2 != null) {
            equationSystem.attach(closedI2);
            branch.setClosedI2(closedI2);
        }
        if (openI2 != null) {
            equationSystem.attach(openI2);
            branch.setOpenI2(openI2);
        }
        if (i2 != null) {
            branch.setI2(i2);
        }
    }

    protected static void createDcBranchEquations(LfDcBranch dcBranch, LfDcBus dcBus1, LfDcBus dcBus2, EquationSystem<AcVariableType, AcEquationType> equationSystem,
                                                Evaluable p1, Evaluable i1,
                                                Evaluable p2, Evaluable i2,
                                                SingleEquationTerm<AcVariableType, AcEquationType> closedP1, SingleEquationTerm<AcVariableType, AcEquationType> closedI1,
                                                SingleEquationTerm<AcVariableType, AcEquationType> closedP2, SingleEquationTerm<AcVariableType, AcEquationType> closedI2) {
        if (closedI1 != null) {
            equationSystem.getEquation(dcBus1.getNum(), AcEquationType.DC_BUS_TARGET_I).orElseThrow()
                    .addTerm(closedI1);
        }
        if (i1 != null) {
            dcBranch.setI1(i1);
        }
        if (closedI2 != null) {
            equationSystem.getEquation(dcBus2.getNum(), AcEquationType.DC_BUS_TARGET_I).orElseThrow()
                    .addTerm(closedI2);
        }
        if (i2 != null) {
            dcBranch.setI2(i2);
        }

        if (closedP1 != null) {
            equationSystem.attach(closedP1);
        }
        if (p1 != null) {
            dcBranch.setP1(p1);
        }

        if (closedP2 != null) {
            equationSystem.attach(closedP2);
        }
        if (p2 != null) {
            dcBranch.setP2(p2);
        }
    }

    protected static void createVoltageSourceConverterEquations(LfVoltageSourceConverter converter, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        LfBus bus = converter.getBus1();
        LfDcBus dcBus1 = converter.getDcBus1();
        LfDcBus dcBus2 = converter.getDcBus2();

        // Create the equations corresponding to each control mode. Then, activate only the required one

        // in PCC mode, we add an equation to set Pac injected into the converter
        Equation<AcVariableType, AcEquationType> pPccEquation = equationSystem.createEquation(converter, AcEquationType.AC_CONV_TARGET_P_REF)
                .addTerm(equationSystem.getVariable(converter.getNum(), AcVariableType.CONV_P_AC)
                        .createTerm());

        // in droop mode, we add an equation enforcing U_dc = refVdc + k*(P - refP), coupling Pac and the DC voltage
        Equation<AcVariableType, AcEquationType> droopEquation = equationSystem.createEquation(converter, AcEquationType.ACDC_CONV_DC_DROOP)
                .addTerm(new ConverterDroopEquationTerm(converter, dcBus1, dcBus2, equationSystem.getVariableSet()));

        // in V mode, we add an equation to set V = v1 - v2 the voltage between the two dc buses connected to the converter
        EquationTerm<AcVariableType, AcEquationType> v1 = equationSystem.getVariable(dcBus1.getNum(), AcVariableType.DC_BUS_V)
                .createTerm();
        EquationTerm<AcVariableType, AcEquationType> v2 = equationSystem.getVariable(dcBus2.getNum(), AcVariableType.DC_BUS_V)
                .createTerm();
        Equation<AcVariableType, AcEquationType> vDcEquation = equationSystem.createEquation(converter, AcEquationType.DC_BUS_TARGET_V_REF)
                .addTerm(v1)
                .addTerm(v2.minus());

        AcEquationSystemUpdater.activateControlModeEquation(pPccEquation, droopEquation, vDcEquation, converter.getControlMode());

        // The converter add its power pAc in AC power balance
        // We choose the convention pAc > 0 if the converter inject power in DC Network.
        EquationTerm<AcVariableType, AcEquationType> pAc = equationSystem.getVariable(converter.getNum(), AcVariableType.CONV_P_AC).createTerm();
        converter.setCalculatedPac(pAc);
        equationSystem.getEquation(bus.getNum(), AcEquationType.BUS_TARGET_P).orElseThrow()
                .addTerm(pAc);

        // The converter add its reactive power qAc in AC reactive power balance
        EquationTerm<AcVariableType, AcEquationType> qAc = equationSystem.getVariable(converter.getNum(), AcVariableType.CONV_Q_AC).createTerm();
        converter.setCalculatedQac(qAc);
        equationSystem.getEquation(bus.getNum(), AcEquationType.BUS_TARGET_Q).orElseThrow()
                .addTerm(qAc);

        // DC current equations
        SingleEquationTerm<AcVariableType, AcEquationType> iConv1 = new ConverterDcCurrentEquationTerm(converter, dcBus1, dcBus2, dcBus1.getNominalV(), equationSystem.getVariableSet());
        SingleEquationTerm<AcVariableType, AcEquationType> iConv2 = new ConverterDcCurrentEquationTerm(converter, dcBus1, dcBus2, dcBus2.getNominalV(), equationSystem.getVariableSet()).minus();
        equationSystem.attach(iConv1);
        converter.setCalculatedIconv1(iConv1);
        equationSystem.attach(iConv2);
        converter.setCalculatedIconv2(iConv2);

        // The converter is injecting current Iconv into DcBus, so we add Iconv to current balance
        if (!dcBus1.isGrounded()) {
            equationSystem.getEquation(dcBus1.getNum(), AcEquationType.DC_BUS_TARGET_I).orElseThrow()
                    .addTerm(iConv1);
        }

        if (!dcBus2.isGrounded()) {
            equationSystem.getEquation(dcBus2.getNum(), AcEquationType.DC_BUS_TARGET_I).orElseThrow()
                    .addTerm(iConv2);
        }

        // If the converter controls vAc instead of Q
        if (converter.isVoltageRegulatorOn()) {
            equationSystem.getEquation(bus.getNum(), AcEquationType.BUS_TARGET_V).orElseThrow()
                    .setActive(true);
        } else {
            equationSystem.createEquation(converter, AcEquationType.AC_CONV_TARGET_Q_REF)
                    .addTerm(equationSystem.getVariable(converter.getNum(), AcVariableType.CONV_Q_AC)
                            .createTerm());
        }
    }

    static void updateBranchEquations(LfBranch branch) {
        if (!branch.isDisabled() && !branch.isZeroImpedance(LoadFlowModel.AC)) {
            if (branch.isConnectedSide1() && branch.isConnectedSide2()) {
                setActive(branch.getOpenP1(), false);
                setActive(branch.getOpenQ1(), false);
                setActive(branch.getClosedP1(), true);
                setActive(branch.getClosedQ1(), true);
                setActive(branch.getOpenP2(), false);
                setActive(branch.getOpenQ2(), false);
                setActive(branch.getClosedP2(), true);
                setActive(branch.getClosedQ2(), true);
                branch.getAdditionalOpenP1().forEach(openP1 -> setActive(openP1, false));
                branch.getAdditionalOpenQ1().forEach(openQ1 -> setActive(openQ1, false));
                branch.getAdditionalClosedP1().forEach(closedP1 -> setActive(closedP1, true));
                branch.getAdditionalClosedQ1().forEach(closedQ1 -> setActive(closedQ1, true));
                branch.getAdditionalOpenP2().forEach(openP2 -> setActive(openP2, false));
                branch.getAdditionalOpenQ2().forEach(openQ2 -> setActive(openQ2, false));
                branch.getAdditionalClosedP2().forEach(closedP2 -> setActive(closedP2, true));
                branch.getAdditionalClosedQ2().forEach(closedQ2 -> setActive(closedQ2, true));
            } else if (branch.isConnectedSide1() && !branch.isConnectedSide2()) {
                setActive(branch.getOpenP1(), true);
                setActive(branch.getOpenQ1(), true);
                setActive(branch.getClosedP1(), false);
                setActive(branch.getClosedQ1(), false);
                setActive(branch.getOpenP2(), false);
                setActive(branch.getOpenQ2(), false);
                setActive(branch.getClosedP2(), false);
                setActive(branch.getClosedQ2(), false);
                branch.getAdditionalOpenP1().forEach(openP1 -> setActive(openP1, true));
                branch.getAdditionalOpenQ1().forEach(openQ1 -> setActive(openQ1, true));
                branch.getAdditionalClosedP1().forEach(closedP1 -> setActive(closedP1, false));
                branch.getAdditionalClosedQ1().forEach(closedQ1 -> setActive(closedQ1, false));
                branch.getAdditionalOpenP2().forEach(openP2 -> setActive(openP2, false));
                branch.getAdditionalOpenQ2().forEach(openQ2 -> setActive(openQ2, false));
                branch.getAdditionalClosedP2().forEach(closedP2 -> setActive(closedP2, false));
                branch.getAdditionalClosedQ2().forEach(closedQ2 -> setActive(closedQ2, false));
            } else if (!branch.isConnectedSide1() && branch.isConnectedSide2()) {
                setActive(branch.getOpenP2(), true);
                setActive(branch.getOpenQ2(), true);
                setActive(branch.getClosedP2(), false);
                setActive(branch.getClosedQ2(), false);
                setActive(branch.getOpenP1(), false);
                setActive(branch.getOpenQ1(), false);
                setActive(branch.getClosedP1(), false);
                setActive(branch.getClosedQ1(), false);
                branch.getAdditionalOpenP1().forEach(openP1 -> setActive(openP1, false));
                branch.getAdditionalOpenQ1().forEach(openQ1 -> setActive(openQ1, false));
                branch.getAdditionalClosedP1().forEach(closedP1 -> setActive(closedP1, false));
                branch.getAdditionalClosedQ1().forEach(closedQ1 -> setActive(closedQ1, false));
                branch.getAdditionalOpenP2().forEach(openP2 -> setActive(openP2, true));
                branch.getAdditionalOpenQ2().forEach(openQ2 -> setActive(openQ2, true));
                branch.getAdditionalClosedP2().forEach(closedP2 -> setActive(closedP2, false));
                branch.getAdditionalClosedQ2().forEach(closedQ2 -> setActive(closedQ2, false));
            } else {
                setActive(branch.getOpenP1(), false);
                setActive(branch.getOpenQ1(), false);
                setActive(branch.getClosedP1(), false);
                setActive(branch.getClosedQ1(), false);
                setActive(branch.getOpenP2(), false);
                setActive(branch.getOpenQ2(), false);
                setActive(branch.getClosedP2(), false);
                setActive(branch.getClosedQ2(), false);
                branch.getAdditionalOpenP1().forEach(openP1 -> setActive(openP1, false));
                branch.getAdditionalOpenQ1().forEach(openQ1 -> setActive(openQ1, false));
                branch.getAdditionalClosedP1().forEach(closedP1 -> setActive(closedP1, false));
                branch.getAdditionalClosedQ1().forEach(closedQ1 -> setActive(closedQ1, false));
                branch.getAdditionalOpenP2().forEach(openP2 -> setActive(openP2, false));
                branch.getAdditionalOpenQ2().forEach(openQ2 -> setActive(openQ2, false));
                branch.getAdditionalClosedP2().forEach(closedP2 -> setActive(closedP2, false));
                branch.getAdditionalClosedQ2().forEach(closedQ2 -> setActive(closedQ2, false));
            }
        }
    }

    private static void createHvdcAcEmulationEquations(LfHvdc hvdc, EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        EquationTerm<AcVariableType, AcEquationType> p1 = null;
        EquationTerm<AcVariableType, AcEquationType> p2 = null;
        if (hvdc.getBus1() != null && hvdc.getBus2() != null && hvdc.isAcEmulation()) {
            p1 = new HvdcAcEmulationSide1ActiveFlowEquationTerm(hvdc, hvdc.getBus1(), hvdc.getBus2(), equationSystem.getVariableSet());
            p2 = new HvdcAcEmulationSide2ActiveFlowEquationTerm(hvdc, hvdc.getBus1(), hvdc.getBus2(), equationSystem.getVariableSet());
        } else {
            // nothing to do
        }

        if (p1 != null) {
            equationSystem.getEquation(hvdc.getBus1().getNum(), AcEquationType.BUS_TARGET_P)
                    .orElseThrow()
                    .addTerm(p1);
            hvdc.setP1(p1);
        }
        if (p2 != null) {
            equationSystem.getEquation(hvdc.getBus2().getNum(), AcEquationType.BUS_TARGET_P)
                    .orElseThrow()
                    .addTerm(p2);
            hvdc.setP2(p2);
        }
        AbstractEquationSystemUpdater.updateHvdcAcEmulationEquations(hvdc);
    }

    private void createImpedantBranchEquations(LfBranch branch,
                                               EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        branch.getAdditionalOpenP1().clear();
        branch.getAdditionalOpenQ1().clear();
        branch.getAdditionalClosedP1().clear();
        branch.getAdditionalClosedQ1().clear();
        branch.getAdditionalOpenP2().clear();
        branch.getAdditionalOpenQ2().clear();
        branch.getAdditionalClosedP2().clear();
        branch.getAdditionalClosedQ2().clear();

        // create zero and non zero impedance branch equations
        if (branch.isZeroImpedance(LoadFlowModel.AC)) {
            createNonImpedantBranch(branch, branch.getBus1(), branch.getBus2(), equationSystem, branch.isSpanningTreeEdge(LoadFlowModel.AC));
        } else {
            createImpedantBranch(branch, branch.getBus1(), branch.getBus2(), equationSystem);
        }
    }

    private void createBranchesEquations(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        for (LfBranch branch : network.getBranches()) {
            createImpedantBranchEquations(branch, equationSystem);
        }
    }

    private void createDcBranchesEquations(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        for (LfDcBranch dcBranch : network.getDcBranches()) {
            createDcBranchEquations(dcBranch, dcBranch.getDcBus1(), dcBranch.getDcBus2(), equationSystem);
        }
    }

    private void createVoltageSourceConvertersEquations(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        for (LfVoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            createVoltageSourceConverterEquations(converter, equationSystem);
        }
    }

    private List<EquationTerm<AcVariableType, AcEquationType>> createActiveInjectionTerms(LfBus bus,
                                                                                          VariableSet<AcVariableType> variableSet) {
        List<EquationTerm<AcVariableType, AcEquationType>> terms = new ArrayList<>();
        for (LfBranch branch : bus.getBranches()) {
            if (branch.isZeroImpedance(LoadFlowModel.AC)) {
                if (branch.isSpanningTreeEdge(LoadFlowModel.AC)) {
                    EquationTerm<AcVariableType, AcEquationType> p = variableSet.getVariable(branch.getNum(), AcVariableType.DUMMY_P).createTerm();
                    if (branch.getBus2() == bus) {
                        p = p.minus();
                    }
                    terms.add(p);
                }
            } else {
                boolean deriveA1 = isDeriveA1(branch, creationParameters);
                boolean deriveR1 = isDeriveR1(branch);
                EquationTerm<AcVariableType, AcEquationType> p;
                EquationTerm<AcVariableType, AcEquationType> openP = null;
                if (branch.getBus1() == bus) {
                    LfBus otherSideBus = branch.getBus2();
                    if (otherSideBus != null) {
                        p = new ClosedBranchSide1ActiveFlowEquationTerm(branch, bus, otherSideBus, variableSet, deriveA1, deriveR1);
                        branch.addAdditionalClosedP1(p);
                        if (branch.isDisconnectionAllowedSide2()) {
                            openP = new OpenBranchSide2ActiveFlowEquationTerm(branch, bus, variableSet);
                            branch.addAdditionalOpenP1(openP);
                        }
                    } else {
                        p = new OpenBranchSide2ActiveFlowEquationTerm(branch, bus, variableSet);
                        branch.addAdditionalOpenP1(p);
                    }
                } else {
                    LfBus otherSideBus = branch.getBus1();
                    if (otherSideBus != null) {
                        p = new ClosedBranchSide2ActiveFlowEquationTerm(branch, otherSideBus, bus, variableSet, deriveA1, deriveR1);
                        branch.addAdditionalClosedP2(p);
                        if (branch.isDisconnectionAllowedSide1()) {
                            openP = new OpenBranchSide1ActiveFlowEquationTerm(branch, bus, variableSet);
                            branch.addAdditionalOpenP2(openP);
                        }
                    } else {
                        p = new OpenBranchSide1ActiveFlowEquationTerm(branch, bus, variableSet);
                        branch.addAdditionalOpenP2(p);
                    }
                }
                terms.add(p);
                if (openP != null) {
                    terms.add(openP);
                }
            }
        }
        return terms;
    }

    /**
     * Create equations specific for the multi-slack bus case.
     * As the active power balance is disabled for these buses, we need to add a new equation connecting the slack buses active power.
     * The equation ensures, for each slack bus (except the first one):
     * branchInjectionAtSlackBus - branchInjectionAtFirstSlackBus = generatorLoadInjectionAtSlackBus - generatorLoadInjectionAtFirstSlackBus
     */
    private void createMultipleSlackBusesEquations(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        // In case of AC-DC load flow, there might be several synchronous component in the LfNetwork.
        // As active power mismatch at slack buses is processed by each synchronous component individually, we must
        // create equations for each synchronous component individually.
        // In case of a classic load flow (with only AC components), this loop will therefore have only one iteration.
        for (LfSynchronousNetwork lfScNetwork : network.getSynchronousNetworks()) {

            List<LfBus> slackBuses = lfScNetwork.getSlackBuses();
            if (slackBuses.size() > 1) {
                LfBus firstSlackBus = slackBuses.get(0);
                for (int i = 1; i < slackBuses.size(); i++) {
                    LfBus slackBus = slackBuses.get(i);
                    // example for 3 slack buses
                    // target_p2 - target_p1 = slack_p2 - slack_p1
                    // target_p3 - target_p1 = slack_p3 - slack_p1
                    equationSystem.createEquation(slackBus, AcEquationType.BUS_DISTR_SLACK_P)
                            .addTerms(createActiveInjectionTerms(firstSlackBus, equationSystem.getVariableSet()).stream()
                                    .map(EquationTerm::minus)
                                    .toList())
                            .addTerms(createActiveInjectionTerms(slackBus, equationSystem.getVariableSet()));
                    // to update open/close terms activation
                    for (LfBranch branch : slackBus.getBranches()) {
                        updateBranchEquations(branch);
                    }
                }
            }
        }
    }

    protected void create(EquationSystem<AcVariableType, AcEquationType> equationSystem) {
        createBusesEquations(equationSystem);
        createMultipleSlackBusesEquations(equationSystem);
        createBranchesEquations(equationSystem);
        createDcBusesEquations(equationSystem);
        createDcBranchesEquations(equationSystem);
        createVoltageSourceConvertersEquations(equationSystem);
        for (LfHvdc hvdc : network.getHvdcs()) {
            createHvdcAcEmulationEquations(hvdc, equationSystem);
        }

        createVoltageControlEquations(equationSystem);

        EquationSystemPostProcessor.findAll().forEach(pp -> pp.onCreate(equationSystem));

        network.addListener(LfNetworkListenerTracer.trace(new AcEquationSystemUpdater(equationSystem, creationParameters)));
    }

    public EquationSystem<AcVariableType, AcEquationType> create() {
        EquationSystem<AcVariableType, AcEquationType> equationSystem = new EquationSystem<>(AcEquationType.class, network);
        create(equationSystem);
        return equationSystem;
    }
}
