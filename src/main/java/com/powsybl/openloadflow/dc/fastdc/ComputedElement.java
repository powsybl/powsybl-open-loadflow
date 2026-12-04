/**
 * Copyright (c) 2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.dc.fastdc;

import com.powsybl.action.GeneratorAction;
import com.powsybl.action.HvdcAction;
import com.powsybl.action.LoadAction;
import com.powsybl.action.PhaseTapChangerTapPositionAction;
import com.powsybl.action.SwitchAction;
import com.powsybl.action.TerminalsConnectionAction;
import com.powsybl.commons.PowsyblException;
import com.powsybl.math.matrix.DenseMatrix;
import com.powsybl.math.matrix.Matrix;
import com.powsybl.openloadflow.dc.DcLoadFlowContext;
import com.powsybl.openloadflow.dc.equations.AbstractClosedBranchDcFlowEquationTerm;
import com.powsybl.openloadflow.dc.equations.DcApproximationType;
import com.powsybl.openloadflow.dc.equations.DcEquationSystemCreationParameters;
import com.powsybl.openloadflow.dc.equations.DcEquationType;
import com.powsybl.openloadflow.dc.equations.DcVariableType;
import com.powsybl.openloadflow.equations.Equation;
import com.powsybl.openloadflow.equations.EquationSystem;
import com.powsybl.openloadflow.equations.EquationTerm;
import com.powsybl.openloadflow.graph.GraphConnectivity;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfElement;
import com.powsybl.openloadflow.network.PiModel;
import com.powsybl.openloadflow.network.TapPositionChange;
import com.powsybl.openloadflow.network.action.AbstractLfBranchAction;
import com.powsybl.openloadflow.network.action.AbstractLfTapChangerAction;
import com.powsybl.openloadflow.network.action.LfAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 * @author Gaël Macherel {@literal <gael.macherel@artelys.com>}
 */
public interface ComputedElement {

    Logger LOGGER = LoggerFactory.getLogger(ComputedElement.class);

    int getComputedElementIndex();

    void setComputedElementIndex(int index);

    int getLocalIndex();

    void setLocalIndex(int index);

    double getAlphaForWoodburyComputation();

    void setAlphaForWoodburyComputation(double alphaForPostContingencyStates);

    /**
     * The network element whose coupling between {@link #getBus1()} and {@link #getBus2()} is modified: a branch, or an
     * HVDC line in AC emulation whose droop law couples its two buses like a virtual branch. Elements sharing the same
     * network element share the same +1/-1 right-hand side column.
     */
    LfElement getLfElement();

    LfBus getBus1();

    LfBus getBus2();

    int getPh1VarRow();

    int getPh2VarRow();

    /**
     * The side 1 active power flow equation term of the coupling, used to evaluate the flow through the element.
     */
    EquationTerm<DcVariableType, DcEquationType> getEquation();

    void applyToConnectivity(GraphConnectivity<LfBus, LfBranch> connectivity);

    /**
     * Set the indexes of the computed elements in the +1-1 rhs, used in Woodbury calculations.
     * The indexes depend on the number of distinct branches affected by the elements.
     * Those affecting the same branch share the same +1-1 rhs column.
     */
    static void setComputedElementIndexes(Collection<? extends ComputedElement> elements) {
        AtomicInteger index = new AtomicInteger(0);
        Map<LfElement, Integer> elementsToRhsIndex = new HashMap<>();
        for (ComputedElement element : elements) {
            Integer elementIndex = elementsToRhsIndex.computeIfAbsent(element.getLfElement(), lfElement -> index.getAndIncrement());
            element.setComputedElementIndex(elementIndex);
        }
    }

    static void setLocalIndexes(Collection<? extends ComputedElement> elements) {
        int index = 0;
        for (ComputedElement element : elements) {
            element.setLocalIndex(index++);
        }
    }

