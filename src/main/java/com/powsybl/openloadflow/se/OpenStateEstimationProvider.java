/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.se;

import com.google.auto.service.AutoService;
import com.google.common.base.Stopwatch;
import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.config.ModuleConfig;
import com.powsybl.commons.config.PlatformConfig;
import com.powsybl.commons.extensions.Extension;
import com.powsybl.commons.parameters.Parameter;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.computation.ComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.openloadflow.dc.DcValueVoltageInitializer;
import com.powsybl.openloadflow.dc.equations.DcEquationSystemCreationParameters;
import com.powsybl.openloadflow.lf.AbstractLoadFlowParameters;
import com.powsybl.openloadflow.network.LfNetwork;
import com.powsybl.openloadflow.network.LfNetworkParameters;
import com.powsybl.openloadflow.network.impl.Networks;
import com.powsybl.openloadflow.network.util.PreviousValueVoltageInitializer;
import com.powsybl.openloadflow.network.util.UniformValueVoltageInitializer;
import com.powsybl.openloadflow.network.util.VoltageInitializer;
import com.powsybl.openloadflow.se.util.StateEstimationReports;
import com.powsybl.openloadflow.util.Markers;
import com.powsybl.openloadflow.util.PowsyblOpenLoadFlowVersion;
import com.powsybl.openloadflow.util.ProviderConstants;
import com.powsybl.stateestimation.BadDataResult;
import com.powsybl.stateestimation.ObservabilityResult;
import com.powsybl.stateestimation.StateEstimationParameters;
import com.powsybl.stateestimation.StateEstimationParameters.UnobservablePolicy;
import com.powsybl.stateestimation.StateEstimationParameters.ZeroInjectionMode;
import com.powsybl.stateestimation.StateEstimationProvider;
import com.powsybl.stateestimation.StateEstimationResult;
import com.powsybl.stateestimation.StateEstimationResult.ComponentResult;
import com.powsybl.stateestimation.StateEstimationRunParameters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs a {@link WlsStateEstimator} on each synchronous component of a network, using the
 * measurements attached to its equipment. Synchronous components connected through detailed DC
 * equipment are loaded as one {@code LfNetwork} and estimated together.
 *
 * <p>Of the three operations of the API, only {@link #estimate} is implemented. When the
 * measurements do not determine the state at every bus of a component, the whole component is
 * reported {@code UNOBSERVABLE}. Its observable islands are not estimated separately, so
 * {@link UnobservablePolicy#ESTIMATE_OBSERVABLE_ISLANDS} behaves as
 * {@link UnobservablePolicy#SKIP_COMPONENT}.</p>
 *
 * <p>The settings of the iteration are taken from the {@link OpenStateEstimationParameters}
 * extension of the parameters. Without the extension, the default values apply.</p>
 *
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
@AutoService(StateEstimationProvider.class)
public class OpenStateEstimationProvider implements StateEstimationProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(OpenStateEstimationProvider.class);

    private final MatrixFactory matrixFactory;

    public OpenStateEstimationProvider() {
        this(new SparseMatrixFactory());
    }

    public OpenStateEstimationProvider(MatrixFactory matrixFactory) {
        this.matrixFactory = Objects.requireNonNull(matrixFactory);
    }

    @Override
    public String getName() {
        return ProviderConstants.NAME;
    }

    @Override
    public String getVersion() {
        return new PowsyblOpenLoadFlowVersion().getMavenProjectVersion();
    }

    @Override
    public CompletableFuture<ObservabilityResult> analyseObservability(Network network, String workingVariantId,
                                                                       StateEstimationRunParameters runParameters) {
        throw new UnsupportedOperationException("Observability analysis is not supported yet");
    }

    @Override
    public CompletableFuture<BadDataResult> detectBadData(Network network, StateEstimationResult estimate,
                                                          ObservabilityResult observability,
                                                          StateEstimationRunParameters runParameters) {
        throw new UnsupportedOperationException("Bad data detection is not supported yet");
    }

    @Override
    public Optional<Class<? extends Extension<StateEstimationParameters>>> getSpecificParametersClass() {
        return Optional.of(OpenStateEstimationParameters.class);
    }

    @Override
    public Optional<Extension<StateEstimationParameters>> loadSpecificParameters(PlatformConfig config) {
        return Optional.of(OpenStateEstimationParameters.load(config));
    }

    @Override
    public Optional<Extension<StateEstimationParameters>> loadSpecificParameters(Map<String, String> properties) {
        return Optional.of(OpenStateEstimationParameters.load(properties));
    }

    @Override
    public Map<String, String> createMapFromSpecificParameters(Extension<StateEstimationParameters> extension) {
        Map<String, String> properties = new LinkedHashMap<>();
        ((OpenStateEstimationParameters) extension).toMap().forEach((name, value) -> properties.put(name, Objects.toString(value)));
        return properties;
    }

    @Override
    public void updateSpecificParameters(Extension<StateEstimationParameters> extension, Map<String, String> properties) {
        ((OpenStateEstimationParameters) extension).update(properties);
    }

    @Override
    public void updateSpecificParameters(Extension<StateEstimationParameters> extension, PlatformConfig config) {
        ((OpenStateEstimationParameters) extension).update(config);
    }

    @Override
    public List<Parameter> getRawSpecificParameters() {
        return OpenStateEstimationParameters.SPECIFIC_PARAMETERS;
    }

    @Override
    public Optional<ModuleConfig> getModuleConfig(PlatformConfig config) {
        return config.getOptionalModuleConfig(OpenStateEstimationParameters.MODULE_SPECIFIC_PARAMETERS);
    }

    /** Returns false when zero injections are requested as equality constraints, which {@link #estimate} does not support. */
    @Override
    public boolean checkParameters(StateEstimationRunParameters runParameters) {
        return runParameters.getStateEstimationParameters().getZeroInjectionMode() != ZeroInjectionMode.EQUALITY_CONSTRAINT;
    }

    @Override
    public CompletableFuture<StateEstimationResult> estimate(Network network, String workingVariantId,
                                                             StateEstimationRunParameters runParameters) {
        Objects.requireNonNull(network);
        Objects.requireNonNull(workingVariantId);
        Objects.requireNonNull(runParameters);
        ComputationManager computationManager = runParameters.getComputationManager();
        StateEstimationParameters parameters = runParameters.getStateEstimationParameters();
        ReportNode reportNode = StateEstimationReports.createStateEstimationReporter(runParameters.getReportNode(), network.getId());

        return CompletableFuture.supplyAsync(() -> {
            network.getVariantManager().setWorkingVariant(workingVariantId);
            Stopwatch stopwatch = Stopwatch.createStarted();

            StateEstimationResult result = run(network, workingVariantId, parameters, reportNode);
            if (parameters.isWriteResultsToNetwork()) {
                writeResultsToNetwork(network, workingVariantId, result);
            }

            LOGGER.info(Markers.PERFORMANCE_MARKER, "State estimation ran in {} ms", stopwatch.elapsed(TimeUnit.MILLISECONDS));
            return result;
        }, computationManager.getExecutor());
    }

    private StateEstimationResult run(Network network, String variantId, StateEstimationParameters parameters,
                                      ReportNode reportNode) {
        OpenStateEstimationParameters parametersExt = OpenStateEstimationParameters.get(parameters);
        MeasurementAggregationParameters aggregation = new MeasurementAggregationParameters()
                .setBusInjectionPolicy(parameters.getBusInjectionPolicy())
                .setDuplicateMeasurementPolicy(parameters.getDuplicateMeasurementPolicy())
                .setZeroInjectionMode(parameters.getZeroInjectionMode())
                .setRelativeStandardDeviationFloor(parameters.getRelativeStandardDeviationFloor());
        // a branch with an impedance below the minimum of the estimator is given that minimum
        LfNetworkParameters networkParameters = new LfNetworkParameters()
                .setComponentMode(componentMode(parameters.getComponentMode()))
                .setAcDcNetwork(network.getDcNodeCount() > 0)
                .setMinImpedance(true)
                .setLowImpedanceThreshold(WlsStateEstimator.MINIMUM_BRANCH_IMPEDANCE);

        StateEstimationResultBuilder results = new StateEstimationResultBuilder(network, parameters.getResidualThreshold());
        // the load flow marks a component without a generator as invalid, but it can still be estimated
        for (LfNetwork lfNetwork : Networks.load(network, networkParameters, reportNode)) {
            List<LfMeasurement> measurements = new MeasurementAggregator(lfNetwork, aggregation).aggregate(network);
            WlsStateEstimator estimator = new WlsStateEstimator(lfNetwork, measurements, matrixFactory);
            estimator.init(voltageInitializer(parameters.getVoltageInitMode(), networkParameters));
            WlsResult result = estimator.estimate(parametersExt.getWlsParameters());
            reportCompletion(lfNetwork.getReportNode(), result);
            ComponentResult component = results.add(lfNetwork, measurements, result);
            if (component.getStatus() == ComponentResult.Status.UNOBSERVABLE
                    && parameters.getUnobservablePolicy() == UnobservablePolicy.THROW) {
                throw new PowsyblException("Network " + lfNetwork + " is unobservable: " + component.getStatusText());
            }
        }
        return results.build(variantId);
    }

    private static void reportCompletion(ReportNode reportNode, WlsResult result) {
        String status = result.getStatus().name();
        if (result.getStatus() == ComponentResult.Status.ESTIMATED) {
            StateEstimationReports.reportStateEstimationCompleteWithSuccess(reportNode, status, result.getIterationCount());
        } else {
            StateEstimationReports.reportStateEstimationCompleteWithError(reportNode, status, result.getIterationCount(), result.getStatusText());
        }
    }

    private static LoadFlowParameters.ComponentMode componentMode(StateEstimationParameters.ComponentMode componentMode) {
        return switch (componentMode) {
            case MAIN_CONNECTED -> LoadFlowParameters.ComponentMode.MAIN_CONNECTED;
            case ALL -> LoadFlowParameters.ComponentMode.ALL_CONNECTED;
            case MAIN_SYNCHRONOUS -> LoadFlowParameters.ComponentMode.MAIN_SYNCHRONOUS;
        };
    }

    private VoltageInitializer voltageInitializer(StateEstimationParameters.VoltageInitMode voltageInitMode,
                                                  LfNetworkParameters networkParameters) {
        return switch (voltageInitMode) {
            case UNIFORM_VALUES -> new UniformValueVoltageInitializer();
            // a bus that has no voltage yet starts from the uniform value
            case PREVIOUS_VALUES -> new PreviousValueVoltageInitializer(true);
            case DC_VALUES -> dcLoadFlowWithDefaultSettings(networkParameters);
        };
    }

    private VoltageInitializer dcLoadFlowWithDefaultSettings(LfNetworkParameters networkParameters) {
        LoadFlowParameters defaults = new LoadFlowParameters();
        return new DcValueVoltageInitializer(networkParameters, defaults.isDistributedSlack(), defaults.getBalanceType(),
                defaults.isDcUseTransformerRatio(), DcEquationSystemCreationParameters.DC_APPROXIMATION_TYPE_DEFAULT_VALUE,
                matrixFactory, AbstractLoadFlowParameters.DEFAULT_MAX_OUTER_LOOP_ITERATIONS);
    }
}
