/*
 * Copyright (c) 2019-2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.ac;

import com.google.common.base.Stopwatch;
import com.google.common.collect.Lists;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.na.equations.EquationSystem;
import com.powsybl.na.equations.Variable;
import com.powsybl.na.equations.ac.AcEquationType;
import com.powsybl.na.equations.ac.AcVariableType;
import com.powsybl.na.network.LfNetwork;
import com.powsybl.na.network.LfSynchronousNetwork;
import com.powsybl.na.network.util.NetworkReports;
import com.powsybl.na.network.util.PreviousValueVoltageInitializer;
import com.powsybl.na.network.util.VoltageInitializer;
import com.powsybl.openloadflow.ac.outerloop.AcActivePowerDistributionOuterLoop;
import com.powsybl.openloadflow.ac.outerloop.AcOuterLoop;
import com.powsybl.openloadflow.ac.solver.AcSolver;
import com.powsybl.openloadflow.ac.solver.AcSolverFactory;
import com.powsybl.openloadflow.ac.solver.AcSolverResult;
import com.powsybl.openloadflow.ac.solver.AcSolverStatus;
import com.powsybl.openloadflow.lf.LoadFlowEngine;
import com.powsybl.openloadflow.lf.LoadFlowStats;
import com.powsybl.openloadflow.lf.outerloop.OuterLoopResult;
import com.powsybl.openloadflow.lf.outerloop.OuterLoopStatus;
import com.powsybl.openloadflow.lf.util.LfReports;
import org.apache.commons.lang3.mutable.MutableInt;
import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * @author Geoffroy Jamgotchian {@literal <geoffroy.jamgotchian at rte-france.com>}
 */
public class AcLoadFlowEngine implements LoadFlowEngine<AcVariableType, AcEquationType, AcLoadFlowParameters, AcLoadFlowResult> {

    private static final Logger LOGGER = LoggerFactory.getLogger(AcLoadFlowEngine.class);

    private final AcLoadFlowContext context;

    private final AcSolverFactory solverFactory;

    public AcLoadFlowEngine(AcLoadFlowContext context) {
        this.context = Objects.requireNonNull(context);
        this.solverFactory = context.getParameters().getSolverFactory();
    }

    @Override
    public AcLoadFlowContext getContext() {
        return context;
    }

    private static final class RunningContext {

        private AcSolverResult lastSolverResult;

        private final Map<String, MutableInt> outerLoopIterationByType = new HashMap<>();

        private int outerLoopTotalIterations = 0;

        private final MutableInt nrTotalIterations = new MutableInt();

        private OuterLoopResult lastOuterLoopResult = OuterLoopResult.stable();

        private AcOuterLoop lastUnrealisticStateFixingLoop;

        private AcOuterLoop lastUnstableOuterLoop;

        private final LoadFlowStats stats = new LoadFlowStats();
    }

    /**
     * If detailed report is requested, include a report node to log outer loop iterations
     *
     * @param outerLoop      The outer loop which will use the report node.
     * @param solver         The AC solver used in the load flow
     * @param runningContext used to get the total number of outer loops iteration
     * @param reportNode     the report node of the LfNetwork
     * @return The report node of the LfNetwork, which can include a report node for the outer loops
     */
    private ReportNode addSolverReporterOuterLoop(AcOuterLoop outerLoop, AcSolver solver, RunningContext runningContext, ReportNode reportNode) {
        if (context.getParameters().isDetailedReport()) {
            if (context.getNetwork().getSynchronousNetworks().size() == 1) {
                return LfReports.createDetailedSolverReporterOuterLoop(reportNode,
                        solver.getName(),
                        context.getNetwork().getNumCC(),
                        context.getNetwork().getSynchronousNetworks().getFirst().getNumSC(),
                        runningContext.outerLoopTotalIterations + 1,
                        outerLoop.getName());
            } else {
                return LfReports.createDetailedSolverReporterOuterLoopConnectedComponent(reportNode,
                        solver.getName(),
                        context.getNetwork().getNumCC(),
                        runningContext.outerLoopTotalIterations + 1,
                        outerLoop.getName());
            }
        }
        return reportNode;
    }

