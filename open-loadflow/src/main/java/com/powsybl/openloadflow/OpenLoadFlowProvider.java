/*
 * Copyright (c) 2018-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow;

import com.google.auto.service.AutoService;
import com.google.common.base.Stopwatch;
import com.powsybl.commons.config.ModuleConfig;
import com.powsybl.commons.config.PlatformConfig;
import com.powsybl.commons.extensions.Extension;
import com.powsybl.commons.extensions.ExtensionJsonSerializer;
import com.powsybl.commons.parameters.Parameter;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.computation.ComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.extensions.ReferenceTerminals;
import com.powsybl.iidm.network.extensions.SlackTerminal;
import com.powsybl.loadflow.*;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.na.commons.*;
import com.powsybl.na.graph.GraphConnectivityFactory;
import com.powsybl.na.graph.dtree.DTreeGraphConnectivityFactory;
import com.powsybl.na.network.*;
import com.powsybl.na.network.impl.LfNetworkList;
import com.powsybl.na.network.impl.LfNetworkLoaderImpl;
import com.powsybl.na.network.impl.Networks;
import com.powsybl.na.network.util.ZeroImpedanceFlows;
import com.powsybl.openloadflow.ac.AcLoadFlowEngine;
import com.powsybl.openloadflow.ac.AcLoadFlowParameters;
import com.powsybl.openloadflow.ac.AcLoadFlowResult;
import com.powsybl.openloadflow.dc.DcLoadFlowEngine;
import com.powsybl.openloadflow.dc.DcLoadFlowResult;
import com.powsybl.openloadflow.lf.AbstractLoadFlowResult;
import com.powsybl.openloadflow.lf.outerloop.OuterLoop;
import com.powsybl.openloadflow.lf.util.LfReports;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.powsybl.openloadflow.OpenLoadFlowParameters.MODULE_SPECIFIC_PARAMETERS;

/**
 * @author Sylvain Leclerc {@literal <sylvain.leclerc at rte-france.com>}
 */
