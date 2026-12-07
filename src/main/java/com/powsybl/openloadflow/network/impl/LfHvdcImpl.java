/*
 * Copyright (c) 2022-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network.impl;

import com.powsybl.commons.PowsyblException;
import com.powsybl.iidm.network.HvdcLine;
import com.powsybl.iidm.network.extensions.HvdcAngleDroopActivePowerControl;
import com.powsybl.iidm.network.extensions.HvdcOperatorActivePowerRange;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.util.Evaluable;
import com.powsybl.openloadflow.util.PerUnit;

import java.util.Objects;

import static com.powsybl.openloadflow.util.EvaluableConstants.NAN;

/**
 * @author Anne Tilloy {@literal <anne.tilloy at rte-france.com>}
 */
public class LfHvdcImpl extends AbstractElement implements LfHvdc {

    private final String id;

    private final LfBus bus1;

    private final LfBus bus2;

    private Evaluable p1 = NAN;

    private Evaluable p2 = NAN;

    private double r = Double.NaN;

    private double nominalV = Double.NaN;

    private LfVscConverterStation converterStation1;

    private LfVscConverterStation converterStation2;

    private boolean acEmulation;

    private AcEmulationControl acEmulationControl;

    public LfHvdcImpl(String id, LfBus bus1, LfBus bus2, LfNetwork network, HvdcLine hvdcLine, boolean acEmulation) {
        super(network);
        this.id = Objects.requireNonNull(id);
        this.bus1 = bus1;
        this.bus2 = bus2;
        this.nominalV = hvdcLine.getNominalV();
        this.r = hvdcLine.getR();
        HvdcAngleDroopActivePowerControl droopControl = hvdcLine.getExtension(HvdcAngleDroopActivePowerControl.class);
        this.acEmulation = acEmulation && droopControl != null && droopControl.isEnabled();
        HvdcOperatorActivePowerRange powerRange = hvdcLine.getExtension(HvdcOperatorActivePowerRange.class);
        double pMaxFromCS1toCS2;
        double pMaxFromCS2toCS1;
        if (powerRange != null) {
            pMaxFromCS1toCS2 = powerRange.getOprFromCS1toCS2();
            pMaxFromCS2toCS1 = powerRange.getOprFromCS2toCS1();
        } else {
            pMaxFromCS2toCS1 = hvdcLine.getMaxP();
            pMaxFromCS1toCS2 = hvdcLine.getMaxP();
        }
        if (this.acEmulation) {
            acEmulationControl = new AcEmulationControl(this, droopControl.getDroop(), droopControl.getP0(), pMaxFromCS1toCS2, pMaxFromCS2toCS1);
        }
    }

    private LfHvdcImpl(LfHvdcImpl other, LfNetwork network, LfBus bus1, LfBus bus2,
                       LfVscConverterStation converterStation1, LfVscConverterStation converterStation2) {
        super(network);
        this.id = other.id;
        this.bus1 = bus1;
        this.bus2 = bus2;
        this.r = other.r;
        this.nominalV = other.nominalV;
        this.acEmulation = other.acEmulation;
        if (other.acEmulationControl != null) {
            this.acEmulationControl = new AcEmulationControl(this, other.acEmulationControl);
        }
        setConverterStation1(converterStation1);
        setConverterStation2(converterStation2);
        this.disabled = other.disabled;
    }

    @Override
    public LfHvdc copy(LfNetwork copyNetwork) {
        return new LfHvdcImpl(this,
                copyNetwork,
                bus1 == null ? null : copyNetwork.getBusById(bus1.getId()),
                bus2 == null ? null : copyNetwork.getBusById(bus2.getId()),
                (LfVscConverterStation) copyNetwork.getGeneratorById(converterStation1.getId()),
                (LfVscConverterStation) copyNetwork.getGeneratorById(converterStation2.getId()));
    }

