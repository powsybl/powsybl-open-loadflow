package com.powsybl.na.equations;

import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * An index that lists all the equations (it is different than EquationSystemIndex because it can store all equations
 * even inactive ones and multiple equations can be associated to the same column)
 *
 * @author Sylvestre Prabakaran {@literal <sylvestre.prabakaran at rte-france.com>}
 */
public class FixedEquationSystemIndex<V extends Enum<V> & Quantity, E extends Enum<E> & Quantity>
        extends EquationSystemIndex<V, E> {

    private static final Logger LOGGER = LoggerFactory.getLogger(EquationSystemIndex.class);

    private int elementCount;

    public final VariablePairing<V, E> variablePairing; // TO DO REMOVE public

    private final Map<Integer, List<Equation<V, E>>> allSortedEquationsMap;

    private final Set<Variable<V>> deactivatedVariables;

    protected boolean fixedVariablesIndexValid = false;

    protected boolean fixedEquationsIndexValid = false;

    @Override
    public void onEquationChange(SingleEquation<V, E> equation, EquationEventType eventType) {
        super.onEquationChange(equation, eventType);
        switch (eventType) {
            case EQUATION_REMOVED, EQUATION_CREATED:
                fixedEquationsIndexValid = false;
                fixedVariablesIndexValid = false;
                variablePairing.invalidatePairing();
                notifyEquationIndexOrderChange();
                break;
        }
    }

    public FixedEquationSystemIndex(EquationSystem<V, E> equationSystem, VariablePairing<V, E> variablePairing) {
        super(equationSystem);
        this.variablePairing = variablePairing;
        this.allSortedEquationsMap = new TreeMap<>();
        this.deactivatedVariables = new HashSet<>();
        this.elementCount = 0;
    }

    @Override
    protected void updateVariablesToFind() {
        if (!variablesIndexValid) {
            sortedVariablesToFind = sortedMapVariablesToFindRefCount.keySet().stream().toList();
            variablesIndexValid = true;
        }
        if (!fixedVariablesIndexValid) {
            deactivatedVariables.clear();
            elementCount = equationSystem.getElementCount(variablePairing.getBlockIndexingElementType());
            rowCount = 0;
            Set<Variable<V>> variablesToProcess = new HashSet<>(equationSystem.getVariableSet().getVariables());
            // First storing every deactivated variables (to replace them by identity in the fixed Jacobian matrix)
            deactivatedVariables.addAll(variablesToProcess);
            deactivatedVariables.removeAll(sortedMapVariablesToFindRefCount.keySet());
            // Then attributing a row to all variables (even inactive ones)
            for (int element = 0; element < elementCount; element++) {
                for (V variableType : variablePairing.getVariablesToSortInBlockIndexing()) {
                    Variable<V> v = equationSystem.getVariable(element, variableType);
                    variablesToProcess.remove(v);
                    v.setRow(rowCount++);
                }
            }
            for (Variable<V> v : variablesToProcess) {
                v.setRow(rowCount++);
            }
            // Sorted variables to find stores only the active variables (as the classic EquationSystemIndex)
            sortedVariablesToFind = sortedMapVariablesToFindRefCount.keySet().stream().sorted(Comparator.comparingInt(Variable::getRow)).toList();
            notifyEquationIndexOrderChange();
            variablesIndexValid = true;
            fixedVariablesIndexValid = true;
            LOGGER.debug("Fixed variables index updated ({} rows)", rowCount);
        }
    }

    @Override
    protected void deactivateEquation(SingleEquation<V, E> equation) {
        // do nothing (overrides equation column resetting of EquationSystemIndex)
    }

    @Override
    protected void activateVariable(Variable<V> variable) {
        deactivatedVariables.remove(variable);
    }

    @Override
    protected void deactivateVariableRow(Variable<V> variable) {
        // overrides variable row resetting of EquationSystemIndex
        deactivatedVariables.add(variable);
    }

    public Set<Variable<V>> getDeactivatedVariables() {
        return deactivatedVariables;
    }

    @Override
    protected void updateEquationsToSolve() {
        if (!equationsIndexValid) {
            sortedSingleEquationsToSolve = sortedSetSingleEquationsToSolve.stream().toList();
            equationsIndexValid = true;
        }
        if (!fixedEquationsIndexValid) {
            sortedEquationArraysToSolve = equationSystem.getEquationArrays().stream().toList(); // all equation arrays are always considered active
            allSortedEquationsMap.clear();
            columnCount = 0;
            for (Variable<V> v : equationSystem.getVariableSet().getVariables()) {
                int column = v.getRow(); // Pairing the column to the same variable row
                Set<Pair<E, Integer>> equationsInfo = variablePairing.getAlternativeEquations(v);
                for (Pair<E, Integer> eqInfo : equationsInfo) {
                    Equation<V, E> eq = equationSystem.getEquation(eqInfo.getRight(), eqInfo.getLeft()).orElseThrow();
                    eq.setColumn(column);
                    allSortedEquationsMap.computeIfAbsent(column, k -> new ArrayList<>()).add(eq);
                }
                columnCount++;
            }
            notifyEquationIndexOrderChange();
            fixedEquationsIndexValid = true;
            LOGGER.info("Fixed equations index updated ({} columns)", columnCount);
        }
    }

    @Override
    public Equation<V, E> getEquationAtColumn(int column) {
        update();
        return allSortedEquationsMap.get(column).stream().filter(Equation::isActive).findFirst().orElse(null);
    }

    public Map<Integer, List<Equation<V, E>>> getAllSortedEquationsMap() {
        return allSortedEquationsMap;
    }
}