    /**
     * Fills the right hand side with +1/-1 to model a branch (or HVDC AC emulation coupling) contingency or action.
     */
    private static void fillRhs(EquationSystem<DcVariableType, DcEquationType> equationSystem, Collection<? extends ComputedElement> computedElements, Matrix rhs) {
        for (ComputedElement element : computedElements) {
            LfBus bus1 = element.getBus1();
            LfBus bus2 = element.getBus2();
            if (bus1 == null || bus2 == null) {
                continue;
            }
            if (bus1.isSlack()) {
                Equation<DcVariableType, DcEquationType> p = equationSystem.getEquation(bus2.getNum(), DcEquationType.BUS_TARGET_P).orElseThrow(IllegalStateException::new);
                rhs.set(p.getColumn(), element.getComputedElementIndex(), -1);
            } else if (bus2.isSlack()) {
                Equation<DcVariableType, DcEquationType> p = equationSystem.getEquation(bus1.getNum(), DcEquationType.BUS_TARGET_P).orElseThrow(IllegalStateException::new);
                rhs.set(p.getColumn(), element.getComputedElementIndex(), 1);
            } else {
                Equation<DcVariableType, DcEquationType> p1 = equationSystem.getEquation(bus1.getNum(), DcEquationType.BUS_TARGET_P).orElseThrow(IllegalStateException::new);
                Equation<DcVariableType, DcEquationType> p2 = equationSystem.getEquation(bus2.getNum(), DcEquationType.BUS_TARGET_P).orElseThrow(IllegalStateException::new);
                rhs.set(p1.getColumn(), element.getComputedElementIndex(), 1);
                rhs.set(p2.getColumn(), element.getComputedElementIndex(), -1);
            }
        }
    }

    static DenseMatrix initRhs(EquationSystem<DcVariableType, DcEquationType> equationSystem, Collection<? extends ComputedElement> elements) {
        // the number of columns of the rhs equals the number of distinct network elements affected by the computed elements
        // those affecting the same network element share the same column
        int columnCount = (int) elements.stream().map(ComputedElement::getLfElement).filter(Objects::nonNull).distinct().count();
        // otherwise, defining the rhs matrix will result in integer overflow
        int equationCount = equationSystem.getIndex().getColumnCount();
        int maxElements = Integer.MAX_VALUE / (equationCount * Double.BYTES);
        if (columnCount > maxElements) {
            throw new PowsyblException("Too many elements " + columnCount
                    + ", maximum is " + maxElements + " for a system with " + equationCount + " equations");
        }
        DenseMatrix rhs = new DenseMatrix(equationCount, columnCount);
        fillRhs(equationSystem, elements, rhs);
        return rhs;
    }

    static DenseMatrix calculateElementsStates(DcLoadFlowContext loadFlowContext, Collection<? extends ComputedElement> computedElements) {
        DenseMatrix elementsStates = initRhs(loadFlowContext.getEquationSystem(), computedElements); // rhs with +1 -1 on computed elements
        loadFlowContext.getJacobianMatrix().solveTransposed(elementsStates);
        return elementsStates;
    }

    static Map<LfAction, List<ComputedElement>> createActionElementsIndexByLfAction(Map<String, LfAction> lfActionById, EquationSystem<DcVariableType, DcEquationType> equationSystem,
                                                                                    DcEquationSystemCreationParameters creationParameters) {
        Map<LfAction, List<ComputedElement>> computedElements = lfActionById.values().stream()
            .flatMap(lfAction -> computeActionElementsIndexByLfAction(lfAction, equationSystem, creationParameters))
            .filter(e -> e.getValue().stream().filter(b -> b.getEquation() == null).findAny().isEmpty())
            .collect(Collectors.toMap(
                Map.Entry::getKey,
                Map.Entry::getValue,
                (existing, replacement) -> existing,
                LinkedHashMap::new
            ));
        ComputedElement.setComputedElementIndexes(computedElements.values().stream().flatMap(Collection::stream).toList());
        return computedElements;
    }

