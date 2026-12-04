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

import static com.powsybl.openloadflow.se.Meters.meter;
import static com.powsybl.openloadflow.se.Meters.meterWithLoadFlowResult;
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

    private List<LfMeasurement> aggregate(MeasurementAggregation settings) {
        return new MeasurementAggregator(lfNetwork, settings).aggregate(network);
    }

    private static Optional<LfMeasurement> of(
            List<LfMeasurement> readings, AcEquationType type) {
        return readings.stream().filter(m -> m.type() == type).findFirst();
    }

    @Test
    void readsNothingFromANetworkWithNoMeters() {
        assertTrue(aggregate(new MeasurementAggregation()
                .setZeroInjectionMode(ZeroInjectionMode.IGNORED)).isEmpty());
    }

    @Test
    void aVoltageReadingIsPerUnitOfTheNominalVoltage() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        meter(load, "v", Measurement.Type.VOLTAGE, null, 1.03 * nominalV, 0.01 * nominalV);

        var reading = of(aggregate(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)), AcEquationType.BUS_TARGET_V).orElseThrow();

        assertEquals(1.03, reading.valuePu(), 1e-12);
        assertEquals(0.01, reading.sigmaPu(), 1e-12);
    }

    @Test
    void aBusInjectionFlipsTheTerminalSignToGenerationPositive() {
        // IIDM terminal convention: a load consuming 21.7 MW reads +21.7 at its terminal
        var load = network.getLoad("B2-L");
        meter(load, "p", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);

        var reading = of(aggregate(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)), AcEquationType.BUS_TARGET_P).orElseThrow();

        assertEquals(-21.7 / PerUnit.SB, reading.valuePu(), 1e-12,
                "consumption at a terminal is a negative injection into the network");
        assertEquals(0.5 / PerUnit.SB, reading.sigmaPu(), 1e-12);
    }

    @Test
    void devicesOnOneBusSumAndTheirVariancesAddUp() {
        // bus VL2 carries both a load and a generator in the IEEE 14-bus case
        var load = network.getLoad("B2-L");
        var generator = network.getGenerator("B2-G");
        meter(load, "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.3);
        meter(generator, "p2", Measurement.Type.ACTIVE_POWER, null, -40.0, 0.4);

        var reading = of(aggregate(new MeasurementAggregation()), AcEquationType.BUS_TARGET_P).orElseThrow();

        assertEquals(-(21.7 - 40.0) / PerUnit.SB, reading.valuePu(), 1e-12);
        assertEquals(Math.hypot(0.3, 0.4) / PerUnit.SB, reading.sigmaPu(), 1e-12,
                "independent readings sum in variance, so sigma is the root of the sum of squares");
    }

    @Test
    void requireAllMeteredFormsNoInjectionWhenADeviceHasNoMeter() {
        // only the load is metered; the generator on the same bus is not
        meter(network.getLoad("B2-L"), "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.3);

        assertTrue(of(aggregate(new MeasurementAggregation()
                .setZeroInjectionMode(ZeroInjectionMode.IGNORED)), AcEquationType.BUS_TARGET_P).isEmpty());

        assertTrue(of(aggregate(new MeasurementAggregation()
                        .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                        .setZeroInjectionMode(ZeroInjectionMode.IGNORED)), AcEquationType.BUS_TARGET_P).isPresent(),
                "summing the metered devices is the other policy, and it does form one");
    }

    @Test
    void aShuntReadingIsIgnoredBecauseTheModelAlreadyCarriesIt() {
        // bus VL9 carries a load and a shunt compensator
        meter(network.getShuntCompensator("B9-SH"), "q", Measurement.Type.REACTIVE_POWER, null, -19.0, 0.5);

        assertTrue(of(aggregate(new MeasurementAggregation()
                        .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                        .setZeroInjectionMode(ZeroInjectionMode.IGNORED)), AcEquationType.BUS_TARGET_Q).isEmpty(),
                "a shunt sits in the network admittance, so its reading would count it twice");
    }

    @Test
    void aShuntDoesNotCountAsADeviceAwaitingAMeter() {
        // VL9 holds one real device, the load, plus a shunt that the model already carries
        meter(network.getLoad("B9-L"), "q", Measurement.Type.REACTIVE_POWER, null, 16.6, 0.4);

        var reading = of(aggregate(new MeasurementAggregation()), AcEquationType.BUS_TARGET_Q).orElseThrow();

        assertEquals(-16.6 / PerUnit.SB, reading.valuePu(), 1e-12,
                "requiring every device to be metered must not wait for a meter on the shunt");
    }

    @Test
    void aStaticVarCompensatorIsADeviceLikeAGenerator() {
        // LfNetwork carries a static var compensator as a generator, not in the network admittance
        Network svcNetwork = SvcTestCaseFactory.create();
        meter(svcNetwork.getLoad("L2"), "load", Measurement.Type.REACTIVE_POWER, null, 50, 0.5);
        meter(svcNetwork.getStaticVarCompensator("SVC2"), "svc", Measurement.Type.REACTIVE_POWER, null, -38.9, 0.5);

        var reading = of(aggregate(svcNetwork), AcEquationType.BUS_TARGET_Q).orElseThrow();

        assertEquals(-(50 - 38.9) / PerUnit.SB, reading.valuePu(), 1e-12);
        assertEquals(2, reading.sourceMeasurementIds().size());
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

        List<LfMeasurement> readings = aggregate(converterNetwork, AC_DC);

        assertTrue(readings.stream().noneMatch(m -> m.element().getId().equals("vl5_0")),
                "the converter feeds the bus from the DC side, so nothing at it is known to be zero");
    }

    @Test
    void anAcDcConverterIsADeviceReadAtItsAcTerminal() {
        Network converterNetwork = AcDcNetworkFactory.createAcDcNetwork1();
        meter(converterNetwork.getLoad("ld5"), "load", Measurement.Type.ACTIVE_POWER, null, 60, 0.5);

        assertTrue(of(aggregate(converterNetwork, AC_DC), AcEquationType.BUS_TARGET_P).isEmpty(),
                "the converter shares the bus and has no meter, so the load alone is not the injection");

        meter(converterNetwork.getVoltageSourceConverter("conv45"), "converter", Measurement.Type.ACTIVE_POWER,
                ThreeSides.ONE, -45, 0.5);
        var reading = of(aggregate(converterNetwork, AC_DC), AcEquationType.BUS_TARGET_P).orElseThrow();

        assertEquals("vl5_0", reading.element().getId());
        assertEquals(-(60 - 45) / PerUnit.SB, reading.valuePu(), 1e-12);
        assertEquals(Set.of("load", "converter"), Set.copyOf(reading.sourceMeasurementIds()));
    }

    @Test
    void readingsOfALoadFlowLeadBackToItAcrossAnAcDcConverter() {
        Network converterNetwork = AcDcNetworkFactory.createAcDcNetwork1();
        LoadFlowParameters parameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(parameters).setAcDcNetwork(true);
        meterWithLoadFlowResult(converterNetwork, parameters);

        LfNetwork converterLfNetwork = Networks.load(converterNetwork, AC_DC).get(0);
        List<LfMeasurement> readings = new MeasurementAggregator(converterLfNetwork, new MeasurementAggregation()).aggregate(converterNetwork);
        WlsResult result = new WlsStateEstimator(converterLfNetwork, readings).estimate();

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (WlsResult.BusResult bus : result.getBusResults()) {
            assertEquals(converterNetwork.getBusView().getBus(bus.busId()).getV(), bus.v(), 0.4, "voltage at " + bus.busId());
        }
        assertEquals(0, result.getObjectiveFunctionValue(), 1e-3, "a converter reading taken with the wrong sign would not fit");
        assertEquals(6, readings.stream().filter(m -> m.type() == AcEquationType.BUS_TARGET_P || m.type() == AcEquationType.BUS_TARGET_Q).count(),
                "every bus has all its devices metered, the two with a converter included");
    }

    @Test
    void aBoundaryLineReadingIsABranchFlow() {
        // an injection in IIDM, a branch in LfNetwork: the bus holds a generator and the boundary line
        Network boundaryNetwork = BoundaryLineNetworkFactory.create();
        meter(boundaryNetwork.getBoundaryLine("BL"), "flow", Measurement.Type.ACTIVE_POWER, null, 54.8, 0.5);
        meter(boundaryNetwork.getGenerators().iterator().next(), "generator", Measurement.Type.ACTIVE_POWER, null, -54.8, 0.5);

        List<LfMeasurement> readings = aggregate(boundaryNetwork);

        var flow = of(readings, AcEquationType.BRANCH_TARGET_P1).orElseThrow();
        assertEquals("BL", flow.element().getId());
        assertEquals(54.8 / PerUnit.SB, flow.valuePu(), 1e-12);
        var injection = of(readings, AcEquationType.BUS_TARGET_P).orElseThrow();
        assertEquals(54.8 / PerUnit.SB, injection.valuePu(), 1e-12,
                "the generator alone: the boundary line is neither summed in nor a device awaiting a meter");
    }

    @Test
    void aReadingOnHalfATieLineResolvesToTheTieLine() {
        Network tieLineNetwork = EurostagTutorialExample1Factory.createWithTieLine();
        meter(tieLineNetwork.getBoundaryLine("XNODE1_NHV2"), "flow", Measurement.Type.ACTIVE_POWER, null, -300, 0.5);

        var flow = of(aggregate(tieLineNetwork), AcEquationType.BRANCH_TARGET_P2).orElseThrow();

        assertEquals("NHV1_NHV2_1", flow.element().getId());
        assertEquals(-3, flow.valuePu(), 1e-12);
    }

    @Test
    void readingsOfALoadFlowLeadBackToItAcrossAStaticVarCompensator() {
        Network svcNetwork = SvcTestCaseFactory.create();
        meterWithLoadFlowResult(svcNetwork);

        WlsResult result = estimate(svcNetwork);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        for (WlsResult.BusResult bus : result.getBusResults()) {
            assertEquals(svcNetwork.getBusView().getBus(bus.busId()).getV(), bus.v(), 0.4, "voltage at " + bus.busId());
        }
    }

    @Test
    void readingsOfALoadFlowLeadBackToItAcrossABoundaryLine() {
        Network boundaryNetwork = BoundaryLineNetworkFactory.create();
        meterWithLoadFlowResult(boundaryNetwork);

        WlsResult result = estimate(boundaryNetwork);

        assertEquals(Status.ESTIMATED, result.getStatus(), result.getStatusText());
        Terminal terminal = boundaryNetwork.getBoundaryLine("BL").getTerminal();
        WlsResult.BranchResult flow = result.getBranchResults().get(0);
        assertEquals("BL", flow.branchId());
        assertEquals(terminal.getP(), flow.p1(), 0.1);
        assertEquals(terminal.getQ(), flow.q1(), 0.1);
    }

    @Test
    void readingsOfALoadFlowLeadBackToItAcrossALineWithoutImpedance() {
        Network coupled = IeeeCdfNetworkFactory.create14();
        Line line = coupled.getLine("L1-2-1");
        line.setR(0).setX(0).setG1(0).setB1(0).setG2(0).setB2(0);
        meterWithLoadFlowResult(coupled);

        // the load flow carries such a line without an impedance, and the estimator needs the smallest one it can resolve
        LfNetwork withMinimumImpedance = Networks.load(coupled, new LfNetworkParameters().setMinImpedance(true)
                .setLowImpedanceThreshold(WlsStateEstimator.MINIMUM_BRANCH_IMPEDANCE)).get(0);
        List<LfMeasurement> readings = new MeasurementAggregator(withMinimumImpedance, new MeasurementAggregation()).aggregate(coupled);
        WlsResult result = new WlsStateEstimator(withMinimumImpedance, readings).estimate();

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
        return new MeasurementAggregator(otherLfNetwork, new MeasurementAggregation()).aggregate(other);
    }

    private static WlsResult estimate(Network other) {
        LfNetwork otherLfNetwork = Networks.load(other, new LfNetworkParameters()).get(0);
        List<LfMeasurement> readings = new MeasurementAggregator(otherLfNetwork, new MeasurementAggregation()).aggregate(other);
        return new WlsStateEstimator(otherLfNetwork, readings).estimate();
    }

    @Test
    void aBranchFlowKeepsItsSideAndIsPerUnitOnTheHundredMvaBase() {
        var line = network.getLine("L1-2-1");
        meter(line, "p", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 156.9, 1.0);

        var reading = of(aggregate(new MeasurementAggregation()), AcEquationType.BRANCH_TARGET_P1).orElseThrow();

        assertEquals(156.9 / PerUnit.SB, reading.valuePu(), 1e-12);
        assertEquals(1.0 / PerUnit.SB, reading.sigmaPu(), 1e-12);
    }

    @Test
    void aCurrentReadingIsPerUnitOfTheBaseCurrentAtItsSide() {
        var line = network.getLine("L1-2-1");
        double nominalV = line.getTerminal1().getVoltageLevel().getNominalV();
        double amps = 400.0;
        meter(line, "i", Measurement.Type.CURRENT, ThreeSides.ONE, amps, 4.0);

        var reading = of(aggregate(new MeasurementAggregation()), AcEquationType.BRANCH_TARGET_I1).orElseThrow();

        assertEquals(amps / PerUnit.ib(nominalV), reading.valuePu(), 1e-12);
    }

    @Test
    void skipsWhatItCannotEstimate() {
        var load = network.getLoad("B2-L");
        meter(load, "invalid", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.3);
        load.getExtension(Measurements.class).getMeasurement("invalid").setValid(false);

        meter(load, "noSigma", Measurement.Type.REACTIVE_POWER, null, 12.7, Double.NaN);
        meter(load, "infinite", Measurement.Type.ACTIVE_POWER, null, Double.POSITIVE_INFINITY, 0.3);
        meter(load, "infiniteSigma", Measurement.Type.REACTIVE_POWER, null, 12.7, Double.POSITIVE_INFINITY);
        meter(load, "frequency", Measurement.Type.FREQUENCY, null, 50.0, 0.01);
        meter(load, "angle", Measurement.Type.ANGLE, null, -5.0, 0.1);

        assertTrue(aggregate(new MeasurementAggregation()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                .setZeroInjectionMode(ZeroInjectionMode.IGNORED)).isEmpty());
    }

    @Test
    void theStandardDeviationFloorIsRelativeToTheReading() {
        var line = network.getLine("L1-2-1");
        meter(line, "p", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 100.0, 0.01);

        var settings = new MeasurementAggregation().setRelativeStandardDeviationFloor(0.02);
        var reading = of(aggregate(settings), AcEquationType.BRANCH_TARGET_P1).orElseThrow();

        assertEquals(0.02 * (100.0 / PerUnit.SB), reading.sigmaPu(), 1e-12,
                "the declared 0.01 MW is below the 2% floor, so the floor applies");
        assertFalse(reading.sigmaPu() == 0.01 / PerUnit.SB);
    }

    @Test
    void aReadingOnAThreeWindingTransformerResolvesToTheLegItSitsOn() {
        // one connectable in IIDM, three branches in the LfNetwork
        Network twtNetwork = ThreeWindingsTransformerNetworkFactory.create();
        ThreeWindingsTransformer transformer = twtNetwork.getThreeWindingsTransformer("3WT");
        meter(transformer, "p", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 10.0, 0.5);

        LfNetwork twtLfNetwork = Networks.load(twtNetwork, new LfNetworkParameters()).get(0);
        List<LfMeasurement> readings = new MeasurementAggregator(twtLfNetwork, new MeasurementAggregation()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED))
                .aggregate(twtNetwork);

        LfMeasurement reading = of(readings, AcEquationType.BRANCH_TARGET_P1).orElseThrow();
        assertEquals("3WT_leg_1", reading.element().getId());
        assertEquals(10.0 / PerUnit.SB, reading.valuePu(), 1e-12);
    }

    @Test
    void aBusWithNoDeviceEntersAsAZeroInjectionPseudoMeasurement() {
        // IEEE 14 bus 7 carries no load and no generator, the textbook zero injection bus
        List<LfMeasurement> readings = aggregate(new MeasurementAggregation());

        assertEquals(2, readings.size(), "one active and one reactive pseudo-measurement");
        for (LfMeasurement reading : readings) {
            assertEquals("VL7_0", reading.element().getId());
            assertEquals(0.0, reading.valuePu(), 1e-12);
            assertEquals(0.001, reading.sigmaPu(), 1e-12);
        }
        assertTrue(of(readings, AcEquationType.BUS_TARGET_P).isPresent());
        assertTrue(of(readings, AcEquationType.BUS_TARGET_Q).isPresent());
    }

    @Test
    void theStarBusOfAThreeWindingTransformerIsAZeroInjection() {
        // the three legs meet at a bus LfNetwork adds and IIDM does not have
        Network twtNetwork = ThreeWindingsTransformerNetworkFactory.create();

        List<LfMeasurement> readings = aggregate(twtNetwork);

        assertEquals(2, readings.size(), "every other bus of this network holds a device");
        for (LfMeasurement reading : readings) {
            assertEquals("3WT_BUS0", reading.element().getId());
            assertEquals(0.0, reading.valuePu(), 1e-12);
        }
    }

    @Test
    void aMeteredBusIsNeverTreatedAsAZeroInjection() {
        meter(network.getLoad("B2-L"), "p", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);

        List<LfMeasurement> readings = aggregate(new MeasurementAggregation()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        assertTrue(readings.stream()
                .filter(m -> m.type() == AcEquationType.BUS_TARGET_P)
                .noneMatch(m -> m.element().getId().equals("VL2_0") && m.sigmaPu() == 0.001));
    }

    @Test
    void theZeroInjectionStandardDeviationIsConfigurable() {
        List<LfMeasurement> readings = aggregate(new MeasurementAggregation()
                .setZeroInjectionStandardDeviationPu(1e-5));

        assertEquals(1e-5, of(readings, AcEquationType.BUS_TARGET_P).orElseThrow().sigmaPu(), 1e-15);
    }

    @Test
    void twoMetersOnOneQuantityMergeByInverseVariance() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        meter(load, "v1", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        meter(load, "v2", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        List<LfMeasurement> readings = aggregate(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        assertEquals(1, readings.stream().filter(m -> m.type() == AcEquationType.BUS_TARGET_V).count());
        var merged = of(readings, AcEquationType.BUS_TARGET_V).orElseThrow();
        // (10000 * 1.02 + 2500 * 1.04) / 12500, so the precise meter dominates
        assertEquals(1.024, merged.valuePu(), 1e-12);
        assertEquals(Math.sqrt(1 / 12500.0), merged.sigmaPu(), 1e-12);
        assertTrue(merged.sigmaPu() < 0.01, "merging two readings cannot widen the uncertainty");
    }

    @Test
    void voltmetersInDifferentBaysOfOneBusReadTheSameQuantity() {
        // a voltage measurement hangs off a device, and every bay of a bus sees the same voltage
        var load = network.getLoad("B2-L");
        var generator = network.getGenerator("B2-G");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        meter(load, "v", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        meter(generator, "v", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        List<LfMeasurement> readings = aggregate(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        assertEquals(1, readings.stream().filter(m -> m.type() == AcEquationType.BUS_TARGET_V).count(),
                "two bays reporting one bus voltage are one measurement of it");
        assertEquals(1.024, of(readings, AcEquationType.BUS_TARGET_V).orElseThrow().valuePu(), 1e-12);
    }

    @Test
    void keepAllLetsEveryReadingContributeItsOwnRow() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        meter(load, "v1", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        meter(load, "v2", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        List<LfMeasurement> readings = aggregate(new MeasurementAggregation()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                .setDuplicateMeasurementPolicy(DuplicateMeasurementPolicy.KEEP_ALL));

        assertEquals(List.of(1.02, 1.04), readings.stream()
                .filter(m -> m.type() == AcEquationType.BUS_TARGET_V)
                .map(LfMeasurement::valuePu)
                .toList());
    }

    @Test
    void throwNamesTheQuantityAndThePlaceThatDuplicated() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        meter(load, "v1", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        meter(load, "v2", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        MeasurementAggregation settings = new MeasurementAggregation()
                .setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)
                .setDuplicateMeasurementPolicy(DuplicateMeasurementPolicy.THROW);

        PowsyblException thrown = assertThrows(PowsyblException.class, () -> aggregate(settings));
        assertTrue(thrown.getMessage().contains("BUS_TARGET_V"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains(load.getTerminal().getBusView().getBus().getId()),
                thrown.getMessage());
    }

    @Test
    void twoMetersOnOneDeviceDoNotCountItsPowerTwice() {
        var load = network.getLoad("B2-L");
        meter(load, "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);
        meter(load, "p2", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);

        var injection = of(aggregate(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)), AcEquationType.BUS_TARGET_P)
                .orElseThrow();

        // one device consuming 21.7 MW, read twice, is still one 21.7 MW device
        assertEquals(-0.217, injection.valuePu(), 1e-12);
        assertEquals(Math.sqrt(1 / 8.0) / PerUnit.SB, injection.sigmaPu(), 1e-12);
    }

    /** The warnings logged while aggregating with these settings. */
    private List<String> warningsOf(MeasurementAggregation settings) {
        Logger logger = (Logger) LoggerFactory.getLogger(MeasurementAggregator.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            aggregate(settings);
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    @Test
    void mergedReadingsThatDisagreeAreReported() {
        var line = network.getLine("L1-2-1");
        meter(line, "p1", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 100.0, 2.0);
        meter(line, "p2", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 160.0, 2.0);

        List<String> warnings = warningsOf(new MeasurementAggregation());

        // 60 MW apart, each within 2 MW: 60 / sqrt(2^2 + 2^2)
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("21.2 standard deviations"), warnings.get(0));
    }

    @Test
    void mergedReadingsThatAgreeAreNotReported() {
        var line = network.getLine("L1-2-1");
        meter(line, "p1", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 100.0, 2.0);
        meter(line, "p2", Measurement.Type.ACTIVE_POWER, ThreeSides.ONE, 102.0, 2.0);

        assertTrue(warningsOf(new MeasurementAggregation()).isEmpty());
    }

    @Test
    void metersOnOneDeviceThatDisagreeAreReported() {
        var load = network.getLoad("B2-L");
        meter(load, "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);
        meter(load, "p2", Measurement.Type.ACTIVE_POWER, null, 30.0, 0.5);

        List<String> warnings = warningsOf(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains(load.getId()), warnings.get(0));
    }

    @Test
    void namesTheIidmMeasurementAReadingCameFrom() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        meter(load, "v", Measurement.Type.VOLTAGE, null, 1.03 * nominalV, 0.01 * nominalV);

        var reading = of(aggregate(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)), AcEquationType.BUS_TARGET_V).orElseThrow();

        assertEquals(List.of("v"), reading.sourceMeasurementIds(),
                "bad data detection reports culprits by IIDM measurement identifier, so a reading has"
                        + " to carry the one it came from");
    }

    @Test
    void aBusInjectionNamesEveryDeviceReadingSummedIntoIt() {
        var load = network.getLoad("B2-L");
        var generator = network.getGenerator("B2-G");
        meter(load, "p1", Measurement.Type.ACTIVE_POWER, null, 21.7, 0.3);
        meter(generator, "p2", Measurement.Type.ACTIVE_POWER, null, -40.0, 0.4);

        var reading = of(aggregate(new MeasurementAggregation()), AcEquationType.BUS_TARGET_P).orElseThrow();

        assertEquals(List.of("p1", "p2"), reading.sourceMeasurementIds(),
                "an injection is a sum of device readings, so either of them can be the bad one");
    }

    @Test
    void aMergedReadingNamesBothMetersItCameFrom() {
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        meter(load, "v1", Measurement.Type.VOLTAGE, null, 1.02 * nominalV, 0.01 * nominalV);
        meter(load, "v2", Measurement.Type.VOLTAGE, null, 1.04 * nominalV, 0.02 * nominalV);

        var merged = of(aggregate(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED)), AcEquationType.BUS_TARGET_V).orElseThrow();

        assertEquals(List.of("v1", "v2"), merged.sourceMeasurementIds(),
                "merging loses which of the two is wrong, so it must at least report that it was one"
                        + " of these");
    }

    @Test
    void aZeroInjectionPseudoMeasurementNamesNoMeter() {
        List<LfMeasurement> readings = aggregate(new MeasurementAggregation());

        assertFalse(readings.isEmpty());
        for (LfMeasurement reading : readings) {
            assertTrue(reading.sourceMeasurementIds().isEmpty(),
                    "no meter produced a zero injection, so there is nothing to blame for it");
        }
    }

    @Test
    void aMeasurementWithoutAnIdentifierIsStillRead() {
        // IIDM lets a measurement go without one
        var load = network.getLoad("B2-L");
        double nominalV = load.getTerminal().getVoltageLevel().getNominalV();
        meter(load, null, Measurement.Type.VOLTAGE, null, 1.03 * nominalV, 0.01 * nominalV);
        meter(load, null, Measurement.Type.ACTIVE_POWER, null, 21.7, 0.5);

        List<LfMeasurement> readings = aggregate(new MeasurementAggregation().setBusInjectionPolicy(BusInjectionPolicy.SUM_METERED));

        var voltage = of(readings, AcEquationType.BUS_TARGET_V).orElseThrow();
        assertEquals(1.03, voltage.valuePu(), 1e-12);
        assertTrue(voltage.sourceMeasurementIds().isEmpty(), "there is no meter to name");
        assertTrue(of(readings, AcEquationType.BUS_TARGET_P).orElseThrow().sourceMeasurementIds().isEmpty());
    }

    @Test
    void aSettingThatIsNotAUsableNumberIsRefused() {
        MeasurementAggregation settings = new MeasurementAggregation();

        assertThrows(IllegalArgumentException.class, () -> settings.setZeroInjectionStandardDeviationPu(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> settings.setZeroInjectionStandardDeviationPu(0));
        assertThrows(IllegalArgumentException.class, () -> settings.setRelativeStandardDeviationFloor(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> settings.setRelativeStandardDeviationFloor(-0.01));
    }

    @Test
    void aZeroInjectionAsAnEqualityConstraintIsRefused() {
        MeasurementAggregation settings = new MeasurementAggregation();

        assertThrows(IllegalArgumentException.class, () -> settings.setZeroInjectionMode(ZeroInjectionMode.EQUALITY_CONSTRAINT));
        assertEquals(ZeroInjectionMode.HIGH_CONFIDENCE_MEASUREMENT, settings.getZeroInjectionMode());
    }
}
