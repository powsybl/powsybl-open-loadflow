/**
 * Copyright (c) 2021, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.powsybl.commons.extensions.ExtensionJsonSerializer;
import com.powsybl.commons.json.JsonUtil;
import com.powsybl.loadflow.LoadFlowParameters;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class OpenLoadFlowParameterJsonSerializer implements ExtensionJsonSerializer<LoadFlowParameters, OpenLoadFlowParameters> {

    @Override
    public String getExtensionName() {
        return "open-load-flow-parameters";
    }

    @Override
    public String getCategoryName() {
        return "loadflow-parameters";
    }

    @Override
    public Class<? super OpenLoadFlowParameters> getExtensionClass() {
        return OpenLoadFlowParameters.class;
    }

    /**
     * Specifies serialization for our extension: ignore name et extendable
     */
    private interface SerializationSpec {

        @JsonIgnore
        String getName();

        @JsonIgnore
        OpenLoadFlowParameters getExtendable();
    }

    private static JsonMapper createMapper() {
        return JsonUtil.createJsonMapperBuilder()
                .addMixIn(OpenLoadFlowParameters.class, SerializationSpec.class)
                .build();
    }

    @Override
    public void serialize(OpenLoadFlowParameters extension, JsonGenerator jsonGenerator, SerializationContext serializationContext) {
        createMapper().writeValue(jsonGenerator, extension);
    }

    @Override
    public OpenLoadFlowParameters deserialize(JsonParser jsonParser, DeserializationContext deserializationContext) {
        return createMapper().readValue(jsonParser, OpenLoadFlowParameters.class);
    }

    @Override
    public OpenLoadFlowParameters deserializeAndUpdate(JsonParser jsonParser, DeserializationContext deserializationContext, OpenLoadFlowParameters extension) {
        JsonMapper jsonMapper = createMapper();
        ObjectReader objectReader = jsonMapper.readerForUpdating(extension);
        return objectReader.readValue(jsonParser);
    }
}
