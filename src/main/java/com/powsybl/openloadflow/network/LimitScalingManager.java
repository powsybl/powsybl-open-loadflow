/**
 * Copyright (c) 2024, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow.network;

import com.powsybl.contingency.ContingencyContext;
import com.powsybl.iidm.criteria.NetworkElementCriterion;
import com.powsybl.iidm.criteria.NetworkElementVisitor;
import com.powsybl.iidm.criteria.duration.AllTemporaryDurationCriterion;
import com.powsybl.iidm.criteria.duration.EqualityTemporaryDurationCriterion;
import com.powsybl.iidm.criteria.duration.IntervalTemporaryDurationCriterion;
import com.powsybl.iidm.criteria.duration.LimitDurationCriterion;
import com.powsybl.iidm.criteria.translation.NetworkElement;
import com.powsybl.iidm.network.LimitType;
import com.powsybl.iidm.network.ThreeSides;
import com.powsybl.security.limitscaling.LimitScaling;
import org.apache.commons.lang3.Range;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 *
 * @author Anne Tilloy {@literal <anne.tilloy at rte-france.com>}
 */
public class LimitScalingManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(LimitScalingManager.class);

    /**
     * @param networkElementCriterion criterion that a network element side must respect for the scaling to apply, can be null (applies to all)
     * @param acceptableDuration can be null
     * @param operationalLimitsGroupIds ids of the operational limits groups the scaling applies to, all groups if empty
     */
    public record TerminalLimitScaling(NetworkElementCriterion networkElementCriterion, boolean isPermanent, Range<Integer> acceptableDuration,
                                         double scaling, List<String> operationalLimitsGroupIds) {

        public TerminalLimitScaling(NetworkElementCriterion networkElementCriterion, boolean isPermanent, Range<Integer> acceptableDuration, double scaling) {
            this(networkElementCriterion, isPermanent, acceptableDuration, scaling, List.of());
        }

        public boolean appliesTo(String operationalLimitsGroupId) {
            return operationalLimitsGroupIds.isEmpty() || operationalLimitsGroupIds.contains(operationalLimitsGroupId);
        }

        public boolean appliesTo(NetworkElement networkElement, ThreeSides side) {
            return networkElementCriterion == null
                    || networkElementCriterion.accept(new NetworkElementVisitor(networkElement, side));
        }
    }

    private final List<TerminalLimitScaling> terminalLimitScalings = new ArrayList<>();

    public boolean isEmpty() {
        return terminalLimitScalings.isEmpty();
    }

    public List<TerminalLimitScaling> getTerminalLimitScalings() {
        return terminalLimitScalings;
    }

    public void addTerminalLimitScaling(TerminalLimitScaling terminalLimitScaling) {
        this.terminalLimitScalings.add(terminalLimitScaling);
    }

    /**
     * Ids of the operational limits groups listed by the scalings applicable to a network element side.
     * Empty if none of the applicable scalings lists any group.
     */
    public Set<String> getMonitoredOperationalLimitsGroupIds(NetworkElement networkElement, ThreeSides side) {
        Set<String> groupIds = new LinkedHashSet<>();
        for (TerminalLimitScaling terminalLimitScaling : terminalLimitScalings) {
            if (!terminalLimitScaling.operationalLimitsGroupIds().isEmpty() && terminalLimitScaling.appliesTo(networkElement, side)) {
                groupIds.addAll(terminalLimitScaling.operationalLimitsGroupIds());
            }
        }
        return groupIds;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof LimitScalingManager other && terminalLimitScalings.equals(other.terminalLimitScalings);
    }

    @Override
    public int hashCode() {
        return terminalLimitScalings.hashCode();
    }

    /**
     * Create a manager with the scalings that are applicable in the pre-contingency state.
     */
    public static LimitScalingManager create(List<LimitScaling> limitScalings) {
        return create(limitScalings, null);
    }

    /**
     * Create a manager with the scalings that are applicable in the given state.
     * @param contingencyId id of the contingency, or null for the pre-contingency state
     */
    public static LimitScalingManager create(List<LimitScaling> limitScalings, String contingencyId) {
        LimitScalingManager limitScalingManager = new LimitScalingManager();
        Range<Integer> acceptableDurationRange;
        boolean permanent;
        for (LimitScaling limitScaling : limitScalings) {
            if (isSupported(limitScaling) && isApplicable(limitScaling.getContingencyContext(), contingencyId)) {
                // Compute the duration data
                permanent = false;
                acceptableDurationRange = null;
                if (limitScaling.getDurationCriteria().isEmpty()) {
                    // When no duration criterion is present, the scaling applies to permanent and temporary limits
                    permanent = true;
                    acceptableDurationRange = Range.of(0, Integer.MAX_VALUE);
                } else { // size 1 or 2 only (when 2, they are not of the same type).
                    for (LimitDurationCriterion limitDurationCriterion : limitScaling.getDurationCriteria()) {
                        LimitDurationCriterion.LimitDurationType type = limitDurationCriterion.getType();
                        if (Objects.requireNonNull(type) == LimitDurationCriterion.LimitDurationType.PERMANENT) {
                            permanent = true;
                        } else if (type == LimitDurationCriterion.LimitDurationType.TEMPORARY) {
                            acceptableDurationRange = getAcceptableDurationRange(limitDurationCriterion);
                        }
                    }
                }
                // Compute the criteria on network elements. When no network element criterion is present,
                // the scaling applies to all network elements. Several criteria are alternatives.
                List<NetworkElementCriterion> criteria = limitScaling.getNetworkElementCriteria().isEmpty() ?
                        Collections.singletonList(null) :
                        limitScaling.getNetworkElementCriteria();

                for (NetworkElementCriterion criterion : criteria) {
                    limitScalingManager.addTerminalLimitScaling(new TerminalLimitScaling(criterion, permanent, acceptableDurationRange, limitScaling.getValue(),
                            List.copyOf(limitScaling.getOperationalLimitsGroupIdsSelection())));
                }
            }
        }
        return limitScalingManager;
    }

    private static Range<Integer> getAcceptableDurationRange(LimitDurationCriterion limitDurationCriterion) {
        Range<Integer> acceptableDurationRange;
        if (limitDurationCriterion instanceof AllTemporaryDurationCriterion) {
            acceptableDurationRange = Range.of(0, Integer.MAX_VALUE);
        } else if (limitDurationCriterion instanceof EqualityTemporaryDurationCriterion equalityTemporaryDurationCriterion) {
            acceptableDurationRange = Range.of(equalityTemporaryDurationCriterion.getDurationEqualityValue(),
                    equalityTemporaryDurationCriterion.getDurationEqualityValue());
        } else { // intervalTemporaryDurationCriterion
            IntervalTemporaryDurationCriterion intervalTemporaryDurationCriterion = (IntervalTemporaryDurationCriterion) limitDurationCriterion;
            acceptableDurationRange = intervalTemporaryDurationCriterion.asRange();
        }
        return acceptableDurationRange;
    }

    private static boolean isApplicable(ContingencyContext context, String contingencyId) {
        return switch (context.getContextType()) {
            case ALL -> true;
            case NONE -> contingencyId == null;
            case ONLY_CONTINGENCIES -> contingencyId != null;
            case SPECIFIC -> contingencyId != null && context.getContingencyId() != null && context.getContingencyId().equals(contingencyId);
        };
    }

    private static boolean isSupported(LimitScaling limitScaling) {
        if (limitScaling.isMonitoringOnly()) {
            // This means that post-contingency limit violations with scalings must not be used for the conditions of
            // operator strategy.
            LOGGER.warn("Limit scalings for monitoring only is not yet supported.");
            return false;
        }
        if (limitScaling.getLimitType() != LimitType.CURRENT) {
            // Note: a list of limit types could be a good feature?
            LOGGER.warn("Only limit scalings for current limits are yet supported.");
            return false;
        }
        if (limitScaling.getDurationCriteria().size() > 2) {
            LOGGER.warn("More than two duration criteria provided.");
            return false;
        }
        if (limitScaling.getDurationCriteria().size() == 2
                && limitScaling.getDurationCriteria().get(0).getType() == limitScaling.getDurationCriteria().get(1).getType()) {
            LOGGER.warn("When two duration criteria are provided, they cannot be of the same type");
            return false;
        }
        return true;
    }
}