    private void runOuterLoop(AcOuterLoop outerLoop, AcOuterLoopContext outerLoopContext, AcSolver solver, RunningContext runningContext, boolean checkUnrealistic) {
        ReportNode olReportNode = LfReports.createOuterLoopReporter(outerLoopContext.getNetwork().getReportNode(), outerLoop.getName());

        LoadFlowStats.OuterLoopStats outerLoopStats = runningContext.stats.getOrCreateOuterLoopStats(outerLoop.getName());

        // for each outer loop re-run solver until stabilization
        OuterLoopResult outerLoopResult;
        do {
            MutableInt outerLoopIteration = runningContext.outerLoopIterationByType.computeIfAbsent(outerLoop.getName(), k -> new MutableInt());

            // check outer loop status
            outerLoopContext.setIteration(outerLoopIteration.getValue());
            outerLoopContext.setOuterLoopTotalIterations(runningContext.outerLoopTotalIterations);
            outerLoopContext.setLastSolverResult(runningContext.lastSolverResult);
            outerLoopStats.getCheckStopwatch().start();
            try {
                outerLoopResult = outerLoop.check(outerLoopContext, olReportNode);
            } finally {
                outerLoopStats.getCheckStopwatch().stop();
            }
            runningContext.lastOuterLoopResult = outerLoopResult;

            if (outerLoopResult.status() == OuterLoopStatus.UNSTABLE) {
                LOGGER.debug("Start outer loop '{}' iteration {}", outerLoop.getName(), runningContext.outerLoopTotalIterations);

                ReportNode reportNode = context.getNetwork().getReportNode();
                reportNode = addSolverReporterOuterLoop(outerLoop, solver, runningContext, reportNode);

                // Keep track that this outer loop went through unstable state.
                runningContext.lastUnstableOuterLoop = outerLoop;
                runningContext.stats.setLastUnstableOuterLoop(outerLoop.getName());

                // if not yet stable, restart solver
                runningContext.lastSolverResult = runAcSolverAndCheckRealisticState(solver, new PreviousValueVoltageInitializer(), reportNode, checkUnrealistic,
                        outerLoopContext.getLoadFlowContext().getParameters(), runningContext.stats, outerLoopStats.getSolverStopwatch());

                runningContext.nrTotalIterations.add(runningContext.lastSolverResult.getIterations());
                runningContext.outerLoopTotalIterations++;

                outerLoopIteration.increment();
                outerLoopStats.incrementIterations();
            }
        } while (outerLoopResult.status() == OuterLoopStatus.UNSTABLE
                && runningContext.lastSolverResult.getStatus() == AcSolverStatus.CONVERGED
                && runningContext.outerLoopTotalIterations < context.getParameters().getMaxOuterLoopIterations());

        if (!checkUnrealistic && runningContext.lastUnrealisticStateFixingLoop == outerLoop && runningContext.lastSolverResult.getStatus() == AcSolverStatus.CONVERGED) {

            // This is time to check the unrealistic state and create a report if needed
            boolean isStateUnrealistic = isStateUnrealistic(context.getNetwork().getReportNode(),
                    outerLoopContext.getLoadFlowContext().getParameters().getMinNominalVoltageRealisticVoltageCheck());

            if (isStateUnrealistic) {
                runningContext.lastSolverResult = new AcSolverResult(AcSolverStatus.UNREALISTIC_STATE,
                                                                     runningContext.lastSolverResult.getIterations(),
                                                                     runningContext.lastSolverResult.getSlackBusActivePowerMismatch(),
                                                                     runningContext.lastSolverResult.getInitialMismatchNorm(),
                                                                     runningContext.lastSolverResult.getFinalMismatchNorm());
            }
        }

        if (outerLoopResult.status() != OuterLoopStatus.STABLE) {
            LfReports.reportUnsuccessfulOuterLoop(olReportNode, outerLoopResult.status().name());
        }
    }

