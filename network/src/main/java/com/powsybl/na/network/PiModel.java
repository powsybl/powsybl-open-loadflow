/**
 * Copyright (c) 2019, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.na.network;

import org.apache.commons.lang3.Range;
import org.apache.commons.math3.complex.Complex;

import java.util.Optional;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public interface PiModel {

    double A2 = 0;

    double R2 = 1;

    double getR();

    PiModel setR(double r);

    double getX();

    PiModel setX(double x);

    double getZ();

    double getY();

    double getKsi();

    double getG1();

    double getB1();

    double getG2();

    double getB2();

    double getR1();

    double getMinR1();

    double getMaxR1();

    double getContinuousR1();

    /**
     * Effective voltage magnitude ratio |v2| / |v1| of the branch at no load, including the effect of its shunt admittances.
     * <p>
     * With side 2 open, |v2| / |v1| = r1 / |1 + y2 z|; with side 1 open, |v2| / |v1| = r1 |1 + y1 z| (shunt y1 is on the
     * inner side of the side 1 ideal ratio r1). Their geometric mean r1 * sqrt(|1 + y1 z| / |1 + y2 z|) cancels the
     * symmetric line charging effect: it equals r1 when y1 == y2. It is a physical property of the branch, so it does not
     * depend on how the nominal voltage ratio is split between r1 and the shunts (e.g. LinePerUnitMode RATIO vs IMPEDANCE).
     * <p>
     * Falls back to r1 if |1 + y1 z| or |1 + y2 z| is zero or not finite.
     */
    default double getEffectiveRatio() {
        double r = getR();
        double x = getX();
        // |1 + y z| with y = g + jb, z = r + jx
        double m1 = Math.hypot(1 + getG1() * r - getB1() * x, getG1() * x + getB1() * r);
        double m2 = Math.hypot(1 + getG2() * r - getB2() * x, getG2() * x + getB2() * r);
        double ratio = m1 / m2;
        // ratio is zero, infinite or NaN if m1 or m2 is zero or not finite: no effective ratio, keep r1
        boolean defined = ratio > 0 && Double.isFinite(ratio);
        if (!defined) {
            return getR1();
        }
        return getR1() * Math.sqrt(ratio);
    }

    double getA1();

    PiModel setA1(double a1);

    PiModel setR1(double r1);

    void roundA1ToClosestTap();

    void roundR1ToClosestTap();

    boolean shiftOneTapPositionToChangeA1(Direction direction);

    Optional<Direction> updateTapPositionToReachNewR1(double deltaR1, int maxTapShift, AllowedDirection allowedDirection);

    Optional<Direction> updateTapPositionToExceedNewA1(double deltaA1, int maxTapShift, AllowedDirection allowedDirection);

    Optional<Direction> updateTapPositionToReachNewA1(double deltaA1, int maxTapShift, AllowedDirection allowedDirection);

    Optional<Complex> getCutZ(double minZ, LoadFlowModel loadFlowModel);

    boolean setMinZ(double minZ, LoadFlowModel loadFlowModel);

    void setBranch(LfBranch branch);

    int getTapPosition();

    PiModel setTapPosition(int tapPosition);

    Range<Integer> getTapPositionRange();

    /**
     * Create a deep copy of this pi model, not attached to any branch yet
     * (see {@link #setBranch(LfBranch)}).
     */
    PiModel copy();
}
