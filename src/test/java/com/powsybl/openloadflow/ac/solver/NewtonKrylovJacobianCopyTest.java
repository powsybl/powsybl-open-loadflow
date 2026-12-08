/*
 * Copyright (c) 2026, Artelys (https://www.artelys.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac.solver;

import com.powsybl.commons.PowsyblException;
import com.powsybl.math.matrix.DenseMatrix;
import com.powsybl.math.matrix.SparseMatrix;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Values of a converted Jacobian copied into the sparse matrix given to KINSOL, within its pattern.
 *
 * @author Michaël Gabay {@literal <michael.gabay at artelys.com>}
 */
class NewtonKrylovJacobianCopyTest {

    private static SparseMatrix sparse(double a, double b, double c) {
        DenseMatrix m = new DenseMatrix(2, 2);
        m.set(0, 0, a);
        m.set(1, 0, b);
        m.set(1, 1, c);
        return m.toSparse();
    }

    @Test
    void testCopyValues() {
        // the pattern of a dense matrix is complete: a zero becoming non-zero is copied
        DenseMatrix dense = new DenseMatrix(2, 2);
        dense.set(0, 0, 1);
        SparseMatrix target = NewtonKrylov.toSparsePattern(dense);
        dense.set(1, 0, 5);
        dense.set(0, 0, 0);
        NewtonKrylov.copyValues(dense.toSparse(), target);
        assertEquals(0, target.toDense().get(0, 0), 0);
        assertEquals(5, target.toDense().get(1, 0), 0);
        assertEquals(0, target.toDense().get(1, 1), 0);

        // a sparse pattern: values copied, entries without non-zero set to zero, a non-zero outside the pattern refused
        SparseMatrix sparseTarget = sparse(1, 2, 3);
        NewtonKrylov.copyValues(sparse(4, 0, 6), sparseTarget);
        assertEquals(4, sparseTarget.toDense().get(0, 0), 0);
        assertEquals(0, sparseTarget.toDense().get(1, 0), 0);
        assertEquals(6, sparseTarget.toDense().get(1, 1), 0);
        DenseMatrix outside = new DenseMatrix(2, 2);
        outside.set(0, 1, 1);
        PowsyblException e = assertThrows(PowsyblException.class, () -> NewtonKrylov.copyValues(outside.toSparse(), sparseTarget));
        assertTrue(e.getMessage().contains("outside the pattern"), e.getMessage());

        // an empty column in the target pattern
        DenseMatrix secondColumn = new DenseMatrix(2, 2);
        secondColumn.set(0, 1, 1);
        secondColumn.set(1, 1, 2);
        SparseMatrix emptyColumnTarget = secondColumn.toSparse();
        secondColumn.set(1, 1, 3);
        NewtonKrylov.copyValues(secondColumn.toSparse(), emptyColumnTarget);
        assertEquals(1, emptyColumnTarget.toDense().get(0, 1), 0);
        assertEquals(3, emptyColumnTarget.toDense().get(1, 1), 0);
        assertThrows(PowsyblException.class, () -> NewtonKrylov.copyValues(dense.toSparse(), emptyColumnTarget));
    }
}
