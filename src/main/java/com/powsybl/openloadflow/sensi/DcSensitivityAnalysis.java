/*
 * Copyright (c) 2020-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.sensi;

import com.google.common.base.Stopwatch;
import com.powsybl.action.Action;
import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.contingency.Contingency;
import com.powsybl.contingency.strategy.OperatorStrategy;
import com.powsybl.iidm.network.Network;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.math.matrix.DenseMatrix;
import com.powsybl.math.matrix.MatrixFactory;
import com.powsybl.openloadflow.NetworkCache;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import com.powsybl.openloadflow.dc.DcLoadFlowContext;
import com.powsybl.openloadflow.dc.DcLoadFlowEngine;
import com.powsybl.openloadflow.dc.DcLoadFlowParameters;
import com.powsybl.openloadflow.dc.equations.DcEquationSystemCreationParameters;
import com.powsybl.openloadflow.dc.equations.DcEquationType;
import com.powsybl.openloadflow.dc.equations.DcVariableType;
import com.powsybl.openloadflow.dc.fastdc.ComputedContingencyElement;
import com.powsybl.openloadflow.dc.fastdc.ComputedElement;
import com.powsybl.openloadflow.dc.fastdc.ComputedHvdcAcEmulationElement;
import com.powsybl.openloadflow.dc.fastdc.ConnectivityBreakAnalysis;
import com.powsybl.openloadflow.dc.fastdc.WoodburyEngine;
import com.powsybl.openloadflow.equations.Derivable;
import com.powsybl.openloadflow.graph.GraphConnectivityFactory;
import com.powsybl.openloadflow.lf.util.ParticipatingElement;
import com.powsybl.openloadflow.network.*;
import com.powsybl.openloadflow.network.action.*;
import com.powsybl.openloadflow.network.impl.LfNetworkList;
import com.powsybl.openloadflow.network.impl.Networks;
import com.powsybl.openloadflow.network.impl.PropagatedContingency;
import com.powsybl.openloadflow.network.impl.PropagatedContingencyCreationParameters;
import com.powsybl.openloadflow.network.util.PreviousValueVoltageInitializer;
import com.powsybl.openloadflow.network.util.UniformValueVoltageInitializer;
import com.powsybl.openloadflow.network.util.VoltageInitializer;
import com.powsybl.openloadflow.util.Indexed;
import com.powsybl.openloadflow.util.PerUnit;
import com.powsybl.sensitivity.*;
import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.powsybl.openloadflow.lf.util.ParticipatingElement.normalizeParticipationFactors;
import static com.powsybl.openloadflow.network.impl.LfNetworkList.getNetworksToSimulate;
import static com.powsybl.openloadflow.network.impl.PropagatedContingency.cleanContingencies;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 * @author Gaël Macherel {@literal <gael.macherel@artelys.com>}
 */
public class DcSensitivityAnalysis extends AbstractSensitivityAnalysis<DcVariableType, DcEquationType> {
    private static final Logger LOGGER = LoggerFactory.getLogger(DcSensitivityAnalysis.class);

    private static final double FUNCTION_REFERENCE_ZER0_THRESHOLD = 1e-13;

    public DcSensitivityAnalysis(MatrixFactory matrixFactory, GraphConnectivityFactory<LfBus, LfBranch> connectivityFactory, SensitivityAnalysisParameters parameters) {
        super(matrixFactory, connectivityFactory, parameters);
    }

    private static DcLoadFlowParameters createDcLoadFlowParameters(LfNetworkParameters networkParameters, MatrixFactory matrixFactory,
                                                                   LoadFlowParameters lfParameters, OpenLoadFlowParameters parametersExt) {
        var equationSystemCreationParameters = new DcEquationSystemCreationParameters()
                .setUpdateFlows(true)
                .setForcePhaseControlOffAndAddAngle1Var(true)
                .setUseTransformerRatio(lfParameters.isDcUseTransformerRatio())
                .setDcApproximationType(parametersExt.getDcApproximationType());

        if (parametersExt.getSlackDistributionFailureBehavior() != OpenLoadFlowParameters.SlackDistributionFailureBehavior.LEAVE_ON_SLACK_BUS) {
            LOGGER.warn("Slack distribution failure mode {} ignored. Using LEAVE_ON_SLACK_BUS for DC sensitivity analysis", parametersExt.getSlackDistributionFailureBehavior());
        }

        return new DcLoadFlowParameters()
                .setNetworkParameters(networkParameters)
                .setEquationSystemCreationParameters(equationSystemCreationParameters)
                .setMatrixFactory(matrixFactory)
                .setDistributedSlack(lfParameters.isDistributedSlack())
                // Currently the DC sensitivity analysis does not check slack distribution success or failure and runs always in
                // mode LEAVE_ON_SLACK_BUS
                .setSlackDistributionFailureBehavior(OpenLoadFlowParameters.SlackDistributionFailureBehavior.LEAVE_ON_SLACK_BUS)
                .setBalanceType(lfParameters.getBalanceType())
                .setSetVToNan(true)
                .setMaxOuterLoopIterations(parametersExt.getMaxOuterLoopIterations());
    }

    /**
     * Calculate the active power flows for pre-contingency or a post-contingency state.
     * The interesting disabled branches are only phase shifters.
     */
    private DenseMatrix calculateFlowStates(DcLoadFlowContext loadFlowContext, List<ParticipatingElement> participatingElements,
                                            DisabledNetwork disabledNetwork, List<LfAction> actions, ReportNode reportNode) {
        DcLoadFlowParameters parameters = loadFlowContext.getParameters();
        // the load flow modifies the network: the slack distribution mutates the participating buses, and the generator/
        // load actions mutate their target P. Save those buses so the base network is restored for the next state.
        Set<LfBus> busesToSave = new LinkedHashSet<>();
        if (parameters.isDistributedSlack()) {
            participatingElements.forEach(participatingElement -> busesToSave.add(participatingElement.getLfBus()));
        }
        actions.stream().filter(LfGeneratorAction.class::isInstance).map(action -> ((LfGeneratorAction) action).getGenerator().getBus()).filter(Objects::nonNull).forEach(busesToSave::add);
        actions.stream().filter(LfLoadAction.class::isInstance).map(action -> ((LfLoadAction) action).getLfLoad().getBus()).filter(Objects::nonNull).forEach(busesToSave::add);
        List<BusState> busStates = busesToSave.isEmpty() ? Collections.emptyList() : ElementState.save(busesToSave, BusState::save);

        double[] dx = WoodburyEngine.runDcLoadFlowWithModifiedTargetVector(loadFlowContext, disabledNetwork, actions, reportNode);

        if (!busStates.isEmpty()) {
            ElementState.restore(busStates);
        }

        return new DenseMatrix(dx.length, 1, dx);
    }

    /**
     * Calculate flow and sensitivity values from pre-contingency states or post-contingency states.
     * Write the flow and sensitivity values for a LfSensitivityFactor in the SensitivityResultWriter.
     */
    private void createBranchSensitivityValue(LfSensitivityFactor<DcVariableType, DcEquationType> factor, SensitivityFactorGroup<DcVariableType, DcEquationType> factorGroup,
                                              DenseMatrix flowStates, DenseMatrix factorStates, PropagatedContingency contingency, LfOperatorStrategy operatorStrategy,
                                              SensitivityResultWriter resultWriter, DisabledNetwork disabledNetwork) {
        Pair<Optional<Double>, Optional<Double>> predefinedResults = getPredefinedResults(factor, disabledNetwork, contingency);
        Optional<Double> sensitivityValuePredefinedResult = predefinedResults.getLeft();
        Optional<Double> functionPredefinedResults = predefinedResults.getRight();
        double sensitivityValue = sensitivityValuePredefinedResult.orElse(0d);
        double functionValue = functionPredefinedResults.orElse(0d);
        Derivable<DcVariableType> p1 = factor.getFunctionEquationTerm();

        if (functionPredefinedResults.isEmpty()) {
            functionValue = p1.calculateSensi(flowStates, 0);
        }

        if (sensitivityValuePredefinedResult.isEmpty()) {
            sensitivityValue = p1.calculateSensi(factorStates, factorGroup.getIndex());
        }

        functionValue = fixZeroFunctionReference(contingency, functionValue);

        double unscaledSensi = unscaleSensitivity(factor, sensitivityValue);
        if (!filterSensitivityValue(unscaledSensi, factor.getVariableType(), factor.getFunctionType(), parameters)) {
            resultWriter.writeSensitivityValue(factor.getIndex(), contingency != null ? contingency.getIndex() : -1, operatorStrategy != null ? operatorStrategy.getIndex() : -1,
                    unscaledSensi, unscaleFunction(factor, functionValue));
        }
    }

