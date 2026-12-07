/**
 * Copyright (c) 2022, Coreso SA (https://www.coreso.eu/) and TSCNET Services GmbH (https://www.tscnet.eu/)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.na.test.networks;

import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.EnergySource;
import com.powsybl.iidm.network.Generator;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.extensions.ActivePowerControlAdder;
import com.powsybl.iidm.network.regulation.RegulationMode;
import org.apache.commons.math3.complex.Complex;

/**
 * <p>test network with lines connecting buses with different nominal voltages
 * , all other parameters identical (r, x, gsh, bsh, ...)</p>
 * <p>all lines should solve to the exact same solution</p>
 *
 * <pre>
 *
 *           225kV Bus     side1    side2      225kV Bus
 *      g1----[b225g]--------(l225-225)---------[b225l]---->l225 Load
 *   Generator   |
 *               |         side1    side2      220kV Bus
 *               ------------(l225-220)---------[b220A]---->l220A Load
 *               |
 *               |         side1    side2      230kV Bus
 *               ------------(l225-230)---------[b230A]---->l230A Load
 *               |
 *               |         side2    side1      220kV Bus
 *               ------------(l220-225)---------[b220B]---->l220B Load
 *               |
 *               |         side2    side1      230kV Bus
 *               ------------(l230-225)---------[b230B]---->l230B Load
 *
 * </pre>
 *
 * @author Damien Jeandemange {@literal <damien.jeandemange at artelys.com>}
 */
public class LinesWithDifferentNominalVoltagesNetworkFactory extends AbstractLoadFlowNetworkFactory {

    public static Network create() {
        Network network = Network.create("lines-different-nominal-voltage", "code");
        Bus b225g = createBus(network, "b225g", 225);
        Bus b225l = createBus(network, "b225l", 225);
        Bus b220A = createBus(network, "b220A", 220);
        Bus b230A = createBus(network, "b230A", 230);
        Bus b220B = createBus(network, "b220B", 220);
        Bus b230B = createBus(network, "b230B", 230);
        Generator g1 = b225g.getVoltageLevel()
                .newGenerator()
                .setId("g1")
                .setBus("b225g")
                .setConnectableBus("b225g")
                .setEnergySource(EnergySource.THERMAL)
                .setMinP(0)
                .setMaxP(600)
                .setTargetP(500)
                .setLocalTargetV(225)
                .newVoltageRegulation().withMode(RegulationMode.VOLTAGE).add()
                .add();
        g1.newExtension(ActivePowerControlAdder.class)
                .withParticipate(true)
                .withDroop(4)
                .add();
        // loads
        final double pLoad = 100;
        final double qLoad = 40;
        createLoad(b225l, "l225", pLoad, qLoad);
        createLoad(b220A, "l220A", pLoad, qLoad);
        createLoad(b230A, "l230A", pLoad, qLoad);
        createLoad(b220B, "l220B", pLoad, qLoad);
        createLoad(b230B, "l230B", pLoad, qLoad);
        // lines
        final double r = 2.0;
        final double x = 30.0;
        final double halfGsh = 3e-5;
        final double halfBsh = 2e-5;
        createLine(network, b225g, b225l, "l225-225", x);
        createLine(network, b225g, b220A, "l225-220", x);
        createLine(network, b225g, b230A, "l225-230", x);
        createLine(network, b220B, b225g, "l220-225", x);
        createLine(network, b230B, b225g, "l230-225", x);
        network.getLines().forEach(l -> l.setR(r).setB1(halfBsh).setG1(halfGsh).setB2(halfBsh).setG2(halfGsh));
        return network;
    }

    /**
     * <p>225 kV generator bus connected to a 63 kV load bus by a single branch carrying the voltage transformation.</p>
     *
     * <pre>
     *           225kV Bus     side1    side2      63kV Bus
     *      g1----[b225]-----------(t225-63)---------[b63]---->l63 Load
     * </pre>
     *
     * <p>The reference is a transformer with an ideal ratio {@code a = 225 / 63} on side 1 and a series impedance
     * {@code zt} on side 2 (63 kV side), whose admittance matrix in physical units, with {@code yt = 1 / zt}, is:</p>
     * <pre>
     *     | I1 |   |  yt / a^2   -yt / a |   | V1 |
     *     | I2 | = | -yt / a      yt     | . | V2 |
     * </pre>
     * <p>The branch is built in one of the two ways a line between different nominal voltages can be represented in
     * per unit (ratio or impedance):</p>
     * <p>If {@code equivalentLine} is false, the voltage transformation is a ratio: the branch is this transformer,
     * with rated voltages 225 kV and 63 kV.</p>
     * <p>If {@code equivalentLine} is true, the voltage transformation is carried by the series impedance and
     * shunt admittances: the branch is a line, the exact pi-equivalent of this transformer. Identifying
     * the admittance matrix above with the one of a pi model gives:</p>
     * <ul>
     *     <li>series impedance: {@code z = a * zt}</li>
     *     <li>side 1 shunt admittance: {@code y1 = yt * (1 - a) / a^2}</li>
     *     <li>side 2 shunt admittance: {@code y2 = yt * (a - 1) / a}</li>
     * </ul>
     * <p>Both networks are physically identical. As {@code a} is the nominal voltages ratio, the no-load voltage at the
     * 63 kV end is 1 p.u.: for the line, with side 2 open, {@code V2 / V1 = 1 / (1 + y2 * z) = 1 / a}.</p>
     */
    public static Network createWithVoltageTransformation(boolean equivalentLine) {
        Network network = Network.create(equivalentLine ? "voltage-transformation-line" : "voltage-transformation-transformer", "code");
        Bus b225 = createBus(network, "s", "b225", 225);
        Bus b63 = createBus(network, "s", "b63", 63);
        createGenerator(b225, "g1", 10, 225);
        createLoad(b63, "l63", 10);
        double a = 225.0 / 63;
        Complex zt = new Complex(0.2, 4); // in ohm, 63 kV side
        if (equivalentLine) {
            Complex yt = zt.reciprocal();
            Complex z = zt.multiply(a);
            Complex y1 = yt.multiply((1 - a) / (a * a));
            Complex y2 = yt.multiply((a - 1) / a);
            createLine(network, b225, b63, "t225-63", z.getReal(), z.getImaginary())
                    .setG1(y1.getReal())
                    .setB1(y1.getImaginary())
                    .setG2(y2.getReal())
                    .setB2(y2.getImaginary());
        } else {
            createTransformer(network, "s", b225, b63, "t225-63", zt.getReal(), zt.getImaginary(), 1);
        }
        return network;
    }

}
