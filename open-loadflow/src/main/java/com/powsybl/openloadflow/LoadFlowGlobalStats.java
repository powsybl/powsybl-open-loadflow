/**
 * Copyright (c) 2026, Artelys (http://www.artelys.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */
package com.powsybl.openloadflow;

import com.google.common.base.Stopwatch;

/**
 * Raw statistics of a load flow run collected by {@link OpenLoadFlowProvider}, across all components.
 * The measured phases are sequential and do not overlap.
 *
 * @author Damien Jeandemange {@literal <damien.jeandemange at artelys.com>}
 */
class LoadFlowGlobalStats {

    private final Stopwatch networkLoadingStopwatch = Stopwatch.createUnstarted();

    private final Stopwatch engineStopwatch = Stopwatch.createUnstarted();

    private final Stopwatch networkUpdateStopwatch = Stopwatch.createUnstarted();

    private boolean networkCacheUsed = false;

    /**
     * Building of the LfNetworks of all components.
     */
    Stopwatch getNetworkLoadingStopwatch() {
        return networkLoadingStopwatch;
    }

    /**
     * Engine runs of all components, including context creation and closing.
     */
    Stopwatch getEngineStopwatch() {
        return engineStopwatch;
    }

    /**
     * Update of the IIDM network with the load flow results.
     */
    Stopwatch getNetworkUpdateStopwatch() {
        return networkUpdateStopwatch;
    }

    /**
     * @return true if LfNetworks have been taken from the network cache instead of being built.
     */
    boolean isNetworkCacheUsed() {
        return networkCacheUsed;
    }

    void setNetworkCacheUsed(boolean networkCacheUsed) {
        this.networkCacheUsed = networkCacheUsed;
    }
}
