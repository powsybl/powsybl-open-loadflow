package com.powsybl.openloadflow.equations;

import com.google.common.base.Stopwatch;
import com.powsybl.math.matrix.MatrixFactory;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.powsybl.openloadflow.util.Markers.PERFORMANCE_MARKER;

public class FixedJacobianMatrix<V extends Enum<V> & Quantity, E extends Enum<E> & Quantity> extends JacobianMatrix<V, E> {

    private final VariablePairing<V, E> variablePairing;

    private final FixedEquationSystemIndex<V, E> fixedEquationSystemIndex;

    public FixedJacobianMatrix(EquationSystem<V, E> equationSystem, MatrixFactory matrixFactory) {
        super(equationSystem, matrixFactory, true);
        this.fixedEquationSystemIndex = (FixedEquationSystemIndex<V, E>) equationSystem.getIndex(); // TO DO better way ??
        this.variablePairing = fixedEquationSystemIndex.getVariablePairing();
    }

    protected void initDer() {
        Stopwatch stopwatch = Stopwatch.createStarted();

        // Computing all derivatives (even the inactive ones)
        // but without filling any matrix, just initializing all caches and saving matrix element indices and rows
        for (SingleEquation<V, E> eq : equationSystem.getEquations()) {
            eq.der((variable, value, matrixElementIndex) -> 0);
        }
        for (EquationArray<V, E> eqArray : equationSystem.getEquationArrays()) {
            eqArray.der(null, true, true);
        }

        createFixedJacobianMatrix();
        updateDer(true);
        LOGGER.debug(PERFORMANCE_MARKER, "Full Jacobian matrix built in {} us", stopwatch.elapsed(TimeUnit.MICROSECONDS));
    }

    private void createFixedJacobianMatrix() {
        int rowCount = equationSystem.getIndex().getRowCount();
        int columnCount = equationSystem.getIndex().getColumnCount();
        int estimatedNonZeroValueCount = rowCount * 3;
        matrix = matrixFactory.create(rowCount, columnCount, estimatedNonZeroValueCount);

        // Pairing equations;
        for (Variable<V> v : equationSystem.getIndex().getSortedVariablesToFind()) {
            int column = v.getRow(); // Pairing the column to the same variable row
            List<Equation<V, E>> equations = variablePairing.getAlternativeEquations(v);
            for (Equation<V, E> eq : equations) {
                // Replacing matrix element indexes (equivalent to replacing one column to another place of the matrix)
                int[] oldMatrixElementIndices = eq.getMatrixElementIndices();
                int[] variableRows = eq.getVariableRowIndices();
                int[] newMatrixElementIndices = new int[oldMatrixElementIndices.length];
                for (int i = 0; i < oldMatrixElementIndices.length; i++) {
                    int newMatrixElementIndex = matrix.addAndGetIndex(variableRows[i], column, 0);
                    newMatrixElementIndices[i] = newMatrixElementIndex;
                }
                eq.replaceMatrixElementIndices(newMatrixElementIndices);
            }
        }
    }
}
