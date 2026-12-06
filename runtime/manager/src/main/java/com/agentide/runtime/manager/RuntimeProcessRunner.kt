package com.agentide.runtime.manager

import com.agentide.core.common.Result

/** Result of a finished runtime process. stdout/stderr are captured in full. */
data class ProcessResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

/** Where a command runs. Since v0.4.0 both values run inside the
 *  same Ubuntu proot guest; the distinction is kept for callers
 *  that named the distro explicitly (OpenCode, LSP). */
enum class ProcessTarget {
    RUNTIME_SHELL,
    PROOT_DISTRO,
}

/**
 * Runs real commands inside the local Linux runtime.
 *
 * v0.4.0: every command runs inside the Ubuntu proot guest via
 * [RuntimePaths.prootCommand] — `proot -0 --kill-on-exit -r
 * <rootfs> -w <guestCwd> -b … <command…>` (v0.5.2: no `--`
 * separator — Termux's proot rejects it). There is no longer a
 * Termux-bootstrap execution path: the old linker64 prefixing and
 * termux-exec preload are gone with it (see docs/RUNTIME.md).
 * This interface is the boundary every other subsystem uses to run
 * commands — Git (Phase 10), OpenCode install/detect (Phase 7),
 * LSP servers (Phase 11) — so they never shell out on their own.
 *
 * Secrets are never put in argv; they go in the process
 * environment, which proot inherits into the guest (and which is
 * never logged or written to a file).
 *
 * Contract:
 * - [exec] returns a [Result.Failure] (never a fake success) when the
 *   runtime is not READY, the command times out, or the process
 *   cannot start. [ProcessResult.exitCode] is the real exit code.
 * - Commands are executed as the given argv list — no shell string
 *   interpolation, so arguments are never re-parsed.
 * - Callers must never pass secrets as arguments; secrets go in
 *   [env] only when the callee documents it (OpenCode server launch).
 */
interface RuntimeProcessRunner {

    /** True when the runtime is READY and commands can run. */
    fun isAvailable(): Boolean

    suspend fun exec(
        command: List<String>,
        workingDirectory: String? = null,
        env: Map<String, String> = emptyMap(),
        target: ProcessTarget = ProcessTarget.RUNTIME_SHELL,
        timeoutMs: Long = 60_000,
    ): Result<ProcessResult>

    /**
     * Like [exec], but delivers each output line to [onLine] as it
     * arrives (stdout and stderr both; a line is one \n-terminated
     * chunk with the line break stripped). Added in v0.5.4 for the
     * `apt-get update` / `apt-get install` steps, so the install
     * UI can show live progress instead of a blind "Setting up
     * packages…" — the returned [ProcessResult] still carries the
     * full stdout/stderr, so failure messages work unchanged.
     * [onLine] is invoked from the stream-reader threads; it must
     * be thread-safe and must not block for long.
     */
    suspend fun execStreaming(
        command: List<String>,
        workingDirectory: String? = null,
        env: Map<String, String> = emptyMap(),
        target: ProcessTarget = ProcessTarget.RUNTIME_SHELL,
        timeoutMs: Long = 60_000,
        onLine: (String) -> Unit,
    ): Result<ProcessResult>

    /**
     * Starts a process that outlives the call (e.g. the OpenCode
     * server) and returns a handle to it. The process is NOT awaited
     * here — the caller polls for readiness and destroys it on
     * failure or shutdown. [StartedProcess.destroy] first asks the
     * process to exit, then force-kills it after a grace period.
     * Added in Phase 5 for [com.agentide.agent.opencode.OpenCodeManager];
     * no other caller uses it yet.
     */
    suspend fun startLongRunning(
        command: List<String>,
        workingDirectory: String? = null,
        env: Map<String, String> = emptyMap(),
        target: ProcessTarget = ProcessTarget.RUNTIME_SHELL,
    ): Result<StartedProcess>
}

/** Handle for a process started with [RuntimeProcessRunner.startLongRunning]. */
interface StartedProcess {
    fun isAlive(): Boolean

    /** Suspends until the process exits; returns its exit code. */
    suspend fun waitForExit(): Int

    /** SIGTERM, then SIGKILL after a grace period if it is still alive. */
    fun destroy()
}
