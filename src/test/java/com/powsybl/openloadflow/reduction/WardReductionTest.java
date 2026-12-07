/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.reduction;

import com.powsybl.ieeecdf.converter.IeeeCdfNetworkFactory;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.extensions.ReferencePriority;
import com.powsybl.loadflow.LoadFlow;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.network.ReferenceBusSelectionMode;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.powsybl.openloadflow.reduction.ReductionUtil.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Romain Courtier {@literal <romain.courtier at rte-france.com>}
 */
class WardReductionTest {

    @Test
    void testWardReductionWith4BusNetwork() {
        testWardReduction(create4BusNetwork(), "GEN1", Set.of("VL1"), Set.of("VL2_0", "VL3_0"));
    }

    @Test
    void testWardReductionWith3wTransformerNetwork() {
        testWardReduction(create3wTransformerNetwork(), "GEN1", Set.of("VL1", "VL21", "VL2"), Set.of("VL23_0"));
    }

    @Test
    void testWardReductionWithIEEE118() {
        testWardReduction(IeeeCdfNetworkFactory.create118(), "B69-G", getIEEE118InternalVlIds(), getIEEE118BoundaryBuses());
    }

    @Test
    void testWardReductionWithIEEE300() {
        testWardReduction(IeeeCdfNetworkFactory.create300(), "B8-G", getIEEE300InternalVlIds(), getIEEE300BoundaryBuses());
    }

    private void testWardReduction(Network network, String refGenId, Set<String> internalVlIds, Set<String> boundaryBuses) {
        // Run a load flow before reduction and read the bus state values on internal and boundary buses
        LoadFlow.Runner loadFlowRunner = LoadFlow.find();
        LoadFlowParameters loadFlowParameters = new LoadFlowParameters()
            .setUseReactiveLimits(false);
        OpenLoadFlowParameters parametersExt = OpenLoadFlowParameters.create(loadFlowParameters);
        parametersExt.setReferenceBusSelectionMode(ReferenceBusSelectionMode.GENERATOR_REFERENCE_PRIORITY)
            .setSlackBusPMaxMismatch(1e-3);
        ReferencePriority.set(network.getGenerator(refGenId), 1);
        loadFlowRunner.run(network, loadFlowParameters);
        List<BusSV> busesSVBeforeReduction = getBusesStateValues(network, internalVlIds, boundaryBuses, true);

        // Reduce the network
        Set<String> externalVlIds = network.getVoltageLevelStream().map(VoltageLevel::getId).filter(id -> !internalVlIds.contains(id)).collect(Collectors.toSet());
        WardReductionParameters wardParameters = new WardReductionParameters()
            .setInternalVoltageLevelIds(internalVlIds)
            .setLoadFlowParameters(loadFlowParameters);
        ReductionEngine.ReductionChanges changes = WardReduction.reduce(network, wardParameters, new SparseMatrixFactory());
        assertEquals(externalVlIds, changes.removedVoltageLevels().stream().map(VoltageLevel::getId).collect(Collectors.toSet()));

        // Run a load flow after reduction and read the bus state values on internal and boundary buses
        loadFlowRunner.run(network, loadFlowParameters);
        List<BusSV> busesSVAfterReduction = getBusesStateValues(network, internalVlIds, boundaryBuses, false);

        // Compare the bus state values before and after reduction
        assertEquals(busesSVBeforeReduction.size(), busesSVAfterReduction.size());
        for (int i = 0; i < busesSVAfterReduction.size(); i++) {
            BusSV busBefore = busesSVBeforeReduction.get(i);
            BusSV busAfter = busesSVAfterReduction.get(i);
            assertEquals(busBefore.id, busAfter.id);
            assertEquals(busBefore.v, busAfter.v, 1e-3);
            assertEquals(busBefore.angle, busAfter.angle, 1e-3);
        }
    }

    private List<BusSV> getBusesStateValues(Network network, Set<String> internalVlIds, Set<String> boundaryBuses, boolean checkBusView) {
        // Internal buses
        List<BusSV> internalBusesSV = network.getBusView().getBusStream()
            .filter(bus -> internalVlIds.contains(bus.getVoltageLevel().getId()))
            .sorted(Comparator.comparing(Bus::getId))
            .map(bus -> new BusSV(
                bus.getId(),
                bus.getV() / bus.getVoltageLevel().getNominalV(),
                bus.getAngle()))
            .toList();

        List<BusSV> boundaryBusesSV;
        if (checkBusView) {
            // Boundary buses before the reduction
            boundaryBusesSV = network.getBusView().getBusStream()
                .filter(bus -> boundaryBuses.contains(bus.getId()))
                .sorted(Comparator.comparing(Bus::getId))
                .map(bus -> new BusSV(
                    bus.getId(),
                    bus.getV() / bus.getVoltageLevel().getNominalV(),
                    bus.getAngle()))
                .toList();
        } else {
            // Boundary buses after the reduction
            boundaryBusesSV = network.getBusBreakerView().getBusStream()
                .filter(bus -> boundaryBuses.contains(bus.getId().replace("-equivalent", "")))
                .sorted(Comparator.comparing(Bus::getId))
                .map(bus -> new BusSV(
                    bus.getId().replace("-equivalent", ""),
                    bus.getV() / bus.getVoltageLevel().getNominalV(),
                    bus.getAngle()))
                .toList();
        }

        return Stream.concat(internalBusesSV.stream(), boundaryBusesSV.stream()).toList();
    }

    private record BusSV(String id, double v, double angle) {
    }
}
