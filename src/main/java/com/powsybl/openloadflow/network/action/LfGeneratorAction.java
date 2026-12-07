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
        return generatorChange.isRelative() ? generator.getTargetP() + generatorChange.change() : generatorChange.change();
    }

    @Override
    public boolean isValid() {
        return generator != null;
    }

    /**
     * As when the network is loaded (see generatorsWithZeroMwTargetAreNotStarted parameter), a generator which is
     * stopped by the action does not control voltage any more: it would otherwise not give the same result as a
     * load flow run on a network on which the action is applied.
     */
    private void stopVoltageControlIfNotStarted(double newTargetP, LfNetworkParameters networkParameters) {
        if (networkParameters.isGeneratorsWithZeroMwTargetAreNotStarted()
                && Math.abs(newTargetP) < POWER_EPSILON_SI
                && generator.getMinP() > POWER_EPSILON_SI
                && generator.getGeneratorControlType() == LfGenerator.GeneratorControlType.VOLTAGE) {
            generator.setGeneratorControlType(LfGenerator.GeneratorControlType.OFF);
            LfBus bus = generator.getBus();
            bus.getGeneratorVoltageControl().ifPresent(GeneratorVoltageControl::updateReactiveKeys);
            if (bus.getGenerators().stream().noneMatch(gen -> gen.getGeneratorControlType() == LfGenerator.GeneratorControlType.VOLTAGE)) {
                bus.setGeneratorVoltageControlEnabledAndRecomputeTargetQ(false);
            }
        }
    }

    @Override
    public boolean apply(LfNetwork network, LfContingency contingency, LfNetworkParameters networkParameters) {
        if (isValid() && !generator.isDisabled()) {
            double newTargetP = getNewTargetP();
            generator.setTargetP(newTargetP);
            generator.setInitialTargetP(newTargetP);
            generator.reApplyActivePowerControlChecks(networkParameters, null);
            stopVoltageControlIfNotStarted(newTargetP, networkParameters);
            return true;
        }
        return false;
    }
}
