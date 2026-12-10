package com.powsybl.na.equations;

import com.google.common.base.Stopwatch;
import com.powsybl.math.matrix.Matrix;
import com.powsybl.math.matrix.MatrixFactory;
import gnu.trove.map.TIntIntMap;
import gnu.trove.map.hash.TIntIntHashMap;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.powsybl.na.commons.Markers.PERFORMANCE_MARKER;

public class FixedJacobianMatrix<V extends Enum<V> & Quantity, E extends Enum<E> & Quantity> extends JacobianMatrix<V, E> {

    private final FixedEquationSystemIndex<V, E> fixedEquationSystemIndex;

    private final TIntIntMap identityMatrixElementIndices;

    public FixedJacobianMatrix(EquationSystem<V, E> equationSystem, MatrixFactory matrixFactory) {
        super(equationSystem, matrixFactory, true);
        this.fixedEquationSystemIndex = (FixedEquationSystemIndex<V, E>) equationSystem.getIndex(); // FixedJacobianMatrix can only work if the index is a FixedEquationSystemIndex
        this.identityMatrixElementIndices = new TIntIntHashMap();
    }

    // Changing status update compared to JacobianMatrix, only equation index order change can trigger a Status.STRUCTURE_CHANGE
    @Override
    public void onEquationChange(SingleEquation<V, E> equation, ChangeType changeType) {
        updateStatus(Status.VALUES_AND_ZEROS_INVALID);
    }

    @Override
    public void onVariableChange(Variable<V> variable, ChangeType changeType) {
        updateStatus(Status.VALUES_AND_ZEROS_INVALID);
    }

    @Override
    public void onEquationArrayChange(EquationArray<V, E> equationArray, ChangeType changeType) {
        updateStatus(Status.VALUES_AND_ZEROS_INVALID);
    }

    @Override
    public void onEquationTermArrayChange(EquationTermArray<V, E> equationTermArray, int termNum, ChangeType changeType) {
        updateStatus(Status.VALUES_AND_ZEROS_INVALID);
    }

    @Override
    protected void initDer() {
        Stopwatch stopwatch = Stopwatch.createStarted();
        int rowCount = equationSystem.getIndex().getRowCount();
        // Computing all derivatives (even the inactive ones)
        // but without filling any matrix, just initializing all caches and saving matrix element indices and rows
        for (SingleEquation<V, E> eq : equationSystem.getEquations()) {
            eq.der((variable, value, matrixElementIndex) -> 0);
        }
        for (EquationArray<V, E> eqArray : equationSystem.getEquationArrays()) {
            eqArray.invalidateEquationDerivativeStructure();
            eqArray.der(null, true, true);
        }
        createFixedJacobianMatrix();
        updateDer(true);
        LOGGER.info(PERFORMANCE_MARKER, "Fixed Jacobian matrix built in {} us", stopwatch.elapsed(TimeUnit.MICROSECONDS));
    }

    @Override
    protected void updateDer(boolean termActiveStatusChanged) {
        super.updateDer(termActiveStatusChanged);
        for (Variable<V> variable : fixedEquationSystemIndex.getDeactivatedVariables()) {
            matrix.setQuickAtIndex(identityMatrixElementIndices.get(variable.getRow()), 1);
        }
    }

    // Class used to safely fill a Matrix, in particular for Sparse Matrix, a row should not be added twice in the same column
    private static final class MatrixColumnFiller {

        private final int[] alreadyComputedVariableRows;
        private final int[] alreadyComputedMatrixElementIndices;
        private int count;

        MatrixColumnFiller(int allocatedSize) {
            alreadyComputedMatrixElementIndices = new int[allocatedSize];
            alreadyComputedVariableRows = new int[allocatedSize];
            count = 0;
        }

        void reset() {
            count = 0;
        }

        int addZeroAndGetIndex(Matrix matrix, int row, int column) {
            int matrixElementIndex = checkAlreadyComputed(row);
            if (matrixElementIndex == -1) {
                matrixElementIndex = matrix.addAndGetIndex(row, column, 0);
                alreadyComputedVariableRows[count] = row;
                alreadyComputedMatrixElementIndices[count] = matrixElementIndex;
                count++;
            }
            return matrixElementIndex;
        }

        int checkAlreadyComputed(int row) {
            for (int i = 0; i < count; i++) {
                if (alreadyComputedVariableRows[i] == row) {
                    return alreadyComputedMatrixElementIndices[i];
                }
            }
            return -1;
        }
    }

    private void createFixedJacobianMatrix() {
        int rowCount = equationSystem.getIndex().getRowCount();
        int columnCount = equationSystem.getIndex().getColumnCount();
        int estimatedNonZeroValueCount = rowCount * 3;
        matrix = matrixFactory.create(rowCount, columnCount, estimatedNonZeroValueCount);

        MatrixColumnFiller matrixColumnFiller = new MatrixColumnFiller(rowCount);
        for (int column = 0; column < fixedEquationSystemIndex.getColumnCount(); column++) {
            matrixColumnFiller.reset();
            List<Equation<V, E>> equations = fixedEquationSystemIndex.getAllSortedEquationsMap().getOrDefault(column, Collections.emptyList());
            for (Equation<V, E> eq : equations) {
                // Replacing matrix element indices (equivalent to replacing one column to another place of the matrix)
                int[] variableRows = eq.getVariableRowIndices();
                int[] newMatrixElementIndices = new int[variableRows.length];
                for (int i = 0; i < variableRows.length; i++) {
                    newMatrixElementIndices[i] = matrixColumnFiller.addZeroAndGetIndex(matrix, variableRows[i], column);
                }
                eq.replaceMatrixElementIndices(newMatrixElementIndices);
                System.out.println("Replaced SAKTI : " + eq + " -> " + Arrays.toString(newMatrixElementIndices));
            }
            // Adding (if non existing) a zero in the diagonal for identity (used when the equation/variable pair is deactivated)
            int identityMatrixElementIndex = matrixColumnFiller.addZeroAndGetIndex(matrix, column, column);
            identityMatrixElementIndices.put(column, identityMatrixElementIndex);
        }
    }
}
