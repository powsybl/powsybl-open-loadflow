/*
 * Copyright (c) 2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.powsybl.openloadflow.sensi.mt;

import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.sensitivity.SensitivityResultWriter;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 *  @author Didier Vidal {@literal <didier.vidal-ext at rte-france.com>}
 * This class ensures that only one thread will write sensitivity results
 */
public class SequentialSensitivityResultWriter implements SensitivityResultWriter, Closeable {

    private final SensitivityResultWriter sensitivityResultWriter;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 1, TimeUnit.MINUTES, new LinkedBlockingQueue<>());
    private final Map<Integer, Boolean> baseCaseSensitivityValueWritten = new ConcurrentHashMap<>();
    private final Set<PreContingencyStateKey> preContingencyStateStatusWritten = ConcurrentHashMap.newKeySet();
    static final int VALUE_BATCH_SIZE = 100;
    private final ThreadLocal<List<SensitivityRecord>> localBatch = ThreadLocal.withInitial(() -> new ArrayList<>(VALUE_BATCH_SIZE));

    record SensitivityRecord(int factorIndex, int contingencyIndex, int operatorStrategyIndex, double value, double functionReference) { }

    private record PreContingencyStateKey(int operatorStrategyIndex, int connectedComponentNum, int synchronousComponentNum) { }

    public SequentialSensitivityResultWriter(SensitivityResultWriter sensitivityResultWriter) {
        this.sensitivityResultWriter = sensitivityResultWriter;
    }

    @Override
    public void writeSensitivityValue(int factorIndex, int contingencyIndex, int operatorStrategyIndex, double value, double functionReference) {
        List<SensitivityRecord> records = localBatch.get();
        if (contingencyIndex == -1) {
            // Write the base case only once
            baseCaseSensitivityValueWritten.computeIfAbsent(factorIndex, i -> {
                records.add(new SensitivityRecord(factorIndex, contingencyIndex, operatorStrategyIndex, value, functionReference));
                return Boolean.TRUE;
            });
        } else {
            records.add(new SensitivityRecord(factorIndex, contingencyIndex, operatorStrategyIndex, value, functionReference));
        }
        if (records.size() == VALUE_BATCH_SIZE) {
            flush();
        }
    }

    @Override
    public void writeStateStatus(int contingencyIndex, int operatorStrategyIndex,
                                 int connectedComponentNum, int synchronousComponentNum,
                                 LoadFlowResult.ComponentResult.Status status, String statusText) {
        flush(); // send all previous values to the writer in case it expects ordered data

        // pre-contingency states are computed by every thread: write their status only once per component
        if (contingencyIndex == -1 && !preContingencyStateStatusWritten.add(new PreContingencyStateKey(operatorStrategyIndex, connectedComponentNum, synchronousComponentNum))) {
            return;
        }
        executor.execute(() -> sensitivityResultWriter.writeStateStatus(contingencyIndex, operatorStrategyIndex,
                connectedComponentNum, synchronousComponentNum, status, statusText));
    }

    @Override
    public void computationComplete() {
        // computation completion is managed by OpenSensitivityAnalysisProvider on the wrapped writer
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isComputationComplete() {
        // computation completion is managed by OpenSensitivityAnalysisProvider on the wrapped writer
        throw new UnsupportedOperationException();
    }

    public void flush() {
        List<SensitivityRecord> records = localBatch.get();
        localBatch.set(new ArrayList<>(VALUE_BATCH_SIZE));
        executor.execute(() -> records.forEach(r ->
                sensitivityResultWriter.writeSensitivityValue(r.factorIndex, r.contingencyIndex, r.operatorStrategyIndex, r.value, r.functionReference)));
    }

    @Override
    public void close() {
        // close shutdowns the executor service and waits until completion of all submitted tasks
        localBatch.remove();
        executor.close();
    }
}
