package com.agentide.agent.opencode

import com.agentide.core.common.Result
import kotlinx.coroutines.flow.StateFlow

/** Lifecycle of the local OpenCode server process. */
enum class OpenCodeServerState {
    NOT_INSTALLED,
    STOPPED,
    STARTING,
    RUNNING,
    FAILED,
}

data class OpenCodeServerStatus(
    val state: OpenCodeServerState,
    /** e.g. "2.4.2" when installed, null otherwise. */
    val version: String? = null,
    val lastError: String? = null,
    val port: Int = DEFAULT_PORT,
) {
    companion object {
        const val DEFAULT_PORT = 4096
    }
}

/**
 * Owns the OpenCode server lifecycle (Phase 7/8).
 *
 * The server runs locally inside the proot Ubuntu distro
 * (`opencode serve --port 4096`, cwd = the project root, loopback
 * only, Basic auth from SecureStorage). This manager starts, stops
 * and supervises that process; [OpenCodeClient] only talks HTTP to
 * it. Implementation lives in :agent:opencode and uses
 * [com.agentide.runtime.manager.RuntimeProcessRunner].
 *
 * Contract: [status] always reflects the true process state. A
 * failed start leaves FAILED with [OpenCodeServerStatus.lastError]
 * set; the manager never reports RUNNING without a responding
 * server (verified with GET /api/info).
 */
interface OpenCodeManager {

    val status: StateFlow<OpenCodeServerStatus>

    /** Runs `opencode --version` inside proot; returns the version or null when not installed. */
    suspend fun detectInstalled(): Result<String?>

    /** Installs OpenCode [com.agentide.runtime.manager.RuntimeConstants.OPENCODE_VERSION]; returns the installed version. */
    suspend fun install(): Result<String>

    /** Starts `opencode serve` for the project at [directory]; waits until /api/info responds. */
    suspend fun start(directory: String): Result<Unit>

    /** Stops the server process (SIGTERM, then SIGKILL on timeout). */
    suspend fun stop(): Result<Unit>

    /** Convenience: [stop] then [start]. */
    suspend fun restart(directory: String): Result<Unit>
}
