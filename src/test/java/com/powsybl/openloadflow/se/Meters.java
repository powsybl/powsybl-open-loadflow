/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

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
 * Puts measurements on the equipment of a test network.
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
final class Meters {

    /** Standard deviation of the power meters of {@link #meterWithLoadFlowResult}, in MW or MVar. */
    static final double POWER_STANDARD_DEVIATION = 0.5;

    /** Standard deviation of its voltage meters, as a share of the nominal voltage. */
    static final double RELATIVE_VOLTAGE_STANDARD_DEVIATION = 0.01;

    private Meters() {
    }

    static void meter(Connectable<?> connectable, String id, Measurement.Type type,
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

    static void meterWithLoadFlowResult(Network network) {
        meterWithLoadFlowResult(network, new LoadFlowParameters());
    }

    /**
     * Solves the network with a load flow and gives every connected terminal a meter for its
     * active power, its reactive power and the voltage at its bus, each reading what the load flow
     * found, so the readings agree with one another. A meter is named after its equipment:
     * {@code LOAD_P} and {@code LOAD_V} on an injection, {@code LINE_Q2} at side 2 of a branch.
     */
    static void meterWithLoadFlowResult(Network network, LoadFlowParameters parameters) {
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
                meter(connectable, connectable.getId() + "_P" + suffix, Measurement.Type.ACTIVE_POWER, side,
                        terminal.getP(), POWER_STANDARD_DEVIATION);
                meter(connectable, connectable.getId() + "_Q" + suffix, Measurement.Type.REACTIVE_POWER, side,
                        terminal.getQ(), POWER_STANDARD_DEVIATION);
                meter(connectable, connectable.getId() + "_V" + suffix, Measurement.Type.VOLTAGE, side,
                        terminal.getBusView().getBus().getV(),
                        RELATIVE_VOLTAGE_STANDARD_DEVIATION * terminal.getVoltageLevel().getNominalV());
            }
        }
    }
}
