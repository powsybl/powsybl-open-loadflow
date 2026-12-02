/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sa;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.powsybl.commons.extensions.ExtensionJsonSerializer;
import com.powsybl.commons.json.JsonUtil;
import com.powsybl.security.SecurityAnalysisParameters;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class OpenSecurityAnalysisParameterJsonSerializer implements ExtensionJsonSerializer<SecurityAnalysisParameters, OpenSecurityAnalysisParameters> {

    @Override
    public String getExtensionName() {
        return "open-security-analysis-parameters";
    }

    @Override
    public String getCategoryName() {
        return "security-analysis-parameters";
    }

    @Override
    public Class<? super OpenSecurityAnalysisParameters> getExtensionClass() {
        return OpenSecurityAnalysisParameters.class;
    }

    /**
     * Specifies serialization for our extension: ignore name et extendable
     */
    private interface SerializationSpec {

        @JsonIgnore
        String getName();

        @JsonIgnore
        OpenSecurityAnalysisParameters getExtendable();
    }

    private static JsonMapper createMapper() {
        return JsonUtil.createJsonMapperBuilder()
            .addMixIn(OpenSecurityAnalysisParameters.class, SerializationSpec.class)
            .build();
    }

    @Override
    public void serialize(OpenSecurityAnalysisParameters extension, JsonGenerator jsonGenerator, SerializationContext serializationContext) {
        createMapper().writeValue(jsonGenerator, extension);
    }

    @Override
    public OpenSecurityAnalysisParameters deserialize(JsonParser jsonParser, DeserializationContext deserializationContext) {
        return createMapper().readValue(jsonParser, OpenSecurityAnalysisParameters.class);
    }

    @Override
    public OpenSecurityAnalysisParameters deserializeAndUpdate(JsonParser jsonParser, DeserializationContext deserializationContext, OpenSecurityAnalysisParameters extension) {
        JsonMapper jsonMapper = createMapper();
        ObjectReader objectReader = jsonMapper.readerForUpdating(extension);
        return objectReader.readValue(jsonParser);
    }
}
