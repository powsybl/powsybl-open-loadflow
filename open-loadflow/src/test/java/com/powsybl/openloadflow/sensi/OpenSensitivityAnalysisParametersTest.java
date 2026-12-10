/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sensi;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import com.powsybl.commons.config.InMemoryPlatformConfig;
import com.powsybl.commons.config.MapModuleConfig;
import com.powsybl.sensitivity.SensitivityAnalysisParameters;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.util.Map;

import static com.powsybl.openloadflow.sensi.OpenSensitivityAnalysisParameters.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Etienne Lesot {@literal <etienne.lesot at rte-france.com>}
 */
class OpenSensitivityAnalysisParametersTest {

    private InMemoryPlatformConfig platformConfig;

    private FileSystem fileSystem;

    @BeforeEach
    public void setUp() {
        fileSystem = Jimfs.newFileSystem(Configuration.unix());
        platformConfig = new InMemoryPlatformConfig(fileSystem);

        MapModuleConfig lfModuleConfig = platformConfig.createModuleConfig("open-sensitivityanalysis-default-parameters");
        lfModuleConfig.setStringProperty("debugDir", "/debugDir");
    }

    @AfterEach
    void tearDown() throws IOException {
        fileSystem.close();
    }

    @Test
    void test() {
        OpenSensitivityAnalysisParameters parameters = OpenSensitivityAnalysisParameters.load(platformConfig);
        Assertions.assertEquals("/debugDir", parameters.getDebugDir());
    }

    @Test
    void testUpdateParametersThroughProvider() {
        SensitivityAnalysisParameters parameters = new SensitivityAnalysisParameters();
        var extension = new OpenSensitivityAnalysisParameters();
        parameters.addExtension(OpenSensitivityAnalysisParameters.class, extension);

        OpenSensitivityAnalysisProvider provider = new OpenSensitivityAnalysisProvider();
        provider.updateSpecificParameters(extension,
                Map.of(DEBUG_DIR_PARAM_NAME, "/dummy/debug/dir",
                        START_WITH_FROZEN_AC_EMULATION_PARAM_NAME, "false",
                        THREAD_COUNT_PARAM_NAME, "3"));

        assertEquals("/dummy/debug/dir", extension.getDebugDir());
        assertEquals(3, extension.getThreadCount());
        assertFalse(extension.isStartWithFrozenACEmulation());
    }
}
