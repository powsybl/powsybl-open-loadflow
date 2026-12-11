/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import com.powsybl.commons.config.InMemoryPlatformConfig;
import com.powsybl.commons.config.MapModuleConfig;
import com.powsybl.commons.parameters.Parameter;
import com.powsybl.openstateestimation.solver.WlsParameters;
import com.powsybl.stateestimation.StateEstimationParameters;
import com.powsybl.stateestimation.StateEstimationProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
class OpenStateEstimationParametersTest {

    private final StateEstimationProvider provider = new OpenStateEstimationProvider();

    private FileSystem fileSystem;

    private InMemoryPlatformConfig platformConfig;

    @BeforeEach
    void setUp() {
        fileSystem = Jimfs.newFileSystem(Configuration.unix());
        platformConfig = new InMemoryPlatformConfig(fileSystem);
    }

    @AfterEach
    void tearDown() throws IOException {
        fileSystem.close();
    }

    @Test
    void startsWithTheDefaultValuesOfTheSolver() {
        OpenStateEstimationParameters parameters = new OpenStateEstimationParameters();

        assertEquals("open-state-estimation-parameters", parameters.getName());
        assertEquals(new WlsParameters(), parameters.getWlsParameters());
        assertEquals(WlsParameters.DEFAULT_MAX_ITERATIONS, parameters.getMaxIterations());
        assertEquals(WlsParameters.DEFAULT_TOLERANCE, parameters.getTolerance());
        assertEquals(WlsParameters.DEFAULT_MAX_STEP, parameters.getMaxStep());
        assertTrue(parameters.isExcludeCurrentsOnFirstIteration());
        assertEquals(0.5, parameters.getMinRealisticVoltage());
        assertEquals(2, parameters.getMaxRealisticVoltage());
    }

    @Test
    void givesTheSolverTheValuesThatWereSet() {
        OpenStateEstimationParameters parameters = new OpenStateEstimationParameters()
                .setMaxIterations(50)
                .setTolerance(1e-8)
                .setMaxStep(Double.POSITIVE_INFINITY)
                .setExcludeCurrentsOnFirstIteration(false)
                .setMinRealisticVoltage(0.7)
                .setMaxRealisticVoltage(1.3);

        assertEquals(new WlsParameters(50, 1e-8, Double.POSITIVE_INFINITY, false), parameters.getWlsParameters());
        assertEquals(0.7, parameters.getMinRealisticVoltage());
        assertEquals(1.3, parameters.getMaxRealisticVoltage());
        assertEquals("OpenStateEstimationParameters{maxIterations=50, tolerance=1.0E-8, maxStep=Infinity,"
                + " excludeCurrentsOnFirstIteration=false, minRealisticVoltage=0.7, maxRealisticVoltage=1.3}", parameters.toString());
    }

