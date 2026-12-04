/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.reduction;

import com.powsybl.ieeecdf.converter.IeeeCdfNetworkFactory;
import com.powsybl.iidm.network.Country;
import com.powsybl.iidm.network.Network;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.test.networks.FourBusNetworkFactory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.powsybl.openloadflow.reduction.ReductionUtil.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Romain Courtier {@literal <romain.courtier at rte-france.com>}
 */
class ZoneDecompositionTest {

    @Test
    void testZoneDecompositionWith4BusNetwork() {
        Network network = create4BusNetwork();
        Set<String> internalVlIds = Set.of("VL1");

        ZoneDecomposition zones = ZoneDecomposition.decompose(network, internalVlIds, new LoadFlowParameters(), new SparseMatrixFactory());

        Set<String> boundaryBuses = getBusIds(zones.getBoundaryBuses());
        Set<String> expectedBoundaryBuses = Set.of("VL2_0", "VL3_0");
        assertEquals(expectedBoundaryBuses, boundaryBuses);

        Set<String> externalVlIds = getVoltageLevelsIds(List.of(zones.getBoundaryBuses(), zones.getExternalBuses()));
        assertTrue(internalVlIds.stream().noneMatch(externalVlIds::contains));

    }

    @Test
    void testZoneDecompositionWithIEEE118() {
        Network network = IeeeCdfNetworkFactory.create118();
        Set<String> internalVlIds = getIEEE118InternalVlIds();

        ZoneDecomposition zones = ZoneDecomposition.decompose(network, internalVlIds, new LoadFlowParameters(), new SparseMatrixFactory());

        Set<String> boundaryBuses = getBusIds(zones.getBoundaryBuses());
        Set<String> expectedBoundaryBuses = getIEEE118BoundaryBuses();
        assertEquals(expectedBoundaryBuses, boundaryBuses);

        Set<String> externalVlIds = getVoltageLevelsIds(List.of(zones.getBoundaryBuses(), zones.getExternalBuses()));
        assertTrue(internalVlIds.stream().noneMatch(externalVlIds::contains));
    }

    @Test
    void testGetInternalVoltageLevelIdsByCountry() {
        Network network = FourBusNetworkFactory.createBaseNetwork();
        Set<String> internalVlIds = ZoneDecomposition.getCountryVoltageLevelIds(network, Country.FR);
        Set<String> expectedInternalVlIds = Set.of("b1_vl", "b2_vl", "b3_vl", "b4_vl");
        assertEquals(expectedInternalVlIds, internalVlIds);

        network.getSubstation("b1_s").setCountry(Country.BE);
        network.getSubstation("b2_s").setCountry(Country.BE);
        internalVlIds = ZoneDecomposition.getCountryVoltageLevelIds(network, Country.FR);
        expectedInternalVlIds = Set.of("b3_vl", "b4_vl");
        assertEquals(expectedInternalVlIds, internalVlIds);
    }

    @Test
    void testGetInternalVoltageLevelIdsByTso() {
        Network network = FourBusNetworkFactory.createBaseNetwork();
        network.getSubstation("b1_s").setTso("ELIA");
        network.getSubstation("b2_s").setTso("ELIA");
        network.getSubstation("b3_s").setTso("RTE");
        network.getSubstation("b4_s").setTso("RTE");

        Set<String> internalVlIds = ZoneDecomposition.getTsoVoltageLevelIds(network, "ELIA");
        Set<String> expectedInternalVlIds = Set.of("b1_vl", "b2_vl");
        assertEquals(expectedInternalVlIds, internalVlIds);

        internalVlIds = ZoneDecomposition.getTsoVoltageLevelIds(network, "RTE");
        expectedInternalVlIds = Set.of("b3_vl", "b4_vl");
        assertEquals(expectedInternalVlIds, internalVlIds);
    }

    private Set<String> getBusIds(List<LfBus> lfBuses) {
        return lfBuses.stream()
            .map(LfBus::getId)
            .collect(Collectors.toSet());
    }

    private Set<String> getVoltageLevelsIds(List<List<LfBus>> lfBuses) {
        return lfBuses.stream()
            .flatMap(List::stream)
            .map(LfBus::getVoltageLevelId)
            .collect(Collectors.toSet());
    }
}
