/**
 * Copyright (c) 2025, Coreso SA (https://www.coreso.eu/) and TSCNET Services GmbH (https://www.tscnet.eu/)
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network.action;

import com.powsybl.action.GeneratorAction;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.util.PerUnit;

import java.util.Optional;
import java.util.OptionalDouble;

/**
 * @author Bertrand Rix {@literal <bertrand.rix at artelys.com>}
 * @author Anne Tilloy {@literal <anne.tilloy at rte-france.com>}
 * @author Jean-Luc Bouchot {@literal <jlbouchot at gmail.com>}
 */
public class LfGeneratorAction extends AbstractLfAction<GeneratorAction> {

    // same threshold as the one used when the network is loaded
    private static final double POWER_EPSILON_SI = 1e-4;

    private final LfGenerator generator;

    private record GeneratorChange(double change, boolean isRelative) { }

    private GeneratorChange generatorChange;

    public LfGeneratorAction(GeneratorAction action, LfNetwork lfNetwork) {
        super(action);
        generator = lfNetwork.getGeneratorById(action.getGeneratorId());
        if (generator != null) {
            OptionalDouble activePowerValue = action.getActivePowerValue();
            Optional<Boolean> relativeValue = action.isActivePowerRelativeValue();
            if (relativeValue.isEmpty() || activePowerValue.isEmpty()) {
                throw new UnsupportedOperationException("Generator action on " + action.getGeneratorId() + " : configuration not supported yet.");
            } else {
                generatorChange = new GeneratorChange(activePowerValue.getAsDouble() / PerUnit.SB, relativeValue.get());
            }
        }
    }

    public LfGenerator getGenerator() {
        return generator;
    }

    public double getNewTargetP() {
        return getNewTargetP(generator.getTargetP());
    }

    /**
     * The target P the action gives to a generator which has the given one.
     */
    public double getNewTargetP(double targetP) {
        return generatorChange.isRelative() ? targetP + generatorChange.change() : generatorChange.change();
    }

    @Override
    public boolean isValid() {
        return generator != null;
    }

    /**
     * As when the network is loaded (see generatorsWithZeroMwTargetAreNotStarted parameter), a generator which is
     * stopped by the action does not control voltage any more, and a generator which is started by the action controls
     * voltage: it would otherwise not give the same result as a load flow run on a network on which the action is
     * applied.
     */
    private void updateVoltageControl(double newTargetP, LfNetworkParameters networkParameters) {
        if (!networkParameters.isGeneratorsWithZeroMwTargetAreNotStarted() || generator.getMinP() <= POWER_EPSILON_SI) {
            return;
        }
        LfBus bus = generator.getBus();
        boolean started = Math.abs(newTargetP) >= POWER_EPSILON_SI;
        if (!started && generator.getGeneratorControlType() == LfGenerator.GeneratorControlType.VOLTAGE) {
            // stopped: in stand-by
            generator.setGeneratorControlType(LfGenerator.GeneratorControlType.STANDBY_VOLTAGE);
            bus.getGeneratorVoltageControl().ifPresent(GeneratorVoltageControl::updateReactiveKeys);
            if (bus.getGenerators().stream().noneMatch(gen -> gen.getGeneratorControlType() == LfGenerator.GeneratorControlType.VOLTAGE)) {
                bus.setGeneratorVoltageControlEnabledAndRecomputeTargetQ(false);
            }
        } else if (started && generator.getGeneratorControlType() == LfGenerator.GeneratorControlType.STANDBY_VOLTAGE
                && bus.getGeneratorVoltageControl().isPresent()
                && isInsideActivePowerLimits(newTargetP, networkParameters)) {
            // started: the voltage control of its bus is enabled if it was only waiting for a started generator
            boolean busWasInStandBy = bus.getGenerators().stream().noneMatch(gen -> gen.getGeneratorControlType() == LfGenerator.GeneratorControlType.VOLTAGE);
            generator.setGeneratorControlType(LfGenerator.GeneratorControlType.VOLTAGE);
            bus.getGeneratorVoltageControl().ifPresent(GeneratorVoltageControl::updateReactiveKeys);
            if (busWasInStandBy) {
                bus.setGeneratorVoltageControlEnabledAndRecomputeTargetQ(true);
            }
        }
    }

    private boolean isInsideActivePowerLimits(double newTargetP, LfNetworkParameters networkParameters) {
        return !(networkParameters.isUseActiveLimits()
                && networkParameters.isDisableVoltageControlOfGeneratorsOutsideActivePowerLimits()
                && (newTargetP < generator.getMinP() || newTargetP > generator.getMaxP()));
    }

    @Override
    public boolean apply(LfNetwork network, LfContingency contingency, LfNetworkParameters networkParameters) {
        if (isValid() && !generator.isDisabled()) {
            double newTargetP = getNewTargetP();
            generator.setTargetP(newTargetP);
            generator.setInitialTargetP(newTargetP);
            generator.reApplyActivePowerControlChecks(networkParameters, null);
            updateVoltageControl(newTargetP, networkParameters);
            return true;
        }
        return false;
    }
}
