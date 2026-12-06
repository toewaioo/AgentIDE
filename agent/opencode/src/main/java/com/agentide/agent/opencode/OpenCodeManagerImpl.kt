package com.agentide.agent.opencode

import android.content.Context
import com.agentide.core.common.AppError
import com.agentide.core.common.PerformanceTuning
import com.agentide.core.common.Result
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.filesystem.PathValidator
import com.agentide.core.security.AuditLogger
import com.agentide.core.security.SecureStorage
import com.agentide.core.security.SecureStorageKeys
import com.agentide.runtime.manager.ProcessTarget
import com.agentide.runtime.manager.RuntimeConstants
import com.agentide.runtime.manager.RuntimeProcessRunner
import com.agentide.runtime.manager.StartedProcess
import dagger.hilt.android.qualifiers.ApplicationContext
import com.agentide.runtime.manager.RuntimeServiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the OpenCode server lifecycle (Phase 7).
 *
 * The server runs inside the proot Ubuntu distro as
 * `opencode serve --port 4096 --hostname 127.0.0.1` (loopback only),
 * with `OPENCODE_PASSWORD` from [SecureStorage] in its environment.
 * The password is never written to a file or a log.
 *
 * Verified against upstream (2026-11-29):
 * - `@opencode/cli` 2.4.2 exists on npm and is the `latest` dist-tag;
 *   install is `npm install -g @opencode/cli@2.4.2` (its postinstall
 *   downloads the native glibc ARM64 binary — hence proot).
 * - `opencode --version` prints `opencode v2.4.2` (leading `v` plus
 *   the program name), NOT a bare `2.4.2` — the version is extracted
 *   with a semver regex, not a prefix match.
 * - `opencode serve` accepts `--port` and `--hostname`
 *   (dev.opencode.ai/docs/cli/web); `--hostname 127.0.0.1` is the
 *   default, and `OPENCODE_PASSWORD` sets the fixed password.
 *   Basic auth user is always `opencode`; health is
 *   `GET http://127.0.0.1:4096/api/info`.
 * - proot shares the host network namespace, so the loopback address
 *   the server binds inside the distro is the same loopback the app
 *   polls from here — no port forwarding is involved.
 * - The npm path needs Node 18+ (Ubuntu 24.04's apt `nodejs` is
 *   18.19, which meets the floor). If a future `@opencode/cli`
 *   postinstall ever requires Node 20+, the npm step fails honestly
 *   and the fix is a NodeSource Node 22 LTS setup inside the distro.
 *
 * Health is verified with a small local OkHttp GET built inline.
 * [OpenCodeClient] is deliberately NOT injected here: its Hilt
 * binding is owned by another phase, and this manager must not
 * depend on it.
 */
