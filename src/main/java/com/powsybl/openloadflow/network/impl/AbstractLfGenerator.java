/*
 * Copyright (c) 2019-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network.impl;

import com.powsybl.commons.PowsyblException;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.extensions.ActivePowerControl;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.network.LfAsymGenerator;
import com.powsybl.openloadflow.network.util.NetworkReports;
import com.powsybl.openloadflow.util.PerUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public abstract class AbstractLfGenerator extends AbstractLfInjection implements LfGenerator, LfReferencePriorityInjection {

    private static final Logger LOGGER = LoggerFactory.getLogger(AbstractLfGenerator.class);

    private static final double POWER_EPSILON_SI = 1e-4;

    protected static final double DEFAULT_DROOP = 4; // why not

    protected final LfNetwork network;

    protected LfBus bus;

    protected double calculatedQ = Double.NaN;

    protected double targetV = Double.NaN;

    private boolean switchedToLocalVoltageRegulation = false;

    protected GeneratorControlType generatorControlType = GeneratorControlType.OFF;

    protected String controlledBusId;

    protected String controlledBranchId;

    protected TwoSides controlledBranchSide;

    protected double remoteTargetQ = Double.NaN;

    private boolean disabled;

    protected LfAsymGenerator asym;

    protected int referencePriority;

    protected boolean reference;

    private final boolean extrapolateReactiveLimits;

    protected boolean isTargetQForcedInReactiveLimits = false;

    protected boolean checkIfTargetQWithinReactiveLimits;

    protected final boolean isReactiveLimits;

    protected double tanPhi = Double.NaN;

    protected AbstractLfGenerator(LfNetwork network, double targetP, LfNetworkParameters parameters) {
        super(targetP, targetP);
        this.network = Objects.requireNonNull(network);
        this.isReactiveLimits = parameters.isReactiveLimits();
        this.extrapolateReactiveLimits = parameters.isExtrapolateReactiveLimits();
        // If parameter isReactiveLimits is active we should check the reactive limits in two cases:
        // forceTargetQInReactiveLimits or tanPhi (overriden later in setReactivePowerPerActivePowerControl())
        this.checkIfTargetQWithinReactiveLimits = parameters.isForceTargetQInReactiveLimits() && isReactiveLimits;
    }

    protected AbstractLfGenerator(AbstractLfGenerator other, LfNetwork network) {
        super(other.initialTargetP, other.targetP);
        this.network = Objects.requireNonNull(network);
        this.asym = other.asym;
        this.calculatedQ = other.calculatedQ;
        this.targetV = other.targetV;
        this.switchedToLocalVoltageRegulation = other.switchedToLocalVoltageRegulation;
        this.generatorControlType = other.generatorControlType;
        this.controlledBusId = other.controlledBusId;
        this.controlledBranchId = other.controlledBranchId;
        this.controlledBranchSide = other.controlledBranchSide;
        this.remoteTargetQ = other.remoteTargetQ;
        this.disabled = other.disabled;
        this.referencePriority = other.referencePriority;
        this.reference = other.reference;
        this.extrapolateReactiveLimits = other.extrapolateReactiveLimits;
        this.isReactiveLimits = other.isReactiveLimits;
        this.checkIfTargetQWithinReactiveLimits = other.checkIfTargetQWithinReactiveLimits;
        this.isTargetQForcedInReactiveLimits = other.isTargetQForcedInReactiveLimits;
        this.tanPhi = other.tanPhi;
    }

    protected record ActivePowerControlHelper(boolean participating, double participationFactor, double droop, double minTargetP, double maxTargetP) {

        @SuppressWarnings("unchecked")
        static ActivePowerControlHelper create(Injection<?> injection, double minP, double maxP) {
            boolean participating = true;
            double participationFactor = 0;
            double droop = DEFAULT_DROOP;
            double minTargetP = minP;
            double maxTargetP = maxP;

            var activePowerControl = injection.getExtension(ActivePowerControl.class);
            if (activePowerControl != null) {
                participating = activePowerControl.isParticipate();
                if (!Double.isNaN(activePowerControl.getDroop())) {
                    droop = activePowerControl.getDroop();
                }
                if (activePowerControl.getParticipationFactor() > 0) {
                    participationFactor = activePowerControl.getParticipationFactor();
                }
                if (activePowerControl.getMinTargetP().isPresent()) {
                    minTargetP = activePowerControl.getMinTargetP().getAsDouble();
                }
                if (activePowerControl.getMaxTargetP().isPresent()) {
                    maxTargetP = activePowerControl.getMaxTargetP().getAsDouble();
                }
            }

            return new ActivePowerControlHelper(participating, participationFactor, droop, minTargetP, maxTargetP);
        }
    }

    @Override
    public String getOriginalId() {
        return getId();
    }

    public LfBus getBus() {
        return bus;
    }

    public void setBus(LfBus bus) {
        this.bus = bus;
    }

    @Override
    public boolean isFictitious() {
        return false;
    }

    @Override
    public void setTargetP(double targetP) {
        if (targetP != this.targetP) {
            double oldTargetP = this.targetP;
            this.targetP = targetP;
            bus.invalidateGenerationTargetP();
            for (LfNetworkListener listener : bus.getNetwork().getListeners()) {
                listener.onGenerationActivePowerTargetChange(this, oldTargetP, targetP);
            }
        }
    }

    @Override
    public double getTargetV() {
        return targetV;
    }

    public boolean switchToLocalVoltageControl() {
        switchedToLocalVoltageRegulation = true;
        return false;
    }

    /**
     * Returns true if an equivalent local target voltage is defined, meaning this generator can be switched from
     * remote to local voltage control without having to rescale its target voltage.
     */
    public boolean hasEquivalentLocalTargetV() {
        return false;
    }

    @Override
    public GeneratorControlType getGeneratorControlType() {
        return generatorControlType;
    }

    @Override
    public void setGeneratorControlType(GeneratorControlType generatorControlType) {
        this.generatorControlType = Objects.requireNonNull(generatorControlType);
    }

    @Override
    public boolean hasRemoteReactivePowerControl() {
        return generatorControlType == GeneratorControlType.REMOTE_REACTIVE_POWER;
    }

    @Override
    public boolean hasReactivePowerPerActivePowerControl() {
        return generatorControlType == GeneratorControlType.REACTIVE_POWER_PER_ACTIVE_POWER;
    }

    @Override
    public OptionalDouble getRemoteControlReactiveKey() {
        return OptionalDouble.empty();
    }

    protected double checkIfWithinReactiveLimits(double targetQ) {
        if (checkIfTargetQWithinReactiveLimits) {
            double computedTargetQ = targetQ;
            double minQ = getMinQ();
            double maxQ = getMaxQ();
            if (computedTargetQ < minQ) {
                computedTargetQ = minQ;
            } else if (computedTargetQ > maxQ) {
                computedTargetQ = maxQ;
            }
            if (!isTargetQForcedInReactiveLimits && targetQ != computedTargetQ) { // Logging and reporting only on first update to avoid too much messages
                String message = NetworkReports.reportGeneratorWithUpdatedTargetQ(network.getReportNode(), this, targetQ * PerUnit.SB, computedTargetQ * PerUnit.SB);
                LOGGER.info(message);
                isTargetQForcedInReactiveLimits = true;
            }
            return computedTargetQ;
        }
        return targetQ;
    }

    protected abstract Optional<ReactiveLimits> getReactiveLimits();

    protected double getMinQ(double activePower) {
        if (getReactiveLimits().isEmpty()) {
            return -Double.MAX_VALUE;
        }
        ReactiveLimits reactiveLimits = getReactiveLimits().orElseThrow();
        if (reactiveLimits.getKind() == ReactiveLimitsKind.CURVE) {
            return ((ReactiveCapabilityCurve) reactiveLimits).getMinQ(activePower * PerUnit.SB, extrapolateReactiveLimits) / PerUnit.SB;
        } else if (reactiveLimits.getKind() == ReactiveLimitsKind.SHAPE) {
            return ((ReactiveCapabilityShape) reactiveLimits).getMinQ(activePower * PerUnit.SB, targetV * getBus().getNominalV());
        } else {
            return reactiveLimits.getMinQ(activePower * PerUnit.SB) / PerUnit.SB;
        }
    }

    protected double getMaxQ(double activePower) {
        if (getReactiveLimits().isEmpty()) {
            return Double.MAX_VALUE;
        }
        ReactiveLimits reactiveLimits = getReactiveLimits().orElseThrow();
        if (reactiveLimits.getKind() == ReactiveLimitsKind.CURVE) {
            return ((ReactiveCapabilityCurve) reactiveLimits).getMaxQ(activePower * PerUnit.SB, extrapolateReactiveLimits) / PerUnit.SB;
        } else if (reactiveLimits.getKind() == ReactiveLimitsKind.SHAPE) {
            return ((ReactiveCapabilityShape) reactiveLimits).getMaxQ(activePower * PerUnit.SB, targetV * getBus().getNominalV());
        } else {
            return reactiveLimits.getMaxQ(activePower * PerUnit.SB) / PerUnit.SB;
        }
    }

    @Override
    public double getMinQ() {
        return getMinQ(targetP);
    }

    @Override
    public double getMaxQ() {
        return getMaxQ(targetP);
    }

    @Override
    public double getRangeQ(ReactiveRangeMode rangeMode) {
        double rangeQ = Double.NaN;
        ReactiveLimits reactiveLimits = getReactiveLimits().orElse(null);
        if (reactiveLimits != null) {
            switch (reactiveLimits.getKind()) {
                case CURVE:
                    ReactiveCapabilityCurve reactiveCapabilityCurve = (ReactiveCapabilityCurve) reactiveLimits;
                    if (rangeMode == ReactiveRangeMode.MIN || rangeMode == ReactiveRangeMode.MAX) {
                        for (ReactiveCapabilityCurve.Point point : reactiveCapabilityCurve.getPoints()) {
                            if (Double.isNaN(rangeQ)) {
                                rangeQ = point.getMaxQ() - point.getMinQ();
                            } else {
                                rangeQ = rangeMode == ReactiveRangeMode.MAX ? Math.max(rangeQ, point.getMaxQ() - point.getMinQ())
                                                                            : Math.min(rangeQ, point.getMaxQ() - point.getMinQ());
                            }
                        }
                    } else if (rangeMode == ReactiveRangeMode.TARGET_P) {
                        rangeQ = reactiveLimits.getMaxQ(targetP * PerUnit.SB) - reactiveLimits.getMinQ(targetP * PerUnit.SB);
                    } else {
                        throw new PowsyblException("Unsupported reactive range mode: " + rangeMode);
                    }
                    break;

                case SHAPE:
                    ReactiveCapabilityShape reactiveCapabilityShape = (ReactiveCapabilityShape) reactiveLimits;
                    // TODO : RangeQ is computed only in the ReactiveRangeMode.TARGET_P way. MAX and MIN are not supported yet
                    if (rangeMode == ReactiveRangeMode.MIN || rangeMode == ReactiveRangeMode.MAX || rangeMode == ReactiveRangeMode.TARGET_P) {
                        if (getBus() != null) {
                            rangeQ = reactiveCapabilityShape.getMaxQ(targetP * PerUnit.SB, targetV * getBus().getNominalV())
                                    - reactiveCapabilityShape.getMinQ(targetP * PerUnit.SB, targetV * getBus().getNominalV());
                        } else {
                            rangeQ = reactiveCapabilityShape.getMaxQ(targetP * PerUnit.SB) - reactiveCapabilityShape.getMinQ(targetP * PerUnit.SB);
                        }
                    } else {
                        throw new PowsyblException("Unsupported reactive range mode for reactive capability shapes: " + rangeMode);
                    }
                    break;

                case MIN_MAX:
                    MinMaxReactiveLimits minMaxReactiveLimits = (MinMaxReactiveLimits) reactiveLimits;
                    rangeQ = minMaxReactiveLimits.getMaxQ() - minMaxReactiveLimits.getMinQ();
                    break;

                default:
                    throw new IllegalStateException("Unknown reactive limits kind: " + reactiveLimits.getKind());
            }
            return rangeQ / PerUnit.SB;
        } else {
            return Double.MAX_VALUE;
        }
    }

    @Override
    public double getCalculatedQ() {
        return calculatedQ;
    }

    @Override
    public void setCalculatedQ(double calculatedQ) {
        this.calculatedQ = calculatedQ;
    }

    @Override
    public LfBus getControlledBus() {
        return switchedToLocalVoltageRegulation ? bus : network.getBusById(controlledBusId);
    }

    protected void setVoltageControl(double targetV, Terminal terminal, Terminal regulatingTerminal, LfNetworkParameters parameters,
                                     LfNetworkLoadingReport report) {
        if (!checkVoltageControlConsistency(parameters, report)) {
            return;
        }
        Bus controlledBus = parameters.isBreakers() ? regulatingTerminal.getBusBreakerView().getBus() : regulatingTerminal.getBusView().getBus();
        if (controlledBus == null || controlledBus.getSynchronousComponent() == null) {
            LOGGER.warn("Regulating terminal of LfGenerator {} is out of voltage: voltage control discarded", getId());
            return;
        }
        boolean inSameSynchronousComponent = parameters.isBreakers()
                ? regulatingTerminal.getBusBreakerView().getBus().getSynchronousComponent().getNum() == terminal.getBusBreakerView().getBus().getSynchronousComponent().getNum()
                : regulatingTerminal.getBusView().getBus().getSynchronousComponent().getNum() == terminal.getBusView().getBus().getSynchronousComponent().getNum();
        if (!inSameSynchronousComponent) {
            LOGGER.warn("Regulating terminal of LfGenerator {} is not in the same synchronous component: voltage control discarded", getId());
            return;
        }
        if (!checkTargetV(getId(), targetV / regulatingTerminal.getVoltageLevel().getNominalV(), regulatingTerminal.getVoltageLevel().getNominalV(), parameters, report)) {
            return;
        }
        this.controlledBusId = controlledBus.getId();
        this.targetV = targetV / regulatingTerminal.getVoltageLevel().getNominalV();
        this.generatorControlType = GeneratorControlType.VOLTAGE;
    }

    protected boolean checkVoltageControlConsistency(LfNetworkParameters parameters, LfNetworkLoadingReport report) {
        return checkIfReactiveRangesAreLargeEnoughForVoltageControl(parameters, report) &&
                checkIfGeneratorStartedForVoltageControl(parameters, report) &&
                checkIfGeneratorIsInsideActivePowerLimitsForVoltageControl(parameters, report);
    }

    protected boolean checkIfReactiveRangesAreLargeEnoughForVoltageControl(LfNetworkParameters parameters, LfNetworkLoadingReport report) {
        if (!parameters.isReactiveLimits()) {
            return true;
        }

        boolean consistency = true;
        double rangeQ;
        switch (parameters.getReactiveRangeCheckMode()) {
            case MIN_MAX -> {
                double minRangeQ = getRangeQ(ReactiveRangeMode.MIN);
                double maxRangeQ = getRangeQ(ReactiveRangeMode.MAX);
                if (maxRangeQ < PlausibleValues.MIN_REACTIVE_RANGE / PerUnit.SB || minRangeQ == 0.0) {
                    LOGGER.trace("Discard generator '{}' from voltage control because min or max reactive ranges (min: {} and max: {}) are too small", getId(), minRangeQ, maxRangeQ);
                    consistency = false;
                }
            }
            case MAX -> {
                rangeQ = getRangeQ(ReactiveRangeMode.MAX);
                if (rangeQ < PlausibleValues.MIN_REACTIVE_RANGE / PerUnit.SB) {
                    LOGGER.trace("Discard generator '{}' from voltage control because max reactive range ({}) is too small", getId(), rangeQ);
                    consistency = false;
                }
            }
            case TARGET_P -> {
                rangeQ = getRangeQ(ReactiveRangeMode.TARGET_P);
                if (rangeQ < PlausibleValues.MIN_REACTIVE_RANGE / PerUnit.SB) {
                    LOGGER.trace("Discard generator '{}' from voltage control because reactive range at targetP ({}) is too small", getId(), rangeQ);
                    consistency = false;
                }
            }
            default ->
                    throw new IllegalStateException("Unknown reactive range check mode: " + parameters.getReactiveRangeCheckMode());
        }
        if (!consistency) {
            if (report.detailed) {
                report.reportGeneratorsDiscardedFromVoltageControlBecauseReactiveRangeIsTooSmall.add(
                    NetworkReports.createRootReportGeneratorsDiscardedFromVoltageControlBecauseReactiveRangeIsTooSmall(report.firstRootReportNode, this));
            }
            report.generatorsDiscardedFromVoltageControlBecauseReactiveRangeIsTooSmall++;
        }
        return consistency;
    }

    protected boolean checkIfGeneratorStartedForVoltageControl(LfNetworkParameters parameters, LfNetworkLoadingReport report) {
        if (parameters.isGeneratorsWithZeroMwTargetAreNotStarted() && Math.abs(getTargetP()) < POWER_EPSILON_SI && getMinP() > POWER_EPSILON_SI) {
            if (report.detailed) {
                report.reportGeneratorsDiscardedFromVoltageControlBecauseNotStarted.add(
                    NetworkReports.createRootReportGeneratorsDiscardedFromVoltageControlBecauseNotStarted(report.firstRootReportNode, this));
            }
            LOGGER.trace("Discard generator '{}' from voltage control because not started (targetP={} MW, minP={} MW)", getId(), getTargetP() * PerUnit.SB, getMinP() * PerUnit.SB);
            report.generatorsDiscardedFromVoltageControlBecauseNotStarted++;
            return false;
        }
        return true;
    }

    protected boolean checkIfGeneratorIsInsideActivePowerLimitsForVoltageControl(LfNetworkParameters parameters, LfNetworkLoadingReport report) {
        if (parameters.isUseActiveLimits() &&
            parameters.isDisableVoltageControlOfGeneratorsOutsideActivePowerLimits() &&
            (getTargetP() < getMinP() || getTargetP() > getMaxP())) {
            if (report.detailed) {
                report.reportGeneratorsDiscardedFromVoltageControlBecauseTargetPIsOutsideActiveLimits.add(
                    NetworkReports.createRootReportGeneratorsDiscardedFromVoltageControlBecauseTargetPIsOutsideActiveLimits(report.firstRootReportNode, this));
            }
            LOGGER.trace("Discard generator '{}' from voltage control because targetP is outside active power limits (targetP={} MW, minP={} MW, maxP={} MW)",
                getId(), getTargetP() * PerUnit.SB, getMinP() * PerUnit.SB, getMaxP() * PerUnit.SB);
            report.generatorsDiscardedFromVoltageControlBecauseTargetPIsOutsideActiveLimits++;
            return false;
        }
        return true;
    }

    public static boolean checkTargetV(String generatorId, double targetV, double nominalV, LfNetworkParameters parameters, LfNetworkLoadingReport report) {
        // check that targetV has a plausible value (wrong nominal voltage issue)
        if (!VoltageControl.checkTargetV(targetV, nominalV, parameters)) {
            LOGGER.trace("Discard generator '{}' from voltage control because of implausible target voltage: {} pu",
                generatorId, targetV);
            if (report != null) {
                if (report.detailed) {
                    report.reportGeneratorsDiscardedFromVoltageControlBecauseImplausibleTargetVoltage.add(
                        NetworkReports.createRootReportGeneratorsDiscardedFromVoltageControlBecauseImplausibleTargetVoltage(report.firstRootReportNode, generatorId, targetV));
                }
                report.generatorsDiscardedFromVoltageControlBecauseImplausibleTargetVoltage++;
            }
            return false;
        }
        return true;
    }

    protected void setRemoteReactivePowerControl(Terminal regulatingTerminal, double remoteTargetQ) {
        Connectable<?> connectable = regulatingTerminal.getConnectable();
        if (connectable instanceof Branch<?> branch) {
            this.controlledBranchSide = branch.getSide(regulatingTerminal);
            this.controlledBranchId = branch.getId();
        } else if (connectable instanceof ThreeWindingsTransformer t3w) {
            this.controlledBranchSide = TwoSides.ONE; // side 2 is star bus of t3w.
            this.controlledBranchId = LfLegBranch.getId(t3w.getSide(regulatingTerminal), t3w.getId());
        } else {
            LOGGER.error("Generator '{}' is remotely controlling reactive power of an instance of {}: not supported",
                    getId(), connectable.getClass());
            return;
        }
        this.generatorControlType = GeneratorControlType.REMOTE_REACTIVE_POWER;
        this.remoteTargetQ = remoteTargetQ / PerUnit.SB;
    }

    protected void setReactivePowerPerActivePowerControl(double tanPhi) {
        if (Double.isNaN(tanPhi)) {
            throw new PowsyblException("Cannot set REACTIVE_POWER_PER_ACTIVE_POWER with NaN slope");
        }
        this.tanPhi = tanPhi;
        this.generatorControlType = GeneratorControlType.REACTIVE_POWER_PER_ACTIVE_POWER;
        if (isReactiveLimits) {
            checkIfTargetQWithinReactiveLimits = true;
        }
    }

    @Override
    public LfBranch getControlledBranch() {
        return network.getBranchById(controlledBranchId);
    }

    @Override
    public TwoSides getControlledBranchSide() {
        return controlledBranchSide;
    }

    @Override
    public double getRemoteTargetQ() {
        return remoteTargetQ;
    }

    @Override
    public void setParticipating(boolean participating) {
        // nothing to do
    }

    public static boolean checkActivePowerControl(String generatorId, double targetP, double maxP,
                                                  double minTargetP, double maxTargetP, LfNetworkParameters parameters, LfNetworkLoadingReport report) {
        if (parameters.isGeneratorsWithZeroMwTargetAreNotStarted() && Math.abs(targetP) < POWER_EPSILON_SI) {
            // if generator is not started, it is not participating, and we can skip the rest of the checks
            LOGGER.trace("Discard generator '{}' from active power control because targetP ({} MW) equals 0",
                    generatorId, targetP);
            if (report != null) {
                if (report.detailed) {
                    report.reportGeneratorsDiscardedFromActivePowerControlBecauseTargetEqualsToZero.add(
                        NetworkReports.createRootReportGeneratorsDiscardedFromActivePowerControlBecauseTargetEqualsToZero(report.firstRootReportNode, generatorId, targetP));
                }
                report.generatorsDiscardedFromActivePowerControlBecauseTargetEqualsToZero++;
            }
            return false;
        }

        boolean participating = true;
        if (maxP > parameters.getPlausibleActivePowerLimit()) {
            // note that we still want this check applied even if active power limits are not to be enforced,
            // e.g. in case of distribution modes proportional to maxP or remaining margin, we don't want to introduce crazy high participation
            // factors for fictitious elements.
            LOGGER.trace("Discard generator '{}' from active power control because maxP ({} MW) > plausibleLimit ({} MW)",
                    generatorId, maxP, parameters.getPlausibleActivePowerLimit());
            if (report != null) {
                if (report.detailed) {
                    report.reportGeneratorsDiscardedFromActivePowerControlBecauseMaxPNotPlausible.add(
                        NetworkReports.createRootReportGeneratorsDiscardedFromActivePowerControlBecauseMaxPNotPlausible(report.firstRootReportNode,
                            generatorId, maxP, parameters.getPlausibleActivePowerLimit()));
                }
                report.generatorsDiscardedFromActivePowerControlBecauseMaxPNotPlausible++;
            }
            participating = false;
        }
        if (!parameters.isUseActiveLimits()) {
            // if active power limits are not to be enforced, we can skip the rest of the checks
            return participating;
        }
        if (targetP > maxTargetP) {
            LOGGER.trace("Discard generator '{}' from active power control because targetP ({} MW) > maxTargetP ({} MW)",
                    generatorId, targetP, maxTargetP);
            if (report != null) {
                if (report.detailed) {
                    report.reportGeneratorsDiscardedFromActivePowerControlBecauseTargetPGreaterThanMaxP.add(
                        NetworkReports.createRootReportGeneratorsDiscardedFromActivePowerControlBecauseTargetPGreaterThanMaxP(report.firstRootReportNode, generatorId, targetP, maxTargetP));
                }
                report.generatorsDiscardedFromActivePowerControlBecauseTargetPGreaterThanMaxP++;
            }
            participating = false;
        }
        if (targetP < minTargetP) {
            LOGGER.trace("Discard generator '{}' from active power control because targetP ({} MW) < minTargetP ({} MW)",
                    generatorId, targetP, minTargetP);
            if (report != null) {
                if (report.detailed) {
                    report.reportGeneratorsDiscardedFromActivePowerControlBecauseTargetPLowerThanMinP.add(
                        NetworkReports.createRootReportGeneratorsDiscardedFromActivePowerControlBecauseTargetPLowerThanMinP(report.firstRootReportNode, generatorId, targetP, minTargetP));
                }
                report.generatorsDiscardedFromActivePowerControlBecauseTargetPLowerThanMinP++;
            }
            participating = false;
        }
        if ((maxTargetP - minTargetP) < POWER_EPSILON_SI) {
            LOGGER.trace("Discard generator '{}' from active power control because maxP ({} MW) equals minP ({} MW)",
                    generatorId, maxTargetP, minTargetP);
            if (report != null) {
                if (report.detailed) {
                    report.reportGeneratorsDiscardedFromActivePowerControlBecauseMaxPEqualsMinP.add(
                        NetworkReports.createRootReportGeneratorsDiscardedFromActivePowerControlBecauseMaxPEqualsMinP(report.firstRootReportNode, generatorId, maxTargetP, minTargetP));
                }
                report.generatorsDiscardedFromActivePowerControlBecauseMaxPEqualsMinP++;
            }
            participating = false;
        }
        return participating;
    }

    @Override
    public String toString() {
        return getId();
    }

    @Override
    public boolean isDisabled() {
        return disabled;
    }

    @Override
    public void setDisabled(boolean disabled) {
        this.disabled = disabled;
    }

    @Override
    public LfAsymGenerator getAsym() {
        return asym;
    }

    @Override
    public void setAsym(LfAsymGenerator asym) {
        this.asym = asym;
    }

    @Override
    public int getReferencePriority() {
        return referencePriority;
    }

    @Override
    public void setReferencePriority(int referencePriority) {
        this.referencePriority = referencePriority;
    }

    @Override
    public boolean isReference() {
        return reference;
    }

    @Override
    public void setReference(boolean reference) {
        this.reference = reference;
    }

    @Override
    public void reApplyActivePowerControlChecks(LfNetworkParameters parameters, LfNetworkLoadingReport report) {
        // nothing to do
    }
}
