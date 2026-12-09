/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation;

import com.powsybl.iidm.network.BusbarSection;
import com.powsybl.iidm.network.Connectable;
import com.powsybl.iidm.network.Injection;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.Terminal;
import com.powsybl.iidm.network.ThreeSides;
import com.powsybl.iidm.network.extensions.Measurement;
import com.powsybl.iidm.network.extensions.Measurements;
import com.powsybl.iidm.network.extensions.MeasurementsAdder;
import com.powsybl.loadflow.LoadFlow;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.math.matrix.DenseMatrixFactory;
import com.powsybl.openloadflow.OpenLoadFlowProvider;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Adds IIDM measurements to the equipment of a test network.
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
final class TestMeasurements {

    /** Standard deviation of the power measurements of {@link #addFromLoadFlow}, in MW or MVar. */
    static final double POWER_STANDARD_DEVIATION = 0.5;

    /** Standard deviation of its voltage measurements, as a share of the nominal voltage. */
    static final double RELATIVE_VOLTAGE_STANDARD_DEVIATION = 0.01;

    private TestMeasurements() {
    }

    static void add(Connectable<?> connectable, String id, Measurement.Type type,
                      ThreeSides side, double value, double standardDeviation) {
        Measurements<?> extension = (Measurements<?>) connectable.getExtensionByName(Measurements.NAME);
        if (extension == null) {
            connectable.newExtension(MeasurementsAdder.class).add();
            extension = (Measurements<?>) connectable.getExtensionByName(Measurements.NAME);
        }
        extension.newMeasurement()
                .setId(id)
                .setType(type)
                .setSide(side)
                .setValue(value)
                .setStandardDeviation(standardDeviation)
                .setValid(true)
                .add();
    }

    static void addFromLoadFlow(Network network) {
        addFromLoadFlow(network, new LoadFlowParameters());
    }

    /**
     * Solves the network with a load flow and adds three measurements at every connected terminal:
     * its active power, its reactive power and the voltage at its bus. Each value is the result of
     * the load flow, so the measurements are consistent with each other. A measurement is named
     * after its equipment: {@code LOAD_P} and {@code LOAD_V} on an injection, {@code LINE_Q2} at
     * side 2 of a branch.
     */
    static void addFromLoadFlow(Network network, LoadFlowParameters parameters) {
        LoadFlow.Runner runner = new LoadFlow.Runner(new OpenLoadFlowProvider(new DenseMatrixFactory()));
        assertTrue(runner.run(network, parameters).isFullyConverged(), "the reference load flow must converge");
        for (Connectable<?> connectable : network.getConnectables()) {
            if (connectable instanceof BusbarSection) {
                continue;
            }
            boolean injection = connectable instanceof Injection<?>;
            List<? extends Terminal> terminals = connectable.getTerminals();
            for (int i = 0; i < terminals.size(); i++) {
                Terminal terminal = terminals.get(i);
                if (!terminal.isConnected() || Double.isNaN(terminal.getP())) {
                    continue;
                }
                ThreeSides side = injection ? null : ThreeSides.valueOf(i + 1);
                String suffix = injection ? "" : String.valueOf(i + 1);
                add(connectable, connectable.getId() + "_P" + suffix, Measurement.Type.ACTIVE_POWER, side,
                        terminal.getP(), POWER_STANDARD_DEVIATION);
                add(connectable, connectable.getId() + "_Q" + suffix, Measurement.Type.REACTIVE_POWER, side,
                        terminal.getQ(), POWER_STANDARD_DEVIATION);
                add(connectable, connectable.getId() + "_V" + suffix, Measurement.Type.VOLTAGE, side,
                        terminal.getBusView().getBus().getV(),
                        RELATIVE_VOLTAGE_STANDARD_DEVIATION * terminal.getVoltageLevel().getNominalV());
            }
        }
    }
}
