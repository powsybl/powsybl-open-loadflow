package com.powsybl.openloadflow.equations;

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

    private final VariablePairing<V, E> variablePairing;

    private final Map<Integer, List<Equation<V, E>>> allSortedEquationsMap;

    public FixedEquationSystemIndex(EquationSystem<V, E> equationSystem, VariablePairing<V, E> variablePairing) {
        super(equationSystem);
        this.variablePairing = variablePairing;
        this.allSortedEquationsMap = new TreeMap<>();
    }

    public VariablePairing<V, E> getVariablePairing() {
        return variablePairing;
    }

    @Override
    protected void addEquation(SingleEquation<V, E> equation) {
        sortedSetSingleEquationsToSolve.add(equation);
        for (SingleEquationTerm<V, E> term : equation.getTerms()) {
            if (term.isActive()) {
                addTerm(term);
            }
        }
    }


    @Override
    protected void updateVariablesToFind() {
        sortedVariablesToFind = sortedMapVariablesToFindRefCount.keySet().stream().sorted().toList();
        elementCount = equationSystem.getElementCount(variablePairing.getBlockIndexingElementType());
        rowCount = 0;
        List<Variable<V>> variablesToProcess = new ArrayList<>(sortedVariablesToFind);
        for (int element = 0; element < elementCount; element++) {
            for (V variableType : variablePairing.getVariablesToSortInBlockIndexing()) {
                Variable<V> v = equationSystem.getVariable(element, variableType);
                v.setRow(rowCount++);
                variablesToProcess.remove(v);
            }
        }
        for (Variable<V> v : variablesToProcess) {
            v.setRow(rowCount++);
        }
        sortedVariablesToFind = sortedMapVariablesToFindRefCount.keySet().stream().sorted(Comparator.comparingInt(Variable::getRow)).toList();
        variablesIndexValid = true;
        LOGGER.debug("Fixed variables index updated ({} rows)", rowCount);
    }

    @Override
    protected void updateEquationsToSolve() {
        sortedSingleEquationsToSolve = sortedSetSingleEquationsToSolve.stream().toList();

        super.updateEquationsToSolve();
        allSortedEquationsMap.clear();
        columnCount = 0;
        for (Variable<V> v : sortedVariablesToFind) {
            int column = v.getRow(); // Pairing the column to the same variable row
            Set<Pair<E, Integer>> equationsInfo = variablePairing.getAlternativeEquations(v);
            for (Pair<E, Integer> eqInfo : equationsInfo) {
                Equation<V, E> eq = equationSystem.getEquation(eqInfo.getRight(), eqInfo.getLeft()).orElseThrow();
                eq.setColumn(column);
                allSortedEquationsMap.computeIfAbsent(column, k -> new ArrayList<>()).add(eq);
            }
            columnCount++;
        }
        equationsIndexValid = true;
        LOGGER.debug("Fixed equations index updated ({} columns)", columnCount);
    }

    public Map<Integer, List<Equation<V, E>>> getAllSortedEquationsMap() {
        return allSortedEquationsMap;
    }
}