    /**
     * Post contingency reference flow, that should be strictly zero, for numeric reason and because it is computed
     * from shifting pre-contingency non-zero flow, cannot end up to a strict zero: very small values are converted to zero.
     */
    private static double fixZeroFunctionReference(PropagatedContingency contingency, double functionValue) {
        if (contingency != null) {
            return Math.abs(functionValue) < FUNCTION_REFERENCE_ZER0_THRESHOLD ? 0 : functionValue;
        }
        return functionValue;
    }

    /**
     * Compute state for sensitivity factors taking into account slack distribution.
     */
    private DenseMatrix calculateFactorStates(DcLoadFlowContext loadFlowContext,
                                              SensitivityFactorGroupList<DcVariableType, DcEquationType> factorGroups,
                                              List<ParticipatingElement> participatingElements) {
        Map<LfBus, Double> slackParticipationByBus;
        if (participatingElements.isEmpty()) {
            slackParticipationByBus = Map.of(loadFlowContext.getNetwork().getSynchronousNetworks().getFirst().getSlackBuses().getFirst(), -1d);
        } else {
            slackParticipationByBus = participatingElements.stream().collect(Collectors.toMap(
                ParticipatingElement::getLfBus,
                element -> -element.getFactor(),
                Double::sum));
        }

        DenseMatrix factorStates = initFactorsRhs(loadFlowContext.getEquationSystem(), factorGroups, slackParticipationByBus);
        loadFlowContext.getJacobianMatrix().solveTransposed(factorStates); // states for the sensitivity factors
        return factorStates;
    }

