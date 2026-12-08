/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.reduction;

import com.powsybl.math.matrix.DenseMatrix;
import com.powsybl.math.matrix.LUDecomposition;
import com.powsybl.math.matrix.Matrix;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.openloadflow.adm.*;
import com.powsybl.openloadflow.equations.Equation;
import com.powsybl.openloadflow.equations.EquationTerm;
import com.powsybl.openloadflow.equations.SingleEquation;
import com.powsybl.openloadflow.equations.Variable;
import com.powsybl.openloadflow.equations.VariableSet;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.reduction.ReductionEngine.*;
import com.powsybl.openloadflow.util.PerUnit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * <p>The Ward equivalent computation.</p>
 *
 * <p>This consists in calculating the admittance matrix of a network
 * and decomposing it into submatrices for internal, boundary and external parts.
 * The external part is then removed by Gaussian elimination
 * and its influence is reported onto the boundary one.</p>
 *
 * <p>This reduction results in equivalent branches, shunts and injections.</p>
 *
 * @author Romain Courtier {@literal <romain.courtier at rte-france.com>}
 */
public final class WardEquivalent {

    private final ZoneDecomposition zones;
    private final List<EquivalentBranch> equivalentBranches;
    private final List<EquivalentShunt> equivalentShunts;
    private final List<EquivalentInjection> equivalentInjections;

    /**
     * Create a new WardEquivalent instance for the given lists of equivalent branches, shunts and injections.
     *
     * @param zones The zone decomposition used to calculate the Ward equivalent.
     * @param equivalentBranches The list of equivalent branches from the Ward equivalent calculation.
     * @param equivalentShunts The list of equivalent shunts from the Ward equivalent calculation.
     * @param equivalentInjections The list of equivalent injections from the Ward equivalent calculation.
     */
    private WardEquivalent(ZoneDecomposition zones, List<EquivalentBranch> equivalentBranches, List<EquivalentShunt> equivalentShunts, List<EquivalentInjection> equivalentInjections) {
        this.zones = zones;
        this.equivalentBranches = equivalentBranches;
        this.equivalentShunts = equivalentShunts;
        this.equivalentInjections = equivalentInjections;
    }

