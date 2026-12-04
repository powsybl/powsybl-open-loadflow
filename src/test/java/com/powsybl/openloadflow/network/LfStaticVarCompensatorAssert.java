/*
 * Copyright (c) 2026, Artelys (http://www.artelys.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network;

import com.powsybl.openloadflow.util.PerUnit;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Damien Jeandemange {@literal <damien.jeandemange at artelys.com>}
 */
public final class LfStaticVarCompensatorAssert {

    private LfStaticVarCompensatorAssert() {
    }

    /**
     * Checks static var compensators state: none is at a reactive limit on a PV bus, and the bus SVC shunt
     * susceptance is the sum of the susceptances of the enabled static var compensators.
     */
    public static void assertStaticVarCompensatorsConsistent(LfNetwork network) {
        for (LfBus bus : network.getBuses()) {
            if (bus.isDisabled()) {
                continue;
            }
            List<LfStaticVarCompensator> svcs = bus.getGenerators().stream()
                    .filter(LfStaticVarCompensator.class::isInstance)
                    .map(LfStaticVarCompensator.class::cast)
                    .toList();
            if (bus.isGeneratorVoltageControlEnabled()) {
                svcs.forEach(svc -> assertTrue(svc.getQLimitType().isEmpty(), "SVC " + svc.getId() + " at limit on PV bus " + bus.getId()));
            }
            bus.getSvcShunt().ifPresent(shunt -> assertEquals(svcs.stream().filter(svc -> !svc.isDisabled()).mapToDouble(LfStaticVarCompensator::getB).sum()
                    * PerUnit.zb(bus.getNominalV()), shunt.getB(), 1e-9, "SVC shunt of bus " + bus.getId()));
        }
    }
}
