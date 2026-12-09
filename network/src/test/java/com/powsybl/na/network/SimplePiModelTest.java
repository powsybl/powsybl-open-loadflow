/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.na.network;

import org.apache.commons.math3.complex.Complex;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
class SimplePiModelTest {

    @Test
    void testRescaleZ() {
        SimplePiModel piModel = new SimplePiModel()
                .setR(1)
                .setX(2.4);
        assertEquals(1, piModel.getR(), 0);
        assertEquals(2.4, piModel.getX(), 0);
        assertEquals(2.6, piModel.getZ(), 0);
        piModel.setMinZ(5.2, LoadFlowModel.AC);
        assertEquals(2, piModel.getR(), 10e-16);
        assertEquals(4.8, piModel.getX(), 10e-16);
        assertEquals(5.2, piModel.getZ(), 10e-16);
    }

    @Test
    void testEffectiveRatioWithEqualShunts() {
        // line charging: same voltage rise at the open end in both directions, cancels out
        SimplePiModel piModel = new SimplePiModel()
                .setR(0.01)
                .setX(0.1)
                .setG1(0.001)
                .setB1(0.2)
                .setG2(0.001)
                .setB2(0.2)
                .setR1(1.05);
        assertEquals(1.05, piModel.getEffectiveRatio(), 0);
    }

    @Test
    void testEffectiveRatioOfTransformerEquivalent() {
        // exact pi equivalent of a transformer with ideal ratio a on side 1 and series impedance zt on side 2:
        // z = a zt, y1 = yt (1 - a) / a^2, y2 = yt (a - 1) / a, so |1 + y1 z| = 1 / a and |1 + y2 z| = a
        double a = 2;
        Complex zt = new Complex(0.01, 0.1);
        Complex yt = zt.reciprocal();
        Complex z = zt.multiply(a);
        Complex y1 = yt.multiply((1 - a) / (a * a));
        Complex y2 = yt.multiply((a - 1) / a);
        SimplePiModel piModel = new SimplePiModel()
                .setR(z.getReal())
                .setX(z.getImaginary())
                .setG1(y1.getReal())
                .setB1(y1.getImaginary())
                .setG2(y2.getReal())
                .setB2(y2.getImaginary());
        assertEquals(1 / a, piModel.getEffectiveRatio(), 1e-12);
    }

    @Test
    void testEffectiveRatioFallback() {
        // |1 + y1 z| = 0: shunt b1 = 1 / x resonating with the series reactance
        assertEquals(1.1, new SimplePiModel().setX(0.5).setB1(2).setR1(1.1).getEffectiveRatio(), 0);
        // |1 + y2 z| = 0
        assertEquals(1.1, new SimplePiModel().setX(0.5).setB2(2).setR1(1.1).getEffectiveRatio(), 0);
    }
}
