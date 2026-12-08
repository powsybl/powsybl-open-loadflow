/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network.impl;

import com.powsybl.openloadflow.network.LfNetwork;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class LfNetworkList implements AutoCloseable {

    public interface VariantCleaner {

        String getTmpVariantId();

        void clean();
    }

    // list of networks sorted by descending size
    private final List<LfNetwork> list;

    private final VariantCleaner variantCleaner;

    // branches kept enabled in LfNetwork that are disconnected in the base case
    private final List<String> permanentContingencyBranchIds;

    public LfNetworkList(List<LfNetwork> list, VariantCleaner variantCleaner, List<String> permanentContingencyBranchIds) {
        this.list = Objects.requireNonNull(list);
        this.variantCleaner = variantCleaner;
        this.permanentContingencyBranchIds = Objects.requireNonNull(permanentContingencyBranchIds);
    }

    public LfNetworkList(List<LfNetwork> list, VariantCleaner variantCleaner) {
        this(list, variantCleaner, Collections.emptyList());
    }

    public LfNetworkList(List<LfNetwork> list) {
        this(list, null, Collections.emptyList());
    }

    public List<LfNetwork> getList() {
        return list;
    }

    public Optional<LfNetwork> getLargest() {
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    @Override
    public void close() {
        if (variantCleaner != null) {
            variantCleaner.clean();
        }
    }

    public VariantCleaner getVariantCleaner() {
        return variantCleaner;
    }

    public List<String> getPermanentContingencyBranchIds() {
        return permanentContingencyBranchIds;
    }
}