    private static Stream<Map.Entry<LfAction, List<ComputedElement>>> computeActionElementsIndexByLfAction(LfAction lfAction,
                                                                                                    EquationSystem<DcVariableType, DcEquationType> equationSystem,
                                                                                                    DcEquationSystemCreationParameters creationParameters) {
        List<ComputedElement> elements = new ArrayList<>();
        switch (lfAction.getType()) {
            case SwitchAction.NAME, TerminalsConnectionAction.NAME -> {
                AbstractLfBranchAction<?> lfBranchAction = (AbstractLfBranchAction<?>) lfAction;
                if (!lfBranchAction.getEnabledBranches().isEmpty()) {
                    elements.addAll(lfBranchAction.getEnabledBranches().stream().map(b -> ComputedSwitchBranchElement.create(b, true, equationSystem)).toList());
                } else if (!lfBranchAction.getDisabledBranches().isEmpty()) {
                    elements.addAll(lfBranchAction.getDisabledBranches().stream().map(b -> ComputedSwitchBranchElement.create(b, false, equationSystem)).toList());
                }
            }
            case PhaseTapChangerTapPositionAction.NAME -> {
                TapPositionChange change = ((AbstractLfTapChangerAction<?>) lfAction).getChange();
                // a pure phase shift (no impedance/ratio change) does not modify the branch power and is fully
                // handled through the target vector: it must not produce a Woodbury element, otherwise its
                // diagonal term (1 / (oldPower - newPower)) would be infinite and corrupt the alpha solve
                if (changesBranchPower(change, creationParameters)) {
                    elements.add(new ComputedTapPositionChangeElement(change, equationSystem));
                }
            }
            case GeneratorAction.NAME -> { /* generator actions modify the target vector, they produce no Woodbury elements */ }
            case LoadAction.NAME -> { /* load actions modify the target vector, they produce no Woodbury elements */ }
            case HvdcAction.NAME -> { /* HVDC set point actions modify the target vector, they produce no Woodbury elements */ }
            default -> throw new IllegalStateException("Only tap position change and branch enabling/disabling are supported in WoodburyDcSecurityAnalysis");
        }
        if (elements.isEmpty()) {
            return Stream.empty();
        }
        return Stream.of(Map.entry(lfAction, elements));
    }

    /**
     * Returns true if the tap position change modifies the branch power. The Woodbury element built for such a change
     * has a diagonal term {@code 1 / (oldPower - newPower)} (see {@link WoodburyEngine}), so it must only be created
     * when the power actually changes, otherwise that term is infinite and corrupts the alpha solve. The power is
     * evaluated with the exact same inputs as the diagonal, i.e. through
     * {@link AbstractClosedBranchDcFlowEquationTerm#computePower} with the configured DC approximation type and
     * transformer ratio usage: depending on those, the power ignores the resistance (IGNORE_R) or the first side ratio
     * (transformer ratio not used), so comparing the pi model resistance, reactance and ratio directly would wrongly
     * flag as power changes some tap changes that leave the power unchanged (e.g. a pure phase shift, but also a
     * resistance-only change in IGNORE_R).
     */
    private static boolean changesBranchPower(TapPositionChange change, DcEquationSystemCreationParameters creationParameters) {
        PiModel oldPiModel = change.getBranch().getPiModel();
        PiModel newPiModel = change.getNewPiModel();
        boolean useTransformerRatio = creationParameters.isUseTransformerRatio();
        DcApproximationType dcApproximationType = creationParameters.getDcApproximationType();
        return AbstractClosedBranchDcFlowEquationTerm.computePower(useTransformerRatio, dcApproximationType, oldPiModel)
                != AbstractClosedBranchDcFlowEquationTerm.computePower(useTransformerRatio, dcApproximationType, newPiModel);
    }
}