    /**
     * Create branch flow and sensitivity values from a pre-contingency state or a post-contingency state.
     */
    private void calculateSensitivityValues(List<LfSensitivityFactor<DcVariableType, DcEquationType>> lfFactors, DenseMatrix factorStates, DenseMatrix flowStates,
                                            PropagatedContingency contingency, LfOperatorStrategy operatorStrategy, SensitivityResultWriter resultWriter, DisabledNetwork disabledNetwork) {
        if (lfFactors.isEmpty()) {
            return;
        }

        lfFactors.stream().filter(factor -> factor.getStatus() == LfSensitivityFactor.Status.VALID_ONLY_FOR_FUNCTION)
                .forEach(factor -> createBranchSensitivityValue(factor, null, flowStates, factorStates, contingency, operatorStrategy, resultWriter, disabledNetwork));

        Map<SensitivityFactorGroup<DcVariableType, DcEquationType>, List<LfSensitivityFactor<DcVariableType, DcEquationType>>> factorsByGroup = lfFactors.stream()
                .filter(factor -> factor.getStatus() == LfSensitivityFactor.Status.VALID)
                .collect(Collectors.groupingBy(LfSensitivityFactor::getGroup, LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<SensitivityFactorGroup<DcVariableType, DcEquationType>, List<LfSensitivityFactor<DcVariableType, DcEquationType>>> e : factorsByGroup.entrySet()) {
            SensitivityFactorGroup<DcVariableType, DcEquationType> factorGroup = e.getKey();
            List<LfSensitivityFactor<DcVariableType, DcEquationType>> factorsForThisGroup = e.getValue();
            for (LfSensitivityFactor<DcVariableType, DcEquationType> factor : factorsForThisGroup) {
                createBranchSensitivityValue(factor, factorGroup, flowStates, factorStates, contingency, operatorStrategy, resultWriter, disabledNetwork);
            }
        }
    }

    /**
     * Calculate sensitivity values for a contingency.
     * In case of connectivity break, a pre-computation has been done in {@link #processContingencyAndOperatorStrategy}
     * to get a first version of the new participating elements, that can be overridden in this method, and to indicate
     * if the factorsStates should be overridden or not in this method.
     * If connectivity, a generator, a load or a phase tap changer is lost due to the contingency,
     * the flowStates are overridden.
     * The matrices factorStates and flowStates are modified by this method.
     */
    private void calculateSensitivityValuesForContingencyAndOperatorStrategy(DcLoadFlowContext loadFlowContext, OpenLoadFlowParameters lfParametersExt,
                                                                             SensitivityFactorHolder<DcVariableType, DcEquationType> validFactorHolder,
                                                                             SensitivityFactorGroupList<DcVariableType, DcEquationType> factorGroups,
                                                                             DenseMatrix factorStates, DenseMatrix contingenciesStates, DenseMatrix actionsStates,
                                                                             DenseMatrix flowStates, PropagatedContingency contingency,
                                                                             LfOperatorStrategy operatorStrategy,
                                                                             Map<String, ComputedContingencyElement> contingencyElementByBranch,
                                                                             ConnectivityBreakAnalysis.HvdcElements hvdcElements,
                                                                             Map<LfAction, List<ComputedElement>> actionElementByLfAction,
                                                                             Set<LfBus> disabledBuses, List<ParticipatingElement> participatingElements,
                                                                             Set<String> elementsToReconnect,
                                                                             SensitivityResultWriter resultWriter, ReportNode reportNode,
                                                                             Set<LfBranch> partialDisabledBranches, boolean rhsChangedAfterConnectivityBreak,
                                                                             List<String> permanentContingencyBranchIds,
                                                                             Set<LfBus> permanentlyIsolatedBuses) {
        List<LfSensitivityFactor<DcVariableType, DcEquationType>> factors = contingency != null
                ? validFactorHolder.getFactorsForContingency(contingency.getContingency().getId())
                : validFactorHolder.getFactorsForBaseNetwork();

        List<LfAction> actions = operatorStrategy != null ? operatorStrategy.getActions().stream().filter(LfAction::isValid).toList()
                                                          : Collections.emptyList();

        // dedup action elements by their LF element: an operator strategy may reference the same action more than
        // once (e.g. a line reconnection that closes a breaker at each end both convert to the same branch action),
        // which would otherwise put two identical rows in the Woodbury matrix and make it singular
        List<ComputedElement> actionElements = actions.stream()
                .map(actionElementByLfAction::get)
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .filter(actionElement -> !elementsToReconnect.contains(actionElement.getLfElement().getId()))
                .collect(Collectors.toMap(ComputedElement::getLfElement, e -> e, (a, b) -> a, LinkedHashMap::new))
                .values().stream().toList();

        // collect branch IDs enabled by actions (used to exclude from permanent disabled set)
        Set<String> actionEnabledBranchIds = actions.stream()
                .filter(a -> a instanceof AbstractLfBranchAction<?>)
                .flatMap(a -> ((AbstractLfBranchAction<?>) a).getEnabledBranches().stream())
                .map(LfBranch::getId)
                .collect(Collectors.toSet());

        var lfNetwork = loadFlowContext.getNetwork();

        // permanently isolated buses that are not re-energized by branch-closing actions in this state: they remain
        // disconnected (and are already disabled in the base flow states). Re-energization is evaluated through the graph
        // connectivity (not just the action branches' endpoints) so that buses reconnected indirectly are detected.
        Set<LfBus> isolatedBuses = computeStillIsolatedBuses(lfNetwork, permanentlyIsolatedBuses, permanentContingencyBranchIds, actionEnabledBranchIds);

        // permanent contingency elements always applied first, excluding those isolating a still-disconnected bus: such a
        // branch (typically a min-impedance switch incident to a disabled bus) would give a singular Woodbury interaction
        // matrix, and its opening is already reflected by the disabled bus in the base flow states
        List<ComputedContingencyElement> permanentElements = permanentContingencyBranchIds.stream()
                .map(contingencyElementByBranch::get)
                .filter(Objects::nonNull)
                .filter(element -> !isIncidentToBus(element.getLfBranch(), isolatedBuses))
                .toList();

        // real contingency elements (exclude permanent contingency branches to avoid duplicates)
        List<ComputedContingencyElement> realContingencyElements = contingency != null ? contingency.getBranchIdsToOpen().keySet().stream()
                                                                                     .filter(element -> !elementsToReconnect.contains(element))
                                                                                     .filter(element -> !permanentContingencyBranchIds.contains(element))
                                                                                     .map(contingencyElementByBranch::get)
                                                                                     .filter(Objects::nonNull)
                                                                                     .toList()
                                                                                   : Collections.emptyList();

        // HVDC lines in AC emulation whose droop coupling is lost in this state: the line is in contingency, or one of its
        // buses is lost (disabled by the contingency or isolated). The coupling is removed with the Woodbury formula like
        // a virtual branch, and the constant term of the droop law is removed from the target vector when the flow states
        // are recomputed.
        Set<LfHvdc> lostHvdcs = findLostHvdcs(contingency, hvdcElements, disabledBuses, isolatedBuses);
        List<ComputedHvdcAcEmulationElement> lostHvdcElements = lostHvdcs.stream().map(hvdc -> hvdcElements.elementById().get(hvdc.getId())).toList();

        List<ComputedElement> allContingencyElements = Stream.concat(Stream.concat(permanentElements.stream(), realContingencyElements.stream()), lostHvdcElements.stream()).toList();

        Set<LfBranch> disabledBranches = findDisabledBranchIds(contingency, actions).stream()
                .map(lfNetwork::getBranchById)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        disabledBranches.addAll(partialDisabledBranches);
        // add permanent contingency branches that are not reconnected by actions
        permanentContingencyBranchIds.stream()
                .filter(id -> !actionEnabledBranchIds.contains(id))
                .map(lfNetwork::getBranchById)
                .filter(Objects::nonNull)
                .forEach(disabledBranches::add);
        DisabledNetwork disabledNetwork = new DisabledNetwork(disabledBuses, disabledBranches, lostHvdcs);
        DenseMatrix newFactorStates = factorStates;

        WoodburyEngine engine = new WoodburyEngine(loadFlowContext.getParameters().getEquationSystemCreationParameters(),
                                                   allContingencyElements, contingenciesStates, hvdcElements.states(), actionElements, actionsStates);
        int operatorStrategyIndex = operatorStrategy != null ? operatorStrategy.getIndex() : -1;
        int contingencyIndex = contingency != null ? contingency.getIndex() : -1;
        if (contingency != null && contingency.getGeneratorIdsToLose().isEmpty() && contingency.getLoadIdsToLose().isEmpty()) {
            DenseMatrix newFlowStates = flowStates;
            // we need to recompute the factor states because the connectivity changed
            if (rhsChangedAfterConnectivityBreak) {
                newFactorStates = calculateFactorStates(loadFlowContext, factorGroups, participatingElements);
            }

            // get the lost phase tap changers for this contingency
            Set<LfBranch> lostPhaseControllers = contingency.getBranchIdsToOpen().keySet().stream()
                    .filter(element -> !elementsToReconnect.contains(element))
                    .map(contingencyElementByBranch::get)
                    .map(ComputedContingencyElement::getLfBranch)
                    .filter(LfBranch::hasPhaseControllerCapability)
                    .collect(Collectors.toSet());

            // if a phase tap changer or an HVDC line in AC emulation is lost, if the connectivity has changed, or if there are
            // PST, generator or load actions, we must recompute load flows
            boolean hasPstActions = actions.stream().anyMatch(AbstractLfTapChangerAction.class::isInstance);
            boolean hasGeneratorActions = actions.stream().anyMatch(LfGeneratorAction.class::isInstance);
            boolean hasLoadActions = actions.stream().anyMatch(LfLoadAction.class::isInstance);
            if (!disabledBuses.isEmpty() || !lostPhaseControllers.isEmpty() || !lostHvdcs.isEmpty() || hasPstActions || hasGeneratorActions || hasLoadActions) {
                newFlowStates = calculateFlowStates(loadFlowContext, participatingElements, disabledNetwork, actions, reportNode);
            }

            engine.toPostContingencyAndOperatorStrategyStates(newFlowStates);
            engine.toPostContingencyAndOperatorStrategyStates(newFactorStates);
            calculateSensitivityValues(factors, newFactorStates, newFlowStates, contingency, operatorStrategy, resultWriter, disabledNetwork);
            // write contingency status
            // the state has an impact if its contingency has one or if its operator strategy has an action in this component
            var status = contingency.hasNoImpact() && actions.isEmpty() ? LoadFlowResult.ComponentResult.Status.NO_CALCULATION : LoadFlowResult.ComponentResult.Status.CONVERGED;
            resultWriter.writeStateStatus(contingencyIndex, operatorStrategyIndex, lfNetwork.getNumCC(),
                    lfNetwork.getSynchronousNetworks().getFirst().getNumSC(), status, "");
        } else {
            // if we have a contingency including the loss of a DC line or a generator or a load
            // save base state for later restoration after each contingency
            DcLoadFlowParameters lfParameters = loadFlowContext.getParameters();
            NetworkState networkState = NetworkState.save(lfNetwork);
            List<ParticipatingElement> newParticipatingElements = participatingElements;
            boolean participatingElementsChanged = false;
            boolean rhsChangedAfterGlskRescaling = false;
            // the state has an impact if its contingency has one or if its operator strategy has an action in this component
            boolean hasImpact = !actions.isEmpty() || contingency == null && operatorStrategy == null;
            if (contingency != null) {
                LfContingency lfContingency = contingency.toLfContingency(lfNetwork).orElse(null);
                if (lfContingency != null) {
                    hasImpact = true;
                    lfContingency.apply(lfParameters.getBalanceType());
                    if (isDistributedSlackOnGenerators(lfParameters) && !contingency.getGeneratorIdsToLose().isEmpty()) {
                        // deep copy of participatingElements, removing the participating LfGeneratorImpl whose targetP has been set to 0
                        Set<LfGenerator> participatingGeneratorsToRemove = lfContingency.getLostGenerators();
                        newParticipatingElements = participatingElements.stream()
                                .filter(participatingElement -> !participatingGeneratorsToRemove.contains(participatingElement.getElement()))
                                .map(participatingElement -> new ParticipatingElement(participatingElement.getElement(), participatingElement.getFactor()))
                                .collect(Collectors.toList());
                        normalizeParticipationFactors(newParticipatingElements);
                        participatingElementsChanged = true;
                    } else if (isDistributedSlackOnLoads(lfParameters) && !contingency.getLoadIdsToLose().isEmpty()) {
                        newParticipatingElements = getParticipatingElements(lfNetwork.getBuses(), lfParameters.getBalanceType(), lfParametersExt);
                        participatingElementsChanged = true;
                    }
                    if (factorGroups.hasMultiVariables()) {
                        Set<LfBus> impactedBuses = lfContingency.getLoadAndGeneratorBuses();
                        rhsChangedAfterGlskRescaling = rescaleGlsk(factorGroups, impactedBuses);
                    }
                }
            }
            // write contingency status
            var status = hasImpact ? LoadFlowResult.ComponentResult.Status.CONVERGED : LoadFlowResult.ComponentResult.Status.NO_CALCULATION;
            resultWriter.writeStateStatus(contingencyIndex, operatorStrategyIndex, lfNetwork.getNumCC(),
                    lfNetwork.getSynchronousNetworks().getFirst().getNumSC(), status, "");

            // we need to recompute the factor states because the rhs or the participating elements have changed
            if (participatingElementsChanged || rhsChangedAfterGlskRescaling || rhsChangedAfterConnectivityBreak) {
                newFactorStates = calculateFactorStates(loadFlowContext, factorGroups, newParticipatingElements);
            }

            DenseMatrix newFlowStates = calculateFlowStates(loadFlowContext, newParticipatingElements, disabledNetwork, actions, reportNode);

            engine.toPostContingencyAndOperatorStrategyStates(newFlowStates);
            engine.toPostContingencyAndOperatorStrategyStates(newFactorStates);
            calculateSensitivityValues(factors, newFactorStates, newFlowStates, contingency, operatorStrategy, resultWriter, disabledNetwork);

            networkState.restore();
        }
    }

    private static boolean isIncidentToBus(LfBranch branch, Set<LfBus> buses) {
        return buses.contains(branch.getBus1()) || buses.contains(branch.getBus2());
    }

    /**
     * HVDC lines in AC emulation whose droop coupling is lost in a state: the line is in contingency, or one of its buses
     * is lost.
     */
    private static Set<LfHvdc> findLostHvdcs(PropagatedContingency contingency, ConnectivityBreakAnalysis.HvdcElements hvdcElements,
                                             Set<LfBus> disabledBuses, Set<LfBus> isolatedBuses) {
        if (hvdcElements.isEmpty()) {
            return Collections.emptySet();
        }
        Set<LfHvdc> lostHvdcs = new LinkedHashSet<>();
        for (ComputedHvdcAcEmulationElement element : hvdcElements.elements()) {
            LfHvdc hvdc = element.getHvdc();
            if (contingency != null && contingency.getHvdcIdsToOpen().contains(hvdc.getId())
                    || disabledBuses.contains(hvdc.getBus1()) || disabledBuses.contains(hvdc.getBus2())
                    || isolatedBuses.contains(hvdc.getBus1()) || isolatedBuses.contains(hvdc.getBus2())) {
                lostHvdcs.add(hvdc);
            }
        }
        return lostHvdcs;
    }

    /**
     * The DC sensitivity analysis has no outer loop: an HVDC line in AC emulation is always modeled with its linear droop
     * law, even when the resulting active power exceeds its limits (where a DC load flow would saturate it).
     */
    private static void warnAboutHvdcAcEmulationLimits(ConnectivityBreakAnalysis.HvdcElements hvdcElements, Set<LfHvdc> lostHvdcs, DenseMatrix flowStates) {
        for (ComputedHvdcAcEmulationElement element : hvdcElements.elements()) {
            LfHvdc hvdc = element.getHvdc();
            if (lostHvdcs.contains(hvdc)) {
                continue;
            }
            LfHvdc.AcEmulationControl control = hvdc.getAcEmulationControl();
            double p1 = element.getEquation().calculateSensi(flowStates, 0) + control.getP0();
            if (p1 > control.getPMaxFromCS1toCS2() || -p1 > control.getPMaxFromCS2toCS1()) {
                LOGGER.warn("HVDC line '{}' in AC emulation exceeds its active power limit in the pre-contingency state ({} MW at converter station 1): " +
                                "saturation is not supported in DC sensitivity analysis, the linear droop model is kept",
                        hvdc.getId(), p1 * PerUnit.SB);
            }
        }
    }

    private static Set<String> findDisabledBranchIds(PropagatedContingency contingency, List<LfAction> actions) {
        Set<String> disableBranchIds = new HashSet<>();
        if (contingency != null) {
            disableBranchIds.addAll(contingency.getBranchIdsToOpen().keySet());
        }
        for (LfAction action : actions) {
            if (action instanceof AbstractLfBranchAction<?> branchAction) {
                if (!branchAction.getDisabledBranches().isEmpty()) {
                    disableBranchIds.addAll(branchAction.getDisabledBranches().stream().map(LfBranch::getId).toList());
                }
            } else if (!(action instanceof AbstractLfTapChangerAction<?>) && !(action instanceof LfGeneratorAction) && !(action instanceof LfLoadAction)) {
                throw new PowsyblException("Unexpected action type: " + action.getClass().getSimpleName());
            }
        }
        for (LfAction action : actions) {
            if (action instanceof AbstractLfBranchAction<?> branchAction) {
                if (!branchAction.getEnabledBranches().isEmpty()) {
                    disableBranchIds.removeAll(branchAction.getEnabledBranches().stream().map(LfBranch::getId).toList());
                }
            }
        }
        return disableBranchIds;
    }

    /**
     * Calculate sensitivity values for a contingency.
     * If the contingnecy is brealing connectivity, tt determines if the right hand side has been changed due to the
     * contingency, e.g. when the slack distribution is impacted by the disabled buses. If so, factorsStates will be
     * overridden in {@link #calculateSensitivityValuesForContingencyAndOperatorStrategy}.
     */
    private void processContingencyAndOperatorStrategy(ConnectivityBreakAnalysis.ConnectivityAnalysisResult connectivityAnalysisResult, DcLoadFlowContext loadFlowContext,
                                                       LoadFlowParameters lfParameters, OpenLoadFlowParameters lfParametersExt,
                                                       SensitivityFactorHolder<DcVariableType, DcEquationType> validFactorHolder,
                                                       SensitivityFactorGroupList<DcVariableType, DcEquationType> factorGroups,
                                                       List<ParticipatingElement> participatingElements,
                                                       Map<String, ComputedContingencyElement> contingencyElementByBranch,
                                                       ConnectivityBreakAnalysis.HvdcElements hvdcElements,
                                                       Map<LfAction, List<ComputedElement>> actionElementByLfAction,
                                                       DenseMatrix flowStates, DenseMatrix factorsStates, DenseMatrix contingenciesStates, DenseMatrix actionsStates,
                                                       SensitivityResultWriter resultWriter,
                                                       ReportNode reportNode,
                                                       List<String> permanentContingencyBranchIds,
                                                       Set<LfBus> permanentlyIsolatedBuses) {
        if (connectivityAnalysisResult.getDisabledBuses().isEmpty()) {
            // there is no connectivity break
            calculateSensitivityValuesForContingencyAndOperatorStrategy(loadFlowContext, lfParametersExt, validFactorHolder, factorGroups,
                    factorsStates, contingenciesStates, actionsStates, flowStates, connectivityAnalysisResult.getPropagatedContingency(),
                    connectivityAnalysisResult.getOperatorStrategy(), contingencyElementByBranch, hvdcElements, actionElementByLfAction, Collections.emptySet(),
                    participatingElements, Collections.emptySet(), resultWriter, reportNode, Collections.emptySet(), false, permanentContingencyBranchIds, permanentlyIsolatedBuses);
        } else {
            // there is a connectivity break
            PropagatedContingency contingency = connectivityAnalysisResult.getPropagatedContingency();
            Set<LfBus> disabledBuses = connectivityAnalysisResult.getDisabledBuses();
            Set<LfBranch> partialDisabledBranches = connectivityAnalysisResult.getPartialDisabledBranches();

            // as we are processing a contingency with connectivity break, we have to reset active power flow of a hvdc line
            // if one bus of the line is lost.
            for (LfHvdc hvdc : loadFlowContext.getNetwork().getHvdcs()) {
                if (Networks.isIsolatedBusForHvdc(hvdc.getBus1(), disabledBuses) ^ Networks.isIsolatedBusForHvdc(hvdc.getBus2(), disabledBuses)) {
                    contingency.getGeneratorIdsToLose().add(hvdc.getConverterStation1().getId());
                    contingency.getGeneratorIdsToLose().add(hvdc.getConverterStation2().getId());
                }
            }

            List<ParticipatingElement> participatingElementsForThisConnectivity = participatingElements;
            boolean rhsChanged = false; // true if the disabled buses change the slack distribution, or the GLSK
            if (lfParameters.isDistributedSlack()) {
                rhsChanged = participatingElements.stream().anyMatch(element -> disabledBuses.contains(element.getLfBus()));
            }
            if (factorGroups.hasMultiVariables()) {
                // some elements of the GLSK may not be in the connected component anymore, we recompute the injections
                rhsChanged |= rescaleGlsk(factorGroups, disabledBuses);
            }

            // we need to recompute the participating elements because the connectivity changed
            if (rhsChanged) {
                participatingElementsForThisConnectivity = lfParameters.isDistributedSlack()
                        ? getParticipatingElements(connectivityAnalysisResult.getSlackConnectedComponent(), lfParameters.getBalanceType(), lfParametersExt)
                        : Collections.emptyList();
                // Note: if a distributed slack is used, it will also be used to recompute the loadflow
            }

            calculateSensitivityValuesForContingencyAndOperatorStrategy(loadFlowContext, lfParametersExt,
                    validFactorHolder, factorGroups, factorsStates, contingenciesStates, actionsStates, flowStates,
                    contingency, connectivityAnalysisResult.getOperatorStrategy(), contingencyElementByBranch, hvdcElements, actionElementByLfAction, disabledBuses,
                    participatingElementsForThisConnectivity, connectivityAnalysisResult.getElementsToReconnect(), resultWriter,
                    reportNode, partialDisabledBranches, rhsChanged, permanentContingencyBranchIds, permanentlyIsolatedBuses);
        }
    }

    private static void checkFactorsSupportedInDc(List<LfSensitivityFactor<DcVariableType, DcEquationType>> lfFactors) {
        lfFactors.stream()
                .filter(lfFactor -> lfFactor.getFunctionType() != SensitivityFunctionType.BRANCH_ACTIVE_POWER_1
                        && lfFactor.getFunctionType() != SensitivityFunctionType.BRANCH_ACTIVE_POWER_2
                        && lfFactor.getFunctionType() != SensitivityFunctionType.BRANCH_ACTIVE_POWER_3
                        || lfFactor.getVariableType() != SensitivityVariableType.INJECTION_ACTIVE_POWER
                        && lfFactor.getVariableType() != SensitivityVariableType.TRANSFORMER_PHASE
                        && lfFactor.getVariableType() != SensitivityVariableType.TRANSFORMER_PHASE_1
                        && lfFactor.getVariableType() != SensitivityVariableType.TRANSFORMER_PHASE_2
                        && lfFactor.getVariableType() != SensitivityVariableType.TRANSFORMER_PHASE_3
                        && lfFactor.getVariableType() != SensitivityVariableType.HVDC_LINE_ACTIVE_POWER)
                .findFirst()
                .ifPresent(ignored -> {
                    throw new PowsyblException("Only variables of type TRANSFORMER_PHASE, TRANSFORMER_PHASE_1, TRANSFORMER_PHASE_2, " +
                            "TRANSFORMER_PHASE_3, INJECTION_ACTIVE_POWER and HVDC_LINE_ACTIVE_POWER, and functions of type BRANCH_ACTIVE_POWER_1, " +
                            "BRANCH_ACTIVE_POWER_2 and BRANCH_ACTIVE_POWER_3 are yet supported in DC");
                });
    }

    private void warnOverridenParameter(String parameterName, String wantedValue, String usedValue) {
        LOGGER.warn("Load flow parameter {}={} is not handled in DC sensitivity analysis, using parameter value {} instead", parameterName, wantedValue, usedValue);
    }

    private LfNetworkParameters overrideUnsupportedParameters(LoadFlowParameters lfParameters, OpenLoadFlowParameters lfParametersExt) {
        if (lfParametersExt.getLowImpedanceBranchMode() != OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_MIN_IMPEDANCE_LINE) {
            warnOverridenParameter("lowImpedanceBranchMode", lfParametersExt.getLowImpedanceBranchMode().name(), OpenLoadFlowParameters.LowImpedanceBranchMode.REPLACE_BY_MIN_IMPEDANCE_LINE.name());
        }
        if (lfParameters.isPhaseShifterRegulationOn()) {
            warnOverridenParameter("phaseShifterRegulationOn", "true", "false");
        }
        if (lfParametersExt.isNetworkCacheEnabled()) {
            warnOverridenParameter("networkCacheEnabled", "true", "false");
        }
        if (lfParametersExt.getReferenceBusSelectionMode() != ReferenceBusSelector.DEFAULT_MODE) {
            warnOverridenParameter("referenceBusSelectionMode", lfParametersExt.getReferenceBusSelectionMode().name(), ReferenceBusSelector.DEFAULT_MODE.name());
        }
        return new LfNetworkParameters()
                .setLoadFlowModel(LoadFlowModel.DC)
                .setGeneratorVoltageRemoteControl(false)        // not used in DC (no warning log needed)
                .setTransformerVoltageControl(false)            // not used in DC (no warning log needed)
                .setVoltagePerReactivePowerControl(false)       // not used in DC (no warning log needed)
                .setGeneratorReactivePowerRemoteControl(false)  // not used in DC (no warning log needed)
                .setTransformerReactivePowerControl(false)      // not used in DC (no warning log needed)
                .setShuntVoltageControl(false)                  // not used in DC (no warning log needed)
                .setReactiveLimits(false)                       // not used in DC (no warning log needed)
                .setMinImpedance(true)
                .setPhaseControl(false)
                .setHvdcAcEmulation(lfParameters.isHvdcAcEmulation()) // linear droop model only, saturation is not handled
                .setCacheEnabled(false) // force not caching as not supported in sensi analysis
                .setReferenceBusSelector(ReferenceBusSelector.DEFAULT_SELECTOR); // not supported yet
    }

    @Override
    public void analyse(Network network, String workingVariantId, List<Contingency> contingencies, List<OperatorStrategy> configuredOperatorStrategies,
                        List<Action> configuredActions, PropagatedContingencyCreationParameters creationParameters,
                        List<SensitivityVariableSet> variableSets, SensitivityFactorReader factorReader,
                        SensitivityResultWriter resultWriter, ReportNode sensiReportNode,
                        OpenSensitivityAnalysisParameters sensitivityAnalysisParametersExt,
                        Executor executor) {
        Objects.requireNonNull(network);
        Objects.requireNonNull(contingencies);
        Objects.requireNonNull(variableSets);
        Objects.requireNonNull(factorReader);
        Objects.requireNonNull(resultWriter);

        network.getVariantManager().setWorkingVariant(workingVariantId);

        checkVariableSet(variableSets);
        checkContingencies(contingencies);

        LoadFlowParameters lfParameters = parameters.getLoadFlowParameters();
        OpenLoadFlowParameters lfParametersExt = OpenLoadFlowParameters.get(lfParameters);

        checkLoadFlowParameters(lfParameters);

        // create the network (we only manage main connected component)
        SlackBusSelector slackBusSelector = SlackBusSelector.fromMode(lfParametersExt.getSlackBusSelectionMode(),
                                                                      lfParametersExt.getSlackBusesIds(),
                                                                      lfParametersExt.getPlausibleActivePowerLimit(),
                                                                      lfParametersExt.getMostMeshedSlackBusSelectorMaxNominalVoltagePercentile(),
                                                                      lfParametersExt.getSlackBusCountryFilter());
        if (lfParameters.isReadSlackBus()) {
            slackBusSelector = new NetworkSlackBusSelector(network, lfParametersExt.getSlackBusCountryFilter(), slackBusSelector);
        }

        LfTopoConfig topoConfig = new LfTopoConfig();
        List<PropagatedContingency> propagatedContingencies = PropagatedContingency.createList(network, contingencies, topoConfig, creationParameters);

        List<OperatorStrategy> operatorStrategies;
        List<Action> actions;
        if (parameters.getOperatorStrategiesCalculationMode() == SensitivityOperatorStrategiesCalculationMode.NONE) {
            operatorStrategies = Collections.emptyList();
            actions = Collections.emptyList();
        } else {
            operatorStrategies = configuredOperatorStrategies;
            actions = configuredActions;
        }

        // update topo config with supported actions
        Actions.addAllSwitchesToOperate(topoConfig, network, actions);
        Actions.addAllBranchesToClose(topoConfig, network, actions);
        Actions.addAllPtcToOperate(topoConfig, actions);

        boolean breakers = topoConfig.isBreaker();

        LfNetworkParameters lfNetworkParameters = overrideUnsupportedParameters(lfParameters, lfParametersExt);
        lfNetworkParameters.setSlackBusSelector(slackBusSelector)
                .setConnectivityFactory(connectivityFactory)
                .setLowImpedanceThreshold(lfParametersExt.getLowImpedanceThreshold())
                .setTwtSplitShuntAdmittance(lfParameters.isTwtSplitShuntAdmittance())
                .setBreakers(breakers)
                .setComponentMode(lfParameters.getComponentMode())
                .setPlausibleActivePowerLimit(lfParametersExt.getPlausibleActivePowerLimit())
                .setCountriesToBalance(lfParameters.getCountriesToBalance())
                .setDistributedOnConformLoad(lfParameters.getBalanceType() == LoadFlowParameters.BalanceType.PROPORTIONAL_TO_CONFORM_LOAD)
                .setComponentMode(lfParameters.getComponentMode())
                .setAllowNonLinearShuntZeroSection(lfParametersExt.isAllowNonLinearShuntZeroSection());

        var dcLoadFlowParameters = createDcLoadFlowParameters(lfNetworkParameters, matrixFactory, lfParameters, lfParametersExt);

        Stopwatch stopwatch = Stopwatch.createStarted();

        Map<String, Action> actionsById = Actions.indexById(actions);
        Map<String, List<Indexed<OperatorStrategy>>> operatorStrategiesByContingencyId =
                OperatorStrategies.indexByContingencyId(propagatedContingencies, operatorStrategies, actionsById, true);
        Set<Action> neededActions = OperatorStrategies.getNeededActions(operatorStrategiesByContingencyId, actionsById);
        Map<String, SensitivityVariableSet> variableSetsById = variableSets.stream().collect(Collectors.toMap(SensitivityVariableSet::getId, Function.identity()));

        if (lfParametersExt.isNetworkCacheEnabled()) {
            var entry = NetworkCache.DC_SENSI_INSTANCE.get(network, new NetworkCache.DcSensiInput(lfParameters, topoConfig.toKeys()));
            if (entry.getValues() == null) {
                // create networks including all necessary switches
                try (LfNetworkList lfNetworkList = Networks.loadWithReconnectableElements(network, topoConfig, lfNetworkParameters,
                        new LfNetworkList.PoolVariantAcquirer(network, lfParametersExt.getNetworkVariantPoolSize()), LfNetworkList.WorkingVariantReverter::new,
                        sensiReportNode, true)) {
                    if (lfNetworkList.getList().isEmpty()) {
                        throw new PowsyblException("Empty network");
                    }
                    // branches that reconnect small components are kept enabled and modeled as permanent contingencies
                    // in Woodbury, exactly as in the non cached path
                    List<String> permanentContingencyBranchIds = lfNetworkList.getPermanentContingencyBranchIds();
                    var values = lfNetworkList.getList()
                            .stream()
                            .map(n -> new NetworkCache.DcSensiValue(new DcLoadFlowContext(n, dcLoadFlowParameters), permanentContingencyBranchIds))
                            .toList();
                    entry.setValues(values);
                    LfNetworkList.VariantCleaner variantCleaner = lfNetworkList.getVariantCleaner();
                    if (variantCleaner != null) {
                        entry.setVariantCleaner(new LfNetworkList.PoolVariantReleaser(network, entry.getWorkingVariantId(), variantCleaner.getTmpVariantId()));
                    }
                }
            }
            Map<LfNetwork, NetworkCache.DcSensiValue> valueByNetwork = new LinkedHashMap<>();
            entry.getValues().forEach(value -> valueByNetwork.put(value.getNetwork(), value));
            List<LfNetwork> lfNetworksToSimulate = getNetworksToSimulate(new ArrayList<>(valueByNetwork.keySet()), lfNetworkParameters.getComponentMode());
            var validFactorHolderByNetwork = readFactorsAndWriteInvalidOnes(network, lfNetworksToSimulate, variableSetsById, factorReader, breakers,
                    propagatedContingencies, operatorStrategiesByContingencyId, resultWriter, contingencies.size(), operatorStrategies.size(), actions.size());
            for (var e : validFactorHolderByNetwork.entrySet()) {
                NetworkCache.DcSensiValue value = valueByNetwork.get(e.getKey());
                analyseNetwork(network, e.getKey(), value.getContext(), e.getValue(), propagatedContingencies,
                        operatorStrategiesByContingencyId, neededActions, resultWriter, sensiReportNode, lfParameters, lfParametersExt,
                        value.getPermanentContingencyBranchIds(), stopwatch);
            }
        } else {
            // create networks including all necessary switches
            // branches that reconnect small components are kept enabled and modeled as permanent contingencies in Woodbury
            try (LfNetworkList lfNetworks = Networks.loadWithReconnectableElements(network, topoConfig, lfNetworkParameters, sensiReportNode, true)) {
                List<String> permanentContingencyBranchIds = lfNetworks.getPermanentContingencyBranchIds();
                // Multi-component support: run the analysis on every component selected by the configured ComponentMode.
                // Factors are first read on every component so that the ones that are not relevant to any component are written once.
                var validFactorHolderByNetwork = readFactorsAndWriteInvalidOnes(network, getNetworksToSimulate(lfNetworks, lfNetworkParameters.getComponentMode()),
                        variableSetsById, factorReader, breakers, propagatedContingencies, operatorStrategiesByContingencyId, resultWriter,
                        contingencies.size(), operatorStrategies.size(), actions.size());
                for (var e : validFactorHolderByNetwork.entrySet()) {
                    try (DcLoadFlowContext loadFlowContext = new DcLoadFlowContext(e.getKey(), dcLoadFlowParameters, false)) {
                        analyseNetwork(network, e.getKey(), loadFlowContext, e.getValue(), propagatedContingencies,
                                operatorStrategiesByContingencyId, neededActions, resultWriter, sensiReportNode, lfParameters, lfParametersExt,
                                permanentContingencyBranchIds, stopwatch);
                    }
                }
            }
        }

        stopwatch.stop();
        LOGGER.info("DC sensitivity analysis done in {} ms", stopwatch.elapsed(TimeUnit.MILLISECONDS));
    }

    private Map<LfNetwork, SensitivityFactorHolder<DcVariableType, DcEquationType>> readFactorsAndWriteInvalidOnes(
            Network network, List<LfNetwork> lfNetworks, Map<String, SensitivityVariableSet> variableSetsById,
            SensitivityFactorReader factorReader, boolean breakers, List<PropagatedContingency> propagatedContingencies,
            Map<String, List<Indexed<OperatorStrategy>>> operatorStrategiesByContingencyId, SensitivityResultWriter resultWriter,
            int contingencyCount, int operatorStrategyCount, int actionCount) {
        Map<LfNetwork, SensitivityFactorHolder<DcVariableType, DcEquationType>> allFactorHolderByNetwork = new LinkedHashMap<>();
        for (LfNetwork lfNetwork : lfNetworks) {
            SensitivityFactorHolder<DcVariableType, DcEquationType> allFactorHolder = readAndCheckFactors(network, variableSetsById, factorReader, lfNetwork, breakers);
            checkFactorsSupportedInDc(allFactorHolder.getAllFactors());
            allFactorHolderByNetwork.put(lfNetwork, allFactorHolder);
        }
        int allLfFactorsCount = allFactorHolderByNetwork.values().stream().findFirst().map(h -> h.getAllFactors().size()).orElse(0);
        LOGGER.info("Running DC sensitivity analysis with {} factors, {} contingencies, {} operator strategies and {} actions",
                allLfFactorsCount, contingencyCount, operatorStrategyCount, actionCount);

        // next we only work with valid factors
        var validFactorHolderByNetwork = writeInvalidFactors(allFactorHolderByNetwork, resultWriter, propagatedContingencies, operatorStrategiesByContingencyId, parameters);
        for (var e : validFactorHolderByNetwork.entrySet()) {
            LOGGER.info("{}/{} factors are valid for component (numCC={}, numSC={})", e.getValue().getAllFactors().size(), allLfFactorsCount,
                    e.getKey().getNumCC(), e.getKey().getSynchronousNetworks().getFirst().getNumSC());
        }
        return validFactorHolderByNetwork;
    }

    /**
     * Among the {@code permanentlyIsolatedBuses} (isolated when all permanent contingency branches are open), the ones
     * that remain isolated in a state where some permanent branches are reconnected by actions. Re-energization is
     * evaluated through the graph connectivity so that buses reconnected indirectly (e.g. through a closed line) are
     * detected, not only the buses directly incident to the reconnected branches.
     */
    private static Set<LfBus> computeStillIsolatedBuses(LfNetwork lfNetwork, Set<LfBus> permanentlyIsolatedBuses,
                                                        List<String> permanentContingencyBranchIds, Set<String> actionEnabledBranchIds) {
        if (permanentlyIsolatedBuses.isEmpty()) {
            return Collections.emptySet();
        }
        // no permanent branch reconnected by an action: all permanently isolated buses stay isolated
        if (permanentContingencyBranchIds.stream().noneMatch(actionEnabledBranchIds::contains)) {
            return permanentlyIsolatedBuses;
        }
        var connectivity = lfNetwork.getConnectivity();
        connectivity.startTemporaryChanges();
        try {
            // keep the permanent branches reconnected by actions closed, remove only the ones that stay open
            permanentContingencyBranchIds.stream()
                    .filter(id -> !actionEnabledBranchIds.contains(id))
                    .map(lfNetwork::getBranchById)
                    .filter(Objects::nonNull)
                    .forEach(connectivity::removeEdge);
            return new HashSet<>(connectivity.getVerticesRemovedFromMainComponent());
        } finally {
            connectivity.undoTemporaryChanges();
        }
    }

    private static Set<LfBus> computePermanentlyIsolatedBuses(LfNetwork lfNetwork, List<String> permanentContingencyBranchIds) {
        if (permanentContingencyBranchIds.isEmpty()) {
            return Collections.emptySet();
        }
        var connectivity = lfNetwork.getConnectivity();
        connectivity.startTemporaryChanges();
        try {
            permanentContingencyBranchIds.stream()
                    .map(lfNetwork::getBranchById)
                    .filter(Objects::nonNull)
                    .forEach(connectivity::removeEdge);
            return new HashSet<>(connectivity.getVerticesRemovedFromMainComponent());
        } finally {
            connectivity.undoTemporaryChanges();
        }
    }

    private void analyseNetwork(Network network, LfNetwork lfNetwork, DcLoadFlowContext loadFlowContext,
            SensitivityFactorHolder<DcVariableType, DcEquationType> validFactorHolder, List<PropagatedContingency> propagatedContingencies,
            Map<String, List<Indexed<OperatorStrategy>>> operatorStrategiesByContingencyId, Set<Action> neededActions,
            SensitivityResultWriter resultWriter, ReportNode sensiReportNode, LoadFlowParameters lfParameters,
            OpenLoadFlowParameters lfParametersExt, List<String> permanentContingencyBranchIds, Stopwatch stopwatch) {
        List<PropagatedContingency> cleanedContingencies = cleanContingencies(lfNetwork, propagatedContingencies);

        Map<String, LfAction> lfActionById = LfActionUtils.createLfActions(lfNetwork, neededActions, network); // only convert needed actions

        var validLfFactors = validFactorHolder.getAllFactors();

        // create jacobian matrix either using calculated voltages from pre-contingency network or nominal voltages
        VoltageInitializer voltageInitializer = lfParameters.getVoltageInitMode() == LoadFlowParameters.VoltageInitMode.PREVIOUS_VALUES
                ? new PreviousValueVoltageInitializer()
                : new UniformValueVoltageInitializer();

        DcLoadFlowEngine.initStateVector(lfNetwork, loadFlowContext.getEquationSystem(), voltageInitializer);

        // index factors by variable group to compute the minimal number of states
        SensitivityFactorGroupList<DcVariableType, DcEquationType> factorGroups = createFactorGroups(validLfFactors.stream()
            .filter(factor -> factor.getStatus() == LfSensitivityFactor.Status.VALID)
            .collect(Collectors.toList()));

        // compute buses that are permanently isolated due to disconnected reconnectable branches
        Set<LfBus> permanentlyIsolatedBuses = computePermanentlyIsolatedBuses(lfNetwork, permanentContingencyBranchIds);

        // compute the participation for each injection factor (+1 on the injection and then -participation factor on all
        // buses that contain elements participating to slack distribution)
        // exclude permanently isolated buses from slack participation
        Collection<LfBus> busesForParticipation = permanentlyIsolatedBuses.isEmpty()
                ? lfNetwork.getBuses()
                : lfNetwork.getBuses().stream().filter(b -> !permanentlyIsolatedBuses.contains(b)).toList();
        List<ParticipatingElement> participatingElements = lfParameters.isDistributedSlack()
                ? getParticipatingElements(busesForParticipation, lfParameters.getBalanceType(), lfParametersExt)
                : Collections.emptyList();

        // HVDC lines in AC emulation: their droop law couples their buses like a virtual branch, and their coupling is
        // removed with the Woodbury formula when they are lost. Compute their +1 -1 states.
        ConnectivityBreakAnalysis.HvdcElements hvdcElements = ConnectivityBreakAnalysis.HvdcElements.create(loadFlowContext);
        Set<LfHvdc> permanentlyLostHvdcs = findLostHvdcs(null, hvdcElements, permanentlyIsolatedBuses, Collections.emptySet());

        // run DC loadflow on pre-contingency network (with permanently isolated buses' injections zeroed)
        DisabledNetwork permanentDisabledNetwork = permanentlyIsolatedBuses.isEmpty()
                ? new DisabledNetwork()
                : new DisabledNetwork(permanentlyIsolatedBuses, Collections.emptySet(), permanentlyLostHvdcs);
        DenseMatrix baseFlowStates = calculateFlowStates(loadFlowContext, participatingElements, permanentDisabledNetwork, Collections.emptyList(), sensiReportNode);
        // create workingFlowStates matrix that will be a working copy of baseFlowStates
        DenseMatrix workingFlowStates = new DenseMatrix(baseFlowStates.getRowCount(), baseFlowStates.getColumnCount());

        // compute the pre-contingency factor states
        DenseMatrix baseFactorStates = calculateFactorStates(loadFlowContext, factorGroups, participatingElements);
        // create workingFactorStates matrix that will be a working copy of baseFactorStates
        DenseMatrix workingFactorStates = new DenseMatrix(baseFactorStates.getRowCount(), baseFactorStates.getColumnCount());

        // filter contingencies without factors
        List<PropagatedContingency> contingenciesWithFactors = new ArrayList<>();
        cleanedContingencies.forEach(contingency -> {
            List<LfSensitivityFactor<DcVariableType, DcEquationType>> lfFactors = validFactorHolder.getFactorsForContingencies(
                    List.of(contingency.getContingency().getId()));
            if (!lfFactors.isEmpty()) {
                contingenciesWithFactors.add(contingency);
            } else {
                resultWriter.writeStateStatus(contingency.getIndex(), -1, lfNetwork.getNumCC(), lfNetwork.getSynchronousNetworks().getFirst().getNumSC(),
                        LoadFlowResult.ComponentResult.Status.CONVERGED, "");
            }
        });

        // compute states with +1 -1 to model the contingencies and run connectivity analysis
        // permanent contingency branches are included so their Woodbury vectors are pre-computed
        ConnectivityBreakAnalysis.ConnectivityBreakAnalysisResults connectivityBreakAnalysisResults =
                ConnectivityBreakAnalysis.run(loadFlowContext, contingenciesWithFactors, permanentContingencyBranchIds, hvdcElements);

        // the map is indexed by lf actions as different kind of actions can be given on the same branch
        Map<LfAction, List<ComputedElement>> actionElementsIndexByLfAction = ComputedElement.createActionElementsIndexByLfAction(lfActionById, loadFlowContext.getEquationSystem(),
                loadFlowContext.getParameters().getEquationSystemCreationParameters());

        // compute states with +1 -1 to model the actions in Woodbury engine
        // note that the number of columns in the matrix depends on the number of distinct branches affected by the action elements
        DenseMatrix actionsStates = ComputedElement.calculateElementsStates(loadFlowContext, actionElementsIndexByLfAction.values().stream().flatMap(Collection::stream).toList());

        // Report the pre-contingency component status
        resultWriter.writeStateStatus(-1, -1, lfNetwork.getNumCC(), lfNetwork.getSynchronousNetworks().getFirst().getNumSC(),
                LoadFlowResult.ComponentResult.Status.CONVERGED, "DC linear update");

        if (parameters.getOperatorStrategiesCalculationMode() != SensitivityOperatorStrategiesCalculationMode.ONLY_OPERATOR_STRATEGIES) {
            // calculate sensitivity values for pre-contingency network
            // if there are permanent contingency branches (or HVDC lines in AC emulation lost with a permanently isolated
            // bus), apply their Woodbury correction first
            List<ComputedContingencyElement> permanentElements = permanentContingencyBranchIds.stream()
                    .map(connectivityBreakAnalysisResults.contingencyElementByBranch()::get)
                    .filter(Objects::nonNull)
                    // exclude permanent branches isolating a bus (radial bridge to a region disabled in the base flow
                    // states): they would give a singular Woodbury interaction matrix and their opening is already
                    // reflected by the disabled bus. Same treatment as the post-contingency states computation.
                    .filter(element -> !isIncidentToBus(element.getLfBranch(), permanentlyIsolatedBuses))
                    .toList();
            List<ComputedHvdcAcEmulationElement> permanentlyLostHvdcElements = permanentlyLostHvdcs.stream()
                    .map(hvdc -> hvdcElements.elementById().get(hvdc.getId()))
                    .toList();
            DenseMatrix permanentFlowStates = baseFlowStates;
            DenseMatrix permanentFactorStates = baseFactorStates;
            if (!permanentElements.isEmpty() || !permanentlyLostHvdcElements.isEmpty()) {
                permanentFlowStates = new DenseMatrix(baseFlowStates.getRowCount(), baseFlowStates.getColumnCount());
                permanentFlowStates.copyValuesFrom(baseFlowStates);
                permanentFactorStates = new DenseMatrix(baseFactorStates.getRowCount(), baseFactorStates.getColumnCount());
                permanentFactorStates.copyValuesFrom(baseFactorStates);
                List<ComputedElement> allPermanentElements = Stream.concat(permanentElements.stream(), permanentlyLostHvdcElements.stream()).toList();
                WoodburyEngine permanentEngine = new WoodburyEngine(loadFlowContext.getParameters().getEquationSystemCreationParameters(),
                        allPermanentElements, connectivityBreakAnalysisResults.contingenciesStates(), hvdcElements.states(),
                        Collections.emptyList(), DenseMatrix.EMPTY);
                permanentEngine.toPostContingencyStates(permanentFlowStates);
                permanentEngine.toPostContingencyStates(permanentFactorStates);
            }
            warnAboutHvdcAcEmulationLimits(hvdcElements, permanentlyLostHvdcs, permanentFlowStates);
            Set<LfBranch> permanentDisabledBranches = permanentContingencyBranchIds.stream()
                    .map(lfNetwork::getBranchById).filter(Objects::nonNull).collect(Collectors.toSet());
            DisabledNetwork baseDisabledNetwork = new DisabledNetwork(permanentlyIsolatedBuses, permanentDisabledBranches, permanentlyLostHvdcs);
            calculateSensitivityValues(validFactorHolder.getFactorsForBaseNetwork(), permanentFactorStates, permanentFlowStates, null, null, resultWriter, baseDisabledNetwork);
        }

        if (parameters.getOperatorStrategiesCalculationMode() != SensitivityOperatorStrategiesCalculationMode.ONLY_OPERATOR_STRATEGIES) {
            LOGGER.info("Processing contingencies with no connectivity break");

            // process contingencies with no connectivity break
            operatorStrategiesSensitivityCalculation(connectivityBreakAnalysisResults.nonBreakingConnectivityAnalysisResults(), workingFlowStates,
                workingFactorStates, baseFlowStates, baseFactorStates, loadFlowContext, lfParameters, lfParametersExt,
                validFactorHolder, factorGroups, participatingElements, connectivityBreakAnalysisResults,
                actionElementsIndexByLfAction, actionsStates, resultWriter, sensiReportNode,
                permanentContingencyBranchIds, permanentlyIsolatedBuses, stopwatch);

            LOGGER.info("Processing contingencies with connectivity break");

            // process contingencies with connectivity break
            operatorStrategiesSensitivityCalculation(connectivityBreakAnalysisResults.connectivityBreakingAnalysisResults(), workingFlowStates,
                workingFactorStates, baseFlowStates, baseFactorStates, loadFlowContext, lfParameters, lfParametersExt,
                validFactorHolder, factorGroups, participatingElements, connectivityBreakAnalysisResults,
                actionElementsIndexByLfAction, actionsStates, resultWriter, sensiReportNode,
                permanentContingencyBranchIds, permanentlyIsolatedBuses, stopwatch);
        }

        // process operator strategies
        if (parameters.getOperatorStrategiesCalculationMode() != SensitivityOperatorStrategiesCalculationMode.NONE) {
            // pre-contingency operator strategies (preventive actions)
            List<Indexed<OperatorStrategy>> preContingencyOperatorStrategies = operatorStrategiesByContingencyId.getOrDefault(null, Collections.emptyList());
            if (!preContingencyOperatorStrategies.isEmpty()) {
                LOGGER.info("Running preventive operator strategies...");

                for (Indexed<OperatorStrategy> operatorStrategyForBaseCase : preContingencyOperatorStrategies) {
                    if (Thread.currentThread().isInterrupted()) {
                        stopwatch.stop();
                        throw new PowsyblException("Computation was interrupted");
                    }
                    workingFlowStates.copyValuesFrom(baseFlowStates);
                    workingFactorStates.copyValuesFrom(baseFactorStates);

                    List<String> operatorStrategyActionIds = operatorStrategyForBaseCase.value().getConditionalActions().stream()
                            .flatMap(conditionalActions -> conditionalActions.getActionIds().stream()).toList();
                    List<LfAction> operatorStrategyLfActions = operatorStrategyActionIds.stream().map(lfActionById::get).toList();
                    LfOperatorStrategy lfOperatorStrategy = new LfOperatorStrategy(operatorStrategyForBaseCase, operatorStrategyLfActions);
                    var postActionsConnectivityAnalysisResult = ConnectivityBreakAnalysis.processPostContingencyAndPostOperatorStrategyConnectivityAnalysisResult(loadFlowContext,
                            ConnectivityBreakAnalysis.ConnectivityAnalysisResult.createNonBreakingConnectivityAnalysisResult(null, lfOperatorStrategy, lfNetwork),
                            connectivityBreakAnalysisResults.contingencyElementByBranch(),
                            connectivityBreakAnalysisResults.contingenciesStates(),
                            connectivityBreakAnalysisResults.hvdcElements(),
                            lfOperatorStrategy,
                            actionElementsIndexByLfAction,
                            actionsStates);

                    processContingencyAndOperatorStrategy(postActionsConnectivityAnalysisResult, loadFlowContext, lfParameters, lfParametersExt,
                            validFactorHolder, factorGroups, participatingElements, connectivityBreakAnalysisResults.contingencyElementByBranch(),
                            connectivityBreakAnalysisResults.hvdcElements(), actionElementsIndexByLfAction,
                            workingFlowStates, workingFactorStates, connectivityBreakAnalysisResults.contingenciesStates(), actionsStates, resultWriter, sensiReportNode,
                            permanentContingencyBranchIds, permanentlyIsolatedBuses);
                }
            }

            LOGGER.info("Running operator strategies connectivity analysis...");
            Stopwatch operatorStrategyStopwatch = Stopwatch.createStarted();
            List<ConnectivityBreakAnalysis.ConnectivityAnalysisResult> postActionsConnectivityAnalysisResults = runOperatorStrategiesConnectivityAnalysis(
                connectivityBreakAnalysisResults, loadFlowContext, operatorStrategiesByContingencyId, lfActionById,
                actionElementsIndexByLfAction, actionsStates, stopwatch);
            operatorStrategyStopwatch.stop();
            LOGGER.info("Operator strategies connectivity analysis done in {} ms", operatorStrategyStopwatch.elapsed(TimeUnit.MILLISECONDS));

            LOGGER.info("Running operator strategies sensitivity calculation...");
            operatorStrategyStopwatch.reset().start();
            operatorStrategiesSensitivityCalculation(postActionsConnectivityAnalysisResults, workingFlowStates,
                workingFactorStates, baseFlowStates, baseFactorStates, loadFlowContext, lfParameters, lfParametersExt,
                validFactorHolder, factorGroups, participatingElements, connectivityBreakAnalysisResults,
                actionElementsIndexByLfAction, actionsStates, resultWriter, sensiReportNode,
                permanentContingencyBranchIds, permanentlyIsolatedBuses, stopwatch);
            LOGGER.info("Operator strategies sensitivity calculation done in {} ms", operatorStrategyStopwatch.elapsed(TimeUnit.MILLISECONDS));
        }
    }

    private List<ConnectivityBreakAnalysis.ConnectivityAnalysisResult> runOperatorStrategiesConnectivityAnalysis(
        ConnectivityBreakAnalysis.ConnectivityBreakAnalysisResults connectivityBreakAnalysisResults, DcLoadFlowContext loadFlowContext,
        Map<String, List<Indexed<OperatorStrategy>>> operatorStrategiesByContingencyId, Map<String, LfAction> lfActionById,
        Map<LfAction, List<ComputedElement>> actionElementsIndexByLfAction, DenseMatrix actionsStates, Stopwatch stopwatch) {
        List<ConnectivityBreakAnalysis.ConnectivityAnalysisResult> postActionsConnectivityAnalysisResults = new ArrayList<>();
        for (ConnectivityBreakAnalysis.ConnectivityAnalysisResult connectivityAnalysisResult : Stream.concat(
            connectivityBreakAnalysisResults.nonBreakingConnectivityAnalysisResults().stream(),
            connectivityBreakAnalysisResults.connectivityBreakingAnalysisResults().stream()).toList()) {
            List<Indexed<OperatorStrategy>> operatorStrategiesForThisContingency = operatorStrategiesByContingencyId.getOrDefault(
                connectivityAnalysisResult.getPropagatedContingency().getContingency().getId(),
                Collections.emptyList());
            for (Indexed<OperatorStrategy> operatorStrategy : operatorStrategiesForThisContingency) {
                if (Thread.currentThread().isInterrupted()) {
                    stopwatch.stop();
                    throw new PowsyblException("Computation was interrupted");
                }

                List<String> operatorStrategyActionIds = operatorStrategy.value().getConditionalActions().stream().flatMap(conditionalActions -> conditionalActions.getActionIds().stream()).toList();
                List<LfAction> operatorStrategyLfActions = operatorStrategyActionIds.stream().map(lfActionById::get).toList();
                LfOperatorStrategy lfOperatorStrategy = new LfOperatorStrategy(operatorStrategy, operatorStrategyLfActions);
                var postActionsConnectivityAnalysisResult = ConnectivityBreakAnalysis.processPostContingencyAndPostOperatorStrategyConnectivityAnalysisResult(loadFlowContext,
                    connectivityAnalysisResult,
                    connectivityBreakAnalysisResults.contingencyElementByBranch(),
                    connectivityBreakAnalysisResults.contingenciesStates(),
                    connectivityBreakAnalysisResults.hvdcElements(),
                    lfOperatorStrategy,
                    actionElementsIndexByLfAction,
                    actionsStates);
                postActionsConnectivityAnalysisResults.add(postActionsConnectivityAnalysisResult);
            }
        }
        return postActionsConnectivityAnalysisResults;
    }

    private void operatorStrategiesSensitivityCalculation(List<ConnectivityBreakAnalysis.ConnectivityAnalysisResult> connectivityAnalysisResultList,
                                                          DenseMatrix workingFlowStates, DenseMatrix workingFactorStates,
                                                          DenseMatrix baseFlowStates, DenseMatrix baseFactorStates,
                                                          DcLoadFlowContext loadFlowContext, LoadFlowParameters lfParameters, OpenLoadFlowParameters lfParametersExt,
                                                          SensitivityFactorHolder<DcVariableType, DcEquationType> validFactorHolder,
                                                          SensitivityFactorGroupList<DcVariableType, DcEquationType> factorGroups,
                                                          List<ParticipatingElement> participatingElements,
                                                          ConnectivityBreakAnalysis.ConnectivityBreakAnalysisResults connectivityBreakAnalysisResults,
                                                          Map<LfAction, List<ComputedElement>> actionElementsIndexByLfAction,
                                                          DenseMatrix actionsStates, SensitivityResultWriter resultWriter, ReportNode sensiReportNode,
                                                          List<String> permanentContingencyBranchIds, Set<LfBus> permanentlyIsolatedBuses,
                                                          Stopwatch stopwatch) {
        for (ConnectivityBreakAnalysis.ConnectivityAnalysisResult postActionsConnectivityAnalysisResult : connectivityAnalysisResultList) {
            if (Thread.currentThread().isInterrupted()) {
                stopwatch.stop();
                throw new PowsyblException("Computation was interrupted");
            }

            workingFlowStates.copyValuesFrom(baseFlowStates);
            workingFactorStates.copyValuesFrom(baseFactorStates);

            processContingencyAndOperatorStrategy(postActionsConnectivityAnalysisResult, loadFlowContext, lfParameters, lfParametersExt,
                    validFactorHolder, factorGroups, participatingElements, connectivityBreakAnalysisResults.contingencyElementByBranch(),
                    connectivityBreakAnalysisResults.hvdcElements(), actionElementsIndexByLfAction,
                    workingFlowStates, workingFactorStates, connectivityBreakAnalysisResults.contingenciesStates(), actionsStates, resultWriter, sensiReportNode,
                    permanentContingencyBranchIds, permanentlyIsolatedBuses);
        }
    }

}
