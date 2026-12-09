/*
 * Copyright (c) 2020-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sensi;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.google.auto.service.AutoService;
import com.powsybl.action.Action;
import com.powsybl.action.ActionList;
import com.powsybl.action.HvdcAction;
import com.powsybl.action.json.ActionJsonModule;
import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.config.PlatformConfig;
import com.powsybl.commons.extensions.Extension;
import com.powsybl.commons.extensions.ExtensionJsonSerializer;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.computation.CompletableFutureTask;
import com.powsybl.computation.ComputationManager;
import com.powsybl.contingency.Contingency;
import com.powsybl.contingency.json.ContingencyJsonModule;
import com.powsybl.contingency.list.ContingencyList;
import com.powsybl.contingency.list.DefaultContingencyList;
import com.powsybl.contingency.strategy.OperatorStrategy;
import com.powsybl.contingency.strategy.OperatorStrategyList;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VariantManagerConstants;
import com.powsybl.iidm.serde.NetworkSerDe;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.loadflow.json.LoadFlowParametersJsonModule;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.math.matrix.SparseMatrixFactory;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.graph.EvenShiloachGraphDecrementalConnectivityFactory;
import com.powsybl.openloadflow.graph.GraphConnectivityFactory;
import com.powsybl.openloadflow.graph.NaiveGraphConnectivityFactory;
import com.powsybl.openloadflow.network.LfBranch;
import com.powsybl.openloadflow.network.LfBus;
import com.powsybl.openloadflow.network.action.Actions;
import com.powsybl.openloadflow.network.impl.PropagatedContingencyCreationParameters;
import com.powsybl.openloadflow.util.DebugUtil;
import com.powsybl.openloadflow.util.PowsyblOpenLoadFlowVersion;
import com.powsybl.openloadflow.util.ProviderConstants;
import com.powsybl.openloadflow.util.Reports;
import com.powsybl.sensitivity.*;
import com.powsybl.sensitivity.json.SensitivityJsonModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.BiFunction;

import static com.powsybl.openloadflow.util.DebugUtil.DATE_TIME_FORMAT;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
@AutoService(SensitivityAnalysisProvider.class)
public class OpenSensitivityAnalysisProvider implements SensitivityAnalysisProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(OpenSensitivityAnalysisProvider.class);

    private final MatrixFactory matrixFactory;

    private final GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory;

    private static final String JSON_EXTENSION = ".json";

    public OpenSensitivityAnalysisProvider() {
        this(new SparseMatrixFactory());
    }

    public OpenSensitivityAnalysisProvider(MatrixFactory matrixFactory) {
        this(matrixFactory, new EvenShiloachGraphDecrementalConnectivityFactory<>());
    }

    public OpenSensitivityAnalysisProvider(MatrixFactory matrixFactory, GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory) {
        this.matrixFactory = matrixFactory;
        this.connectivityFactory = connectivityFactory;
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
    public Optional<String> getLoadFlowProviderName() {
        return Optional.of(ProviderConstants.NAME);
    }

    @Override
    public Optional<ExtensionJsonSerializer> getSpecificParametersSerializer() {
        return Optional.of(new OpenSensitivityAnalysisParameterJsonSerializer());
    }

    @Override
    public Optional<Extension<SensitivityAnalysisParameters>> loadSpecificParameters(PlatformConfig platformConfig) {
        return Optional.of(OpenSensitivityAnalysisParameters.load(platformConfig));
    }

    @Override
    public Optional<Extension<SensitivityAnalysisParameters>> loadSpecificParameters(Map<String, String> properties) {
        return Optional.of(OpenSensitivityAnalysisParameters.load(properties));
    }

    @Override
    public List<String> getSpecificParametersNames() {
        return OpenSensitivityAnalysisParameters.SPECIFIC_PARAMETERS_NAMES;
    }

    private static ObjectMapper createObjectMapper() {
        return new ObjectMapper()
                .registerModule(new ContingencyJsonModule())
                .registerModule(new ActionJsonModule())
                .registerModule(new LoadFlowParametersJsonModule())
                .registerModule(new SensitivityJsonModule());
    }

    Void runSync(Network network,
                 String workingVariantId,
                 SensitivityFactorReader factorReader,
                 SensitivityResultWriter resultWriter,
                 List<Contingency> contingencies,
                 List<SensitivityVariableSet> variableSets,
                 List<OperatorStrategy> operatorStrategies,
                 List<Action> actions,
                 SensitivityAnalysisParameters sensitivityAnalysisParameters,
                 ComputationManager computationManager,
                 ReportNode reportNode) throws ExecutionException {

        LOGGER.info("Version: {}", new PowsyblOpenLoadFlowVersion());

        LoadFlowParameters loadFlowParameters = sensitivityAnalysisParameters.getLoadFlowParameters();
        OpenLoadFlowParameters loadFlowParametersExt = OpenLoadFlowParameters.get(loadFlowParameters);
        OpenLoadFlowParameters.log(loadFlowParameters, loadFlowParametersExt);

        network.getVariantManager().setWorkingVariant(workingVariantId);
        ReportNode sensiReportNode = Reports.createSensitivityAnalysis(reportNode, network.getId());

        OpenSensitivityAnalysisParameters sensitivityAnalysisParametersExt =
                OpenSensitivityAnalysisParameters.getOrDefault(sensitivityAnalysisParameters);

        // in DC, we have a limited number of actions supported by Woodbury engine (in AC, the actions are applied on
        // the network before running a load flow: all the actions supported by the load flow are)
        if (loadFlowParameters.isDc()) {
            Actions.checkDcSensitivitySupported(network, actions);
        }

        // check actions validity
        Actions.checkValidity(network, actions);

        // Contingency propagation is not supported yet.
        // Contingency propagation leads to numerous zero impedance branches, that are managed as min impedance
        // branches in sensitivity analysis. It could lead to issues with voltage controls in AC analysis.
        PropagatedContingencyCreationParameters creationParameters = new PropagatedContingencyCreationParameters()
            .setContingencyPropagation(false)
            .setShuntCompensatorVoltageControlOn(!loadFlowParameters.isDc() && loadFlowParameters.isShuntCompensatorVoltageControlOn())
            .setSlackDistributionOnConformLoad(loadFlowParameters.getBalanceType() == LoadFlowParameters.BalanceType.PROPORTIONAL_TO_CONFORM_LOAD)
            .setHvdcAcEmulation(loadFlowParameters.isHvdcAcEmulation());

        SensitivityFactorReader decoratedFactorReader = factorReader;

        if (OpenLoadFlowParameters.get(loadFlowParameters).isAcDcNetwork()) {
            throw new PowsyblException("Sensitivity analysis does not support AC-DC networks");
        }

        // debugging
        if (sensitivityAnalysisParametersExt.getDebugDir() != null && !sensitivityAnalysisParametersExt.getDebugDir().isEmpty()) {
            Path debugDir = DebugUtil.getDebugDir(sensitivityAnalysisParametersExt.getDebugDir());
            String dateStr = ZonedDateTime.now().format(DATE_TIME_FORMAT);

            NetworkSerDe.write(network, debugDir.resolve("network-" + dateStr + ".xiidm"));

            ObjectWriter objectWriter = createObjectMapper()
                .writerWithDefaultPrettyPrinter();
            try {
                try (BufferedWriter writer = Files.newBufferedWriter(debugDir.resolve("contingencies-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                    ContingencyList contingencyList = new DefaultContingencyList("default", contingencies);
                    objectWriter.writeValue(writer, contingencyList);
                }

                try (BufferedWriter writer = Files.newBufferedWriter(debugDir.resolve("actions-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                    ActionList actionList = new ActionList(actions);
                    objectWriter.writeValue(writer, actionList);
                }

                try (BufferedWriter writer = Files.newBufferedWriter(debugDir.resolve("operator-strategies-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                    OperatorStrategyList operatorStrategyList = new OperatorStrategyList(operatorStrategies);
                    objectWriter.writeValue(writer, operatorStrategyList);
                }

                try (BufferedWriter writer = Files.newBufferedWriter(debugDir.resolve("variable-sets-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                    objectWriter.writeValue(writer, variableSets);
                }

                try (BufferedWriter writer = Files.newBufferedWriter(debugDir.resolve("parameters-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                    objectWriter.writeValue(writer, sensitivityAnalysisParameters);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }

            decoratedFactorReader = new SensitivityFactoryJsonRecorder(factorReader, debugDir.resolve("factors-" + dateStr + JSON_EXTENSION));
        }

        GraphConnectivityFactory<LfBus, LfBranch> selectedConnectivityFactory;
        if (operatorStrategies.isEmpty() && actions.isEmpty()) {
            selectedConnectivityFactory = connectivityFactory;
        } else {
            // with actions, even unused, switches and branches which are open may be kept closed in the LF network and
            // opened as permanent contingencies: the connectivity needs several levels of temporary changes
            LOGGER.warn("Naive (and slow!!!) connectivity algorithm has been selected because at least one operator strategy or action is configured");
            selectedConnectivityFactory = new NaiveGraphConnectivityFactory<>(LfBus::getNum);
        }

        AbstractSensitivityAnalysis<?, ?> analysis;
        if (loadFlowParameters.isDc()) {
            analysis = new DcSensitivityAnalysis(matrixFactory, selectedConnectivityFactory, sensitivityAnalysisParameters);
        } else {
            analysis = new AcSensitivityAnalysis(matrixFactory, selectedConnectivityFactory, sensitivityAnalysisParameters);
        }
        analysis.setHvdcLinesWithAcEmulationDisabledByAction(actions.stream()
                .filter(HvdcAction.class::isInstance)
                .map(HvdcAction.class::cast)
                .filter(hvdcAction -> !hvdcAction.isAcEmulationEnabled().orElse(true))
                .map(HvdcAction::getHvdcId)
                .collect(java.util.stream.Collectors.toSet()));
        analysis.analyse(network, workingVariantId, contingencies, operatorStrategies, actions, creationParameters, variableSets,
                decoratedFactorReader, resultWriter, sensiReportNode, sensitivityAnalysisParametersExt, computationManager.getExecutor());
        return null;
    }

    public CompletableFuture<Void> run(Network network,
                                       String workingVariantId,
                                       SensitivityFactorReader factorReader,
                                       SensitivityResultWriter resultWriter,
                                       SensitivityAnalysisRunParameters runParameters) {
        Objects.requireNonNull(network);
        Objects.requireNonNull(factorReader);
        Objects.requireNonNull(resultWriter);
        Objects.requireNonNull(runParameters);

        return CompletableFutureTask.runAsync(() -> runSync(network,
            workingVariantId,
            factorReader,
            resultWriter,
            runParameters.getContingencies(),
            runParameters.getVariableSets(),
            runParameters.getOperatorStrategies(),
            runParameters.getActions(),
            runParameters.getSensitivityAnalysisParameters(),
            runParameters.getComputationManager(),
            runParameters.getReportNode()), runParameters.getComputationManager().getExecutor());
    }

    /**
     * Reverse-mode (adjoint) sensitivity, AC only: given cotangents over the monitored functions, returns
     * dL/dvariable for each declared lever without materialising the sensitivity matrix. Reuses the AC load flow
     * retained in the network cache, so a load flow with {@code networkCacheEnabled} must have run on
     * {@code network} first. See {@link AcSensitivityAnalysis#runAdjoint}.
     */
    public Map<AcSensitivityAnalysis.VariableRef, Double> runAdjoint(Network network,
                                          String workingVariantId,
                                          Map<AcSensitivityAnalysis.FunctionRef, Double> cotangentsByFunction,
                                          List<AcSensitivityAnalysis.AdjointVariable> variables,
                                          List<SensitivityVariableSet> variableSets,
                                          SensitivityAnalysisParameters sensitivityAnalysisParameters) {
        Objects.requireNonNull(network);
        Objects.requireNonNull(cotangentsByFunction);
        Objects.requireNonNull(variables);
        Objects.requireNonNull(sensitivityAnalysisParameters);
        if (sensitivityAnalysisParameters.getLoadFlowParameters().isDc()) {
            throw new PowsyblException("Adjoint (VJP) sensitivity is only supported in AC");
        }
        AcSensitivityAnalysis analysis = new AcSensitivityAnalysis(matrixFactory, connectivityFactory, sensitivityAnalysisParameters);
        return analysis.runAdjoint(network, workingVariantId, variableSets, cotangentsByFunction, variables);
    }

    public record ReplayResult<T extends SensitivityResultWriter>(T resultWriter, List<SensitivityFactor> factors, List<Contingency> contingencies) {
    }

    public <T extends SensitivityResultWriter> ReplayResult<T> replay(ZonedDateTime date, Path debugDir, BiFunction<List<Contingency>,
            List<OperatorStrategy>, T> resultWriterProvider, ReportNode reportNode) {
        Objects.requireNonNull(date);
        Objects.requireNonNull(debugDir);
        Objects.requireNonNull(resultWriterProvider);
        Objects.requireNonNull(reportNode);

        String dateStr = date.format(DATE_TIME_FORMAT);

        Network network = NetworkSerDe.read(debugDir.resolve("network-" + dateStr + ".xiidm"));

        ObjectMapper objectMapper = createObjectMapper();
        List<SensitivityFactor> factors;
        List<Contingency> contingencies;
        List<Action> actions;
        List<OperatorStrategy> operatorStrategies;
        List<SensitivityVariableSet> variableSets;
        SensitivityAnalysisParameters sensitivityAnalysisParameters;
        try {
            try (BufferedReader reader = Files.newBufferedReader(debugDir.resolve("factors-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                factors = objectMapper.readValue(reader, new TypeReference<>() {
                });
            }
            try (BufferedReader reader = Files.newBufferedReader(debugDir.resolve("contingencies-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                ContingencyList contingencyList = objectMapper.readValue(reader, DefaultContingencyList.class);
                contingencies = contingencyList.getContingencies(network);
            }
            try (BufferedReader reader = Files.newBufferedReader(debugDir.resolve("actions-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                ActionList actionList = objectMapper.readValue(reader, ActionList.class);
                actions = actionList.getActions();
            }
            try (BufferedReader reader = Files.newBufferedReader(debugDir.resolve("operator-strategies-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                OperatorStrategyList operatorStrategyList = objectMapper.readValue(reader, OperatorStrategyList.class);
                operatorStrategies = operatorStrategyList.getOperatorStrategies();
            }
            try (BufferedReader reader = Files.newBufferedReader(debugDir.resolve("variable-sets-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                variableSets = objectMapper.readValue(reader, new TypeReference<>() {
                });
            }
            try (BufferedReader reader = Files.newBufferedReader(debugDir.resolve("parameters-" + dateStr + JSON_EXTENSION), StandardCharsets.UTF_8)) {
                sensitivityAnalysisParameters = objectMapper.readValue(reader, new TypeReference<>() {
                });
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        // to avoid regenerating debug file during replay
        OpenSensitivityAnalysisParameters sensiParametersExt = sensitivityAnalysisParameters.getExtension(OpenSensitivityAnalysisParameters.class);
        if (sensiParametersExt != null) {
            sensiParametersExt.setDebugDir(null);
        }

        var resultWriter = Objects.requireNonNull(resultWriterProvider.apply(contingencies, operatorStrategies));

        run(network, VariantManagerConstants.INITIAL_VARIANT_ID, new SensitivityFactorModelReader(factors, network), resultWriter,
                new SensitivityAnalysisRunParameters()
                        .setContingencies(contingencies)
                        .setActions(actions)
                        .setOperatorStrategies(operatorStrategies)
                        .setVariableSets(variableSets)
                        .setParameters(sensitivityAnalysisParameters)
                        .setReportNode(reportNode))
                .join();

        return new ReplayResult<>(resultWriter, factors, contingencies);
    }

    public <T extends SensitivityResultWriter> ReplayResult<T> replay(ZonedDateTime date, Path debugDir, BiFunction<List<Contingency>, List<OperatorStrategy>, T> resultWriterProvider) {
        return replay(date, debugDir, resultWriterProvider, ReportNode.NO_OP);
    }

    public ReplayResult<SensitivityResultModelWriter> replay(ZonedDateTime date, Path debugDir) {
        return replay(date, debugDir, SensitivityResultModelWriter::new);
    }
}