@AutoService(LoadFlowProvider.class)
public class OpenLoadFlowProvider implements LoadFlowProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(OpenLoadFlowProvider.class);

    private final MatrixFactory matrixFactory;

    private final GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory;

    private boolean forcePhaseControlOffAndAddAngle1Var = false; // just for unit testing

    public OpenLoadFlowProvider() {
        this(new SparseMatrixFactory());
    }

    public OpenLoadFlowProvider(MatrixFactory matrixFactory) {
        this(matrixFactory, new DTreeGraphConnectivityFactory<>());
    }

    public OpenLoadFlowProvider(MatrixFactory matrixFactory, GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory) {
        this.matrixFactory = Objects.requireNonNull(matrixFactory);
        this.connectivityFactory = Objects.requireNonNull(connectivityFactory);
    }

    public void setForcePhaseControlOffAndAddAngle1Var(boolean forcePhaseControlOffAndAddAngle1Var) {
        this.forcePhaseControlOffAndAddAngle1Var = forcePhaseControlOffAndAddAngle1Var;
    }

    @Override
    public String getName() {
        return ProviderConstants.NAME;
    }

    @Override
    public String getVersion() {
        return new PowsyblOpenLoadFlowVersion().getMavenProjectVersion();
    }

    private void updateAcState(Network network, LoadFlowParameters parameters, OpenLoadFlowParameters parametersExt,
                               AcLoadFlowResult result, AcLoadFlowParameters acParameters, boolean atLeastOneComponentHasToBeUpdated) {
        if (parametersExt.isNetworkCacheEnabled()) {
            NetworkCache.AC_LF_INSTANCE.findEntry(network, parametersExt.getNetworkCacheScope()).orElseThrow().setPause(true);
        }
        try {
            // update network state
            if (atLeastOneComponentHasToBeUpdated && result.isSuccess()
                    || parametersExt.isAlwaysUpdateNetwork()) {
                boolean loadPowerFactorConstant = (parameters.isDistributedSlack() || parametersExt.isAreaInterchangeControl())
                    && (parameters.getBalanceType() == LoadFlowParameters.BalanceType.PROPORTIONAL_TO_LOAD
                    || parameters.getBalanceType() == LoadFlowParameters.BalanceType.PROPORTIONAL_TO_CONFORM_LOAD)
                    && parametersExt.isLoadPowerFactorConstant();
                var updateParameters = new LfNetworkStateUpdateParameters(parameters.isUseReactiveLimits(),
                                                                          parameters.isWriteSlackBus(),
                                                                          parameters.isPhaseShifterRegulationOn(),
                                                                          parameters.isTransformerVoltageControlOn(),
                                                                          parametersExt.isTransformerReactivePowerControl(),
                                                                          loadPowerFactorConstant,
                                                                          parameters.isDc(),
                                                                          acParameters.getNetworkParameters().isBreakers(),
                                                                          parametersExt.getReactivePowerDispatchMode(),
                                                                          parametersExt.isWriteReferenceTerminals(),
                                                                          parametersExt.getReferenceBusSelectionMode(),
                                                                          parametersExt.isSimulateAutomationSystems());
                result.getNetwork().updateState(updateParameters);

                // zero or low impedance branch flows computation
                computeZeroImpedanceFlows(result.getNetwork(), LoadFlowModel.AC, parameters.getDcPowerFactor());
            }
        } finally {
            if (parametersExt.isNetworkCacheEnabled()) {
                NetworkCache.AC_LF_INSTANCE.findEntry(network, parametersExt.getNetworkCacheScope()).orElseThrow().setPause(false);
            }
        }
    }

    private LoadFlowResult runAc(Network network, LoadFlowParameters parameters, OpenLoadFlowParameters parametersExt, ReportNode reportNode,
                                 LoadFlowGlobalStats globalStats) {
        GraphConnectivityFactory<LfBus, LfBranch> selectedConnectivityFactory = OpenLoadFlowParameters.getConnectivityFactory(parametersExt, connectivityFactory);
        AcLoadFlowParameters acParameters = OpenLoadFlowParameters.createAcParameters(network, parameters, parametersExt, matrixFactory, selectedConnectivityFactory);
        acParameters.setDetailedReport(parametersExt.getReportedFeatures().contains(OpenLoadFlowParameters.ReportedFeatures.NEWTON_RAPHSON_LOAD_FLOW));

        if (LOGGER.isInfoEnabled()) {
            LOGGER.info("Outer loops: {}", acParameters.getOuterLoops().stream().map(OuterLoop::getName).toList());
        }

        List<AcLoadFlowResult> results;
        if (parametersExt.isNetworkCacheEnabled()) {
            results = new AcLoadFlowFromCache(network, parameters, parametersExt, acParameters, reportNode)
                    .run(globalStats);
        } else {
            globalStats.getNetworkLoadingStopwatch().start();
            try (LfNetworkList lfNetworkList = Networks.loadWithReconnectableElements(network, new LfTopoConfig(), acParameters.getNetworkParameters(), reportNode)) {
                globalStats.getNetworkLoadingStopwatch().stop();
                globalStats.getEngineStopwatch().start();
                results = AcLoadFlowEngine.run(lfNetworkList.getList(), acParameters);
                globalStats.getEngineStopwatch().stop();
            }
        }

        // we reset the state if at least one component needs a network update.
        globalStats.getNetworkUpdateStopwatch().start();
        boolean atLeastOneComponentHasToBeUpdated = results.stream().anyMatch(AcLoadFlowResult::isWithNetworkUpdate);
        if (atLeastOneComponentHasToBeUpdated || parametersExt.isAlwaysUpdateNetwork()) {
            Networks.resetState(network);

            // reset slack buses if at least one component has converged
            if (parameters.isWriteSlackBus()) {
                SlackTerminal.reset(network);
            }
            // reset reference terminals if at least one component has converged
            if (parametersExt.isWriteReferenceTerminals()) {
                ReferenceTerminals.reset(network);
            }
        }

        for (AcLoadFlowResult result : results) {
            updateAcState(network, parameters, parametersExt, result, acParameters, atLeastOneComponentHasToBeUpdated);
        }
        globalStats.getNetworkUpdateStopwatch().stop();

        List<LoadFlowResult.ComponentResult> componentResults = new ArrayList<>(results.size());
        for (AcLoadFlowResult result : results) {
            final var status = result.toComponentResultStatus();
            Map<String, String> metrics = OpenLoadFlowMetrics.buildComponentMetrics(result);
            List<LfSynchronousNetwork> lfScNetworks = result.getNetwork().getSynchronousNetworks();

            for (LfSynchronousNetwork lfScNetwork : lfScNetworks) {
                ReferenceBusAndSlackBusesResults referenceBusAndSlackBusResults = buildReferenceBusAndSlackBusesResults(result, lfScNetwork, result.getNetwork().getValidity());
                componentResults.add(new LoadFlowResultImpl.ComponentResultImpl(
                        result.getNetwork().getNumCC(),
                        lfScNetwork.getNumSC(),
                        status.status(),
                        status.statusText(),
                        metrics,
                        result.getSolverIterations(),
                        referenceBusAndSlackBusResults.referenceBusId(),
                        referenceBusAndSlackBusResults.slackBusResultList(),
                        result.getDistributedActivePower(lfScNetwork.getNumSC()) * PerUnit.SB));
            }
        }

        boolean ok = results.stream().anyMatch(AcLoadFlowResult::isSuccess);
        return new LoadFlowResultImpl(ok, Collections.emptyMap(), null, componentResults); // global metrics are set by caller
    }

    private static ReferenceBusAndSlackBusesResults buildReferenceBusAndSlackBusesResults(AbstractLoadFlowResult result, LfSynchronousNetwork lfScNetwork, LfNetwork.Validity validity) {
        String referenceBusId = null;
        List<LoadFlowResult.SlackBusResult> slackBusResultList = new ArrayList<>();

        if (validity == LfNetwork.Validity.VALID) {
            double slackBusActivePowerMismatch = result.getSlackBusActivePowerMismatch(lfScNetwork.getNumSC()) * PerUnit.SB;
            referenceBusId = lfScNetwork.getReferenceBus().getId();
            List<LfBus> slackBuses = lfScNetwork.getSlackBuses();
            slackBusResultList = slackBuses.stream().map(
                    b -> (LoadFlowResult.SlackBusResult) new LoadFlowResultImpl.SlackBusResultImpl(b.getId(),
                            slackBusActivePowerMismatch / slackBuses.size())).toList();
        }
        return new ReferenceBusAndSlackBusesResults(referenceBusId, slackBusResultList);
    }

    private record ReferenceBusAndSlackBusesResults(String referenceBusId, List<LoadFlowResult.SlackBusResult> slackBusResultList) {
    }

    private void computeZeroImpedanceFlows(LfNetwork network, LoadFlowModel loadFlowModel, double dcPowerFactor) {
        for (LfZeroImpedanceNetwork zeroImpedanceNetwork : network.getZeroImpedanceNetworks(loadFlowModel)) {
            new ZeroImpedanceFlows(zeroImpedanceNetwork.getGraph(), zeroImpedanceNetwork.getSpanningTree(), loadFlowModel, dcPowerFactor)
                    .compute()
                    .forEach((branch, flows) -> branch.updateFlows(flows.p1(), flows.q1(), flows.p2(), flows.q2()));
        }
    }

    private LoadFlowResult runDc(Network network, LoadFlowParameters parameters, OpenLoadFlowParameters parametersExt, ReportNode reportNode,
                                 LoadFlowGlobalStats globalStats) {

        var dcParameters = OpenLoadFlowParameters.createDcParameters(network, parameters, parametersExt, matrixFactory, connectivityFactory, forcePhaseControlOffAndAddAngle1Var);

        List<DcLoadFlowResult> results;
        if (parametersExt.isNetworkCacheEnabled()) {
            var networkCacheDcEntry = NetworkCache.DC_LF_INSTANCE.findEntry(network, parametersExt.getNetworkCacheScope()).orElse(null);
            if (networkCacheDcEntry == null || networkCacheDcEntry.getValues() == null || networkCacheDcEntry.getValues().stream().anyMatch(NetworkCache.AbstractValue::isTopologyUpdated)) {
                globalStats.getNetworkUpdateStopwatch().start();
                Networks.resetState(network); // reset state only if new NetworkCache has to be created or if topology has been updated
                globalStats.getNetworkUpdateStopwatch().stop();
            }
            results = new DcLoadFlowFromCache(network, parameters, parametersExt, dcParameters, reportNode)
                    .run(globalStats);
            NetworkCache.DC_LF_INSTANCE.findEntry(network, parametersExt.getNetworkCacheScope()).orElseThrow().setPause(true);
        } else {
            globalStats.getNetworkLoadingStopwatch().start();
            List<LfNetwork> lfNetworks = LfNetwork.load(network, new LfNetworkLoaderImpl(), dcParameters.getNetworkParameters(), reportNode);
            globalStats.getNetworkLoadingStopwatch().stop();
            globalStats.getEngineStopwatch().start();
            results = DcLoadFlowEngine.run(lfNetworks, dcParameters);
            globalStats.getEngineStopwatch().stop();
            globalStats.getNetworkUpdateStopwatch().start();
            Networks.resetState(network);
            globalStats.getNetworkUpdateStopwatch().stop();
        }

        List<LoadFlowResult.ComponentResult> componentsResult = results.stream()
            .map(r -> processResult(network, r, parameters, parametersExt, dcParameters.getNetworkParameters().isBreakers(), globalStats))
            .toList();
        boolean ok = results.stream().anyMatch(DcLoadFlowResult::isSuccess);
        if (parametersExt.isNetworkCacheEnabled()) {
            NetworkCache.DC_LF_INSTANCE.findEntry(network, parametersExt.getNetworkCacheScope()).orElseThrow().setPause(false);
        }
        return new LoadFlowResultImpl(ok, Collections.emptyMap(), null, componentsResult); // global metrics are set by caller
    }

    private LoadFlowResult.ComponentResult processResult(Network network, DcLoadFlowResult result, LoadFlowParameters parameters, OpenLoadFlowParameters parametersExt,
                                                         boolean breakers, LoadFlowGlobalStats globalStats) {
        globalStats.getNetworkUpdateStopwatch().start();
        if (result.isSuccess() && parameters.isWriteSlackBus()) {
            SlackTerminal.reset(network);
        }

        if (result.isSuccess()) {
            var updateParameters = new LfNetworkStateUpdateParameters(false,
                                                                      parameters.isWriteSlackBus(),
                                                                      parameters.isPhaseShifterRegulationOn(),
                                                                      parameters.isTransformerVoltageControlOn(),
                                                                      false,
                                                                      false,
                                                                      true,
                                                                      breakers,
                                                                      ReactivePowerDispatchMode.Q_EQUAL_PROPORTION,
                                                                      parametersExt.isWriteReferenceTerminals(),
                                                                      parametersExt.getReferenceBusSelectionMode(),
                                                                      false);
            result.getNetwork().updateState(updateParameters);

            // zero or low impedance branch flows computation
            computeZeroImpedanceFlows(result.getNetwork(), LoadFlowModel.DC, parameters.getDcPowerFactor());
        }
        globalStats.getNetworkUpdateStopwatch().stop();

        // DC load flow does not support AC-DC network. Thus, there is only one synchronous network in the LfNetwork
        LfSynchronousNetwork lfScNetwork = result.getNetwork().getSynchronousNetworks().getFirst();
        var referenceBusAndSlackBusesResults = buildReferenceBusAndSlackBusesResults(result, lfScNetwork, result.getNetwork().getValidity());
        final var status = result.toComponentResultStatus();
        return new LoadFlowResultImpl.ComponentResultImpl(
                result.getNetwork().getNumCC(),
                lfScNetwork.getNumSC(),
                status.status(),
                status.statusText(),
                OpenLoadFlowMetrics.buildComponentMetrics(result),
                0, // iterationCount
                referenceBusAndSlackBusesResults.referenceBusId(),
                referenceBusAndSlackBusesResults.slackBusResultList(),
                result.getDistributedActivePower() * PerUnit.SB);
    }

    @Override
    public CompletableFuture<LoadFlowResult> run(Network network, String workingVariantId, LoadFlowRunParameters loadFlowRunParameters) {
        Objects.requireNonNull(network);
        Objects.requireNonNull(workingVariantId);
        Objects.requireNonNull(loadFlowRunParameters);
        ComputationManager computationManager = Objects.requireNonNull(loadFlowRunParameters.getComputationManager());
        LoadFlowParameters parameters = Objects.requireNonNull(loadFlowRunParameters.getLoadFlowParameters());
        ReportNode reportNode = Objects.requireNonNull(loadFlowRunParameters.getReportNode());

        LOGGER.info("Version: {}", new PowsyblOpenLoadFlowVersion());

        ReportNode lfReportNode = LfReports.createLoadFlowReporter(reportNode, network.getId());

        return CompletableFuture.supplyAsync(() -> {

            network.getVariantManager().setWorkingVariant(workingVariantId);

            Stopwatch stopwatch = Stopwatch.createStarted();

            OpenLoadFlowParameters parametersExt = OpenLoadFlowParameters.get(parameters);
            OpenLoadFlowParameters.log(parameters, parametersExt);

            LoadFlowGlobalStats globalStats = new LoadFlowGlobalStats();
            LoadFlowResult result = parameters.isDc() ? runDc(network, parameters, parametersExt, lfReportNode, globalStats)
                                                      : runAc(network, parameters, parametersExt, lfReportNode, globalStats);

            stopwatch.stop();
            LOGGER.info(Markers.PERFORMANCE_MARKER, "Load flow ran in {} ms", stopwatch.elapsed(TimeUnit.MILLISECONDS));

            return new LoadFlowResultImpl(result.isOk(), OpenLoadFlowMetrics.buildGlobalMetrics(globalStats, stopwatch),
                                          result.getLogs(), result.getComponentResults());
        }, computationManager.getExecutor());
    }

    @Override
    public Optional<ExtensionJsonSerializer> getSpecificParametersSerializer() {
        return Optional.of(new OpenLoadFlowParameterJsonSerializer());
    }

    @Override
    public Optional<Extension<LoadFlowParameters>> loadSpecificParameters(PlatformConfig platformConfig) {
        return Optional.of(OpenLoadFlowParameters.load(platformConfig));
    }

    @Override
    public Optional<Extension<LoadFlowParameters>> loadSpecificParameters(Map<String, String> properties) {
        return Optional.of(OpenLoadFlowParameters.load(properties));
    }

    @Override
    public List<Parameter> getRawSpecificParameters() {
        return OpenLoadFlowParameters.SPECIFIC_PARAMETERS;
    }

    @Override
    public void updateSpecificParameters(Extension<LoadFlowParameters> extension, Map<String, String> properties) {
        ((OpenLoadFlowParameters) extension).update(properties);
    }

    @Override
    public void updateSpecificParameters(Extension<LoadFlowParameters> extension, PlatformConfig config) {
        ((OpenLoadFlowParameters) extension).update(config);
    }

    @Override
    public Optional<Class<? extends Extension<LoadFlowParameters>>> getSpecificParametersClass() {
        return Optional.of(OpenLoadFlowParameters.class);
    }

    @Override
    public Map<String, String> createMapFromSpecificParameters(Extension<LoadFlowParameters> extension) {
        var parametersMap = ((OpenLoadFlowParameters) extension).toMap();
        Map<String, String> resMap = new HashMap<>();
        parametersMap.forEach((key, value) -> {
            if (value != null) {
                if (value instanceof List || value instanceof Set) {
                    resMap.put(key, String.join(",", ((Collection<?>) value).stream().map(Object::toString).toList()));
                } else {
                    resMap.put(key, Objects.toString(value));
                }
            }
        });
        return resMap;
    }

    @Override
    public Optional<ModuleConfig> getModuleConfig(PlatformConfig platformConfig) {
        return platformConfig.getOptionalModuleConfig(MODULE_SPECIFIC_PARAMETERS);
    }
}
