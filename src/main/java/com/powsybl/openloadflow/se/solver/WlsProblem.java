/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se.solver;

import com.powsybl.math.matrix.Matrix;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.ac.equations.AcVariableType;
import com.powsybl.openloadflow.equations.Equation;
import com.powsybl.openloadflow.equations.EquationSystem;

import java.util.List;
import java.util.Objects;

/**
 * The weighted least squares problem that a {@link WlsSolver} works on: the measurement function
 * h(x), the value and the weight of each measurement, and the state variables that are unknowns.
 *
 * <p>h is held in an {@code EquationSystem} of the load flow, with one equation per measured
 * quantity. Two measurements of the same quantity have the same equation and the same row of H, but
 * each has its own residual.</p>
 *
 * <p>The equation system can contain equations and state variables that are not part of the
 * problem. The two flag arrays of the constructor exclude measurements and fix state variables,
 * such as the angle of a reference bus and the variables of a bus outside the islands to solve.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public final class WlsProblem {

    /**
     * @param matrix {@code W^(1/2) H^T} over the unknowns only
     * @param finite whether every derivative in it is a finite number
     */
    public record ScaledJacobian(Matrix matrix, boolean finite) {
    }

    private final EquationSystem<AcVariableType, AcEquationType> equationSystem;

    /** The equation of each measurement, in measurement order. Two measurements of the same quantity have the same equation. */
    private final List<Equation<AcVariableType, AcEquationType>> equations;

    private final double[] values;

    /**
     * The weight of each measurement. It is zero for an excluded measurement, which then does not
     * contribute to the equation weights, to the projected residuals or to the objective function.
     */
    private final double[] weights;

    private final int includedMeasurementCount;

    private final MatrixFactory matrixFactory;

    /** Per equation, the square root of the sum of the weights of the included measurements of that quantity. */
    private final double[] sqrtWeight;

    /** Per equation, whether it is a current magnitude. */
    private final boolean[] current;

    /** Per state row, the gain column of the variable, or -1 when the variable is not an unknown. */
    private final int[] rowToColumn;

    private final int unknownCount;

    /**
     * @param equationSystem     the measurement model
     * @param equations          the equation of each measurement, in measurement order
     * @param values             the value of each measurement, per unit
     * @param standardDeviations the standard deviation of each measurement, per unit
     * @param included           per measurement, whether the problem includes it
     * @param unknown            per state row, whether the variable is an unknown of the problem
     * @param matrixFactory      creates the matrices given to a solver
     */
    public WlsProblem(EquationSystem<AcVariableType, AcEquationType> equationSystem,
                      List<Equation<AcVariableType, AcEquationType>> equations, double[] values,
                      double[] standardDeviations, boolean[] included, boolean[] unknown, MatrixFactory matrixFactory) {
        this.equationSystem = Objects.requireNonNull(equationSystem);
        this.equations = List.copyOf(equations);
        this.values = values.clone();
        this.matrixFactory = Objects.requireNonNull(matrixFactory);
        if (values.length != equations.size() || standardDeviations.length != equations.size() || included.length != equations.size()) {
            throw new IllegalArgumentException("Expected one value, one standard deviation and one inclusion flag per measurement");
        }
        if (unknown.length != equationSystem.getIndex().getRowCount()) {
            throw new IllegalArgumentException("Expected one flag per state row that tells whether the variable is an unknown");
        }
        weights = new double[values.length];
        int count = 0;
        for (int i = 0; i < weights.length; i++) {
            if (included[i]) {
                weights[i] = 1 / (standardDeviations[i] * standardDeviations[i]);
                count++;
            }
        }
        includedMeasurementCount = count;

        // measurements sharing a row of H add their weights
        int equationCount = equationSystem.getIndex().getColumnCount();
        sqrtWeight = new double[equationCount];
        current = new boolean[equationCount];
        for (int i = 0; i < weights.length; i++) {
            Equation<AcVariableType, AcEquationType> equation = this.equations.get(i);
            sqrtWeight[equation.getColumn()] += weights[i];
            current[equation.getColumn()] = equation.getType() == AcEquationType.BRANCH_TARGET_I1
                    || equation.getType() == AcEquationType.BRANCH_TARGET_I2;
        }
        for (int column = 0; column < equationCount; column++) {
            sqrtWeight[column] = Math.sqrt(sqrtWeight[column]);
        }

        rowToColumn = new int[unknown.length];
        int next = 0;
        for (int row = 0; row < unknown.length; row++) {
            rowToColumn[row] = unknown[row] ? next++ : -1;
        }
        unknownCount = next;
    }

    /** The number of included measurements. */
    public int getIncludedMeasurementCount() {
        return includedMeasurementCount;
    }

    /** Whether the problem includes the measurement at this position. */
    public boolean isIncluded(int measurementIndex) {
        return weights[measurementIndex] > 0;
    }

    /** The number of measured quantities. It is smaller than the number of measurements when two measurements measure the same quantity. */
    public int getEquationCount() {
        return sqrtWeight.length;
    }

    public int getUnknownCount() {
        return unknownCount;
    }

    /** The column of the quantity of a measurement in H^T, which is also its column in a scaled Jacobian. */
    public int getEquationColumn(int measurement) {
        return equations.get(measurement).getColumn();
    }

    /** The sum of the weights of the included measurements of the quantity in that column. */
    public double getEquationWeight(int equationColumn) {
        return sqrtWeight[equationColumn] * sqrtWeight[equationColumn];
    }

    /** The gain matrix column of the variable at a state row, or -1 if it is not an unknown. */
    public int getGainColumn(int stateRow) {
        return stateRow >= 0 && stateRow < rowToColumn.length ? rowToColumn[stateRow] : -1;
    }

    /** What the meters are predicted to read at the current state, per unit, in measurement order. */
    public double[] evaluate() {
        double[] h = new double[equations.size()];
        for (int i = 0; i < h.length; i++) {
            h[i] = equations.get(i).eval();
        }
        return h;
    }

    /**
     * The value of each measurement minus the value predicted at the current state, per unit, in
     * measurement order. Zero for an excluded measurement, which is not evaluated because it can depend
     * on state variables that are not unknowns and whose values can be {@code NaN}.
     */
    public double[] residuals() {
        double[] residuals = new double[equations.size()];
        for (int i = 0; i < residuals.length; i++) {
            if (isIncluded(i)) {
                residuals[i] = values[i] - equations.get(i).eval();
            }
        }
        return residuals;
    }

    /** The weighted sum of squared residuals. */
    public double objective(double[] residuals) {
        double objective = 0;
        for (int i = 0; i < residuals.length; i++) {
            objective += weights[i] * residuals[i] * residuals[i];
        }
        return objective;
    }

    /**
     * Builds W^(1/2) H^T restricted to the unknowns. The gain matrix is this matrix times its
     * transpose. A new matrix is built at each call. The reason is that a dense matrix iterates only
     * over its non-zero values, so the position of an element in that iteration changes when a
     * derivative that was zero at a flat start becomes non-zero.
     *
     * @param transposedJacobian H^T, as {@code JacobianMatrix} holds it
     * @param withCurrents       whether current magnitude measurements are included. When they are not,
     *                           their columns are left empty, like those of the excluded measurements
     * @return the scaled matrix, and whether every derivative in it is a finite number
     */
    public ScaledJacobian scaleJacobian(Matrix transposedJacobian, boolean withCurrents) {
        // a sparse matrix must be filled column by column, which is the order this iterates in
        Matrix scaled = matrixFactory.create(unknownCount, sqrtWeight.length, 3 * unknownCount);
        boolean[] finite = {true};
        transposedJacobian.iterateNonZeroValue((row, column, value) -> {
            int gainColumn = rowToColumn[row];
            if (gainColumn >= 0 && sqrtWeight[column] > 0 && (withCurrents || !current[column])) {
                finite[0] &= Double.isFinite(value);
                // set, not add: only set fills in the start of a skipped (empty) column
                scaled.set(gainColumn, column, value * sqrtWeight[column]);
            }
        });
        return new ScaledJacobian(scaled, finite[0]);
    }

    /**
     * Computes H^T W (z - h(x)) from a scaled Jacobian, whose columns are already multiplied by
     * sqrt(w). A measurement whose column is empty in the scaled Jacobian contributes nothing.
     */
    public double[] projectResiduals(Matrix scaledJacobian, double[] residuals) {
        double[] residualPerQuantity = new double[sqrtWeight.length];
        for (int i = 0; i < residuals.length; i++) {
            residualPerQuantity[equations.get(i).getColumn()] += weights[i] * residuals[i];
        }
        for (int column = 0; column < residualPerQuantity.length; column++) {
            if (sqrtWeight[column] > 0) {
                residualPerQuantity[column] /= sqrtWeight[column];
            }
        }
        double[] projection = new double[unknownCount];
        scaledJacobian.iterateNonZeroValue((row, column, value) ->
                projection[row] += value * residualPerQuantity[column]);
        return projection;
    }

    /** Moves the state by an increment indexed by gain column. */
    public void addToState(double[] increment) {
        double[] x = equationSystem.getStateVector().get().clone();
        for (int row = 0; row < rowToColumn.length; row++) {
            if (rowToColumn[row] >= 0) {
                x[row] += increment[rowToColumn[row]];
            }
        }
        equationSystem.getStateVector().set(x);
    }
}
