/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.powsybl.commons.PowsyblException;
import com.powsybl.ieeecdf.converter.IeeeCdfNetworkFactory;
import com.powsybl.iidm.network.Line;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.Terminal;
import com.powsybl.iidm.network.ThreeSides;
import com.powsybl.iidm.network.ThreeWindingsTransformer;
import com.powsybl.iidm.network.extensions.Measurement;
import com.powsybl.iidm.network.extensions.Measurements;
import com.powsybl.iidm.network.test.BoundaryLineNetworkFactory;
import com.powsybl.iidm.network.test.EurostagTutorialExample1Factory;
import com.powsybl.iidm.network.test.SvcTestCaseFactory;
import com.powsybl.iidm.network.test.ThreeWindingsTransformerNetworkFactory;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.ac.equations.AcEquationType;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.LfNetworkParameters;
import com.powsybl.openloadflow.network.impl.Networks;
import com.powsybl.openloadflow.test.networks.AcDcNetworkFactory;
import com.powsybl.openloadflow.util.PerUnit;
import com.powsybl.stateestimation.StateEstimationParameters.BusInjectionPolicy;
import com.powsybl.stateestimation.StateEstimationParameters.DuplicateMeasurementPolicy;
import com.powsybl.stateestimation.StateEstimationParameters.ZeroInjectionMode;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
class MeasurementAggregatorTest {

    /** The load flow refuses a network with AC/DC converters unless told to model them. */
    private static final LfNetworkParameters AC_DC = new LfNetworkParameters().setAcDcNetwork(true);

    private Network network;

    private LfNetwork lfNetwork;

    @BeforeEach
    void setUp() {
        network = IeeeCdfNetworkFactory.create14();
        lfNetwork = Networks.load(network, new LfNetworkParameters()).get(0);
    }

    private List<LfMeasurement> aggregate(MeasurementAggregationParameters parameters) {
        return new MeasurementAggregator(lfNetwork, parameters).aggregate(network);
    }

    private static Optional<LfMeasurement> of(
            List<LfMeasurement> measurements, AcEquationType type) {
        return measurements.stream().filter(m -> m.type() == type).findFirst();
    }

    @Test
    void readsNothingFromANetworkWithNoMeters() {
        assertTrue(aggregate(new MeasurementAggregationParameters()
                .setZeroInjectionMode(ZeroInjectionMode.IGNORED)).isEmpty());
    }

    @Test
    void aVoltageMeasurementIsPerUnitOfTheNominalVoltage() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        TestMeasurements.add(load, "v", Measurement.Type.VOLTAGE, null, 1.03 * nominalV, 0.01 * nominalV);