    private boolean isStateUnrealistic(ReportNode reportNode, double minNominalVoltageRealisticVoltageCheck) {

        EquationSystem<AcVariableType, AcEquationType> equationSystem = context.getEquationSystem();
        AcLoadFlowParameters parameters = context.getParameters();
        LfNetwork network = context.getNetwork();
        Map<String, Double> busesOutOfNormalVoltageRange = new LinkedHashMap<>();
        for (Variable<AcVariableType> v : equationSystem.getIndex().getSortedVariablesToFind()) {
            if (v.getType() == AcVariableType.BUS_V && !network.getBus(v.getElementNum()).isFictitious()) {
                double value = equationSystem.getStateVector().get(v.getRow());
                if (value < parameters.getMinRealisticVoltage() || value > parameters.getMaxRealisticVoltage()) {
                    // only consider unrealistic if nominal voltage high enough
                    if (network.getBus(v.getElementNum()).getNominalV() >= minNominalVoltageRealisticVoltageCheck) {
                        busesOutOfNormalVoltageRange.put(network.getBus(v.getElementNum()).getId(), value);
                    }
                }
            }
        }
        if (!busesOutOfNormalVoltageRange.isEmpty()) {
            if (LOGGER.isTraceEnabled()) {
                for (var e : busesOutOfNormalVoltageRange.entrySet()) {
                    LOGGER.trace("Bus '{}' has an unrealistic voltage magnitude: {} pu", e.getKey(), e.getValue());
                }
            }
            LOGGER.error("{} buses have a voltage magnitude out of range [{}, {}]: {}",
                    busesOutOfNormalVoltageRange.size(), parameters.getMinRealisticVoltage(), parameters.getMaxRealisticVoltage(), busesOutOfNormalVoltageRange);

            LfReports.reportNewtonRaphsonBusesOutOfRealisticVoltageRange(reportNode, busesOutOfNormalVoltageRange, parameters.getMinRealisticVoltage(), parameters.getMaxRealisticVoltage());
        }
        return !busesOutOfNormalVoltageRange.isEmpty();
    }

    /**
     * @param outerLoopSolverStopwatch stopwatch of the outer loop having triggered this solver run, null for the initial run
     */
    private AcSolverResult runAcSolverAndCheckRealisticState(AcSolver solver, VoltageInitializer voltageInitializer,
                                                             ReportNode reportNode, boolean checkUnrealistic, AcLoadFlowParameters parameters,
                                                             LoadFlowStats stats, Stopwatch outerLoopSolverStopwatch) {
        AcSolverResult result = runAcSolver(solver, voltageInitializer, reportNode, stats, outerLoopSolverStopwatch);

        if (checkUnrealistic && result.getStatus() == AcSolverStatus.CONVERGED && isStateUnrealistic(reportNode, parameters.getMinNominalVoltageRealisticVoltageCheck())) {
            result = new AcSolverResult(AcSolverStatus.UNREALISTIC_STATE, result.getIterations(), result.getSlackBusActivePowerMismatch(),
                                        result.getInitialMismatchNorm(), result.getFinalMismatchNorm());
        }

        return result;
    }

    private static AcSolverResult runAcSolver(AcSolver solver, VoltageInitializer voltageInitializer, ReportNode reportNode,
                                              LoadFlowStats stats, Stopwatch outerLoopSolverStopwatch) {
        // the initial solver run is the only one not triggered by an outer loop
        boolean initialRun = outerLoopSolverStopwatch == null;
        stats.getSolverStopwatch().start();
        if (outerLoopSolverStopwatch != null) {
            outerLoopSolverStopwatch.start();
        }
        AcSolverResult result;
        try {
            result = solver.run(voltageInitializer, reportNode);
        } finally {
            if (outerLoopSolverStopwatch != null) {
                outerLoopSolverStopwatch.stop();
            }
            stats.getSolverStopwatch().stop();
        }
        if (initialRun) {
            stats.setInitialMismatchNorm(result.getInitialMismatchNorm());
        }
        stats.setFinalMismatchNorm(result.getFinalMismatchNorm());
        return result;
    }