@Singleton
class OpenCodeManagerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val runner: RuntimeProcessRunner,
    private val secureStorage: SecureStorage,
    private val keepAlive: RuntimeServiceController,
    private val auditLogger: AuditLogger,
    private val settingsRepository: SettingsRepository,
) : OpenCodeManager {

    private val lifecycleMutex = Mutex()
    private val supervisorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var supervisorJob: Job? = null
    private var supervisorRestarts = 0
    private var keepAliveHeld = false
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .writeTimeout(2, TimeUnit.SECONDS)
            .build()
    }

    private val _status = MutableStateFlow(
        OpenCodeServerStatus(OpenCodeServerState.NOT_INSTALLED),
    )
    override val status: StateFlow<OpenCodeServerStatus> = _status.asStateFlow()

    private var serverProcess: StartedProcess? = null
    private var currentDirectory: String? = null

    // ------------------------------------------------------------------
    // Detection / install
    // ------------------------------------------------------------------

    override suspend fun detectInstalled(): Result<String?> {
        return when (val raw = detectVersionRaw()) {
            is Result.Failure -> raw
            is Result.Success -> {
                val version = raw.value
                when {
                    version == null -> raw // status already NOT_INSTALLED
                    version == RuntimeConstants.OPENCODE_VERSION -> {
                        if (_status.value.state != OpenCodeServerState.RUNNING &&
                            _status.value.state != OpenCodeServerState.STARTING
                        ) {
                            _status.value = OpenCodeServerStatus(
                                OpenCodeServerState.STOPPED,
                                version = version,
                            )
                        }
                        raw
                    }
                    else -> Result.Failure(
                        AppError.AgentUnavailable(
                            "unexpected OpenCode version '$version' " +
                                "(expected ${RuntimeConstants.OPENCODE_VERSION})",
                        ),
                    )
                }
            }
        }
    }

    /**
     * Raw version probe: the parsed version (any), or null when the
     * binary is absent. Runner-level failures (runtime not READY,
     * proot missing/broken) are returned as Failures, NOT as null —
     * "not installed" must never mask a broken runtime.
     */
    private suspend fun detectVersionRaw(): Result<String?> {
        val run = runner.exec(
            command = listOf("opencode", "--version"),
            target = ProcessTarget.PROOT_DISTRO,
            timeoutMs = 30_000,
        )
        return when (run) {
            is Result.Failure -> run
            is Result.Success -> {
                if (run.value.exitCode != 0) {
                    val output = (run.value.stdout + "\n" + run.value.stderr).trim()
                    if (output.contains("not found", ignoreCase = true) ||
                        output.contains("No such file", ignoreCase = true)
                    ) {
                        _status.value = OpenCodeServerStatus(OpenCodeServerState.NOT_INSTALLED)
                        Result.Success(null)
                    } else {
                        Result.Failure(
                            AppError.AgentUnavailable(
                                "`opencode --version` failed " +
                                    "(exit ${run.value.exitCode}): ${output.take(300)}",
                            ),
                        )
                    }
                } else {
                    // `opencode v2.4.2` — the semver hides inside the line.
                    val version = VERSION_REGEX.find(run.value.stdout)?.value
                        ?: return Result.Failure(
                            AppError.AgentUnavailable(
                                "Could not parse an OpenCode version from: " +
                                    run.value.stdout.trim().take(100),
                            ),
                        )
                    Result.Success(version)
                }
            }
        }
    }

    override suspend fun install(): Result<String> {
        installMutex.withLock {
            return installLocked()
        }
    }

    private val installMutex = Mutex()

    /** Curl-based install (v0.8.3); npm is no longer used. */
    private val curlInstaller = OpenCodeCurlInstaller(runner)

    private suspend fun installLocked(): Result<String> {
        when (val detected = detectVersionRaw()) {
            is Result.Failure -> return detected
            is Result.Success -> {
                if (detected.value == RuntimeConstants.OPENCODE_VERSION) {
                    _status.value = OpenCodeServerStatus(
                        OpenCodeServerState.STOPPED,
                        version = detected.value,
                    )
                    return Result.Success(RuntimeConstants.OPENCODE_VERSION)
                }
            }
        }

        // Curl install (v0.8.3) — see OpenCodeCurlInstaller. npm is
        // out: it kept failing on Ko's phone, and the binary is
        // fetched straight from the GitHub release instead.
        return curlInstaller.install(RuntimeConstants.OPENCODE_VERSION) {
            detectInstalled()
        }
    }

    // ------------------------------------------------------------------
    // Server lifecycle
    // ------------------------------------------------------------------

    override suspend fun start(directory: String): Result<Unit> {
        lifecycleMutex.withLock {
            val result = startLocked(directory)
            if (result is Result.Success) {
                acquireKeepAlive()
                supervisorRestarts = 0
                startSupervisor()
            }
            auditLogger.log(
                "opencode.server.start",
                target = directory,
                result = if (result is Result.Success) "ok" else "failed",
                detail = (result as? Result.Failure)?.error?.message,
            )
            return result
        }
    }

    private suspend fun startLocked(directory: String): Result<Unit> {
        if (_status.value.state == OpenCodeServerState.RUNNING &&
            currentDirectory == directory &&
            serverProcess?.isAlive() == true
        ) {
            return Result.Success(Unit)
        }
        if (_status.value.state == OpenCodeServerState.RUNNING ||
            _status.value.state == OpenCodeServerState.STARTING
        ) {
            stopLocked()
        }
        val knownVersion = _status.value.version
        _status.value = OpenCodeServerStatus(
            OpenCodeServerState.STARTING,
            version = knownVersion,
        )

        val projectsRoot = File(context.filesDir, "projects")
        if (!PathValidator.isAbsoluteInsideWorkspace(projectsRoot, directory)) {
            val message = "Directory is outside the workspace: $directory"
            _status.value = OpenCodeServerStatus(
                OpenCodeServerState.FAILED,
                version = knownVersion,
                lastError = message,
            )
            return Result.Failure(AppError.InvalidPath(message))
        }
        if (!File(directory).isDirectory) {
            val message = "Project directory does not exist: $directory"
            _status.value = OpenCodeServerStatus(
                OpenCodeServerState.FAILED,
                version = knownVersion,
                lastError = message,
            )
            return Result.Failure(AppError.NotFound(message))
        }

        when (val detected = detectInstalled()) {
            is Result.Failure -> {
                _status.value = OpenCodeServerStatus(
                    OpenCodeServerState.FAILED,
                    version = knownVersion,
                    lastError = detected.error.message,
                )
                return detected
            }
            is Result.Success -> {
                if (detected.value == null) {
                    val message = "OpenCode is not installed. Install it before starting the server."
                    _status.value = OpenCodeServerStatus(
                        OpenCodeServerState.FAILED,
                        version = knownVersion,
                        lastError = message,
                    )
                    return Result.Failure(AppError.AgentUnavailable(message))
                }
            }
        }

        var password = secureStorage.get(SecureStorageKeys.OPENCODE_PASSWORD)
        if (password.isNullOrBlank()) {
            password = generatePassword()
            secureStorage.put(SecureStorageKeys.OPENCODE_PASSWORD, password)
        }

        val started = runner.startLongRunning(
            command = listOf(
                "opencode", "serve",
                "--port", OpenCodeServerStatus.DEFAULT_PORT.toString(),
                "--hostname", "127.0.0.1",
            ),
            workingDirectory = directory,
            env = mapOf("OPENCODE_PASSWORD" to password),
            target = ProcessTarget.PROOT_DISTRO,
        )
        when (started) {
            is Result.Failure -> {
                _status.value = OpenCodeServerStatus(
                    OpenCodeServerState.FAILED,
                    version = knownVersion,
                    lastError = started.error.message,
                )
                return started
            }
            is Result.Success -> {
                serverProcess = started.value
                currentDirectory = directory
            }
        }

        if (!pollHealth(password)) {
            serverProcess?.destroy()
            serverProcess = null
            currentDirectory = null
            val message = "OpenCode server did not respond on " +
                "http://127.0.0.1:${OpenCodeServerStatus.DEFAULT_PORT}/api/info within 30s."
            _status.value = OpenCodeServerStatus(
                OpenCodeServerState.FAILED,
                version = knownVersion,
                lastError = message,
            )
            return Result.Failure(AppError.AgentUnavailable(message))
        }

        _status.value = OpenCodeServerStatus(
            OpenCodeServerState.RUNNING,
            version = _status.value.version ?: RuntimeConstants.OPENCODE_VERSION,
        )
        return Result.Success(Unit)
    }

    /** Polls GET /api/info every 500 ms (up to 30 s) until HTTP 200. */
    private suspend fun pollHealth(password: String): Boolean {
        val deadline = System.currentTimeMillis() + SERVER_START_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (serverProcess?.isAlive() != true) return false
            if (probeInfo(password)) return true
            delay(HEALTH_POLL_INTERVAL_MS)
        }
        return probeInfo(password)
    }

    private suspend fun probeInfo(password: String): Boolean =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("http://127.0.0.1:${OpenCodeServerStatus.DEFAULT_PORT}/api/info")
                .header("Authorization", Credentials.basic(AUTH_USER, password))
                .get()
                .build()
            try {
                httpClient.newCall(request).execute().use { response ->
                    response.isSuccessful
                }
            } catch (_: Exception) {
                false
            }
        }

    override suspend fun stop(): Result<Unit> {
        lifecycleMutex.withLock {
            supervisorJob?.cancel()
            supervisorJob = null
            releaseKeepAlive()
            val result = stopLocked()
            auditLogger.log("opencode.server.stop")
            return result
        }
    }

    /** Process only: destroys the server process and marks STOPPED. */
    private suspend fun stopLocked(): Result<Unit> {
        val process = serverProcess
        serverProcess = null
        currentDirectory = null
        if (process != null) {
            withContext(Dispatchers.IO) { process.destroy() }
        }
        if (_status.value.state != OpenCodeServerState.NOT_INSTALLED) {
            _status.value = OpenCodeServerStatus(
                OpenCodeServerState.STOPPED,
                version = _status.value.version,
            )
        }
        return Result.Success(Unit)
    }

    override suspend fun restart(directory: String): Result<Unit> {
        lifecycleMutex.withLock {
            supervisorJob?.cancel()
            supervisorJob = null
            releaseKeepAlive()
            stopLocked()
            val result = startLocked(directory)
            if (result is Result.Success) {
                acquireKeepAlive()
                supervisorRestarts = 0
                startSupervisor()
            }
            return result
        }
    }

    /**
     * Supervisor-only restart: stops and starts the server process
     * without touching the supervisor job or the keep-alive (both
     * stay live across a supervised restart — the job that called
     * this must never cancel itself).
     */
    private suspend fun restartServer(directory: String): Result<Unit> {
        lifecycleMutex.withLock {
            stopLocked()
            return startLocked(directory)
        }
    }

    /**
     * Process supervision (Phase 12).
     *
     * While the server is RUNNING, polls the process every 2 s. An
     * unexpected exit triggers a bounded restart (max 3, backoff
     * 1 s / 2 s / 4 s) through [restartServer], which re-runs the
     * start path without touching the supervisor job itself. When
     * the restarts are exhausted — or a restart fails — the status
     * becomes FAILED with an honest reason and supervision stops.
     * A user-initiated [stop] cancels the job first, so a deliberate
     * stop is never "restarted".
     */
    private fun startSupervisor() {
        supervisorJob?.cancel()
        supervisorJob = supervisorScope.launch {
            // Performance profile decides the poll interval (Phase 13).
            val pollMs = runCatching {
                PerformanceTuning.supervisorPollMs(
                    settingsRepository.settings.first().performanceProfile,
                )
            }.getOrDefault(SUPERVISOR_POLL_MS)
            while (isActive) {
                delay(pollMs)
                val process = serverProcess
                if (_status.value.state != OpenCodeServerState.RUNNING) return@launch
                if (process != null && process.isAlive()) continue
                if (supervisorRestarts >= MAX_SUPERVISOR_RESTARTS) {
                    _status.value = OpenCodeServerStatus(
                        OpenCodeServerState.FAILED,
                        version = _status.value.version,
                        lastError = "OpenCode server exited unexpectedly and did not recover " +
                            "after $MAX_SUPERVISOR_RESTARTS restarts.",
                    )
                    auditLogger.log(
                        "opencode.server.supervision.exhausted",
                        result = "failed",
                        detail = "server exited unexpectedly; $MAX_SUPERVISOR_RESTARTS restarts failed",
                    )
                    return@launch
                }
                val backoff = SUPERVISOR_BACKOFF_MS shl supervisorRestarts
                supervisorRestarts++
                delay(backoff)
                val directory = currentDirectory ?: return@launch
                when (restartServer(directory)) {
                    is Result.Success -> Unit // keep polling the new process.
                    is Result.Failure -> return@launch // startLocked already set FAILED.
                }
            }
        }
    }

    private fun acquireKeepAlive() {
        if (!keepAliveHeld) {
            keepAliveHeld = true
            keepAlive.acquire()
        }
    }

    private fun releaseKeepAlive() {
        if (keepAliveHeld) {
            keepAliveHeld = false
            keepAlive.release()
        }
    }
    private fun generatePassword(): String {
        val random = SecureRandom()
        return buildString(PASSWORD_LENGTH) {
            repeat(PASSWORD_LENGTH) {
                append(PASSWORD_ALPHABET[random.nextInt(PASSWORD_ALPHABET.length)])
            }
        }
    }

    companion object {
        private const val AUTH_USER = "opencode"
        private const val PASSWORD_LENGTH = 32
        private const val PASSWORD_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private const val HEALTH_POLL_INTERVAL_MS: Long = 500
        private const val SERVER_START_TIMEOUT_MS: Long = 30_000
        private const val SUPERVISOR_POLL_MS: Long = 2_000
        private const val SUPERVISOR_BACKOFF_MS: Long = 1_000
        private const val MAX_SUPERVISOR_RESTARTS = 3

        /** Finds `2.4.2` inside `opencode v2.4.2`. */
        private val VERSION_REGEX = Regex("""\d+\.\d+\.\d+""")
    }
}
