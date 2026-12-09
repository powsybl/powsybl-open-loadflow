/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation;

import com.powsybl.stateestimation.StateEstimationParameters.BusInjectionPolicy;
import com.powsybl.stateestimation.StateEstimationParameters.DuplicateMeasurementPolicy;
import com.powsybl.stateestimation.StateEstimationParameters.ZeroInjectionMode;

import java.util.Objects;

/**
 * Parameters of {@link MeasurementAggregator}:
 *
 * <ul>
 *   <li>the policy for forming a bus injection from the devices of a bus;</li>
 *   <li>the policy for duplicate measurements;</li>
 *   <li>the treatment of a bus without devices;</li>
 *   <li>the lower bound on standard deviations.</li>
 * </ul>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public class MeasurementAggregationParameters {

    private BusInjectionPolicy busInjectionPolicy = BusInjectionPolicy.REQUIRE_ALL_METERED;

    private DuplicateMeasurementPolicy duplicateMeasurementPolicy = DuplicateMeasurementPolicy.MERGE_INVERSE_VARIANCE;

    private ZeroInjectionMode zeroInjectionMode = ZeroInjectionMode.HIGH_CONFIDENCE_MEASUREMENT;

    private double zeroInjectionStandardDeviationPu = 0.001;

    private double relativeStandardDeviationFloor = 0.0;

    public BusInjectionPolicy getBusInjectionPolicy() {
        return busInjectionPolicy;
    }

    public MeasurementAggregationParameters setBusInjectionPolicy(BusInjectionPolicy busInjectionPolicy) {
        this.busInjectionPolicy = Objects.requireNonNull(busInjectionPolicy);
        return this;
    }

    /**
     * What happens to measurements of the same quantity at the same bus or branch side. Several meters
     * on one device at a bus are outside this policy: they are always merged by inverse variance,
     * before the devices are summed into the bus injection.
     */
    public DuplicateMeasurementPolicy getDuplicateMeasurementPolicy() {
        return duplicateMeasurementPolicy;
    }

    public MeasurementAggregationParameters setDuplicateMeasurementPolicy(DuplicateMeasurementPolicy duplicateMeasurementPolicy) {
        this.duplicateMeasurementPolicy = Objects.requireNonNull(duplicateMeasurementPolicy);
        return this;
    }

    public ZeroInjectionMode getZeroInjectionMode() {
        return zeroInjectionMode;
    }

    /** A bus with no device, or the star bus of a three winding transformer, injects nothing. */
    public MeasurementAggregationParameters setZeroInjectionMode(ZeroInjectionMode zeroInjectionMode) {
        if (zeroInjectionMode == ZeroInjectionMode.EQUALITY_CONSTRAINT) {
            throw new IllegalArgumentException("Zero injections as equality constraints are not supported");
        }
        this.zeroInjectionMode = Objects.requireNonNull(zeroInjectionMode);
        return this;
    }

    /**
     * The standard deviation given to a zero injection pseudo-measurement, per unit. The relative
     * floor has no effect on it, because that floor is a fraction of the measurement and the measurement
     * is zero.
     */
    public double getZeroInjectionStandardDeviationPu() {
        return zeroInjectionStandardDeviationPu;
    }

    public MeasurementAggregationParameters setZeroInjectionStandardDeviationPu(double zeroInjectionStandardDeviationPu) {
        if (!Double.isFinite(zeroInjectionStandardDeviationPu) || zeroInjectionStandardDeviationPu <= 0) {
            throw new IllegalArgumentException("Zero injection standard deviation must be a positive finite number, was "
                    + zeroInjectionStandardDeviationPu);
        }
        this.zeroInjectionStandardDeviationPu = zeroInjectionStandardDeviationPu;
        return this;
    }

    /**
     * Lower bound on a measurement's standard deviation, as a fraction of the measurement itself.
     * Applied to each measurement as it is converted, and to a bus injection once its devices are
     * summed, so two measurements merged as duplicates can still land below it. Zero, the default,
     * applies no floor.
     *
     * <p>The floor grows with the measurement, so a grossly wrong measurement gets a larger standard
     * deviation and a smaller normalized residual, which can hide it from a bad data detection.</p>
     */
    public double getRelativeStandardDeviationFloor() {
        return relativeStandardDeviationFloor;
    }

    public MeasurementAggregationParameters setRelativeStandardDeviationFloor(double relativeStandardDeviationFloor) {
        if (!Double.isFinite(relativeStandardDeviationFloor) || relativeStandardDeviationFloor < 0) {
            throw new IllegalArgumentException("Relative standard deviation floor must be a finite number and not negative, was "
                    + relativeStandardDeviationFloor);
        }
        this.relativeStandardDeviationFloor = relativeStandardDeviationFloor;
        return this;
    }
}
