package com.agentide.runtime.manager

import kotlinx.coroutines.flow.StateFlow

/**
 * Runtime installation / lifecycle state machine.
 *
 *   NOT_INSTALLED -> DOWNLOADING -> EXTRACTING -> INITIALIZING -> READY
 *   Any state -> FAILED (with a reason; retry returns to DOWNLOADING
 *   only after the failure is cleared) -> NOT_INSTALLED (after reset)
 *   READY -> UPDATING -> READY
 *
 * The state is persisted (Room: RuntimeInstallationEntity) so a
 * killed app resumes in the true state instead of assuming READY.
 * FAILED is terminal until the user retries — a failed install is
 * never silently treated as ready.
 */
enum class RuntimeState {
    NOT_INSTALLED,
    DOWNLOADING,
    EXTRACTING,
    INITIALIZING,
    READY,
    UPDATING,
    FAILED,
}

data class RuntimeStatus(
    val state: RuntimeState,
    /** 0.0–1.0 progress for DOWNLOADING/EXTRACTING/INITIALIZING, null otherwise. */
    val progress: Float? = null,
    val bootstrapVersion: String? = null,
    /** e.g. "ubuntu-24.04" when a proot distro is installed, null otherwise. */
    val prootDistro: String? = null,
    val lastError: String? = null,
    /** Absolute path of the runtime root inside app-private storage. */
    val runtimeRoot: String? = null,
    /** Live install detail (v0.5.4): the current package-manager
     *  activity line, e.g. "Setting up rustc (1.85.0…)". Null
     *  outside INITIALIZING/UPDATING. */
    val detail: String? = null,
    /** Live install log tail (v0.5.4): last ≤ 40 package-manager output lines. */
    val logLines: List<String> = emptyList(),
    /** Packages done / total during the package install (v0.5.4);
     *  total is 0 until the manager reports its count. */
    val donePackages: Int = 0,
    val totalPackages: Int = 0,
    /** When the current step started (epoch ms, v0.5.4) — the UI
     *  derives elapsed time and an ETA from it. Null when idle. */
    val stepStartedAtMs: Long? = null,
)

/** One bootstrap download entry: URL + expected SHA-256 (verified before extraction). */
data class RuntimePackage(
    val name: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
)

/**
 * RuntimeManager — owns the local Linux-compatible environment.
 *
 * v0.4.0: the implementation performs the rootfs download,
 * integrity verification, extraction and package install, and every
 * command runs inside the proot guest. Every method reports
 * failures through [com.agentide.core.common.Result]; a failed step
 * leaves the state at FAILED with [RuntimeStatus.lastError] set and
 * never pretends the runtime is usable.
 */
interface RuntimeManager {

    /** Current state; UI observes this. */
    val status: StateFlow<RuntimeStatus>

    /** Pre-flight checks: arm64-v8a CPU, Android version, free storage. */
    suspend fun checkPrerequisites(): com.agentide.core.common.Result<Unit>

    /** Full bootstrap: download -> verify -> extract -> initialise -> verify tools.
     *  [distro] is the Linux distribution to install (v0.16.0 —
     *  Ubuntu is the default; the wizard lets Ko pick Alpine
     *  before the download starts). */
    suspend fun install(distro: LinuxDistro = LinuxDistro.UBUNTU): com.agentide.core.common.Result<Unit>

    /** Re-runs the health checks (binaries present and executable). */
    suspend fun verifyHealth(): com.agentide.core.common.Result<Unit>

    /** Guest path of a tool inside the runtime, e.g. "/usr/bin/git".
     *  The path is only meaningful INSIDE the proot guest — it is
     *  not executable from the host. */
    suspend fun toolPath(name: String): com.agentide.core.common.Result<String>

    /** Environment variables for a runtime process (PATH, HOME, TERM, ...). */
    fun environment(): Map<String, String>

    /** Deletes the runtime and returns to NOT_INSTALLED. */
    suspend fun reset(): com.agentide.core.common.Result<Unit>
}
