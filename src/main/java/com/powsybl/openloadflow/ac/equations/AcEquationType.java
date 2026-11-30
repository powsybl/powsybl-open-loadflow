/**
 * Copyright (c) 2021, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac.equations;

import com.powsybl.iidm.network.TwoSides;
import com.powsybl.openloadflow.equations.Quantity;
import com.powsybl.openloadflow.network.ElementType;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public enum AcEquationType implements Quantity {
    BUS_TARGET_P("bus_target_p", ElementType.BUS), // bus active power target
    BUS_TARGET_Q("bus_target_q", ElementType.BUS), // bus reactive power target
    BUS_TARGET_V("bus_target_v", ElementType.BUS), // bus voltage magnitude control
    BUS_TARGET_PHI("bus_target_\u03C6", ElementType.BUS), // slack bus voltage angle target
    SHUNT_TARGET_B("shunt_target_b", ElementType.SHUNT_COMPENSATOR), // shunt susceptance
    BRANCH_TARGET_P1("branch_target_p1", ElementType.BRANCH), // active power at side 1 of a branch, phase shifter active flow control
    BRANCH_TARGET_P2("branch_target_p2", ElementType.BRANCH), // active power at side 2 of a branch, phase shifter active flow control
    BRANCH_TARGET_Q1("branch_target_q1", ElementType.BRANCH), // reactive power at side 1 of a branch, generator reactive power control
    BRANCH_TARGET_Q2("branch_target_q2", ElementType.BRANCH), // reactive power at side 2 of a branch, generator reactive power control
    BRANCH_TARGET_ALPHA1("branch_target_\u03B1", ElementType.BRANCH), // phase shifter constant shift
    BRANCH_TARGET_RHO1("branch_target_\u03C1", ElementType.BRANCH), // transformer constant voltage control
    DISTR_Q("distr_q", ElementType.BUS), // remote control reactive power distribution, both for voltage and reactive power control
    ZERO_V("zero_v", ElementType.BRANCH), // zero impedance branch, voltage magnitude equality
    ZERO_PHI("zero_\u03C6", ElementType.BRANCH), // zero impedance branch, voltage angle equality
    DISTR_RHO("distr_\u03C1", ElementType.BRANCH), // remote transformer voltage control ratio distribution
    DISTR_SHUNT_B("distr_b", ElementType.SHUNT_COMPENSATOR), // shunt remote voltage control susceptance distribution
    DUMMY_TARGET_P("dummy_target_p", ElementType.BRANCH),
    DUMMY_TARGET_Q("dummy_target_q", ElementType.BRANCH),
    BUS_DISTR_SLACK_P("bus_distr_slack_p", ElementType.BUS), // multiple slack buses distribution
    BUS_TARGET_IX_ZERO("bus_target_ix_zero", ElementType.BUS), // bus real part current target for zero sequence
    BUS_TARGET_IY_ZERO("bus_target_iy_zero", ElementType.BUS), // bus imaginary part current target for zero sequence
    BUS_TARGET_IX_NEGATIVE("bus_target_ix_negative", ElementType.BUS), // bus real part current target for negative sequence
    BUS_TARGET_IY_NEGATIVE("bus_target_iy_negative", ElementType.BUS), // bus imaginary part current target for negative sequence
    DC_BUS_TARGET_I("dc_bus_target_i", ElementType.DC_BUS), // dcBus current target
    DC_BUS_GROUND("dc_bus_ground", ElementType.DC_BUS), // magnitude control for grounded DC buses
    AC_CONV_TARGET_P_REF("bus_target_p_ref", ElementType.CONVERTER), // AC active power control
    ACDC_CONV_DC_DROOP("acdc_conv_dc_droop", ElementType.CONVERTER), // AC active power droop control (U_dc = refVdc + k*(P - refP))
    AC_CONV_TARGET_Q_REF("bus_target_q_ref", ElementType.CONVERTER), // AC reactive power control
    DC_BUS_TARGET_V_REF("dc_bus_target_v_ref", ElementType.CONVERTER), // DC magnitude control
    DISTR_Q_ZERO("distr_q_zero", ElementType.BUS), // generator voltage control total reactive power set to zero, when none of the controller buses is controlling voltage
    DISTR_RHO_ZERO("distr_\u03C1_zero", ElementType.BUS), // transformer voltage control shared ratio set to zero, when none of the controller branches is controlling voltage
    BRANCH_DISTR_Q_ZERO("distr_q_zero", ElementType.BRANCH), // generator reactive power control total reactive power set to zero, when none of the controller buses is controlling reactive power
    DISTR_SHUNT_B_ZERO("distr_b_zero", ElementType.BUS); // shunt voltage control shared susceptance set to zero, when none of the controller shunts is controlling voltage

    private final String symbol;

    private final ElementType elementType;

    AcEquationType(String symbol, ElementType elementType) {
        this.symbol = symbol;
        this.elementType = elementType;
    }

    @Override
    public String getSymbol() {
        return symbol;
    }

    @Override
    public ElementType getElementType() {
        return elementType;
    }

    public static AcEquationType branchTargetP(TwoSides side) {
        return switch (side) {
            case ONE -> BRANCH_TARGET_P1;
            case TWO -> BRANCH_TARGET_P2;
        };
    }

    public static AcEquationType branchTargetQ(TwoSides side) {
        return switch (side) {
            case ONE -> BRANCH_TARGET_Q1;
            case TWO -> BRANCH_TARGET_Q2;
        };
    }
}
