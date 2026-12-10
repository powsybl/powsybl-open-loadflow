/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.na.equations;

import com.powsybl.na.network.ElementType;
import org.apache.commons.lang3.tuple.Pair;

import java.util.List;
import java.util.Set;

/**
 * @author Gautier Bureau {@literal <gautier.bureau at rte-france.com>}
 */
public interface VariablePairing<V extends Enum<V> & Quantity, E extends Enum<E> & Quantity> {

    V variableType(E equationType);

    void setEquationSystem(EquationSystem<V, E> equationSystem);

    ElementType getBlockIndexingElementType();

    List<V> getVariablesToSortInBlockIndexing();

    Set<Pair<E, Integer>> getAlternativeEquations(Variable<V> v);

    void invalidatePairing();

    @FunctionalInterface
    interface ControllerVariableConsumer<V extends Enum<V> & Quantity, E extends Enum<E> & Quantity> {
        void accept(E equationType, int equationElementNum, V variableType, int variableElementNum);
    }
}
