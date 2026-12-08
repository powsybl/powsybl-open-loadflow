/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.reduction;

import com.powsybl.iidm.network.Country;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.Substation;
import com.powsybl.iidm.network.VoltageLevel;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.ac.AcLoadFlowParameters;
import com.powsybl.openloadflow.graph.dtree.DTreeGraphConnectivityFactory;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.impl.LfNetworkLoaderImpl;
import com.powsybl.openloadflow.network.impl.LfStarBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.stream.Collectors;

/**
 * A partition of a {@link Network} into lists of internal, boundary, and external {@link LfBus}
 *
 * <p>
 * The internal buses are those that belong to a specified set of internal {@link VoltageLevel};
 * the boundary buses are those that are not in said voltage levels but directly connected to buses belonging to them;
 * and the external buses are those that are not inside specified voltage levels nor directly connected to their buses.
 * </p>
 *
 * @author Romain Courtier {@literal <romain.courtier at rte-france.com>}
 */
public final class ZoneDecomposition {

    private final Network network;
    private final LfNetwork lfNetwork;
    private final List<LfBus> internalBuses;
    private final List<LfBus> boundaryBuses;
    private final List<LfBus> externalBuses;

    private static final Logger LOGGER = LoggerFactory.getLogger(ZoneDecomposition.class);

    /**
     * Create a new ZoneDecomposition instance for the given network, lfNetwork and zones.
     *
     * @param network The decomposed network
     * @param lfNetwork The main LfNetwork of the network
     * @param internalBuses The list of buses in the internal zone
     * @param boundaryBuses The list of buses in the boundary zone
     * @param externalBuses The list of buses in the external zone
     */
    private ZoneDecomposition(Network network, LfNetwork lfNetwork, List<LfBus> internalBuses, List<LfBus> boundaryBuses, List<LfBus> externalBuses) {
        this.network = network;
        this.lfNetwork = lfNetwork;
        this.internalBuses = internalBuses;
        this.boundaryBuses = boundaryBuses;
        this.externalBuses = externalBuses;
    }

    /**
     * Decompose a {@link Network} into lists of internal, boundary, and external {@link LfBus}
     * based on specified internal {@link VoltageLevel} IDs.
     *
     * @param network the {@link Network} to decompose
     * @param internalVoltageLevelIds the set of internal {@link VoltageLevel} IDs
     * @param lfParameters the load flow parameters for the LfNetwork calculation
     * @param matrixFactory the matrix factory for the LfNetwork calculation
     * @return A {@link ZoneDecomposition} instance containing the network decomposition into zones
     */
    public static ZoneDecomposition decompose(Network network, Set<String> internalVoltageLevelIds, LoadFlowParameters lfParameters, MatrixFactory matrixFactory) {
        // Create a LfNetwork
        OpenLoadFlowParameters lfParametersExt = OpenLoadFlowParameters.get(lfParameters);
        AcLoadFlowParameters acLfParameters = OpenLoadFlowParameters.createAcParameters(
            network, lfParameters, lfParametersExt, matrixFactory, new DTreeGraphConnectivityFactory<>()
        );
        List<LfNetwork> lfNetworks = LfNetwork.load(network, new LfNetworkLoaderImpl(), acLfParameters.getNetworkParameters());
        if (lfNetworks.size() > 1) {
            LOGGER.warn("More than one LfNetwork found, only the first one will be used");
        }
        LfNetwork lfNetwork = lfNetworks.getFirst();

        // Initialize zones lists
        List<LfBus> internalBuses = new ArrayList<>();
        List<LfBus> boundaryBuses = new ArrayList<>();
        List<LfBus> externalBuses = new ArrayList<>();

        // Retrieve internal buses
        lfNetwork.getBuses().stream()
            .filter(b -> isInternalBus(b, internalVoltageLevelIds))
            .sorted(Comparator.comparing(LfBus::getNum))
            .forEach(internalBuses::add);

        // Retrieve boundary buses
        lfNetwork.getBuses().stream()
            .filter(b -> isBoundaryBus(b, internalBuses))
            .sorted(Comparator.comparing(LfBus::getNum))
            .forEach(boundaryBuses::add);

        // Retrieve external buses
        lfNetwork.getBuses().stream()
            .filter(b -> !internalBuses.contains(b) && !boundaryBuses.contains(b))
            .sorted(Comparator.comparing(LfBus::getNum))
            .forEach(externalBuses::add);

        // Return the partition in the form of a ZoneDecomposition instance
        return new ZoneDecomposition(network, lfNetwork, internalBuses, boundaryBuses, externalBuses);
    }

