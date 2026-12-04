/**
 * Copyright (c) 2025, Coreso SA (https://www.coreso.eu/) and TSCNET Services GmbH (https://www.tscnet.eu/)
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network.action;

import com.powsybl.action.HvdcAction;
import com.powsybl.iidm.network.HvdcLine;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.util.HvdcUtils;
import com.powsybl.openloadflow.network.LfContingency;
import com.powsybl.openloadflow.network.LfHvdc;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.LfNetworkParameters;
import com.powsybl.openloadflow.util.PerUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * @author Bertrand Rix {@literal <bertrand.rix at artelys.com>}
 * @author Anne Tilloy {@literal <anne.tilloy at rte-france.com>}
 * @author Jean-Luc Bouchot {@literal <jlbouchot at gmail.com>}
 */
public class LfHvdcAction extends AbstractLfAction<HvdcAction> {

    private static final Logger LOGGER = LoggerFactory.getLogger(LfHvdcAction.class);

    private final LfHvdc lfHvdc;

    /**
     * Target P (per unit, generator convention) of the converter stations for the active power set point of the
     * action, null if the action has no active power set point.
     */
    private double[] setPointTargetP;

    public LfHvdcAction(HvdcAction action, LfNetwork network) {
        this(action, null, network);
    }

    /**
     * @param network the IIDM network, needed to support an action with an active power set point (the losses of the
     *                HVDC line are needed to compute the active power of the inverter)
     */
    public LfHvdcAction(HvdcAction action, Network network, LfNetwork lfNetwork) {
        super(action);
        // The supported actions are: switching an HVDC line operated in AC emulation into an active power set point
        // operation mode, and changing the active power set point (and the converters mode) of a VSC HVDC line.
        if (action.isAcEmulationEnabled().orElse(false)) {
            throw new UnsupportedOperationException("Hvdc action: enabling ac emulation mode through an action is not supported yet.");
        }
        lfHvdc = lfNetwork.getHvdcById(action.getHvdcId());
        if (action.getActivePowerSetpoint().isPresent() && network != null) {
            HvdcLine hvdcLine = network.getHvdcLine(action.getHvdcId());
            if (hvdcLine != null) {
                setPointTargetP = computeSetPointTargetP(action, hvdcLine);
            }
        }
    }

    /**
     * Same computation as {@link HvdcUtils#getConverterStationTargetP}, for the set point and the converters mode of the action.
     */
    private static double[] computeSetPointTargetP(HvdcAction action, HvdcLine hvdcLine) {
        double setPoint = action.getActivePowerSetpoint().orElseThrow();
        if (action.isRelativeValue().orElse(false)) {
            setPoint += hvdcLine.getActivePowerSetpoint();
        }
        HvdcLine.ConvertersMode convertersMode = action.getConverterMode().orElse(hvdcLine.getConvertersMode());
        boolean side1Rectifier = convertersMode == HvdcLine.ConvertersMode.SIDE_1_RECTIFIER_SIDE_2_INVERTER;
        double rectifierLossFactor = (side1Rectifier ? hvdcLine.getConverterStation1() : hvdcLine.getConverterStation2()).getLossFactor();
        double inverterLossFactor = (side1Rectifier ? hvdcLine.getConverterStation2() : hvdcLine.getConverterStation1()).getLossFactor();
        double rectifierPDc = setPoint * (1 - rectifierLossFactor / 100);
        double inverterPDc = rectifierPDc - HvdcUtils.getHvdcLineLosses(rectifierPDc, hvdcLine.getNominalV(), hvdcLine.getR());
        double inverterPAc = inverterPDc * (1 - inverterLossFactor / 100);
        // generator convention: the rectifier consumes the set point, the inverter produces what remains after the losses
        double rectifierTargetP = -setPoint / PerUnit.SB;
        double inverterTargetP = inverterPAc / PerUnit.SB;
        return side1Rectifier ? new double[] {rectifierTargetP, inverterTargetP} : new double[] {inverterTargetP, rectifierTargetP};
    }

    public LfHvdc getLfHvdc() {
        return lfHvdc;
    }

    /**
     * Whether the action switches off the AC emulation of an HVDC line which is currently operated in AC emulation.
     */
    public boolean disablesAcEmulation() {
        return isValid() && lfHvdc.isAcEmulation() && !action.isAcEmulationEnabled().orElse(true);
    }

    @Override
    public boolean isValid() {
        return lfHvdc != null;
    }

    @Override
    public boolean apply(LfNetwork network, LfContingency contingency, LfNetworkParameters networkParameters) {
        if (!isValid()) {
            LOGGER.warn("Hvdc action {}: hvdc line not found", action.getId());
            return false;
        }
        if (lfHvdc.isDisabled()) {
            LOGGER.warn("Hvdc action {}: HVDC is disconnected, no HVDC action can be computed", action.getId());
            return false;
        }
        if (lfHvdc.isAcEmulation()) {
            if (action.isAcEmulationEnabled().isEmpty()) {
                // the set point of an HVDC line operated in AC emulation is not used
                LOGGER.warn("Hvdc action {}: the HVDC line is operated in AC emulation and the action does not disable it, the action has no effect", action.getId());
                return false;
            }
            // the operation mode changes from AC emulation to fixed active power set point.
            lfHvdc.setAcEmulation(false);
            if (setPointTargetP == null) {
                // active power set point is set at the last computed ac emulation active power flow (at post-contingency state)
                lfHvdc.getConverterStation1().setTargetP(-lfHvdc.getAcEmulationControl().getComputedAcEmulationP1());
                lfHvdc.getConverterStation2().setTargetP(-lfHvdc.getAcEmulationControl().getComputedAcEmulationP2());
                return true;
            }
        }
        if (setPointTargetP == null) {
            LOGGER.warn("Hvdc action {}: no active power set point and no ac emulation to disable, the action has no effect", action.getId());
            return false;
        }
        lfHvdc.getConverterStation1().setTargetP(setPointTargetP[0]);
        lfHvdc.getConverterStation2().setTargetP(setPointTargetP[1]);
        return true;
    }
}