    @Test
    void refusesAValueTheSolverCannotUse() {
        OpenStateEstimationParameters parameters = new OpenStateEstimationParameters();

        assertThrows(IllegalArgumentException.class, () -> parameters.setMaxIterations(0));
        assertThrows(IllegalArgumentException.class, () -> parameters.setTolerance(0));
        assertThrows(IllegalArgumentException.class, () -> parameters.setTolerance(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> parameters.setMaxStep(0));
        assertThrows(IllegalArgumentException.class, () -> parameters.setMinRealisticVoltage(-1));
        assertThrows(IllegalArgumentException.class, () -> parameters.setMaxRealisticVoltage(Double.NaN));
        assertEquals(0.5, parameters.getMinRealisticVoltage());
        assertEquals(2, parameters.getMaxRealisticVoltage());
        assertEquals(new WlsParameters(), parameters.getWlsParameters(), "a refused value changes nothing");
    }

    @Test
    void isAttachedToTheParametersOrReplacedByTheDefaultValues() {
        StateEstimationParameters parameters = new StateEstimationParameters();
        assertEquals(new WlsParameters(), OpenStateEstimationParameters.get(parameters).getWlsParameters());

        OpenStateEstimationParameters created = OpenStateEstimationParameters.create(parameters).setMaxIterations(7);
        assertSame(created, OpenStateEstimationParameters.get(parameters));
        assertSame(created, parameters.getExtension(OpenStateEstimationParameters.class));
    }

    @Test
    void updatesOnlyThePropertiesThatAreGiven() {
        OpenStateEstimationParameters parameters = OpenStateEstimationParameters.load(Map.of(
                "maxIterations", "12", "tolerance", "1e-4", "maxStep", "0.5", "excludeCurrentsOnFirstIteration", "false",
                "minRealisticVoltage", "0.8"));
        assertEquals(new WlsParameters(12, 1e-4, 0.5, false), parameters.getWlsParameters());
        assertEquals(0.8, parameters.getMinRealisticVoltage());
        assertEquals(2, parameters.getMaxRealisticVoltage());

        parameters.update(Map.of("maxIterations", "20"));
        assertEquals(new WlsParameters(20, 1e-4, 0.5, false), parameters.getWlsParameters());
    }

    @Test
    void isReadFromThePlatformConfiguration() {
        assertEquals(new WlsParameters(), OpenStateEstimationParameters.load(platformConfig).getWlsParameters(),
                "without the module, the default values apply");

        MapModuleConfig moduleConfig = platformConfig.createModuleConfig("open-state-estimation-default-parameters");
        moduleConfig.setStringProperty("maxIterations", "15");
        moduleConfig.setStringProperty("tolerance", "1e-5");
        moduleConfig.setStringProperty("maxStep", "0.2");
        moduleConfig.setStringProperty("excludeCurrentsOnFirstIteration", "false");
        moduleConfig.setStringProperty("minRealisticVoltage", "0.6");
        moduleConfig.setStringProperty("maxRealisticVoltage", "1.5");

        assertEquals(new WlsParameters(15, 1e-5, 0.2, false), OpenStateEstimationParameters.load(platformConfig).getWlsParameters());
        assertEquals(0.6, OpenStateEstimationParameters.load(platformConfig).getMinRealisticVoltage());
        assertEquals(1.5, OpenStateEstimationParameters.load(platformConfig).getMaxRealisticVoltage());

        OpenStateEstimationParameters attached = StateEstimationParameters.load(platformConfig).getExtension(OpenStateEstimationParameters.class);
        assertNotNull(attached, "the parameters of the API load the extension of each provider");
        assertEquals(15, attached.getMaxIterations());
    }

    @Test
    void isExposedByTheProvider() {
        assertEquals(OpenStateEstimationParameters.class, provider.getSpecificParametersClass().orElseThrow());
        assertEquals(List.of("maxIterations", "tolerance", "maxStep", "excludeCurrentsOnFirstIteration", "minRealisticVoltage", "maxRealisticVoltage"),
                provider.getRawSpecificParameters().stream().map(Parameter::getName).toList());
        assertFalse(provider.getSpecificParametersSerializer().isPresent());
        assertFalse(provider.getModuleConfig(platformConfig).isPresent());

        OpenStateEstimationParameters loaded = (OpenStateEstimationParameters) provider.loadSpecificParameters(Map.of("maxIterations", "9")).orElseThrow();
        assertEquals(9, loaded.getMaxIterations());
        assertEquals(Map.of("maxIterations", "9", "tolerance", "1.0E-6", "maxStep", "0.35", "excludeCurrentsOnFirstIteration", "true",
                        "minRealisticVoltage", "0.5", "maxRealisticVoltage", "2.0"),
                provider.createMapFromSpecificParameters(loaded));

        provider.updateSpecificParameters(loaded, Map.of("tolerance", "1e-3"));
        assertEquals(1e-3, loaded.getTolerance());

        platformConfig.createModuleConfig("open-state-estimation-default-parameters").setStringProperty("maxStep", "1.5");
        provider.updateSpecificParameters(loaded, platformConfig);
        assertEquals(new WlsParameters(9, 1e-3, 1.5, true), loaded.getWlsParameters());
        assertTrue(provider.getModuleConfig(platformConfig).isPresent());
        assertEquals(1.5, ((OpenStateEstimationParameters) provider.loadSpecificParameters(platformConfig).orElseThrow()).getMaxStep());
        assertEquals(1.5, provider.getSpecificParameters(platformConfig).stream()
                .filter(parameter -> parameter.getName().equals("maxStep")).findFirst().orElseThrow().getDefaultValue());
    }
}