    @Override
    public ElementType getType() {
        return ElementType.HVDC;
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public LfBus getBus1() {
        return this.bus1;
    }

    @Override
    public LfBus getBus2() {
        return this.bus2;
    }

    @Override
    public LfBus getOtherBus(LfBus bus) {
        return bus.equals(bus1) ? bus2 : bus1;
    }

    @Override
    public void setDisabled(boolean disabled) {
        super.setDisabled(disabled); // for AC emulation equations only.
        if (!acEmulation && !disabled) {
            // re-active power transmission to initial target values.
            converterStation1.setTargetP(converterStation1.getInitialTargetP());
            converterStation2.setTargetP(converterStation2.getInitialTargetP());
        }
    }

    @Override
    public void setP1(Evaluable p1) {
        this.p1 = Objects.requireNonNull(p1);
    }

    @Override
    public Evaluable getP1() {
        return this.p1;
    }

    @Override
    public void setP2(Evaluable p2) {
        this.p2 = Objects.requireNonNull(p2);
    }

    @Override
    public Evaluable getP2() {
        return this.p2;
    }

    @Override
    public double getR() {
        return r / PerUnit.zb(nominalV);
    }

    @Override
    public boolean isAcEmulation() {
        return acEmulation;
    }

    @Override
    public void setAcEmulation(boolean acEmulation) {
        if (acEmulation && acEmulationControl == null) {
            throw new PowsyblException("Cannot switch to AC Emulation mode without defined AC Emulation Control");
        }
        if (this.acEmulation != acEmulation) {
            this.acEmulation = acEmulation;
            for (LfNetworkListener listener : network.getListeners()) {
                listener.onHvdcAcEmulationStatusChange(this, acEmulation ? acEmulationControl.getAcEmulationStatus() : null);
            }
        }
    }

    @Override
    public LfVscConverterStation getConverterStation1() {
        return converterStation1;
    }

    @Override
    public LfVscConverterStation getConverterStation2() {
        return converterStation2;
    }

    @Override
    public void setConverterStation1(LfVscConverterStation converterStation1) {
        this.converterStation1 = Objects.requireNonNull(converterStation1);
        converterStation1.setHvdc(this);
    }

    @Override
    public void setConverterStation2(LfVscConverterStation converterStation2) {
        this.converterStation2 = Objects.requireNonNull(converterStation2);
        converterStation2.setHvdc(this);
    }

    @Override
    public void updateState() {
        if (acEmulation) {
            switch (getAcEmulationControl().getAcEmulationStatus()) {
                case LINEAR_MODE -> {
                    ((LfVscConverterStationImpl) converterStation1).getStation().getTerminal().setP(p1.eval() * PerUnit.SB);
                    ((LfVscConverterStationImpl) converterStation2).getStation().getTerminal().setP(p2.eval() * PerUnit.SB);
                }
                case SATURATION_MODE_FROM_CS1_TO_CS2, SATURATION_MODE_FROM_CS2_TO_CS1, FROZEN -> { // VSCs targetP are in load convention
                    ((LfVscConverterStationImpl) converterStation1).getStation().getTerminal().setP(-converterStation1.getTargetP() * PerUnit.SB);
                    ((LfVscConverterStationImpl) converterStation2).getStation().getTerminal().setP(-converterStation2.getTargetP() * PerUnit.SB);
                }
            }
        }
    }

    @Override
    public AcEmulationControl getAcEmulationControl() {
        return acEmulationControl;
    }

    @Override
    public void updateAcEmulationStatus(AcEmulationControl.AcEmulationStatus acEmulationStatus) {
        double oldTargetP1 = converterStation1 != null ? converterStation1.getTargetP() : Double.NaN;
        double oldTargetP2 = converterStation2 != null ? converterStation2.getTargetP() : Double.NaN;
        acEmulationControl.setAcEmulationStatus(acEmulationStatus);
        // The target P of the converter stations depends on the status (it is zero in linear mode, whatever the value
        // they hold): a change of status changes it even when the held value does not change, so the generation target
        // P of their buses and the targets of the equation system have to be updated.
        notifyTargetPChange(converterStation1, oldTargetP1);
        notifyTargetPChange(converterStation2, oldTargetP2);
        for (LfNetworkListener listener : network.getListeners()) {
            listener.onHvdcAcEmulationStatusChange(this, acEmulationStatus);
        }
    }

    private void notifyTargetPChange(LfVscConverterStation converterStation, double oldTargetP) {
        if (converterStation == null || converterStation.getBus() == null) {
            return;
        }
        double newTargetP = converterStation.getTargetP();
        if (newTargetP != oldTargetP) {
            converterStation.getBus().invalidateGenerationTargetP();
            for (LfNetworkListener listener : network.getListeners()) {
                listener.onGenerationActivePowerTargetChange(converterStation, oldTargetP, newTargetP);
            }
        }
    }
}
