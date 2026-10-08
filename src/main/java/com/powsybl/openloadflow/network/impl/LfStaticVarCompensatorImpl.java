/**
 * Copyright (c) 2019, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network.impl;

import com.powsybl.iidm.network.MinMaxReactiveLimits;
import com.powsybl.iidm.network.ReactiveLimits;
import com.powsybl.iidm.network.ReactiveLimitsKind;
import com.powsybl.iidm.network.StaticVarCompensator;
import com.powsybl.iidm.network.extensions.StandbyAutomaton;
import com.powsybl.iidm.network.regulation.RegulationMode;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.util.PerUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public final class LfStaticVarCompensatorImpl extends AbstractLfGenerator implements LfStaticVarCompensator {

    private static final Logger LOGGER = LoggerFactory.getLogger(LfStaticVarCompensatorImpl.class);

    private final Ref<StaticVarCompensator> svcRef;

    private final ReactiveLimits reactiveLimits;

    double nominalV;

    private double slope = 0;

    double targetQ = 0;

    private StandByAutomaton standByAutomaton;

    private double b0 = 0.0;

    /**
     * Reactive limits depending on the current voltage of the SVC bus
     * (uses the generator bus field so that it stays correct on a deep copy).
     */
    private final class SvcReactiveLimits implements MinMaxReactiveLimits {

        @Override
        public double getMinQ() {
            double v = bus.getV() * nominalV;
            return svcRef.get().getBmin() * v * v;
        }

        @Override
        public double getMaxQ() {
            double v = bus.getV() * nominalV;
            return svcRef.get().getBmax() * v * v;
        }

        @Override
        public ReactiveLimitsKind getKind() {
            return ReactiveLimitsKind.MIN_MAX;
        }

        @Override
        public double getMinQ(double p) {
            return getMinQ();
        }

        @Override
        public double getMaxQ(double p) {
            return getMaxQ();
        }

        @Override
        public boolean hasProperty() {
            throw new UnsupportedOperationException("No property management");
        }

        @Override
        public String getProperty(String key) {
            throw new UnsupportedOperationException("No property management");
        }

        @Override
        public String setProperty(String key, String value) {
            throw new UnsupportedOperationException("No property management");
        }

        @Override
        public Set<String> getPropertyNames() {
            throw new UnsupportedOperationException("No property management");
        }

        @Override
        public String getProperty(String key, String defaultValue) {
            throw new UnsupportedOperationException("No property management");
        }

        @Override
        public boolean hasProperty(String key) {
            throw new UnsupportedOperationException("No property management");
        }

        @Override
        public boolean removeProperty(String key) {
            throw new UnsupportedOperationException("No property management");
        }
    }

    private LfStaticVarCompensatorImpl(StaticVarCompensator svc, LfNetwork network, LfNetworkParameters parameters,
                                       LfNetworkLoadingReport report) {
        super(network, 0, parameters);
        this.svcRef = Ref.create(svc, parameters.isCacheEnabled());
        this.nominalV = svc.getTerminal().getVoltageLevel().getNominalV();
        this.reactiveLimits = new SvcReactiveLimits();

        if (svc.isRegulating()) {
            switch (svc.getVoltageRegulation().getMode()) {
                case VOLTAGE, VOLTAGE_PER_REACTIVE_POWER -> setupVoltageControl(svc, parameters, report);
                case REACTIVE_POWER -> targetQ = -svc.getRegulatingTargetQ() / PerUnit.SB;
            }
        } else {
            targetQ = 0;
        }
    }

    private LfStaticVarCompensatorImpl(LfStaticVarCompensatorImpl other, LfNetwork network) {
        super(other, network);
        this.svcRef = other.svcRef;
        this.nominalV = other.nominalV;
        this.reactiveLimits = new SvcReactiveLimits();
        this.slope = other.slope;
        this.targetQ = other.targetQ;
        this.standByAutomaton = other.standByAutomaton;
        this.b0 = other.b0;
    }

    private void setupVoltageControl(StaticVarCompensator svc, LfNetworkParameters parameters, LfNetworkLoadingReport report) {
        setVoltageControl(svc.getRegulatingTargetV(), svc.getTerminal(), svc.getRegulatingTerminal(), parameters, report);

        // slope model: check if to be applied based on 1/ option and 2/ the regulation mode
        boolean svcWithVoltagePerReactivePowerControl = parameters.isVoltagePerReactivePowerControl()
            && svc.isWithMode(RegulationMode.VOLTAGE_PER_REACTIVE_POWER);

        // standby automaton: same, check if to be applied based on 1/ option and 2/ this SVC extension
        StandbyAutomaton standbyAutomaton = svc.getExtension(StandbyAutomaton.class);
        boolean svcWithStandbyAutomaton = parameters.isSvcVoltageMonitoring() && standbyAutomaton != null;

        // we can't do both slope model & standby automaton. Keep only standby automaton if both present.
        if (svcWithStandbyAutomaton && svcWithVoltagePerReactivePowerControl) {
            LOGGER.warn("Static var compensator {} has VOLTAGE_PER_REACTIVE_POWER regulation mode" +
                    " and StandbyAutomaton extensions: VOLTAGE_PER_REACTIVE_POWER regulation mode ignored", svc.getId());
            svcWithVoltagePerReactivePowerControl = false;
        }

        if (svcWithVoltagePerReactivePowerControl) {
            this.slope = svc.getVoltageRegulation().getSlope() * PerUnit.SB / nominalV;
        }
        if (svcWithStandbyAutomaton) {
            if (standbyAutomaton.getB0() != 0.0) {
                // a static var compensator with an extension stand by automaton includes an offset of B0,
                // whatever it is in stand by or not.
                b0 = standbyAutomaton.getB0();
            }
            if (standbyAutomaton.isStandby()) {
                standByAutomaton = new StandByAutomaton(standbyAutomaton.getHighVoltageThreshold() / nominalV,
                        standbyAutomaton.getLowVoltageThreshold() / nominalV,
                        standbyAutomaton.getHighVoltageSetpoint() / nominalV,
                        standbyAutomaton.getLowVoltageSetpoint() / nominalV);
                generatorControlType = GeneratorControlType.MONITORING_VOLTAGE;
            }
        }
    }

    @Override
    public LfGenerator copy(LfBus copyBus) {
        return new LfStaticVarCompensatorImpl(this, copyBus.getNetwork());
    }

    public static LfStaticVarCompensatorImpl create(StaticVarCompensator svc, LfNetwork network, AbstractLfBus bus, LfNetworkParameters parameters,
                                                    LfNetworkLoadingReport report) {
        Objects.requireNonNull(svc);
        Objects.requireNonNull(network);
        Objects.requireNonNull(bus);
        Objects.requireNonNull(parameters);
        Objects.requireNonNull(report);
        return new LfStaticVarCompensatorImpl(svc, network, parameters, report);
    }

    private StaticVarCompensator getSvc() {
        return svcRef.get();
    }

    @Override
    public String getId() {
        return getSvc().getId();
    }

    @Override
    public double getTargetQ() {
        return targetQ;
    }

    @Override
    public double getMinP() {
        return -Double.MAX_VALUE;
    }

    @Override
    public double getMaxP() {
        return Double.MAX_VALUE;
    }

    @Override
    protected Optional<ReactiveLimits> getReactiveLimits() {
        return Optional.of(reactiveLimits);
    }

    @Override
    public void updateState(LfNetworkStateUpdateParameters parameters) {
        double vSquare = bus.getV() * bus.getV() * nominalV * nominalV;
        double q = (Double.isNaN(calculatedQ) ? -targetQ : -calculatedQ) * PerUnit.SB;
        getSvc().getTerminal()
                .setP(0)
                .setQ(q - getB() * vSquare);
    }

    @Override
    public double getSlope() {
        return this.slope;
    }

    @Override
    public void setSlope(double slope) {
        this.slope = slope;
    }

    @Override
    public double getB0() {
        return b0;
    }

    @Override
    public double getBmin() {
        return getSvc().getBmin();
    }

    @Override
    public double getBmax() {
        return getSvc().getBmax();
    }

    @Override
    public Optional<StandByAutomaton> getStandByAutomaton() {
        return Optional.ofNullable(standByAutomaton);
    }

    @Override
    public Optional<LfBus.QLimitType> getQLimitType() {
        if (bus == null || isDisabled() || generatorControlType != GeneratorControlType.VOLTAGE || bus.isGeneratorVoltageControlEnabled()) {
            return Optional.empty();
        }
        return bus.getQLimitType().filter(qLimitType -> qLimitType == LfBus.QLimitType.MIN_Q || qLimitType == LfBus.QLimitType.MAX_Q);
    }

    @Override
    public double getB() {
        return b0 + getQLimitType().map(qLimitType -> qLimitType == LfBus.QLimitType.MIN_Q ? getBmin() : getBmax()).orElse(0.0);
    }

    // the bus SVC shunt susceptance depends on the disabling status and the control type of the SVC

    @Override
    public void setDisabled(boolean disabled) {
        super.setDisabled(disabled);
        if (bus != null) {
            bus.updateSvcShunt();
        }
    }

    @Override
    public void setGeneratorControlType(GeneratorControlType generatorControlType) {
        super.setGeneratorControlType(generatorControlType);
        if (bus != null) {
            bus.updateSvcShunt();
        }
    }

    @Override
    public int getReferencePriority() {
        // never selected
        return -1;
    }

    @Override
    public double getRangeQ(ReactiveRangeMode rangeMode) {
        // rangeQ is used for shared voltage control reactive distribution keys.
        // Note that rangeQ of SVCs is always calculated assuming nominal voltage
        // and is not re-evaluated during calculation with solved voltage.
        return (svcRef.get().getBmax() - svcRef.get().getBmin())
                * nominalV * nominalV / PerUnit.SB;
    }
}
