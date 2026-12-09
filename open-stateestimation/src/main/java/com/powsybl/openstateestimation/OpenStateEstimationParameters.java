/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation;

import com.powsybl.commons.config.ModuleConfig;
import com.powsybl.commons.config.PlatformConfig;
import com.powsybl.commons.extensions.AbstractExtension;
import com.powsybl.commons.parameters.Parameter;
import com.powsybl.commons.parameters.ParameterScope;
import com.powsybl.commons.parameters.ParameterType;
import com.powsybl.openstateestimation.solver.WlsParameters;
import com.powsybl.stateestimation.StateEstimationParameters;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The parameters of the state estimation that are specific to this implementation. They are the
 * settings of the weighted least squares iteration, see {@link WlsParameters}.
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public class OpenStateEstimationParameters extends AbstractExtension<StateEstimationParameters> {

    public static final String MODULE_SPECIFIC_PARAMETERS = "open-state-estimation-default-parameters";

    public static final String MAX_ITERATIONS_PARAM_NAME = "maxIterations";

    public static final String TOLERANCE_PARAM_NAME = "tolerance";

    public static final String MAX_STEP_PARAM_NAME = "maxStep";

    public static final String EXCLUDE_CURRENTS_ON_FIRST_ITERATION_PARAM_NAME = "excludeCurrentsOnFirstIteration";

    public static final String SOLVER_CATEGORY_KEY = "Solver";

    public static final List<Parameter> SPECIFIC_PARAMETERS = List.of(
        new Parameter(MAX_ITERATIONS_PARAM_NAME, ParameterType.INTEGER,
            "Maximum number of iterations",
            WlsParameters.DEFAULT_MAX_ITERATIONS, ParameterScope.FUNCTIONAL, SOLVER_CATEGORY_KEY),
        new Parameter(TOLERANCE_PARAM_NAME, ParameterType.DOUBLE,
            "Convergence threshold on the largest state change of an iteration, per unit",
            WlsParameters.DEFAULT_TOLERANCE, ParameterScope.FUNCTIONAL, SOLVER_CATEGORY_KEY),
        new Parameter(MAX_STEP_PARAM_NAME, ParameterType.DOUBLE,
            "Largest change one iteration applies to a state variable, per unit or radians",
            WlsParameters.DEFAULT_MAX_STEP, ParameterScope.FUNCTIONAL, SOLVER_CATEGORY_KEY),
        new Parameter(EXCLUDE_CURRENTS_ON_FIRST_ITERATION_PARAM_NAME, ParameterType.BOOLEAN,
            "Exclude current magnitude measurements from the first iteration",
            WlsParameters.DEFAULT_EXCLUDE_CURRENTS_ON_FIRST_ITERATION, ParameterScope.FUNCTIONAL, SOLVER_CATEGORY_KEY)
    );

    // the record checks every value, so a setter that builds a new one rejects an invalid value
    private WlsParameters wlsParameters = new WlsParameters();

    @Override
    public String getName() {
        return "open-state-estimation-parameters";
    }

    /** The settings of the iteration, as the solver takes them. */
    public WlsParameters getWlsParameters() {
        return wlsParameters;
    }

    public int getMaxIterations() {
        return wlsParameters.maxIterations();
    }

    public OpenStateEstimationParameters setMaxIterations(int maxIterations) {
        wlsParameters = new WlsParameters(maxIterations, wlsParameters.tolerance(), wlsParameters.maxStep(),
                wlsParameters.excludeCurrentsOnFirstIteration());
        return this;
    }

    public double getTolerance() {
        return wlsParameters.tolerance();
    }

    public OpenStateEstimationParameters setTolerance(double tolerance) {
        wlsParameters = new WlsParameters(wlsParameters.maxIterations(), tolerance, wlsParameters.maxStep(),
                wlsParameters.excludeCurrentsOnFirstIteration());
        return this;
    }

    public double getMaxStep() {
        return wlsParameters.maxStep();
    }

    /** {@code Double.POSITIVE_INFINITY} applies every step without scaling it down. */
    public OpenStateEstimationParameters setMaxStep(double maxStep) {
        wlsParameters = new WlsParameters(wlsParameters.maxIterations(), wlsParameters.tolerance(), maxStep,
                wlsParameters.excludeCurrentsOnFirstIteration());
        return this;
    }

    public boolean isExcludeCurrentsOnFirstIteration() {
        return wlsParameters.excludeCurrentsOnFirstIteration();
    }

    public OpenStateEstimationParameters setExcludeCurrentsOnFirstIteration(boolean excludeCurrentsOnFirstIteration) {
        wlsParameters = new WlsParameters(wlsParameters.maxIterations(), wlsParameters.tolerance(), wlsParameters.maxStep(),
                excludeCurrentsOnFirstIteration);
        return this;
    }

    /** The extension attached to these parameters, or one with the default values when there is none. */
    public static OpenStateEstimationParameters get(StateEstimationParameters parameters) {
        Objects.requireNonNull(parameters);
        OpenStateEstimationParameters parametersExt = parameters.getExtension(OpenStateEstimationParameters.class);
        return parametersExt != null ? parametersExt : new OpenStateEstimationParameters();
    }

    /** Attaches a new extension with the default values to these parameters and returns it. */
    public static OpenStateEstimationParameters create(StateEstimationParameters parameters) {
        Objects.requireNonNull(parameters);
        OpenStateEstimationParameters parametersExt = new OpenStateEstimationParameters();
        parameters.addExtension(OpenStateEstimationParameters.class, parametersExt);
        return parametersExt;
    }

    public static OpenStateEstimationParameters load() {
        return load(PlatformConfig.defaultConfig());
    }

    public static OpenStateEstimationParameters load(PlatformConfig platformConfig) {
        return new OpenStateEstimationParameters().update(platformConfig);
    }

    public static OpenStateEstimationParameters load(Map<String, String> properties) {
        return new OpenStateEstimationParameters().update(properties);
    }

    public OpenStateEstimationParameters update(PlatformConfig platformConfig) {
        Objects.requireNonNull(platformConfig);
        platformConfig.getOptionalModuleConfig(MODULE_SPECIFIC_PARAMETERS).ifPresent(this::update);
        return this;
    }

    private void update(ModuleConfig config) {
        config.getOptionalIntProperty(MAX_ITERATIONS_PARAM_NAME).ifPresent(this::setMaxIterations);
        config.getOptionalDoubleProperty(TOLERANCE_PARAM_NAME).ifPresent(this::setTolerance);
        config.getOptionalDoubleProperty(MAX_STEP_PARAM_NAME).ifPresent(this::setMaxStep);
        config.getOptionalBooleanProperty(EXCLUDE_CURRENTS_ON_FIRST_ITERATION_PARAM_NAME)
                .ifPresent(this::setExcludeCurrentsOnFirstIteration);
    }

    /** Applies the properties that are present and leaves the other settings as they are. */
    public OpenStateEstimationParameters update(Map<String, String> properties) {
        Objects.requireNonNull(properties);
        Optional.ofNullable(properties.get(MAX_ITERATIONS_PARAM_NAME))
                .ifPresent(value -> setMaxIterations(Integer.parseInt(value)));
        Optional.ofNullable(properties.get(TOLERANCE_PARAM_NAME))
                .ifPresent(value -> setTolerance(Double.parseDouble(value)));
        Optional.ofNullable(properties.get(MAX_STEP_PARAM_NAME))
                .ifPresent(value -> setMaxStep(Double.parseDouble(value)));
        Optional.ofNullable(properties.get(EXCLUDE_CURRENTS_ON_FIRST_ITERATION_PARAM_NAME))
                .ifPresent(value -> setExcludeCurrentsOnFirstIteration(Boolean.parseBoolean(value)));
        return this;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(MAX_ITERATIONS_PARAM_NAME, getMaxIterations());
        map.put(TOLERANCE_PARAM_NAME, getTolerance());
        map.put(MAX_STEP_PARAM_NAME, getMaxStep());
        map.put(EXCLUDE_CURRENTS_ON_FIRST_ITERATION_PARAM_NAME, isExcludeCurrentsOnFirstIteration());
        return map;
    }

    @Override
    public String toString() {
        return "OpenStateEstimationParameters" + toMap();
    }
}