    /**
     * Calculate the WardEquivalent for the given network, zone decomposition, equivalent type and matrix factory.
     *
     * @param zones The {@link ZoneDecomposition} according to which the admittance matrix is to be partitioned.
     * @param wardEquivalentType The {@link WardEquivalentType} specifying the equivalent to be calculated.
     * @param matrixFactory The {@link MatrixFactory} for creating matrices used in the computations.
     */
    public static WardEquivalent calculate(ZoneDecomposition zones, WardEquivalentType wardEquivalentType, MatrixFactory matrixFactory) {
        // Don't calculate the equivalent if the zone decomposition does not contain at least one internal, one boundary and one external bus
        if (zones.getInternalBuses().isEmpty() || zones.getBoundaryBuses().isEmpty() || zones.getExternalBuses().isEmpty()) {
            return new WardEquivalent(zones, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }

        // Calculate the admittance matrix
        AdmittanceEquationSystem yEquationSystem = createEquationSystem(zones.getLfNetwork(), wardEquivalentType);
        Matrix yMatrix;
        try (AdmittanceMatrix y = AdmittanceMatrix.create(yEquationSystem, matrixFactory)) {
            yMatrix = y.getMatrix().transpose();
        }

        // Split the admittance matrix in subsets: internal, boundary and external
        // ┌    ┐     ┌                   ┐   ┌    ┐
        // │ Ii │     │ Yii    Yib     0  │   │ Vi │
        // │ Ib │  =  │ Ybi    Ybb    Ybe │ * │ Vb │
        // │ Ie │     │  0     Yeb    Yee │   │ Ve │
        // └    ┘     └                   ┘   └    ┘

        // Get sub admittance matrices using selectors
        Matrix boundaryRowsSelector = getRowSelectorMatrix(zones.getBoundaryBuses(), yEquationSystem, matrixFactory);
        Matrix externalRowsSelector = getRowSelectorMatrix(zones.getExternalBuses(), yEquationSystem, matrixFactory);
        Matrix internalColsSelector = getColSelectorMatrix(zones.getInternalBuses(), yEquationSystem, matrixFactory);
        Matrix boundaryColsSelector = getColSelectorMatrix(zones.getBoundaryBuses(), yEquationSystem, matrixFactory);
        Matrix externalColsSelector = getColSelectorMatrix(zones.getExternalBuses(), yEquationSystem, matrixFactory);

        Matrix ybi = boundaryRowsSelector.times(yMatrix).times(internalColsSelector);
        Matrix ybb = boundaryRowsSelector.times(yMatrix).times(boundaryColsSelector);
        Matrix ybe = boundaryRowsSelector.times(yMatrix).times(externalColsSelector);
        Matrix yeb = externalRowsSelector.times(yMatrix).times(boundaryColsSelector);
        Matrix yee = externalRowsSelector.times(yMatrix).times(externalColsSelector);

        // Get bus voltage vectors
        Matrix vi = getVoltageVector(zones.getInternalBuses(), matrixFactory);
        Matrix vb = getVoltageVector(zones.getBoundaryBuses(), matrixFactory);
        Matrix ve = getVoltageVector(zones.getExternalBuses(), matrixFactory);

        // Retrieve current nodal injection vectors
        //   Ib = Ybi * Vi + Ybb * Vb + Ybe * Ve
        //   Ie = Yeb * Vb + Yee * Ve
        Matrix ib = ybi.times(vi).add(ybb.times(vb)).add(ybe.times(ve));
        Matrix ie = yeb.times(vb).add(yee.times(ve));

        // Reduce the system to:
        // ┌     ┐     ┌                     ┐   ┌    ┐
        // │ Ii  │     │ Yii        Yib      │   │ Vi │
        // │ Ieq │  =  │ Ybi    Ybb(i) + Yeq │ * │ Vb │
        // └     ┘     └                     ┘   └    ┘
        // where:
        //   Ieq = Ib - Ybe * Yee⁻1 * Ie
        //   Yeq = Ybb(b+e) - Ybe * Yee^-1 * Yeb
        // note:
        //   Ybb = Ybb(i) + Ybb(b+e)
        //   Ybb(i) contains the branch admittances between boundary buses and internal buses (tie lines)
        //   Ybb(b+e) contains the branch admittances between boundary buses and other boundary or external buses
        // the distinction is important since the former is kept while the latter is reduced
        DenseMatrix yeeInv = getIdentityMatrix(2 * zones.getExternalBuses().size(), matrixFactory).toDense();
        try (LUDecomposition lu = yee.decomposeLU()) {
            lu.solve(yeeInv);
        }
        DenseMatrix ieq = ib.add(ybe.times(yeeInv).times(ie, -1.0)).toDense();
        Matrix ybbWithoutInternal = getYbbWithoutInternal(ybb, zones, yEquationSystem, matrixFactory);
        DenseMatrix yeq = ybbWithoutInternal.add(ybe.times(yeeInv).times(yeb, -1.0)).toDense();

        // Calculate equivalents line, shunts, injections from the equivalent admittance and current injection matrices
        List<EquivalentBranch> equivalentBranches = new ArrayList<>();
        List<EquivalentShunt> equivalentShunts = new ArrayList<>();
        List<EquivalentInjection> equivalentInjections = new ArrayList<>();

        calculateEquivalentBranches(yeq, zones.getBoundaryBuses(), equivalentBranches, equivalentShunts);
        calculateEquivalentShunts(yeq, zones.getBoundaryBuses(), equivalentShunts);
        calculateEquivalentInjections(ieq, zones.getBoundaryBuses(), equivalentInjections);

        return new WardEquivalent(zones, equivalentBranches, equivalentShunts, equivalentInjections);
    }

    private static AdmittanceEquationSystem createEquationSystem(LfNetwork lfNetwork, WardEquivalentType wardEquivalentType) {
        // Create the equation system based on the Ward equivalent type
        if (wardEquivalentType == WardEquivalentType.STANDARD) {
            return AdmittanceEquationSystem.create(lfNetwork, new VariableSet<>());
        } else {
            throw new IllegalStateException("Unknown Ward equivalent type: " + wardEquivalentType);
        }
    }

    private static Matrix getRowSelectorMatrix(List<LfBus> buses, AdmittanceEquationSystem yEquationSystem, MatrixFactory matrixFactory) {
        // Return a row selector matrix for the given buses
        Set<Integer> busNums = buses.stream().map(LfBus::getNum).collect(Collectors.toSet());
        Matrix selector = matrixFactory.create(2 * busNums.size(), yEquationSystem.getEquationSystem().getEquations().size(), 2 * busNums.size());
        List<Integer> eqColNums = getEqColNums(busNums, yEquationSystem);
        for (int i = 0; i < eqColNums.size(); i++) {
            selector.set(i, eqColNums.get(i), 1.0);
        }
        return selector;
    }

    private static Matrix getColSelectorMatrix(List<LfBus> buses, AdmittanceEquationSystem yEquationSystem, MatrixFactory matrixFactory) {
        // Return a column selector matrix for the given buses
        Set<Integer> busNums = buses.stream().map(LfBus::getNum).collect(Collectors.toSet());
        Matrix selector = matrixFactory.create(yEquationSystem.getEquationSystem().getEquations().size(), 2 * busNums.size(), 2 * busNums.size());
        List<Integer> eqColNums = getEqColNums(busNums, yEquationSystem);
        for (int j = 0; j < eqColNums.size(); j++) {
            selector.set(eqColNums.get(j), j, 1.0);
        }
        return selector;
    }

    private static List<Integer> getEqColNums(Set<Integer> busNums, AdmittanceEquationSystem yEquationSystem) {
        // Return the column numbers of equations associated with the given bus numbers
        return yEquationSystem.getEquationSystem().getEquations().stream()
            .filter(eq -> busNums.contains(eq.getElementNum()))
            .map(SingleEquation::getColumn)
            .sorted()
            .toList();
    }

    private static Matrix getVoltageVector(List<LfBus> buses, MatrixFactory matrixFactory) {
        // Return a vector containing bus voltages real part and imaginary part
        Matrix voltageVector = matrixFactory.create(2 * buses.size(), 1, 2 * buses.size());
        for (int i = 0; i < buses.size(); i++) {
            double v = buses.get(i).getV();
            double angle = buses.get(i).getAngle();
            voltageVector.set(2 * i, 0, v * Math.cos(angle));
            voltageVector.set(2 * i + 1, 0, v * Math.sin(angle));
        }
        return voltageVector;
    }

    private static Matrix getIdentityMatrix(int size, MatrixFactory matrixFactory) {
        // Return an identity matrix of given size
        Matrix identity = matrixFactory.create(size, size, size);
        for (int i = 0; i < size; i++) {
            identity.set(i, i, 1.0);
        }
        return identity;
    }

    private static Matrix getYbbWithoutInternal(Matrix ybb, ZoneDecomposition zones, AdmittanceEquationSystem yEquationSystem, MatrixFactory matrixFactory) {
        // Calculate Ybb(b+e) where Ybb = Ybb(i) + Ybb(b+e)
        // that is remove the influence of tie-lines onto the Ybb sub admittance matrix
        Matrix ybbWithoutInternal = ybb.copy(matrixFactory).toDense();
        DenseMatrix ybbDense = ybb.toDense();
        Set<Integer> internalBusNums = zones.getInternalBuses().stream()
            .map(LfBus::getNum)
            .collect(Collectors.toSet());
        for (int i = 0; i < zones.getBoundaryBuses().size(); i++) {
            // Total G and B including the influence of tie-lines
            double gi = ybbDense.get(2 * i, 2 * i);
            double bi = ybbDense.get(2 * i + 1, 2 * i);

            // Retrieve the boundary bus equation
            LfBus boundaryBus = zones.getBoundaryBuses().get(i);
            Equation<AdmittanceVariableType, AdmittanceEquationType> equation = yEquationSystem
                .getEquationSystem()
                .getEquation(boundaryBus.getNum(), AdmittanceEquationType.BUS_ADM_IX)
                .orElseThrow(() -> new IllegalStateException("Equation not found"));

            // Select the terms related to a tie-line
            for (EquationTerm<AdmittanceVariableType, AdmittanceEquationType> term : equation.getTerms()) {
                List<Variable<AdmittanceVariableType>> variables = term.getVariables();
                if (variables.stream().anyMatch(v -> internalBusNums.contains(v.getElementNum()))) {
                    // Subtract the series and shunt admittance of the boundary side
                    double gSum = term.der(variables.stream()
                        .filter(v -> v.getElementNum() == boundaryBus.getNum()
                            && v.getType() == AdmittanceVariableType.BUS_ADM_VX)
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("Variable not found")));
                    double bSum = -term.der(variables.stream()
                        .filter(v -> v.getElementNum() == boundaryBus.getNum()
                            && v.getType() == AdmittanceVariableType.BUS_ADM_VY)
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("Variable not found")));

                    gi -= gSum;
                    bi -= bSum;
                }
            }

            ybbWithoutInternal.set(2 * i, 2 * i, gi);
            ybbWithoutInternal.set(2 * i, 2 * i + 1, -bi);
            ybbWithoutInternal.set(2 * i + 1, 2 * i, bi);
            ybbWithoutInternal.set(2 * i + 1, 2 * i + 1, gi);
        }

