package com.agentide.runtime.manager

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Runs real commands inside the local Linux runtime (v0.4.0).
 *
 * Every command — [ProcessTarget.RUNTIME_SHELL] and
 * [ProcessTarget.PROOT_DISTRO] alike — runs inside the Ubuntu
 * proot guest via [RuntimePaths.prootCommand]. The process
 * environment is built clean (see [buildEnvironment]): the
 * inherited Android JVM environment is cleared first, then the
 * proot variables are set, then the caller's additions (minus the
 * reserved proot keys). The host working directory is the rootfs
 * (proot chroots into it; the guest cwd comes from `-w`).
 *
 * Secrets are never put in argv (they go in the process
 * environment). For [ProcessTarget.PROOT_DISTRO] there used to be
 * no other channel (proot-distro did not inherit the host env, so
 * secrets went through `-e KEY=VALUE` args, visible in the process
 * list); plain proot DOES inherit the host environment into the
 * guest, so that leak is gone.
 */
@Singleton
class RuntimeProcessRunnerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    /** Lazy: [RuntimeManagerImpl] needs this runner, so a direct
     *  dependency would be a construction cycle. Only [isAvailable]
     *  reads through it. */
    private val runtimeManagerProvider: Provider<RuntimeManager>,
) : RuntimeProcessRunner {

    override fun isAvailable(): Boolean = try {
        runtimeManagerProvider.get().status.value.state == RuntimeState.READY
    } catch (_: Exception) {
        false
    }

    override suspend fun exec(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
        timeoutMs: Long,
    ): Result<ProcessResult> = withContext(Dispatchers.IO) {
        if (command.isEmpty()) {
            return@withContext Result.Failure(
                AppError.RuntimeUnavailable("Cannot run an empty command."),
            )
        }
        val argv = when (val resolved = resolveArgv(command, workingDirectory, env, target)) {
            is Result.Failure -> return@withContext resolved
            is Result.Success -> resolved.value
        }
        // The host working directory is the rootfs; proot chroots
        // into it and the guest cwd comes from `-w` (see
        // RuntimePaths.prootCommand).
        val workDir = RuntimePaths.rootfsDir(context)
        runProcess(argv, workDir, env, target, timeoutMs)
    }

    override suspend fun execStreaming(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
        timeoutMs: Long,
        onLine: (String) -> Unit,
    ): Result<ProcessResult> = withContext(Dispatchers.IO) {
        if (command.isEmpty()) {
            return@withContext Result.Failure(
                AppError.RuntimeUnavailable("Cannot run an empty command."),
            )
        }
        val argv = when (val resolved = resolveArgv(command, workingDirectory, env, target)) {
            is Result.Failure -> return@withContext resolved
            is Result.Success -> resolved.value
        }
        val workDir = RuntimePaths.rootfsDir(context)
        val process: Process
        try {
            process = startGuestProcess(argv, workDir, env)
        } catch (e: IOException) {
            return@withContext Result.Failure(
                AppError.RuntimeUnavailable("Could not start process: ${e.message}"),
            )
        } catch (e: SecurityException) {
            return@withContext Result.Failure(
                AppError.RuntimeUnavailable("Not allowed to start process: ${e.message}"),
            )
        }

        // Line readers on daemon threads: each line reaches onLine
        // as it arrives, and the full streams are still captured
        // for the returned ProcessResult.
        val stdoutBuilder = StringBuilder()
        val stderrBuilder = StringBuilder()
        val stdoutDone = CountDownLatch(1)
        val stderrDone = CountDownLatch(1)
        fun pump(stream: InputStream, builder: StringBuilder, done: CountDownLatch) {
            thread(isDaemon = true, name = "agentide-stream-pump") {
                try {
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            synchronized(builder) { builder.append(line).append('\n') }
                            runCatching { onLine(line) }
                        }
                    }
                } catch (_: IOException) {
                    // Child died mid-stream; the exit code below decides.
                } finally {
                    done.countDown()
                }
            }
        }
        pump(process.inputStream, stdoutBuilder, stdoutDone)
        pump(process.errorStream, stderrBuilder, stderrDone)

        val finished = ProcessCompat.waitFor(process, timeoutMs)
        if (!finished) {
            ProcessCompat.destroyForcibly(process)
            return@withContext Result.Failure(
                AppError.RuntimeUnavailable(
                    "Command timed out after ${timeoutMs}ms: ${argv.firstOrNull()}",
                ),
            )
        }
        // The streams close when the child exits; give the pumps a
        // moment to drain the last lines before capturing output.
        stdoutDone.await(5, TimeUnit.SECONDS)
        stderrDone.await(5, TimeUnit.SECONDS)
        val exitCode = try {
            process.exitValue()
        } catch (e: IllegalThreadStateException) {
            return@withContext Result.Failure(
                AppError.Unknown("Process exited but no exit code is available.", e),
            )
        }
        val stdout = synchronized(stdoutBuilder) { stdoutBuilder.toString() }
        val stderr = synchronized(stderrBuilder) { stderrBuilder.toString() }
        Result.Success(ProcessResult(exitCode, stdout, stderr))
    }

    override suspend fun startLongRunning(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
    ): Result<StartedProcess> = withContext(Dispatchers.IO) {
        if (command.isEmpty()) {
            return@withContext Result.Failure(
                AppError.RuntimeUnavailable("Cannot run an empty command."),
            )
        }
        val argv = when (val resolved = resolveArgv(command, workingDirectory, env, target)) {
            is Result.Failure -> return@withContext resolved
            is Result.Success -> resolved.value
        }
        val workDir = RuntimePaths.rootfsDir(context)
        try {
            val builder = ProcessBuilder(argv)
            builder.directory(workDir)
            builder.environment().clear()
            builder.environment().putAll(buildEnvironment(env))
            // No stdin for a server process; output goes to a log file
            // so the child never blocks on a full pipe.
            // ProcessBuilder.redirect* needs API 26 (minSdk 24): on
            // API 26+ use the redirect; below that, close stdin
            // (EOF, same as /dev/null) and pump both streams to the
            // log file on daemon threads.
            val logFile = logFileFor(command)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                redirectToFile(builder, logFile)
                val process = builder.start()
                Result.Success(ProcessHandle(process))
            } else {
                val process = builder.start()
                runCatching { process.outputStream.close() }
                pumpStreamsToFile(process, logFile)
                Result.Success(ProcessHandle(process))
            }
        } catch (e: IOException) {
            Result.Failure(
                AppError.RuntimeUnavailable(
                    "Could not start '${command.first()}': ${e.message}",
                ),
            )
        } catch (e: SecurityException) {
            Result.Failure(
                AppError.RuntimeUnavailable(
                    "Not allowed to start '${command.first()}': ${e.message}",
                ),
            )
        }
    }

    // ------------------------------------------------------------------
    // Command construction
    // ------------------------------------------------------------------

    /**
     * Builds the host-side argv for a command: the proot invocation
     * for the guest (both targets route identically since v0.4.0).
     * The guest reports its own errors (missing rootfs, seccomp,
     * unknown command) honestly through the process result — there
     * is no pre-flight tool lookup any more.
     */
    private fun resolveArgv(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
    ): Result<List<String>> {
        return Result.Success(
            RuntimePaths.prootCommand(context, command, workingDirectory),
        )
    }

    /**
     * Clean environment for a proot process: the proot variables
     * first, then the caller's additions — except the reserved
     * proot keys, which the caller must never override. Callers
     * must clear the builder's inherited environment before
     * putting this map in (Android JVM variables break proot's
     * fork+exec).
     */
    private fun buildEnvironment(callerEnv: Map<String, String>): Map<String, String> {
        val env = RuntimePaths.prootEnvironment(context).toMutableMap()
        for ((key, value) in callerEnv) {
            if (key !in RuntimePaths.RESERVED_ENV_KEYS) {
                env[key] = value
            }
        }
        return env
    }

    // ------------------------------------------------------------------
    // Process execution
    // ------------------------------------------------------------------

    private suspend fun runProcess(
        argv: List<String>,
        workDir: File?,
        env: Map<String, String>,
        target: ProcessTarget,
        timeoutMs: Long,
    ): Result<ProcessResult> {
        val process: Process
        try {
            process = startGuestProcess(argv, workDir, env)
        } catch (e: IOException) {
            return Result.Failure(
                AppError.RuntimeUnavailable("Could not start process: ${e.message}"),
            )
        } catch (e: SecurityException) {
            return Result.Failure(
                AppError.RuntimeUnavailable("Not allowed to start process: ${e.message}"),
            )
        }

        // Drain both streams concurrently so a chatty child can never
        // deadlock on a full pipe while we wait for it to exit.
        return kotlinx.coroutines.coroutineScope {
            val stdoutDeferred = async(Dispatchers.IO) {
                runCatching { process.inputStream.use { it.readBytes() } }
                    .getOrDefault(ByteArray(0))
            }
            val stderrDeferred = async(Dispatchers.IO) {
                runCatching { process.errorStream.use { it.readBytes() } }
                    .getOrDefault(ByteArray(0))
            }
            val finished = ProcessCompat.waitFor(process, timeoutMs)
            if (!finished) {
                ProcessCompat.destroyForcibly(process)
                stdoutDeferred.cancel()
                stderrDeferred.cancel()
                return@coroutineScope Result.Failure(
                    AppError.RuntimeUnavailable(
                        "Command timed out after ${timeoutMs}ms: ${argv.firstOrNull()}",
                    ),
                )
            }
            val exitCode = try {
                process.exitValue()
            } catch (e: IllegalThreadStateException) {
                return@coroutineScope Result.Failure(
                    AppError.Unknown("Process exited but no exit code is available.", e),
                )
            }
            val stdout = stdoutDeferred.await().toString(Charsets.UTF_8)
            val stderr = stderrDeferred.await().toString(Charsets.UTF_8)
            Result.Success(ProcessResult(exitCode, stdout, stderr))
        }
    }

    private fun logFileFor(command: List<String>): File {
        val logs = RuntimePaths.logsDir(context).apply { mkdirs() }
        val name = command.firstOrNull()
            ?.substringAfterLast('/')
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.ifBlank { "process" } ?: "process"
        return File(logs, "$name-${System.currentTimeMillis()}.log")
    }

    /**
     * Starts a guest process with the clean proot environment.
     * Shared by [runProcess] and [execStreaming]. Children never
     * read stdin (apt must never block on a prompt): redirectInput
     * needs API 26; below that, stdin is closed after start (EOF,
     * same as /dev/null).
     */
    private fun startGuestProcess(
        argv: List<String>,
        workDir: File?,
        env: Map<String, String>,
    ): Process {
        val builder = ProcessBuilder(argv)
        if (workDir != null) builder.directory(workDir)
        builder.environment().clear()
        builder.environment().putAll(buildEnvironment(env))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            redirectInputDevNull(builder)
        }
        builder.redirectErrorStream(false)
        val process = builder.start()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            runCatching { process.outputStream.close() }
        }
        return process
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    /**
     * API 26+ stdin redirection from /dev/null. Guarded by the
     * caller's SDK_INT check; the lint suppression is scoped here.
     */
    @SuppressLint("NewApi")
    private fun redirectInputDevNull(builder: ProcessBuilder) {
        builder.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
    }

    /**
     * API 26+ stream redirection: stdin from /dev/null, stdout and
     * stderr appended to [logFile]. Guarded by the caller's SDK_INT
     * check; the lint suppression is scoped to this method only.
     */
    @SuppressLint("NewApi")
    private fun redirectToFile(builder: ProcessBuilder, logFile: File) {
        builder.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        builder.redirectOutput(ProcessBuilder.Redirect.to(logFile))
        builder.redirectError(ProcessBuilder.Redirect.to(logFile))
    }

    /**
     * Pre-API-26 fallback for [redirectToFile]: stdin is closed by
     * the caller (EOF), and both output streams are pumped to
     * [logFile] on daemon threads so the child can never block on a
     * full pipe. Writes from the two pumps are serialised on one
     * lock; the file is closed once both streams reach EOF.
     */
    private fun pumpStreamsToFile(process: Process, logFile: File) {
        val out = try {
            FileOutputStream(logFile, true)
        } catch (_: IOException) {
            return
        }
        val lock = Any()
        val remaining = AtomicInteger(2)
        fun pump(input: InputStream) {
            thread(isDaemon = true, name = "agentide-log-pump") {
                val buffer = ByteArray(8192)
                try {
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        synchronized(lock) {
                            out.write(buffer, 0, n)
                            out.flush()
                        }
                    }
                } catch (_: IOException) {
                    // Child died or the log is gone; nothing to do.
                } finally {
                    runCatching { input.close() }
                    if (remaining.decrementAndGet() == 0) {
                        runCatching { out.close() }
                    }
                }
            }
        }
        pump(process.inputStream)
        pump(process.errorStream)
    }

    private class ProcessHandle(private val process: Process) : StartedProcess {
        override fun isAlive(): Boolean = ProcessCompat.isAlive(process)

        override suspend fun waitForExit(): Int = withContext(Dispatchers.IO) {
            process.waitFor()
        }

        override fun destroy() {
            process.destroy()
            if (!ProcessCompat.waitFor(process, DESTROY_GRACE_MS)) {
                ProcessCompat.destroyForcibly(process)
            }
        }
    }

    companion object {
        /** Grace period between SIGTERM and SIGKILL in [StartedProcess.destroy]. */
        const val DESTROY_GRACE_MS: Long = 5_000
    }
}

/**
 * [Process] APIs that only exist on API 26+ (`isAlive`,
 * `destroyForcibly`, `waitFor(timeout, unit)`), guarded for minSdk 24.
 * On API 24–25 the fallbacks use only APIs present since API 1
 * (`exitValue`, `destroy`, polling) — same behaviour, no crash.
 */
@SuppressLint("NewApi")
internal object ProcessCompat {

    fun isAlive(process: Process): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            process.isAlive
        } else {
            try {
                process.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }
    }

    fun destroyForcibly(process: Process) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            process.destroyForcibly()
        } else {
            // No SIGKILL API before API 26; SIGTERM is the best available.
            process.destroy()
        }
    }

    /** True when the process exited within [timeoutMs]. */
    fun waitFor(process: Process, timeoutMs: Long): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                process.exitValue()
                return true
            } catch (_: IllegalThreadStateException) {
                Thread.sleep(100)
            }
        }
        return try {
            process.exitValue()
            true
        } catch (_: IllegalThreadStateException) {
            false
        }
    }
}
