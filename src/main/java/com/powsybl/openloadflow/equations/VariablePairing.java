/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.equations;

import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.ac.equations.AcVariableType;
import com.powsybl.openloadflow.network.ElementType;
import com.powsybl.openloadflow.network.LfNetwork;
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

    boolean fixesVariable(E equationType);

    default void forEachControllerVariable(ControllerVariableConsumer<V, E> consumer) {
    }



    @FunctionalInterface
    interface ControllerVariableConsumer<V extends Enum<V> & Quantity, E extends Enum<E> & Quantity> {
        void accept(E equationType, int equationElementNum, V variableType, int variableElementNum);
    }
}
