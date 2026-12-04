/**
 * Copyright (c) 2023, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac.solver;

import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.math.matrix.DenseMatrix;
import com.powsybl.math.matrix.Matrix;
import com.powsybl.math.matrix.SparseMatrix;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.math.solver.Kinsol;
import com.powsybl.math.solver.KinsolParameters;
import com.powsybl.math.solver.KinsolResult;
import com.powsybl.math.solver.KinsolStatus;
import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.ac.equations.AcStateVectorUtil;
import com.powsybl.openloadflow.ac.equations.AcVariableType;
import com.powsybl.openloadflow.equations.EquationSystem;
import com.powsybl.openloadflow.equations.EquationVector;
import com.powsybl.openloadflow.equations.JacobianMatrix;
import com.powsybl.openloadflow.equations.TargetVector;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.util.VoltageInitializer;

import java.util.Arrays;
import java.util.Collections;
import java.util.Objects;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class NewtonKrylov extends AbstractAcSolver {

    private final NewtonKrylovParameters parameters;

    public NewtonKrylov(LfNetwork network, NewtonKrylovParameters parameters,
                        EquationSystem<AcVariableType, AcEquationType> equationSystem,
                        JacobianMatrix<AcVariableType, AcEquationType> j, TargetVector<AcVariableType, AcEquationType> targetVector,
                        EquationVector<AcVariableType, AcEquationType> equationVector) {
        super(network, equationSystem, j, targetVector, equationVector, false);
        this.parameters = Objects.requireNonNull(parameters);
    }

    @Override
    public String getName() {
        return "Newton-Krylov";
    }

    private AcSolverStatus getStatus(KinsolStatus status) {
        return switch (status) {
            case KIN_SUCCESS, KIN_INITIAL_GUESS_OK -> AcSolverStatus.CONVERGED;
            case KIN_MAXITER_REACHED -> AcSolverStatus.MAX_ITERATION_REACHED;
            default -> AcSolverStatus.SOLVER_FAILED;
        };
    }

    @Override
    public AcSolverResult run(VoltageInitializer voltageInitializer, ReportNode reportNode) {
        // initialize state vector
        AcStateVectorUtil.initStateVector(network, equationSystem, voltageInitializer);

        KinsolParameters kinsolParameters = new KinsolParameters()
                .setMaxIters(parameters.getMaxIterations())
                .setLineSearch(parameters.isLineSearch());
        j.checkSquare();
        // KINSOL reads the arrays of a sparse matrix and solves with its own linear solver: a Jacobian of another
        // matrix factory (e.g. the dense LU) is converted, and its values copied at each update
        Matrix matrix = j.getMatrix();
        SparseMatrix sparse = matrix instanceof SparseMatrix s ? s : toSparsePattern(matrix);
        Kinsol kinsol = new Kinsol(sparse, (x, f) -> {
            equationSystem.getStateVector().set(x);
            equationVector.minus(targetVector);
            System.arraycopy(equationVector.getArray(), 0, f, 0, equationVector.getArray().length);
        }, (x, j) -> {
            // force jacobian values update because on C side we directly get access to internal data structure which
            // does not update with last state vector
            NewtonKrylov.this.j.forceUpdate();
            if (sparse != matrix) {
                copyValues(matrix.toSparse(), sparse);
            }
        });
        KinsolResult result = kinsol.solveTransposed(equationSystem.getStateVector().get(), kinsolParameters);

        if (result.getStatus() == KinsolStatus.KIN_SUCCESS) {
            AcSolverUtil.updateNetwork(network, equationSystem);
        }

        // This solver does not support AC-DC networks. Thus, the LfNetwork contains only one synchronous component
        int numSc = network.getSynchronousNetworks().getFirst().getNumSC();
        return new AcSolverResult(getStatus(result.getStatus()), (int) result.getIterations(), Collections.singletonMap(numSc, 0.));
    }

    /**
     * Sparse copy of a Jacobian whose pattern holds all its later non-zeros: a dense matrix has no structure (its
     * conversion drops the values that are zero now, e.g. derivatives of lossless branches at a flat start), so all its
     * entries are kept (the dense LU is meant for small networks: tests); the other matrices keep their stored entries.
     */
    static SparseMatrix toSparsePattern(Matrix matrix) {
        if (matrix instanceof DenseMatrix dense) {
            int rowCount = dense.getRowCount();
            int columnCount = dense.getColumnCount();
            SparseMatrix sparse = new SparseMatrixFactory().create(rowCount, columnCount, rowCount * columnCount);
            for (int j = 0; j < columnCount; j++) {
                for (int i = 0; i < rowCount; i++) {
                    sparse.set(i, j, dense.get(i, j));
                }
            }
            return sparse;
        }
        return matrix.toSparse();
    }

    /**
     * Copies the non-zeros of a converted Jacobian into the sparse matrix given to KINSOL, the other entries of its
     * pattern being zero.
     *
     * @throws PowsyblException if a non-zero is outside the pattern of the target
     */
    static void copyValues(SparseMatrix source, SparseMatrix target) {
        int[] targetStart = target.getColumnStart();
        int[] targetRows = target.getRowIndices();
        double[] targetValues = target.getValues();
        int[] position = new int[target.getRowCount()];
        Arrays.fill(position, -1);
        for (int j = 0; j < target.getColumnCount(); j++) {
            int start = targetStart[j];
            int end = columnEnd(targetStart, j);
            for (int p = start; p < end; p++) {
                position[targetRows[p]] = p;
                targetValues[p] = 0;
            }
            source.iterateNonZeroValueOfColumn(j, (i, column, value) -> {
                int p = position[i];
                if (p < 0) {
                    throw new PowsyblException("Non-zero of the Jacobian matrix outside the pattern given to the Newton-Krylov solver");
                }
                targetValues[p] += value;
            });
            for (int p = start; p < end; p++) {
                position[targetRows[p]] = -1;
            }
        }
    }

    /** End of the entries of column j of a sparse matrix (empty columns have a start of -1). */
    private static int columnEnd(int[] columnStart, int j) {
        if (columnStart[j] < 0) {
            return -1;
        }
        for (int k = j + 1; k < columnStart.length; k++) {
            if (columnStart[k] >= 0) {
                return columnStart[k];
            }
        }
        return columnStart[j];
    }
}
