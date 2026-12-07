/**
 * Copyright (c) 2021, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToDoubleFunction;

/**
 * @author Anne Tilloy {@literal <anne.tilloy at rte-france.com>}
 * @author Florian Dupuy {@literal <florian.dupuy at rte-france.com>}
 */
public class GeneratorVoltageControl extends VoltageControl<LfBus> implements LfCopyable<GeneratorVoltageControl, LfNetwork> {

    public GeneratorVoltageControl(LfBus controlledBus, int targetPriority, double targetValue) {
        super(targetValue, Type.GENERATOR, targetPriority, controlledBus);
    }

    @Override
    public GeneratorVoltageControl copy(LfNetwork copyNetwork) {
        LfBus copiedBus = copyNetwork.getBusById(controlledBus.getId());
        GeneratorVoltageControl copiedVc = new GeneratorVoltageControl(copiedBus, targetPriority, targetValue);
        for (LfBus controllerBus : controllerElements) {
            copiedVc.addControllerElement(copyNetwork.getBusById(controllerBus.getId()));
        }
        return copiedVc;
    }

    /**
     * A voltage control whose generators are all in stand-by (not started) does not control anything yet: it must not
     * hide the other voltage controls (transformer, shunt) of the controlled bus.
     */
    @Override
    public boolean isDisabled() {
        if (super.isDisabled()) {
            return true;
        }
        return getMergedControllerElements().stream().allMatch(GeneratorVoltageControl::isStandBy);
    }

    private static boolean isStandBy(LfBus controllerBus) {
        boolean standBy = false;
        for (LfGenerator generator : controllerBus.getGenerators()) {
            switch (generator.getGeneratorControlType()) {
                case VOLTAGE, MONITORING_VOLTAGE -> {
                    return false;
                }
                case STANDBY_VOLTAGE -> standBy = true;
                default -> {
                    // nothing to do
                }
            }
        }
        return standBy;
    }

    @Override
    public boolean isControllerEnabled(LfBus controllerElement) {
        return controllerElement.isGeneratorVoltageControlEnabled();
    }

    @Override
    public void setTargetValue(double targetValue) {
        if (targetValue != this.targetValue) {
            this.targetValue = targetValue;
            controlledBus.getNetwork().getListeners().forEach(l -> l.onGeneratorVoltageControlTargetChange(this, targetValue));
        }
    }

    @Override
    public void addControllerElement(LfBus controllerBus) {
        super.addControllerElement(controllerBus);
        controllerBus.setGeneratorVoltageControl(this);
    }

    /**
     * Check if the voltage control is ONLY local
     * @return true if the voltage control is ONLY local, false otherwise
     */
    public boolean isLocalControl() {
        return isLocalControl(getMergedControllerElements());
    }

    private boolean isLocalControl(List<LfBus> controllerElements) {
        return controllerElements.size() == 1 && controllerElements.contains(controlledBus);
    }

    /**
     * Check if the voltage control is shared
     * @return true if the voltage control is shared, false otherwise
     */
    public boolean isSharedControl() {
        return controllerElements.stream().flatMap(lfBus -> lfBus.getGenerators().stream())
                .filter(gen -> gen.getGeneratorControlType() == LfGenerator.GeneratorControlType.VOLTAGE).count() > 1;
    }

    public void updateReactiveKeys() {
        List<LfBus> controllerBuses = getMergedControllerElements();

        double[] reactiveKeys = createReactiveKeys(controllerBuses, LfGenerator.GeneratorControlType.VOLTAGE);

        // no reactive dispatch on PQ buses, so we set the key to 0
        for (int i = 0; i < controllerBuses.size(); i++) {
            LfBus controllerBus = controllerBuses.get(i);
            if (controllerBus.isDisabled() || !controllerBus.isGeneratorVoltageControlEnabled()) {
                reactiveKeys[i] = 0d;
            }
        }

        // update bus reactive keys for remote voltage control
        double reactiveKeysSum = Arrays.stream(reactiveKeys).sum();
        for (int i = 0; i < controllerBuses.size(); i++) {
            LfBus controllerBus = controllerBuses.get(i);
            controllerBus.setRemoteControlReactivePercent(reactiveKeysSum == 0 ? 0 : reactiveKeys[i] / reactiveKeysSum);
        }
    }

    /**
     * Returns itself in case of local control, split into several local voltage controls in case of remote control,
     * each one getting the target voltage given by {@code localTargetV} for its controller bus.
     */
    public List<GeneratorVoltageControl> toLocalVoltageControls(ToDoubleFunction<LfBus> localTargetV) {
        if (isLocalControl()) {
            return List.of(this);
        } else {
            List<GeneratorVoltageControl> generatorVoltageControls = new ArrayList<>(controllerElements.size());
            // create one (local) generator control per controller bus and remove this one
            controlledBus.setGeneratorVoltageControl(null);
            for (LfBus controllerBus : controllerElements) {
                var generatorVoltageControl = new GeneratorVoltageControl(controllerBus, targetPriority, localTargetV.applyAsDouble(controllerBus));
                generatorVoltageControl.addControllerElement(controllerBus);
                generatorVoltageControls.add(generatorVoltageControl);
            }
            return generatorVoltageControls;
        }
    }
}