    @Override
    public AcLoadFlowResult run() {
        LOGGER.info("Start AC loadflow on network {}", context.getNetwork());

        RunningContext runningContext = new RunningContext();
        runningContext.stats.setEngineRun(true);
        runningContext.stats.setSolverType(solverFactory.getName());
        runningContext.stats.getEngineStopwatch().start();

        ReportNode reportNode = context.getNetwork().getReportNode();
        VoltageInitializer voltageInitializer = context.getParameters().getVoltageInitializer();
        // in case of a DC voltage initializer, an DC equation system in created and equations are attached
        // to the network. It is important that DC init is done before AC equation system is created by
        // calling ACLoadContext.getEquationSystem to avoid DC equations overwrite AC ones in the network.
        runningContext.stats.getVoltageInitStopwatch().start();
        try {
            voltageInitializer.prepare(
                    context.getNetwork(),
                    context.getParameters().isVoltageInitReport() ? reportNode : ReportNode.NO_OP
            );
        } finally {
            runningContext.stats.getVoltageInitStopwatch().stop();
        }

        Map<Integer, Double> distributedActivePowerPerSc = new TreeMap<>();
        context.getNetwork().getSynchronousNetworks().forEach(lfScNetwork -> distributedActivePowerPerSc.put(lfScNetwork.getNumSC(), 0.0));

        // Verify whether a regulated bus voltage exists.
        // If not, then fail immediately with SOLVER_FAILED status.
        // Note that this approach is not perfect and could be improved in the future, in particular in
        // security analysis and remedial actions context.
        // For example: a contingency may cause the last PV node to disappear. In this case here we would
        // just report SOLVER_FAILED. However, there could be other generators blocked at MinQ or MaxQ that
        // _could potentially_ recover the situation, but this will not be tried at all...
        boolean hasVoltageRegulatedBus = context.getNetwork().getBuses().stream()
                .anyMatch(b -> b.isGeneratorVoltageControlEnabled() && !b.isDisabled() && !b.getGeneratorVoltageControl().orElseThrow().isDisabled());
        if (!hasVoltageRegulatedBus) {
            LOGGER.info("Network must have at least one bus with generator voltage control enabled");
            NetworkReports.reportNetworkMustHaveAtLeastOneBusGeneratorVoltageControlEnabled(reportNode);
            Map<Integer, Double> nonInitializedSlackMismatch = new TreeMap<>();
            context.getNetwork().getSynchronousNetworks().forEach(lfScNetwork -> nonInitializedSlackMismatch.put(lfScNetwork.getNumSC(), Double.NaN));
            runningContext.lastSolverResult = new AcSolverResult(AcSolverStatus.SOLVER_FAILED, 0, nonInitializedSlackMismatch);
            return buildAcLoadFlowResult(runningContext, OuterLoopResult.stable(), distributedActivePowerPerSc);
        }

        // create equation system and related objects if not already done (they are lazily created and may be reused)
        runningContext.stats.getEquationSystemCreationStopwatch().start();
        try {
            context.getEquationSystem();
            context.getJacobianMatrix();
            context.getTargetVector();
            context.getEquationVector();
        } finally {
            runningContext.stats.getEquationSystemCreationStopwatch().stop();
        }

        AcSolver solver = solverFactory.create(context.getNetwork(),
                                               context.getParameters(),
                                               context.getEquationSystem(),
                                               context.getJacobianMatrix(),
                                               context.getTargetVector(),
                                               context.getEquationVector());

        List<AcOuterLoop> outerLoops = context.getParameters().getOuterLoops().stream().filter(o -> o.isNeeded(context)).toList();
        List<Pair<AcOuterLoop, AcOuterLoopContext>> outerLoopsAndContexts = outerLoops.stream()
                .map(outerLoop -> Pair.of(outerLoop, new AcOuterLoopContext(context.getNetwork())))
                .toList();

        // outer loops initialization
        for (var outerLoopAndContext : outerLoopsAndContexts) {
            var outerLoop = outerLoopAndContext.getLeft();
            var outerLoopContext = outerLoopAndContext.getRight();
            outerLoopContext.setLoadFlowContext(context);
            outerLoop.initialize(outerLoopContext);
            // register active outer loops so that they appear in statistics even when never unstable
            runningContext.stats.getOrCreateOuterLoopStats(outerLoop.getName());
        }

        if (context.getParameters().isDetailedReport()) {
            if (context.getNetwork().getSynchronousNetworks().size() == 1) {
                reportNode = LfReports.createDetailedSolverReporter(reportNode,
                        solver.getName(),
                        context.getNetwork().getNumCC(),
                        context.getNetwork().getSynchronousNetworks().getFirst().getNumSC());
            } else {
                reportNode = LfReports.createDetailedSolverReporterConnectedComponent(reportNode,
                        solver.getName(),
                        context.getNetwork().getNumCC());
            }
        }

        // If in remote voltage control robust mode, find the latest outerloop that can fix unrealistic state
        // to apply the check after that loop only
        runningContext.lastUnrealisticStateFixingLoop = context.getParameters().isVoltageRemoteControlRobustMode() ?
                outerLoopsAndContexts.stream()
                .map(Pair::getLeft)
                .filter(AcOuterLoop::canFixUnrealisticState)
                .reduce((first, second) -> second).orElse(null)
            :
            null;

        // Don't check unrealistic voltage yet if an outer loop can fix them
        boolean checkUnrealisticStates = runningContext.lastUnrealisticStateFixingLoop == null;

        // initial solver run
        runningContext.lastSolverResult = runAcSolverAndCheckRealisticState(solver, voltageInitializer, reportNode, checkUnrealisticStates, context.getParameters(),
                                                                            runningContext.stats, null);

        runningContext.nrTotalIterations.add(runningContext.lastSolverResult.getIterations());

        // continue with outer loops only if solver succeed
        if (runningContext.lastSolverResult.getStatus() == AcSolverStatus.CONVERGED) {

            // re-run all outer loops until solver failed or no more solver iterations are needed
            int oldNrTotalIterations;
            do {
                // Restore the flag before each outerloop iteration
                checkUnrealisticStates = runningContext.lastUnrealisticStateFixingLoop == null;

                oldNrTotalIterations = runningContext.nrTotalIterations.getValue();

                // outer loops are nested: innermost loop first in the list, outermost loop last
                for (var outerLoopAndContext : outerLoopsAndContexts) {
                    AcOuterLoop outerLoop = outerLoopAndContext.getLeft();
                    // continue with next outer loop only if:
                    // - another outerloop went through unstable state
                    // - last solver run succeed,
                    // - last OuterLoopStatus is not FAILED
                    // - we have not reached max number of outer loop iteration
                    if (outerLoop == runningContext.lastUnstableOuterLoop // We went through all other outer loops and none of them modified anything -> we are done.
                        || runningContext.lastSolverResult.getStatus() != AcSolverStatus.CONVERGED
                        || runningContext.lastOuterLoopResult.status() == OuterLoopStatus.FAILED
                        || runningContext.outerLoopTotalIterations >= context.getParameters().getMaxOuterLoopIterations()) {
                        break;
                    }
                    runOuterLoop(outerLoop, outerLoopAndContext.getRight(), solver, runningContext, checkUnrealisticStates);

                    if (outerLoop == runningContext.lastUnrealisticStateFixingLoop) {
                        checkUnrealisticStates = true;
                    }
                }
            } while (runningContext.nrTotalIterations.getValue() > oldNrTotalIterations
                    && runningContext.lastSolverResult.getStatus() == AcSolverStatus.CONVERGED
                    && runningContext.lastOuterLoopResult.status() != OuterLoopStatus.FAILED
                    && runningContext.outerLoopTotalIterations < context.getParameters().getMaxOuterLoopIterations());
        }

        // outer loops finalization (in reverse order to allow correct cleanup)
        for (var outerLoopAndContext : Lists.reverse(outerLoopsAndContexts)) {
            var outerLoop = outerLoopAndContext.getLeft();
            var outerLoopContext = outerLoopAndContext.getRight();
            if (outerLoop instanceof AcActivePowerDistributionOuterLoop activePowerDistributionOuterLoop) {
                for (int numSC : context.getNetwork().getSynchronousNetworks().stream().map(LfSynchronousNetwork::getNumSC).toList()) {
                    distributedActivePowerPerSc.put(numSC, activePowerDistributionOuterLoop.getDistributedActivePower(outerLoopContext, numSC));
                }
            }
            outerLoop.cleanup(outerLoopContext);
        }

        if (runningContext.outerLoopTotalIterations >= context.getParameters().getMaxOuterLoopIterations()) {
            LfReports.reportMaxOuterLoopIterations(reportNode, runningContext.outerLoopTotalIterations, true, LOGGER);
        }

        final OuterLoopResult outerLoopFinalResult;
        if (runningContext.lastOuterLoopResult.status() == OuterLoopStatus.FAILED) {
            outerLoopFinalResult = runningContext.lastOuterLoopResult;
        } else {
            outerLoopFinalResult = runningContext.outerLoopTotalIterations < context.getParameters().getMaxOuterLoopIterations()
                    ? new OuterLoopResult(runningContext.lastOuterLoopResult.outerLoopName(), OuterLoopStatus.STABLE, runningContext.lastOuterLoopResult.statusText()) :
                    new OuterLoopResult(runningContext.lastOuterLoopResult.outerLoopName(), OuterLoopStatus.UNSTABLE, runningContext.lastOuterLoopResult.statusText());
        }

        return buildAcLoadFlowResult(runningContext, outerLoopFinalResult, distributedActivePowerPerSc);
    }

