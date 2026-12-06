package com.agentide.core.common

import com.agentide.core.common.settings.PerformanceProfile

/**
 * Performance-profile enforcement (Phase 13).
 *
 * The profile is a user setting (Settings screen); this maps it to
 * the concrete polling intervals the app actually uses, so the
 * setting does something instead of being decorative. Battery Saver
 * polls less often (less CPU/wakeups); Performance polls faster
 * (snappier terminal exit detection and server supervision).
 */
object PerformanceTuning {

    /** How often the terminal exit watcher polls (ms). */
    fun terminalPollMs(profile: PerformanceProfile): Long = when (profile) {
        PerformanceProfile.BATTERY_SAVER -> 2_000
        PerformanceProfile.BALANCED -> 500
        PerformanceProfile.PERFORMANCE -> 250
    }

    /** How often the OpenCode supervisor polls the server process (ms). */
    fun supervisorPollMs(profile: PerformanceProfile): Long = when (profile) {
        PerformanceProfile.BATTERY_SAVER -> 5_000
        PerformanceProfile.BALANCED -> 2_000
        PerformanceProfile.PERFORMANCE -> 1_000
    }
}