    private static boolean isInternalBus(LfBus bus, Set<String> internalVoltageLevelIds) {
        // Internal buses are buses in the internal voltage levels
        // and 3-winding transformer star buses when one leg of the transformer is internal.
        return bus != null &&
            (internalVoltageLevelIds.contains(bus.getVoltageLevelId()) ||
                bus instanceof LfStarBus && bus.getBranches().stream()
                    .anyMatch(br -> internalVoltageLevelIds.contains(br.getBus1().getVoltageLevelId())
                        || internalVoltageLevelIds.contains(br.getBus2().getVoltageLevelId())));
    }

    private static boolean isBoundaryBus(LfBus lfBus, List<LfBus> internalBuses) {
        // A boundary bus is an external voltage level bus having a branch linking it to an internal bus
        return lfBus != null
            && !internalBuses.contains(lfBus)
            && lfBus.getBranches().stream()
            .anyMatch(br -> internalBuses.contains(br.getBus1()) || internalBuses.contains(br.getBus2()));
    }

    /**
     * Get the decomposed network.
     *
     * @return the decomposed network
     */
    public Network getNetwork() {
        return network;
    }

    /**
     * Get the main LfNetwork of the network.
     *
     * @return the main LfNetwork of the network
     */
    public LfNetwork getLfNetwork() {
        return lfNetwork;
    }

    /**
     * Get the list of buses in the internal zone.
     *
     * @return the list of buses in the internal zone
     */
    public List<LfBus> getInternalBuses() {
        return internalBuses;
    }

    /**
     * Get the list of buses in the boundary zone.
     *
     * @return the list of buses in the boundary zone
     */
    public List<LfBus> getBoundaryBuses() {
        return boundaryBuses;
    }

    /**
     * Get the list of buses in the external zone.
     *
     * @return the list of buses in the external zone
     */
    public List<LfBus> getExternalBuses() {
        return externalBuses;
    }

    /**
     * Get the set of internal voltage level IDs for a specified country within a given network.
     *
     * @param network the {@link Network} from which to retrieve the internal voltage level IDs
     * @param country the {@link Country} whose internal voltage level IDs are to be retrieved
     * @return a set of voltage level IDs corresponding to the specified country within the provided network
     * @throws NullPointerException if the provided country is null
     */
    public static Set<String> getCountryVoltageLevelIds(Network network, Country country) {
        Objects.requireNonNull(country);
        return network.getSubstationStream()
            .filter(s -> s.getNullableCountry() == country)
            .flatMap(Substation::getVoltageLevelStream)
            .map(VoltageLevel::getId)
            .collect(Collectors.toSet());
    }

    /**
     * Get the set of internal voltage level IDs for a specified TSO within a given network.
     *
     * @param network the {@link Network} from which to retrieve the internal voltage level IDs
     * @param tso the TSO whose internal voltage level IDs are to be retrieved
     * @return a set of voltage level IDs corresponding to the specified TSO within the provided network
     * @throws NullPointerException if the provided TSO is null
     */
    public static Set<String> getTsoVoltageLevelIds(Network network, String tso) {
        Objects.requireNonNull(tso);
        return network.getSubstationStream()
            .filter(s -> tso.equals(s.getTso()))
            .flatMap(Substation::getVoltageLevelStream)
            .map(VoltageLevel::getId)
            .collect(Collectors.toSet());
    }
}
