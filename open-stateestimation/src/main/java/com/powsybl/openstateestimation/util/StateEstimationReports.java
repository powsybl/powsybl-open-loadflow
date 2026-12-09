/**
 * Copyright (c) 2026, Elia Group (https://www.eliagroup.eu)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openstateestimation.util;

import com.powsybl.commons.report.ReportNode;
import com.powsybl.commons.report.TypedValue;

/**
 * @author Šime Pavlić {@literal <sime.pavlic at kickstage.com>}
 */
public final class StateEstimationReports {

    private static final String COUNT = "count";

    private static final String STATUS = "status";

    private static final String ITERATION_COUNT = "iterationCount";

    private StateEstimationReports() {
    }

    public static ReportNode createStateEstimationReporter(ReportNode reportNode, String networkId) {
        return reportNode.newReportNode()
                .withMessageTemplate("olf.stateEstimation")
                .withUntypedValue("networkId", networkId)
                .add();
    }

    public static ReportNode reportMeasurementAggregation(ReportNode reportNode, int lfMeasurementCount, int iidmMeasurementCount) {
        return reportNode.newReportNode()
                .withMessageTemplate("olf.stateEstimationMeasurementAggregation")
                .withUntypedValue("lfMeasurementCount", lfMeasurementCount)
                .withUntypedValue("iidmMeasurementCount", iidmMeasurementCount)
                .withSeverity(TypedValue.INFO_SEVERITY)
                .add();
    }

    public static void reportIgnoredMeasurements(ReportNode reportNode, int count, String reason) {
        reportNode.newReportNode()
                .withMessageTemplate("olf.stateEstimationIgnoredMeasurements")
                .withUntypedValue(COUNT, count)
                .withUntypedValue("reason", reason)
                .withSeverity(TypedValue.WARN_SEVERITY)
                .add();
    }

    public static void reportMergedMeasurements(ReportNode reportNode, int count) {
        reportNode.newReportNode()
                .withMessageTemplate("olf.stateEstimationMergedMeasurements")
                .withUntypedValue(COUNT, count)
                .withSeverity(TypedValue.INFO_SEVERITY)
                .add();
    }

    public static void reportMeasurementsSummedIntoBusInjections(ReportNode reportNode, int count) {
        reportNode.newReportNode()
                .withMessageTemplate("olf.stateEstimationMeasurementsSummedIntoBusInjections")
                .withUntypedValue(COUNT, count)
                .withSeverity(TypedValue.INFO_SEVERITY)
                .add();
    }

    public static void reportZeroInjections(ReportNode reportNode, int count) {
        reportNode.newReportNode()
                .withMessageTemplate("olf.stateEstimationZeroInjections")
                .withUntypedValue(COUNT, count)
                .withSeverity(TypedValue.INFO_SEVERITY)
                .add();
    }

    public static void reportStateEstimationCompleteWithSuccess(ReportNode reportNode, String status, int iterationCount) {
        reportNode.newReportNode()
                .withMessageTemplate("olf.stateEstimationCompleteWithSuccess")
                .withUntypedValue(STATUS, status)
                .withUntypedValue(ITERATION_COUNT, iterationCount)
                .withSeverity(TypedValue.INFO_SEVERITY)
                .add();
    }

    public static void reportStateEstimationCompleteWithError(ReportNode reportNode, String status, int iterationCount, String statusText) {
        ReportNode errorNode = reportNode.newReportNode()
                .withMessageTemplate("olf.stateEstimationCompleteWithError")
                .withUntypedValue(STATUS, status)
                .withUntypedValue(ITERATION_COUNT, iterationCount)
                .withSeverity(TypedValue.ERROR_SEVERITY)
                .add();
        if (!statusText.isEmpty()) {
            errorNode.newReportNode()
                    .withMessageTemplate("olf.stateEstimationStatusText")
                    .withUntypedValue("statusText", statusText)
                    .withSeverity(TypedValue.ERROR_SEVERITY)
                    .add();
        }
    }
}