        return ybbWithoutInternal;
    }

    private static void calculateEquivalentBranches(DenseMatrix yeq, List<LfBus> boundaryBuses, List<EquivalentBranch> equivalentBranches, List<EquivalentShunt> equivalentShunts) {
        // Retrieve the equivalent branches between boundary buses from the mutual admittances of equivalent Y matrix
        double zb;
        for (int i = 0; i < boundaryBuses.size(); i++) {
            for (int j = i + 1; j < boundaryBuses.size(); j++) {
                LfBus bus1 = boundaryBuses.get(i);
                LfBus bus2 = boundaryBuses.get(j);
                // Calculate the series admittance in engineering units
                double v1 = bus1.getNominalV();
                double v2 = bus2.getNominalV();
                zb = v1 * v2 / PerUnit.SB;
                double g = -yeq.get(2 * i, 2 * j) / zb;
                double b = yeq.get(2 * i, 2 * j + 1) / zb;
                equivalentBranches.add(new EquivalentBranch(bus1, bus2, g, b));

                // Compute line shunt admittances as separate shunt objects.
                // This is a way to preserve distinct values for both buses when exporting to external formats
                // (such as CGMES) where line shunt admittances are aggregated into a single g and b.
                if (v1 != v2) {
                    double g1 = (v2 - v1) / v1 * g;
                    double b1 = (v2 - v1) / v1 * b;
                    equivalentShunts.add(new EquivalentShunt(bus1, g1, b1));

                    double g2 = (v1 - v2) / v2 * g;
                    double b2 = (v1 - v2) / v2 * b;
                    equivalentShunts.add(new EquivalentShunt(bus2, g2, b2));
                }
            }
        }
    }

    private static void calculateEquivalentShunts(DenseMatrix yeq, List<LfBus> boundaryBuses, List<EquivalentShunt> equivalentShunts) {
        // Retrieve the equivalent shunts at boundary buses from the self and mutual admittances of equivalent Y matrix
        double zb;
        for (int j = 0; j < boundaryBuses.size(); j++) {
            double g = 0.0;
            double b = 0.0;
            for (int i = 0; i < boundaryBuses.size(); i++) {
                g += yeq.get(2 * i, 2 * j);
                b += yeq.get(2 * i + 1, 2 * j);
            }
            LfBus bus = boundaryBuses.get(j);
            // Calculate the shunt admittance in engineering units
            zb = PerUnit.zb(bus.getNominalV());
            g = g / zb;
            b = b / zb;
            equivalentShunts.add(new EquivalentShunt(bus, g, b));
        }
    }

    private static void calculateEquivalentInjections(DenseMatrix ieq, List<LfBus> boundaryBuses, List<EquivalentInjection> equivalentInjections) {
        // Retrieve the equivalent power injections at boundary buses from the equivalent I matrix
        for (int i = 0; i < boundaryBuses.size(); i++) {
            // S = P + j Q
            //   = U I*
            //   = (Ux + j Uy) (Ix - j Iy)
            //   = (Ux Ix + Uy Iy) + j (-Ux Iy + Uy Ix)
            LfBus bus = boundaryBuses.get(i);
            double ux = bus.getV() * Math.cos(bus.getAngle());
            double uy = bus.getV() * Math.sin(bus.getAngle());
            double ix = ieq.get(2 * i, 0);
            double iy = ieq.get(2 * i + 1, 0);
            // Calculate the power injection in engineering units
            double p = (ux * ix + uy * iy) * PerUnit.SB;
            double q = (-ux * iy + uy * ix) * PerUnit.SB;
            equivalentInjections.add(new EquivalentInjection(bus, p, q));
        }
    }

    /**
     * Get the zone decomposition used to calculate the Ward equivalent.
     *
     * @return the zone decomposition used to calculate the Ward equivalent
     */
    public ZoneDecomposition getZones() {
        return zones;
    }

    /**
     * Get the list of equivalent branches between boundary buses stemming from the reduction process.
     *
     * @return a list of {@link EquivalentBranch} between boundary buses.
     */
    public List<EquivalentBranch> getEquivalentBranches() {
        return equivalentBranches;
    }

    /**
     * Get the list of equivalent shunts at boundary buses stemming from the reduction process.
     *
     * @return a list of {@link EquivalentShunt} at boundary buses.
     */
    public List<EquivalentShunt> getEquivalentShunts() {
        // Merge equivalent shunts on the same bus
        return equivalentShunts.stream()
            .collect(Collectors.toMap(
                EquivalentShunt::bus,
                Function.identity(),
                (shunt1, shunt2) -> new EquivalentShunt(
                    shunt1.bus(), shunt1.g() + shunt2.g(), shunt1.b() + shunt2.b())))
            .values().stream()
            .sorted(Comparator.comparing(e -> e.bus().getId()))
            .toList();
    }

    /**
     * Get the list of equivalent injections at boundary buses stemming from the reduction process.
     *
     * @return a list of {@link EquivalentInjection} at boundary buses.
     */
    public List<EquivalentInjection> getEquivalentInjections() {
        return equivalentInjections;
    }

}
