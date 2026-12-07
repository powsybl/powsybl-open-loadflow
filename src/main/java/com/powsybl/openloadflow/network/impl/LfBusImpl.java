/*
 * Copyright (c) 2019-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network.impl;

import com.powsybl.contingency.violations.BusBreakerViolationLocation;
import com.powsybl.contingency.violations.NodeBreakerViolationLocation;
import com.powsybl.contingency.violations.ViolationLocation;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.extensions.LoadAsymmetrical;
import com.powsybl.iidm.network.extensions.ReferenceTerminals;
import com.powsybl.iidm.network.extensions.SlackTerminal;
import com.powsybl.iidm.network.util.HypotheticalTopology;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.util.PerUnit;
import com.powsybl.security.results.BusResult;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class LfBusImpl extends AbstractLfBus {

    private final Ref<Bus> busRef;

    private final double nominalV;

    private final double lowVoltageLimit;

    private final double highVoltageLimit;

    private final boolean participating;

    private final boolean breakers;

    private final Country country;

    private final List<String> bbsIds;

    private final double fictitiousInjectionTargetP;

    private final double fictitiousInjectionTargetQ;

    // Lazy initialiation
    private ViolationLocation violationLocation = null;

    protected LfBusImpl(Bus bus, LfNetwork network, double v, double angle, LfNetworkParameters parameters,
                        boolean participating) {
        super(network, v, angle, bus.getSynchronousComponent().getNum(), parameters);
        this.busRef = Ref.create(bus, parameters.isCacheEnabled());
        nominalV = bus.getVoltageLevel().getNominalV();
        lowVoltageLimit = bus.getVoltageLevel().getLowVoltageLimit();
        highVoltageLimit = bus.getVoltageLevel().getHighVoltageLimit();
        this.participating = participating;
        this.breakers = parameters.isBreakers();
        country = bus.getVoltageLevel().getSubstation().flatMap(Substation::getCountry).orElse(null);
        fictitiousInjectionTargetP = bus.getFictitiousP0() / PerUnit.SB;
        fictitiousInjectionTargetQ = bus.getFictitiousQ0() / PerUnit.SB;
        if (bus.getVoltageLevel().getTopologyKind() == TopologyKind.NODE_BREAKER) {
            bbsIds = bus.getConnectedTerminalStream()
                    .map(Terminal::getConnectable)
                    .filter(BusbarSection.class::isInstance)
                    .map(Connectable::getId)
                    .toList();
        } else {
            bbsIds = Collections.emptyList();
        }

    }

    private LfBusImpl(LfBusImpl other, LfNetwork network) {
        super(other, network);
        this.busRef = other.busRef;
        this.nominalV = other.nominalV;
        this.lowVoltageLimit = other.lowVoltageLimit;
        this.highVoltageLimit = other.highVoltageLimit;
        this.participating = other.participating;
        this.breakers = other.breakers;
        this.country = other.country;
        this.bbsIds = other.bbsIds;
        this.fictitiousInjectionTargetP = other.fictitiousInjectionTargetP;
        this.fictitiousInjectionTargetQ = other.fictitiousInjectionTargetQ;
    }

    private static void createAsym(Bus bus, LfBusImpl lfBus) {
        double totalDeltaPa = 0;
        double totalDeltaQa = 0;
        double totalDeltaPb = 0;
        double totalDeltaQb = 0;
        double totalDeltaPc = 0;
        double totalDeltaQc = 0;
        for (Load load : bus.getLoads()) {
            var extension = load.getExtension(LoadAsymmetrical.class);
            if (extension != null) {
                totalDeltaPa += extension.getDeltaPa() / PerUnit.SB;
                totalDeltaQa += extension.getDeltaQa() / PerUnit.SB;
                totalDeltaPb += extension.getDeltaPb() / PerUnit.SB;
                totalDeltaQb += extension.getDeltaQb() / PerUnit.SB;
                totalDeltaPc += extension.getDeltaPc() / PerUnit.SB;
                totalDeltaQc += extension.getDeltaQc() / PerUnit.SB;
            }
        }
        lfBus.setAsym(new LfAsymBus(totalDeltaPa, totalDeltaQa, totalDeltaPb, totalDeltaQb, totalDeltaPc, totalDeltaQc));
    }

    @Override
    public LfBus copy(LfNetwork copyNetwork) {
        return new LfBusImpl(this, copyNetwork);
    }

    public static LfBusImpl create(Bus bus, LfNetwork network, LfNetworkParameters parameters, boolean participating) {
        Objects.requireNonNull(bus);
        Objects.requireNonNull(parameters);
        var lfBus = new LfBusImpl(bus, network, bus.getV(), Math.toRadians(bus.getAngle()), parameters, participating);
        if (parameters.isAsymmetrical()) {
            createAsym(bus, lfBus);
        }
        return lfBus;
    }

    private Bus getBus() {
        return busRef.get();
    }

    @Override
    public String getId() {
        return getBus().getId();
    }

    @Override
    public String getVoltageLevelId() {
        return getBus().getVoltageLevel().getId();
    }

    @Override
    public boolean isFictitious() {
        return false;
    }

    @Override
    public double getNominalV() {
        return nominalV;
    }

    @Override
    public double getLowVoltageLimit() {
        return lowVoltageLimit / nominalV;
    }

    @Override
    public double getHighVoltageLimit() {
        return highVoltageLimit / nominalV;
    }

    @Override
    public void updateState(LfNetworkStateUpdateParameters parameters) {
        var bus = getBus();
        if (!parameters.isDc()) {
            bus.setV(Math.max(v, 0.0));
        }
        bus.setAngle(Math.toDegrees(angle));

        // update slack bus
        if (slack && parameters.isWriteSlackBus()) {
            SlackTerminal.attach(bus);
        }
        if (reference && parameters.isWriteReferenceTerminals() && parameters.getReferenceBusSelectionMode() == ReferenceBusSelectionMode.FIRST_SLACK) {
            bus.getConnectedTerminalStream().findFirst().ifPresent(ReferenceTerminals::addTerminal);
        }

        super.updateState(parameters);
    }

    @Override
    public boolean isParticipating() {
        return participating;
    }

    @Override
    public List<BusResult> createBusResults() {
        var bus = getBus();
        if (breakers) {
            if (bbsIds.isEmpty()) {
                return List.of(new BusResult(getVoltageLevelId(), bus.getId(), v, Math.toDegrees(angle)));
            } else {
                return bbsIds.stream()
                        .map(bbsId -> new BusResult(getVoltageLevelId(), bbsId, v, Math.toDegrees(angle)))
                        .collect(Collectors.toList());
            }
        } else {
            return getConfiguredBusIds(bus)
                    .stream().map(busId -> new BusResult(getVoltageLevelId(), busId, v, Math.toDegrees(angle))).collect(Collectors.toList());
        }
    }

    @Override
    public Optional<Country> getCountry() {
        return Optional.ofNullable(country);
    }

    @Override
    public double getTargetP() {
        if (asym != null) {
            return getGenerationTargetP();
            // we use the detection of the asymmetry extension at bus to check if we are in asymmetrical calculation
            // in this case, load target is set to zero and the constant-balanced load model (in 3 phased representation)
            // is replaced by a model depending on v1, v2, v0 (equivalent fortescue representation)
        }
        return super.getTargetP();
    }

    @Override
    public double getTargetQ() {
        if (asym != null) {
            return getGenerationTargetQ();
            // we use the detection of the asymmetry extension at bus to check if we are in asymmetrical calculation
            // in this case, load target is set to zero and the constant power load model (in 3 phased representation)
            // is replaced by a model depending on v1, v2, v0 (equivalent fortescue representation)
        }
        return super.getTargetQ();
    }

    @Override
    public double getFictitiousInjectionTargetP() {
        return fictitiousInjectionTargetP;
    }

    @Override
    public double getFictitiousInjectionTargetQ() {
        return fictitiousInjectionTargetQ;
    }

    public ViolationLocation getViolationLocation() {
        return computeViolationLocation();
    }

    /**
     * The ids of the buses of the bus/breaker view merged in a bus of the bus view of a voltage level with a
     * bus/breaker topology. The bus may be a bus of a hypothetical topology: it is not looked for in the network.
     */
    private static List<String> getConfiguredBusIds(Bus mergedBus) {
        if (mergedBus instanceof HypotheticalTopology.HypotheticalBus) {
            return mergedBus.getConnectedTerminalStream()
                    .map(t -> t.getBusBreakerView().getConnectableBus().getId())
                    .distinct()
                    .toList();
        }
        return mergedBus.getVoltageLevel().getBusBreakerView().getBusStreamFromBusViewBusId(mergedBus.getId())
                .map(Identifiable::getId)
                .toList();
    }

    private ViolationLocation computeViolationLocation() {
        TopologyKind topologyKind = getBus().getVoltageLevel().getTopologyKind();
        if (violationLocation == null) {
            violationLocation = switch (topologyKind) {
                case NODE_BREAKER -> {
                    List<Integer> nodes = getBus().getConnectedTerminalStream().map(t -> t.getNodeBreakerView().getNode()).toList();
                    yield nodes.isEmpty() ? null : new NodeBreakerViolationLocation(getVoltageLevelId(), nodes);
                }
                case BUS_BREAKER -> {
                    // are we in breaker mode ?
                    var busBreakerView = getBus().getVoltageLevel().getBusBreakerView();
                    if (busBreakerView.getBus(getBus().getId()) != null) {
                        yield new BusBreakerViolationLocation(List.of(getBus().getId()));
                    } else {
                        // Bus is a merged bus from thebus view
                        List<String> busIds = getConfiguredBusIds(getBus()).stream().sorted().toList();
                        yield busIds.isEmpty() ? null : new BusBreakerViolationLocation(busIds);
                    }
                }
            };
        }
        return violationLocation;
    }
}