        var measurement = of(aggregate(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)),
                AcEquationType.BUS_TARGET_V).orElseThrow();

        assertEquals(1.03, measurement.valuePu(), 1e-12);
        assertEquals(0.01, measurement.sigmaPu(), 1e-12);
    }

    @Test
    void aBusInjectionFlipsTheTerminalSignToGenerationPositive() {
        // IIDM terminal convention: a load consuming 21.7 MW reads +21.7 at its terminal
        var load = network.getLoad("B2-L");
        TestMeasurements.add(load, "p", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);

        var measurement = of(aggregate(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)),
                AcEquationType.BUS_TARGET_P).orElseThrow();

        assertEquals(-21.7 / PerUnit.SB, measurement.valuePu(), 1e-12,
                "consumption at a terminal is a negative injection into the network");
        assertEquals(0.5 / PerUnit.SB, measurement.sigmaPu(), 1e-12);
    }

    @Test
    void devicesOnOneBusSumAndTheirVariancesAddUp() {
        // bus VL2 carries both a load and a generator in the IEEE 14-bus case
        var load = network.getLoad("B2-L");
        var generator = network.getGenerator("B2-G");
        TestMeasurements.add(load, "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.3);
        TestMeasurements.add(generator, "p2", Measurement.Type.ACTIVE_POWER, null, -40.0, 0.4);

        var measurement = of(aggregate(new MeasurementAggregationParameters()), AcEquationType.BUS_TARGET_P).orElseThrow();

        assertEquals(-(21.7 - 40.0) / PerUnit.SB, measurement.valuePu(), 1e-12);
        assertEquals(Math.hypot(0.3, 0.4) / PerUnit.SB, measurement.sigmaPu(), 1e-12,
                "independent measurements sum in variance, so sigma is the root of the sum of squares");
    }

    @Test
    void requireAllMeteredFormsNoInjectionWhenADeviceHasNoMeter() {
        // only the load is metered; the generator on the same bus is not
        TestMeasurements.add(network.getLoad("B2-L"), "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.3);

        assertTrue(of(aggregate(new MeasurementAggregationParameters()
                .setZeroInjectionMode(ZeroInjectionMode.IGNORED)), AcEquationType.BUS_TARGET_P).isEmpty());

        assertTrue(of(aggregate(new MeasurementAggregationParameters()
                        .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                        .setZeroInjectionMode(ZeroInjectionMode.IGNORED)), AcEquationType.BUS_TARGET_P).isPresent(),
                "summing the metered devices is the other policy, and it does form one");
    }

    @Test
    void aShuntMeasurementIsIgnoredBecauseTheModelAlreadyCarriesIt() {
        // bus VL9 carries a load and a shunt compensator
        TestMeasurements.add(network.getShuntCompensator("B9-SH"), "q", Measurement.Type.REACTIVE_POWER, null, -19.0, 0.5);

        assertTrue(of(aggregate(new MeasurementAggregationParameters()
                        .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                        .setZeroInjectionMode(ZeroInjectionMode.IGNORED)), AcEquationType.BUS_TARGET_Q).isEmpty(),
                "a shunt sits in the network admittance, so its measurement would count it twice");
    }

    @Test
    void aShuntDoesNotCountAsADeviceAwaitingAMeter() {
        // VL9 holds one real device, the load, plus a shunt that the model already carries
        TestMeasurements.add(network.getLoad("B9-L"), "q", Measurement.Type.REACTIVE_POWER, null, 16.6, 0.4);

        var measurement = of(aggregate(new MeasurementAggregationParameters()), AcEquationType.BUS_TARGET_Q).orElseThrow();

        assertEquals(-16.6 / PerUnit.SB, measurement.valuePu(), 1e-12,
                "requiring every device to be metered must not wait for a meter on the shunt");
    }

    @Test
    void aStaticVarCompensatorIsADeviceLikeAGenerator() {
        // LfNetwork carries a static var compensator as a generator, not in the network admittance
        Network svcNetwork = SvcTestCaseFactory.create();
        TestMeasurements.add(svcNetwork.getLoad("L2"), "load", Measurement.Type.REACTIVE_POWER, null, 50, 0.5);
        TestMeasurements.add(svcNetwork.getStaticVarCompensator("SVC2"), "svc", Measurement.Type.REACTIVE_POWER, null, -38.9, 0.5);

        var measurement = of(aggregate(svcNetwork), AcEquationType.BUS_TARGET_Q).orElseThrow();

        assertEquals(-(50 - 38.9) / PerUnit.SB, measurement.valuePu(), 1e-12);
        assertEquals(2, measurement.sourceMeasurementIds().size());
    }

    @Test
    void aBusHoldingOnlyAStaticVarCompensatorIsNotAZeroInjection() {
        Network svcNetwork = SvcTestCaseFactory.create();
        svcNetwork.getLoad("L2").remove();

        assertTrue(aggregate(svcNetwork).isEmpty(),
                "the compensator injects reactive power, so nothing at its bus is known to be zero");
    }

    @Test
    void aBusHoldingOnlyAnAcDcConverterIsNotAZeroInjection() {
        Network converterNetwork = AcDcNetworkFactory.createAcDcNetwork1();
        converterNetwork.getLoad("ld5").remove();

        List<LfMeasurement> measurements = aggregate(converterNetwork, AC_DC);

        assertTrue(measurements.stream().noneMatch(m -> m.element().getId().equals("vl5_0")),
                "the converter feeds the bus from the DC side, so nothing at it is known to be zero");
    }

    @Test
    void anAcDcConverterIsADeviceReadAtItsAcTerminal() {
        Network converterNetwork = AcDcNetworkFactory.createAcDcNetwork1();
        TestMeasurements.add(converterNetwork.getLoad("ld5"), "load", Measurement.Type.ACTIVE_POWER, null, 60, 0.5);

        assertTrue(of(aggregate(converterNetwork, AC_DC), AcEquationType.BUS_TARGET_P).isEmpty(),
                "the converter shares the bus and has no meter, so the load alone is not the injection");

        TestMeasurements.add(converterNetwork.getVoltageSourceConverter("conv45"), "converter", Measurement.Type.ACTIVE_POWER,
                ThreeSides.ONE, -45, 0.5);
        var measurement = of(aggregate(converterNetwork, AC_DC), AcEquationType.BUS_TARGET_P).orElseThrow();

        assertEquals("vl5_0", measurement.element().getId());
        assertEquals(-(60 - 45) / PerUnit.SB, measurement.valuePu(), 1e-12);
        assertEquals(Set.of("load", "converter"), Set.copyOf(measurement.sourceMeasurementIds()));
    }

    @Test
    void measurementsOfALoadFlowLeadBackToItAcrossAnAcDcConverter() {
        Network converterNetwork = AcDcNetworkFactory.createAcDcNetwork1();
        LoadFlowParameters parameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(parameters).setAcDcNetwork(true);
        TestMeasurements.addFromLoadFlow(converterNetwork, parameters);

        LfNetwork converterLfNetwork = Networks.load(converterNetwork, AC_DC).get(0);
        List<LfMeasurement> measurements = new MeasurementAggregator(converterLfNetwork, new MeasurementAggregationParameters()).aggregate(converterNetwork);
        WlsResult result = new WlsStateEstimator(converterLfNetwork, measurements).estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (WlsResult.BusResult bus : result.getBusResults()) {
            assertEquals(converterNetwork.getBusView().getBus(bus.busId()).getV(), bus.v(), 0.4, "voltage at " + bus.busId());
        }
        assertEquals(0, result.getObjectiveFunctionValue(), 1e-3, "a converter measurement taken with the wrong sign would not fit");
        assertEquals(6, measurements.stream().filter(m -> m.type() == AcEquationType.BUS_TARGET_P || m.type() == AcEquationType.BUS_TARGET_Q).count(),
                "every bus has all its devices metered, the two with a converter included");
    }

    @Test
    void aBoundaryLineMeasurementIsABranchFlow() {
        // an injection in IIDM, a branch in LfNetwork: the bus holds a generator and the boundary line
        Network boundaryNetwork = BoundaryLineNetworkFactory.create();
        TestMeasurements.add(boundaryNetwork.getBoundaryLine("BL"), "flow", Measurement.Type.ACTIVE_POWER, null, 54.8, 0.5);
        TestMeasurements.add(boundaryNetwork.getGenerators().iterator().next(), "generator", Measurement.Type.ACTIVE_POWER, null, -54.8, 0.5);

        List<LfMeasurement> measurements = aggregate(boundaryNetwork);

        var flow = of(measurements, AcEquationType.BRANCH_TARGET_P1).orElseThrow();
        assertEquals("BL", flow.element().getId());
        assertEquals(54.8 / PerUnit.SB, flow.valuePu(), 1e-12);
        var injection = of(measurements, AcEquationType.BUS_TARGET_P).orElseThrow();
        assertEquals(54.8 / PerUnit.SB, injection.valuePu(), 1e-12,
                "the generator alone: the boundary line is neither summed in nor a device awaiting a meter");
    }

    @Test
    void aMeasurementOnHalfATieLineResolvesToTheTieLine() {
        Network tieLineNetwork = EurostagTutorialExample1Factory.createWithTieLine();
        TestMeasurements.add(tieLineNetwork.getBoundaryLine("XNODE1_NHV2"), "flow", Measurement.Type.ACTIVE_POWER, null, -300, 0.5);

        var flow = of(aggregate(tieLineNetwork), AcEquationType.BRANCH_TARGET_P2).orElseThrow();

        assertEquals("NHV1_NHV2_1", flow.element().getId());
        assertEquals(-3, flow.valuePu(), 1e-12);
    }

    @Test
    void measurementsOfALoadFlowLeadBackToItAcrossAStaticVarCompensator() {
        Network svcNetwork = SvcTestCaseFactory.create();
        TestMeasurements.addFromLoadFlow(svcNetwork);

        WlsResult result = estimate(svcNetwork);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (WlsResult.BusResult bus : result.getBusResults()) {
            assertEquals(svcNetwork.getBusView().getBus(bus.busId()).getV(), bus.v(), 0.4, "voltage at " + bus.busId());
        }
    }

    @Test
    void measurementsOfALoadFlowLeadBackToItAcrossABoundaryLine() {
        Network boundaryNetwork = BoundaryLineNetworkFactory.create();
        TestMeasurements.addFromLoadFlow(boundaryNetwork);

        WlsResult result = estimate(boundaryNetwork);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        Terminal terminal = boundaryNetwork.getBoundaryLine("BL").getTerminal();
        WlsResult.BranchResult flow = result.getBranchResults().get(0);
        assertEquals("BL", flow.branchId());
        assertEquals(terminal.getP(), flow.p1(), 0.1);
        assertEquals(terminal.getQ(), flow.q1(), 0.1);
    }

    @Test
    void measurementsOfALoadFlowLeadBackToItAcrossALineWithoutImpedance() {
        Network coupled = IeeeCdfNetworkFactory.create14();
        Line line = coupled.getLine("L1-2-1");
        line.setR(0).setX(0).setG1(0).setB1(0).setG2(0).setB2(0);
        TestMeasurements.addFromLoadFlow(coupled);

        // the load flow carries such a line without an impedance, and the estimator needs the smallest one it can resolve
        LfNetwork withMinimumImpedance = Networks.load(coupled, new LfNetworkParameters().setMinImpedance(true)
                .setLowImpedanceThreshold(WlsStateEstimator.MINIMUM_BRANCH_IMPEDANCE)).get(0);
        List<LfMeasurement> measurements = new MeasurementAggregator(withMinimumImpedance, new MeasurementAggregationParameters()).aggregate(coupled);
        WlsResult result = new WlsStateEstimator(withMinimumImpedance, measurements).estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (WlsResult.BusResult bus : result.getBusResults()) {
            assertEquals(coupled.getBusView().getBus(bus.busId()).getV(), bus.v(), 1e-3, "voltage at " + bus.busId());
        }
        WlsResult.BranchResult flow = result.getBranchResults().stream()
                .filter(branch -> branch.branchId().equals("L1-2-1")).findFirst().orElseThrow();
        assertEquals(line.getTerminal1().getP(), flow.p1(), 1e-2);
        assertEquals(line.getTerminal1().getQ(), flow.q1(), 1e-2);
        assertTrue(Math.abs(flow.p1()) > 100, "the line carries real power, so the check is not one of zero against zero");
    }

    private static List<LfMeasurement> aggregate(Network other) {
        return aggregate(other, new LfNetworkParameters());
    }

    private static List<LfMeasurement> aggregate(Network other, LfNetworkParameters parameters) {
        LfNetwork otherLfNetwork = Networks.load(other, parameters).get(0);
        return new MeasurementAggregator(otherLfNetwork, new MeasurementAggregationParameters()).aggregate(other);
    }

    private static WlsResult estimate(Network other) {
        LfNetwork otherLfNetwork = Networks.load(other, new LfNetworkParameters()).get(0);
        List<LfMeasurement> measurements = new MeasurementAggregator(otherLfNetwork, new MeasurementAggregationParameters()).aggregate(other);
        return new WlsStateEstimator(otherLfNetwork, measurements).estimate();
    }

    @Test
    void aBranchFlowKeepsItsSideAndIsPerUnitOnTheHundredMvaBase() {
        var line = network.getLine("L1-2-1");
        TestMeasurements.add(line, "p", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 156.9, 1.0);

        var measurement = of(aggregate(new MeasurementAggregationParameters()), AcEquationType.BRANCH_TARGET_P1).orElseThrow();

        assertEquals(156.9 / PerUnit.SB, measurement.valuePu(), 1e-12);
        assertEquals(1.0 / PerUnit.SB, measurement.sigmaPu(), 1e-12);
    }

    @Test
    void aCurrentMeasurementIsPerUnitOfTheBaseCurrentAtItsSide() {
        var line = network.getLine("L1-2-1");
        double nominalV = line.getTerminal1().getVoltageLevel().getNominalV();
        double amps = 400.0;
        TestMeasurements.add(line, "i", Measurement.Type.CURRENT, ThreeSides.ONE, amps, 4.0);

        var measurement = of(aggregate(new MeasurementAggregationParameters()), AcEquationType.BRANCH_TARGET_I1).orElseThrow();

        assertEquals(amps / PerUnit.ib(nominalV), measurement.valuePu(), 1e-12);
    }

    @Test
    void skipsWhatItCannotEstimate() {
        var load = network.getLoad("B2-L");
        TestMeasurements.add(load, "invalid", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.3);
        load.getExtension(Measurements.class).getMeasurement("invalid").setValid(false);

        TestMeasurements.add(load, "noSigma", Measurement.Type.REACTIVE_POWER, null, 12.7, Double.NaN);
        TestMeasurements.add(load, "infinite", Measurement.Type.ACTIVE_POWER, null, Double.POSITIVE_INFINITY, 0.3);
        TestMeasurements.add(load, "infiniteSigma", Measurement.Type.REACTIVE_POWER, null, 12.7, Double.POSITIVE_INFINITY);
        TestMeasurements.add(load, "frequency", Measurement.Type.FREQUENCY, null, 50.0, 0.01);
        TestMeasurements.add(load, "angle", Measurement.Type.ANGLE, null, -5.0, 0.1);

        assertTrue(aggregate(new MeasurementAggregationParameters()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                .setZeroInjectionMode(ZeroInjectionMode.IGNORED)).isEmpty());
    }

    @Test
    void theStandardDeviationFloorIsRelativeToTheMeasurement() {
        var line = network.getLine("L1-2-1");
        TestMeasurements.add(line, "p", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 100.0, 0.01);

        var parameters = new MeasurementAggregationParameters().setRelativeStandardDeviationFloor(0.02);
        var measurement = of(aggregate(parameters), AcEquationType.BRANCH_TARGET_P1).orElseThrow();

        assertEquals(0.02 * (100.0 / PerUnit.SB), measurement.sigmaPu(), 1e-12,
                "the declared 0.01 MW is below the 2% floor, so the floor applies");
        assertFalse(measurement.sigmaPu() == 0.01 / PerUnit.SB);
    }

    @Test
    void aMeasurementOnAThreeWindingTransformerResolvesToTheLegItSitsOn() {
        // one connectable in IIDM, three branches in the LfNetwork
        Network twtNetwork = ThreeWindingsTransformerNetworkFactory.create();
        ThreeWindingsTransformer transformer = twtNetwork.getThreeWindingsTransformer("3WT");
        TestMeasurements.add(transformer, "p", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 10.0, 0.5);

        LfNetwork twtLfNetwork = Networks.load(twtNetwork, new LfNetworkParameters()).get(0);
        List<LfMeasurement> measurements = new MeasurementAggregator(twtLfNetwork, new MeasurementAggregationParameters()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED))
                .aggregate(twtNetwork);

        LfMeasurement measurement = of(measurements, AcEquationType.BRANCH_TARGET_P1).orElseThrow();
        assertEquals("3WT_leg_1", measurement.element().getId());
        assertEquals(10.0 / PerUnit.SB, measurement.valuePu(), 1e-12);
    }

    @Test
    void aBusWithNoDeviceEntersAsAZeroInjectionPseudoMeasurement() {
        // IEEE 14 bus 7 carries no load and no generator, the textbook zero injection bus
        List<LfMeasurement> measurements = aggregate(new MeasurementAggregationParameters());

        assertEquals(2, measurements.size(), "one active and one reactive pseudo-measurement");
        for (LfMeasurement measurement : measurements) {
            assertEquals("VL7_0", measurement.element().getId());
            assertEquals(0.0, measurement.valuePu(), 1e-12);
            assertEquals(0.001, measurement.sigmaPu(), 1e-12);
        }
        assertTrue(of(measurements, AcEquationType.BUS_TARGET_P).isPresent());
        assertTrue(of(measurements, AcEquationType.BUS_TARGET_Q).isPresent());
    }

    @Test
    void theStarBusOfAThreeWindingTransformerIsAZeroInjection() {
        // the three legs meet at a bus LfNetwork adds and IIDM does not have
        Network twtNetwork = ThreeWindingsTransformerNetworkFactory.create();

        List<LfMeasurement> measurements = aggregate(twtNetwork);

        assertEquals(2, measurements.size(), "every other bus of this network holds a device");
        for (LfMeasurement measurement : measurements) {
            assertEquals("3WT_BUS0", measurement.element().getId());
            assertEquals(0.0, measurement.valuePu(), 1e-12);
        }
    }

    @Test
    void aMeteredBusIsNeverTreatedAsAZeroInjection() {
        TestMeasurements.add(network.getLoad("B2-L"), "p", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);

        List<LfMeasurement> measurements = aggregate(new MeasurementAggregationParameters()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        assertTrue(measurements.stream()
                .filter(m -> m.type() == AcEquationType.BUS_TARGET_P)
                .noneMatch(m -> m.element().getId().equals("VL2_0") && m.sigmaPu() == 0.001));
    }

    @Test
    void theZeroInjectionStandardDeviationIsConfigurable() {
        List<LfMeasurement> measurements = aggregate(new MeasurementAggregationParameters()
                .setZeroInjectionStandardDeviationPu(1e-5));

        assertEquals(1e-5, of(measurements, AcEquationType.BUS_TARGET_P).orElseThrow().sigmaPu(), 1e-15);
    }

    @Test
    void twoMetersOnOneQuantityMergeByInverseVariance() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        TestMeasurements.add(load, "v1", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        TestMeasurements.add(load, "v2", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        List<LfMeasurement> measurements = aggregate(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        assertEquals(1, measurements.stream().filter(m -> m.type() == AcEquationType.BUS_TARGET_V).count());
        var merged = of(measurements, AcEquationType.BUS_TARGET_V).orElseThrow();
        // (10000 * 1.02 + 2500 * 1.04) / 12500, so the precise meter dominates
        assertEquals(1.024, merged.valuePu(), 1e-12);
        assertEquals(Math.sqrt(1 / 12500.0), merged.sigmaPu(), 1e-12);
        assertTrue(merged.sigmaPu() < 0.01, "merging two measurements cannot widen the uncertainty");
    }

    @Test
    void voltmetersInDifferentBaysOfOneBusReadTheSameQuantity() {
        // a voltage measurement hangs off a device, and every bay of a bus sees the same voltage
        var load = network.getLoad("B2-L");
        var generator = network.getGenerator("B2-G");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        TestMeasurements.add(load, "v", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        TestMeasurements.add(generator, "v", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        List<LfMeasurement> measurements = aggregate(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        assertEquals(1, measurements.stream().filter(m -> m.type() == AcEquationType.BUS_TARGET_V).count(),
                "two bays reporting one bus voltage are one measurement of it");
        assertEquals(1.024, of(measurements, AcEquationType.BUS_TARGET_V).orElseThrow().valuePu(), 1e-12);
    }

    @Test
    void keepAllLetsEveryMeasurementContributeItsOwnRow() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        TestMeasurements.add(load, "v1", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        TestMeasurements.add(load, "v2", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        List<LfMeasurement> measurements = aggregate(new MeasurementAggregationParameters()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                .setDuplicateMeasurementPolicy(DuplicateMeasurementPolicy.KEEP_ALL));

        assertEquals(List.of(1.02, 1.04), measurements.stream()
                .filter(m -> m.type() == AcEquationType.BUS_TARGET_V)
                .map(LfMeasurement::valuePu)
                .toList());
    }

    @Test
    void throwNamesTheQuantityAndThePlaceThatDuplicated() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        TestMeasurements.add(load, "v1", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        TestMeasurements.add(load, "v2", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        MeasurementAggregationParameters parameters = new MeasurementAggregationParameters()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                .setDuplicateMeasurementPolicy(DuplicateMeasurementPolicy.THROW);

        PowsyblException thrown = assertThrows(PowsyblException.class, () -> aggregate(parameters));
        assertTrue(thrown.getMessage().contains("BUS_TARGET_V"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains(load.getTerminal().getBusView().getBus().getId()),
                thrown.getMessage());
    }

    @Test
    void twoMetersOnOneDeviceDoNotCountItsPowerTwice() {
        var load = network.getLoad("B2-L");
        TestMeasurements.add(load, "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);
        TestMeasurements.add(load, "p2", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);

        var injection = of(aggregate(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)),
                AcEquationType.BUS_TARGET_P)
                .orElseThrow();

        // one device consuming 21.7 MW, read twice, is still one 21.7 MW device
        assertEquals(-0.217, injection.valuePu(), 1e-12);
        assertEquals(Math.sqrt(1 / 8.0) / PerUnit.SB, injection.sigmaPu(), 1e-12);
    }

    /** The warnings logged while aggregating with these parameters. */
    private List<String> warningsOf(MeasurementAggregationParameters parameters) {
        Logger logger = (Logger) LoggerFactory.getLogger(MeasurementAggregator.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            aggregate(parameters);
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    @Test
    void mergedMeasurementsThatDisagreeAreReported() {
        var line = network.getLine("L1-2-1");
        TestMeasurements.add(line, "p1", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 100.0, 2.0);
        TestMeasurements.add(line, "p2", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 160.0, 2.0);

        List<String> warnings = warningsOf(new MeasurementAggregationParameters());

        // 60 MW apart, each within 2 MW: 60 / sqrt(2^2 + 2^2)
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("21.2 standard deviations"), warnings.get(0));
    }

    @Test
    void mergedMeasurementsThatAgreeAreNotReported() {
        var line = network.getLine("L1-2-1");
        TestMeasurements.add(line, "p1", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 100.0, 2.0);
        TestMeasurements.add(line, "p2", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 102.0, 2.0);

        assertTrue(warningsOf(new MeasurementAggregationParameters()).isEmpty());
    }

    @Test
    void metersOnOneDeviceThatDisagreeAreReported() {
        var load = network.getLoad("B2-L");
        TestMeasurements.add(load, "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);
        TestMeasurements.add(load, "p2", Measurement.Type.ACTIVE_POWER, null, 30.0, 0.5);

        List<String> warnings = warningsOf(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains(load.getId()), warnings.get(0));
    }

    @Test
    void namesTheIidmMeasurementAnLfMeasurementCameFrom() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        TestMeasurements.add(load, "v", Measurement.Type.VOLTAGE, null, 1.03 * nominalV, 0.01 * nominalV);

        var measurement = of(aggregate(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)),
                AcEquationType.BUS_TARGET_V).orElseThrow();

        assertEquals(List.of("v"), measurement.sourceMeasurementIds(),
                "bad data detection reports culprits by IIDM measurement identifier, so a measurement has"
                        + " to carry the one it came from");
    }

    @Test
    void aBusInjectionNamesEveryDeviceMeasurementSummedIntoIt() {
        var load = network.getLoad("B2-L");
        var generator = network.getGenerator("B2-G");
        TestMeasurements.add(load, "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.3);
        TestMeasurements.add(generator, "p2", Measurement.Type.ACTIVE_POWER, null, -40.0, 0.4);

        var measurement = of(aggregate(new MeasurementAggregationParameters()), AcEquationType.BUS_TARGET_P).orElseThrow();

        assertEquals(List.of("p1", "p2"), measurement.sourceMeasurementIds(),
                "an injection is a sum of device measurements, so either of them can be the bad one");
    }

    @Test
    void aMergedMeasurementNamesBothMetersItCameFrom() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        TestMeasurements.add(load, "v1", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        TestMeasurements.add(load, "v2", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        var merged = of(aggregate(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)),
                AcEquationType.BUS_TARGET_V).orElseThrow();

        assertEquals(List.of("v1", "v2"), merged.sourceMeasurementIds(),
                "merging loses which of the two is wrong, so it must at least report that it was one"
                        + " of these");
    }

    @Test
    void aZeroInjectionPseudoMeasurementNamesNoMeter() {
        List<LfMeasurement> measurements = aggregate(new MeasurementAggregationParameters());

        assertFalse(measurements.isEmpty());
        for (LfMeasurement measurement : measurements) {
            assertTrue(measurement.sourceMeasurementIds().isEmpty(),
                    "no meter produced a zero injection, so there is nothing to blame for it");
        }
    }

    @Test
    void aMeasurementWithoutAnIdentifierIsStillRead() {
        // IIDM lets a measurement go without one
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        TestMeasurements.add(load, null, Measurement.Type.VOLTAGE, null, 1.03 * nominalV, 0.01 * nominalV);
        TestMeasurements.add(load, null, Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);

        List<LfMeasurement> measurements = aggregate(new MeasurementAggregationParameters().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        var voltage = of(measurements, AcEquationType.BUS_TARGET_V).orElseThrow();
        assertEquals(1.03, voltage.valuePu(), 1e-12);
        assertTrue(voltage.sourceMeasurementIds().isEmpty(), "there is no meter to name");
        assertTrue(of(measurements, AcEquationType.BUS_TARGET_P).orElseThrow().sourceMeasurementIds().isEmpty());
    }

    @Test
    void aSettingThatIsNotAUsableNumberIsRefused() {
        MeasurementAggregationParameters parameters = new MeasurementAggregationParameters();

        assertThrows(IllegalArgumentException.class, () -> parameters.setZeroInjectionStandardDeviationPu(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> parameters.setZeroInjectionStandardDeviationPu(0));
        assertThrows(IllegalArgumentException.class, () -> parameters.setRelativeStandardDeviationFloor(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> parameters.setRelativeStandardDeviationFloor(-0.01));
    }

    @Test
    void aZeroInjectionAsAnEqualityConstraintIsRefused() {
        MeasurementAggregationParameters parameters = new MeasurementAggregationParameters();

        assertThrows(IllegalArgumentException.class, () -> parameters.setZeroInjectionMode(ZeroInjectionMode.EQUALITY_CONSTRAINT));
        assertEquals(ZeroInjectionMode.HIGH_CONFIDENCE_MEASUREMENT, parameters.getZeroInjectionMode());
    }
}
