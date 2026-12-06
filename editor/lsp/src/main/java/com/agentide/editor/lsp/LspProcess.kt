package com.agentide.editor.lsp

import android.content.Context
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.runtime.manager.RuntimePaths
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Process transport for LSP servers (Phase 11).
 *
 * DESIGN NOTE — why this module starts its own processes instead of
 * using RuntimeProcessRunner: that interface only offers one-shot
 * `exec`, but an LSP server is a LONG-RUNNING stdio process. Extending
 * it is another agent's territory, so this module defines its own
 * minimal [LspProcessFactory] and keeps every LSP concern in one place.
 * The factory still runs servers the same way the runtime would — via
 * [RuntimePaths.prootCommand] — because Node/npm servers are glibc
 * binaries that cannot run directly on Android's bionic libc (see
 * docs/RUNTIME.md).
 *
 * The runtime layout is the one documented in docs/RUNTIME.md:
 * `<filesDir>/runtime/rootfs/` is the Ubuntu guest, entered with the
 * proot binary from the APK's native library directory.
 */

/** One long-running server process, spoken to over stdio. */
interface LspProcess {
    /** Bytes the client writes to the server's stdin. */
    val stdin: OutputStream

    /** Bytes the server writes to its stdout. */
    val stdout: InputStream

    /** Bytes the server writes to its stderr (diagnosing crashes). */
    val stderr: InputStream

    fun isAlive(): Boolean
    fun destroy()
}

/** A finished one-shot command (install / install-check). */
data class LspOneShotResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

/** Starts long-running server processes and one-shot helper commands. */
interface LspProcessFactory {
    /**
     * Starts [command] (argv, no shell interpolation) inside the proot
     * distro, with [workingDirectory] as the Android-side working
     * directory. Note: `proot-distro login` starts the server in the
     * distro's default directory; the LSP `rootUri` (sent in
     * `initialize`) and absolute file URIs are what anchor the server
     * to the project, not the process cwd.
     */
    fun start(command: List<String>, workingDirectory: String): Result<LspProcess>

    /**
     * Runs [command] once inside the proot distro and captures its
     * output. Used for install checks and installs. Returns Failure
     * (never a fake success) when the runtime is missing, the command
     * cannot start, or it does not finish within [timeoutMs].
     */
    suspend fun runOneShot(
        command: List<String>,
        workingDirectory: String,
        timeoutMs: Long = 60_000,
    ): Result<LspOneShotResult>
}

/** [LspProcess] backed by a real [Process]. */
class ProcessBuilderLspProcess internal constructor(private val process: Process) : LspProcess {
    override val stdin: OutputStream get() = process.outputStream
    override val stdout: InputStream get() = process.inputStream
    override val stderr: InputStream get() = process.errorStream

    // NOTE: Process.isAlive(), waitFor(timeout, unit) and
    // destroyForcibly() all require API 26, but minSdk is 24 — lint
    // (NewApi) rightly flags them. The equivalents below work on
    // every API level: exitValue() throws while the process runs, and
    // on Android destroy() already terminates the process (there is
    // no separate "force" kill in the platform API).
    override fun isAlive(): Boolean = try {
        process.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    override fun destroy() {
        process.destroy()
        // Give the server a moment to exit cleanly, then kill again.
        val deadline = System.currentTimeMillis() + DESTROY_WAIT_MS
        while (isAlive() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        if (isAlive()) process.destroy()
    }

    companion object {
        private const val DESTROY_WAIT_MS = 2_000L
    }
}

/**
 * [LspProcessFactory] that runs commands inside the Ubuntu proot
 * guest (v0.4.0).
 *
 * The proot argv and environment come from [RuntimePaths] — the
 * same invocation the runner uses — so language servers run in the
 * identical guest as Git, the terminal and OpenCode. The process
 * environment is cleared first (Android JVM variables break
 * proot's fork+exec) and rebuilt from
 * [RuntimePaths.prootEnvironment].
 *
 * @param context used only to resolve the native library dir and
 *   the rootfs. No other Android API is touched, so tests can
 *   substitute a fake factory instead of this one.
 */
class RuntimeLspProcessFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) : LspProcessFactory {

    /** Builds the ProcessBuilder for [command] in the guest. */
    private fun guestBuilder(command: List<String>, workingDirectory: String): ProcessBuilder {
        val builder = ProcessBuilder(
            RuntimePaths.prootCommand(context, command, workingDirectory),
        )
        builder.directory(RuntimePaths.rootfsDir(context))
        builder.environment().clear()
        builder.environment().putAll(RuntimePaths.prootEnvironment(context))
        return builder
    }

    override fun start(command: List<String>, workingDirectory: String): Result<LspProcess> {
        return try {
            val process = guestBuilder(command, workingDirectory).start()
            Result.Success(ProcessBuilderLspProcess(process))
        } catch (e: IOException) {
            Result.Failure(
                AppError.Unknown("Failed to start language server (${command.firstOrNull()}): ${e.message}", e),
            )
        }
    }

    override suspend fun runOneShot(
        command: List<String>,
        workingDirectory: String,
        timeoutMs: Long,
    ): Result<LspOneShotResult> {
        return withContext(Dispatchers.IO) {
            val process = try {
                guestBuilder(command, workingDirectory).start()
            } catch (e: IOException) {
                return@withContext Result.Failure(
                    AppError.Unknown("Failed to run (${command.firstOrNull()}): ${e.message}", e),
                )
            }
            try {
                val stdoutDeferred = async { process.inputStream.bufferedReader().readText() }
                val stderrDeferred = async { process.errorStream.bufferedReader().readText() }
                val finished = withTimeout(timeoutMs) {
                    process.waitFor()
                    // waitFor() returns only after exit; the streams are
                    // then at EOF, so awaiting them cannot hang.
                    LspOneShotResult(
                        exitCode = process.exitValue(),
                        stdout = stdoutDeferred.await(),
                        stderr = stderrDeferred.await(),
                    )
                }
                Result.Success(finished)
            } catch (_: TimeoutCancellationException) {
                process.destroy()
                Result.Failure(
                    AppError.Unknown(
                        "Command timed out after ${timeoutMs}ms: ${command.firstOrNull()}",
                    ),
                )
            } catch (e: IOException) {
                Result.Failure(AppError.Unknown("Failed to read command output: ${e.message}", e))
            }
        }
    }
}