    private AcLoadFlowResult buildAcLoadFlowResult(RunningContext runningContext, OuterLoopResult outerLoopFinalResult, Map<Integer, Double> distributedActivePower) {
        runningContext.stats.getEngineStopwatch().stop();
        AcLoadFlowResult result = new AcLoadFlowResult(context.getNetwork(),
                                                       runningContext.outerLoopTotalIterations,
                                                       runningContext.nrTotalIterations.getValue(),
                                                       runningContext.lastSolverResult.getStatus(),
                                                       outerLoopFinalResult,
                                                       runningContext.lastSolverResult.getSlackBusActivePowerMismatch(),
                                                       distributedActivePower,
                                                       runningContext.stats
                                                       );

        final String acLoadflowCompleteMessage = "AC loadflow complete on network {} (result={})";
        if (result.isSuccess()) {
            LOGGER.info(acLoadflowCompleteMessage, context.getNetwork(), result);
            LfReports.reportAcLfCompleteWithSuccess(context.getNetwork().getReportNode(), result.getSolverStatus().name(), result.getOuterLoopResult().status().name());
        } else {
            LOGGER.error(acLoadflowCompleteMessage, context.getNetwork(), result);
            LfReports.reportAcLfCompleteWithError(context.getNetwork().getReportNode(), result.getSolverStatus().name(), result.getOuterLoopResult().status().name());
        }

        context.setResult(result);

        return result;
    }

    public static List<AcLoadFlowResult> run(List<LfNetwork> lfNetworks, AcLoadFlowParameters parameters) {
        return lfNetworks.stream()
                .map(n -> {
                    if (n.getValidity() == LfNetwork.Validity.VALID) {
                        try (AcLoadFlowContext context = new AcLoadFlowContext(n, parameters)) {
                            return new AcLoadFlowEngine(context)
                                    .run();
                        }
                    }
                    return AcLoadFlowResult.createNoCalculationResult(n);
                })
                .toList();
    }
}
