package com.agentide

import com.agentide.core.database.AgentIdeDatabase
import javax.inject.Inject

/**
 * Session recovery (Phase 12).
 *
 * Runs once at application start, before any UI reads session state.
 * A terminal session still marked "running" or an agent session still
 * marked "active" in Room died with the previous process — the PTY
 * children and the OpenCode server are gone. They are marked
 * "interrupted" so the UI shows the true state instead of pretending
 * a dead process is running. Editor tabs need no recovery: their
 * content lives in files and their cursor state is already persisted.
 */
class SessionRecovery @Inject constructor(
    private val database: AgentIdeDatabase,
) {

    suspend fun recover() {
        database.terminalSessionDao().markRunningInterrupted()
        database.agentSessionDao().markActiveInterrupted()
    }
}
