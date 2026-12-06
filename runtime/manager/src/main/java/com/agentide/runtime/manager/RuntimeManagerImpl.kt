package com.agentide.runtime.manager

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.database.AgentIdeDatabase
import com.agentide.core.database.RuntimeInstallationDao
import com.agentide.core.database.RuntimeInstallationEntity
import com.agentide.core.security.AuditLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * proot + Ubuntu rootfs installer + lifecycle (v0.4.0).
 *
 * Install flow: prerequisites → migrate the projects directory
 * (v0.3.x kept it as a symlink into the old runtime home) →
 * download the ubuntu-base tarball (OkHttp, progress) → SHA-256
 * verify **before** extraction → extract to `<runtime>/rootfs`
 * (hand-written tar reader, [TarGzipExtractor]) → write
 * resolv.conf + create the /work bind target → proot smoke probe
 * (`echo proot-ok` inside the guest — this is where an Android
 * 15+ seccomp failure shows up) → `apt-get update` → `apt-get
 * install` initial packages → [verifyHealth].
 *
 * The install is RESUMABLE (v0.5.8): a verified tarball on disk
 * is reused with no download and no DOWNLOADING state, an
 * already-extracted rootfs (marker file) skips the re-extract —
 * which also preserves apt's downloaded .deb cache, so a retry
 * does not re-download the packages either. Only the steps that
 * have not succeeded yet actually run.
 *
 * The tarball is the one published by cdimage.ubuntu.com (see
 * [RuntimeConstants.ROOTFS_URL] / [RuntimeConstants.ROOTFS_SHA256],
 * verified 2026-11-29). The checksum is checked on every download;
 * a mismatch deletes the file and fails the install.
 *
 * `reset()` deletes the whole runtime directory. Since v0.4.0 the
 * project files live in `<filesDir>/projects` — a REAL directory,
 * outside the runtime — so reset no longer deletes the user's
 * projects (the v0.3.x footgun, where reset deleted them with the
 * runtime home, is gone).
 */
@Singleton
class RuntimeManagerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    db: AgentIdeDatabase,
    private val runner: RuntimeProcessRunner,
    private val auditLogger: AuditLogger,
) : RuntimeManager {

    private val dao: RuntimeInstallationDao = db.runtimeInstallationDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val installMutex = Mutex()
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val runtimeRoot: File get() = RuntimePaths.runtimeRoot(context)
    private val rootfsDir: File get() = RuntimePaths.rootfsDir(context)

    private val _status = MutableStateFlow(
        RuntimeStatus(
            state = RuntimeState.NOT_INSTALLED,
            runtimeRoot = runtimeRoot.absolutePath,
        ),
    )
    override val status: StateFlow<RuntimeStatus> = _status.asStateFlow()

    /** Set when the runtime first reaches READY; persisted with the state. */
    private var installedAtMs: Long? = null

    /**
     * The distro this install run is installing (v0.16.0). Set by
     * [install] before [runInstall]; the pipeline reads it
     * everywhere a distro fact is needed (tarball, packages,
     * marker, status). The persisted `prootDistro` is the
     * source of truth for an already-installed runtime.
     */
    private var installDistro: LinuxDistro = LinuxDistro.UBUNTU

    /**
     * Per-stage timings for the current install run (v0.17.0 —
     * Ko: the install is very slow, and guessing which stage
     * costs the time helps nobody). [beginStageTiming] resets
     * them at the start of [runInstall]; [recordStage] appends
     * one entry per completed stage and logs it; [fail] and the
     * success path persist the breakdown to
     * [RuntimePaths.installTimingsFile], which Settings shows —
     * so one screenshot of Settings names the slow stage.
     * Only the install thread touches these (all under the
     * install mutex); the timings file is the cross-thread
     * hand-off.
     */
    private val stageTimings = mutableListOf<Pair<String, Long>>()
    private var installStartedMs = 0L
    private var stageStartedMs = 0L

    /** Starts timing a fresh install run. */
    private fun beginStageTiming() {
        stageTimings.clear()
        installStartedMs = SystemClock.elapsedRealtime()
        stageStartedMs = installStartedMs
    }

    /** Records the time since the previous stage boundary (or the install start). */
    private fun recordStage(name: String) {
        val now = SystemClock.elapsedRealtime()
        val took = now - stageStartedMs
        stageTimings += name to took
        stageStartedMs = now
        Log.i(TAG, "Install stage $name took ${formatStageDuration(took)}")
    }

    /**
     * Writes the stage breakdown to the timings file
     * (best-effort; never fails the caller). Called on success
     * and from [fail], so a failed install still leaves its
     * partial timings behind.
     */
    private fun writeStageTimingsFile(success: Boolean, error: String?) {
        runCatching {
            val file = RuntimePaths.installTimingsFile(context)
            file.parentFile?.mkdirs()
            val total = SystemClock.elapsedRealtime() - installStartedMs
            val sb = StringBuilder()
            sb.append("AgentIDE install — ${installDistro.displayName} — ")
                .append(if (success) "SUCCESS" else "FAILED").append('\n')
            if (!success && error != null) {
                sb.append("Error: ").append(error.take(200)).append('\n')
            }
            for ((name, took) in stageTimings) {
                sb.append(name).append(": ").append(formatStageDuration(took)).append('\n')
            }
            sb.append("total: ").append(formatStageDuration(total)).append('\n')
            file.writeText(sb.toString())
        }.onFailure {
            Log.w(TAG, "Could not write install timings file", it)
        }
    }

    init {
        scope.launch { loadPersistedState() }
    }

    // ------------------------------------------------------------------
    // State persistence
    // ------------------------------------------------------------------

    private suspend fun loadPersistedState() {
        val entity = try {
            dao.get()
        } catch (e: Exception) {
            Log.e(TAG, "Could not load persisted runtime state", e)
            return
        } ?: return
        val state = try {
            RuntimeState.valueOf(entity.state)
        } catch (_: IllegalArgumentException) {
            RuntimeState.NOT_INSTALLED
        }
        installedAtMs = entity.installedAtMs
        val resumed = when (state) {
            // An install that was killed mid-flight never resumes as
            // "in progress" — it failed and must be retried.
            RuntimeState.DOWNLOADING,
            RuntimeState.EXTRACTING,
            RuntimeState.INITIALIZING,
            RuntimeState.UPDATING,
            -> RuntimeStatus(
                state = RuntimeState.FAILED,
                bootstrapVersion = entity.bootstrapVersion,
                prootDistro = entity.prootDistro,
                lastError = "Install was interrupted (app was killed). Retry the install.",
                runtimeRoot = runtimeRoot.absolutePath,
            )
            RuntimeState.READY -> {
                // The rootfs must actually exist; if app data was
                // cleared behind our back, do not claim READY.
                // The shell path is per distro (Alpine ships only
                // busybox sh; bash is installed as a package).
                val distro = LinuxDistro.fromProotDistro(entity.prootDistro)
                // v0.19.0: guestEntryExists, not isFile — Alpine's
                // shell is a symlink to absolute /bin/busybox,
                // which dangles on the host (see guestEntryExists).
                if (guestEntryExists(File(rootfsDir, distro.shellPath))) {
                    RuntimeStatus(
                        state = RuntimeState.READY,
                        bootstrapVersion = entity.bootstrapVersion,
                        prootDistro = entity.prootDistro,
                        runtimeRoot = runtimeRoot.absolutePath,
                    )
                } else {
                    RuntimeStatus(
                        state = RuntimeState.NOT_INSTALLED,
                        lastError = "Runtime files are missing; reinstall required.",
                        runtimeRoot = runtimeRoot.absolutePath,
                    )
                }
            }
            else -> RuntimeStatus(
                state = state,
                bootstrapVersion = entity.bootstrapVersion,
                prootDistro = entity.prootDistro,
                lastError = entity.lastError,
                runtimeRoot = runtimeRoot.absolutePath,
            )
        }
        _status.value = resumed
    }

    /** Sets the state and persists it. Use [updateProgress] for
     *  progress-only updates, which skip the Room write. */
    private suspend fun setStatus(newStatus: RuntimeStatus) {
        _status.value = newStatus
        try {
            dao.upsert(
                RuntimeInstallationEntity(
                    state = newStatus.state.name,
                    bootstrapVersion = newStatus.bootstrapVersion,
                    prootDistro = newStatus.prootDistro,
                    installedAtMs = installedAtMs,
                    lastError = newStatus.lastError,
                ),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not persist runtime state $newStatus", e)
        }
    }

    private fun updateProgress(state: RuntimeState, progress: Float) {
        val current = _status.value
        _status.value = current.copy(state = state, progress = progress)
    }

    private suspend fun fail(message: String): Result.Failure {
        writeStageTimingsFile(success = false, error = message)
        setStatus(
            _status.value.copy(
                state = RuntimeState.FAILED,
                progress = null,
                lastError = message,
            ),
        )
        Log.e(TAG, "Runtime install failed: $message")
        return Result.Failure(AppError.RuntimeUnavailable(message))
    }

    // ------------------------------------------------------------------
    // RuntimeManager
    // ------------------------------------------------------------------

    override suspend fun checkPrerequisites(): Result<Unit> =
        withContext(Dispatchers.IO) {
            val failures = mutableListOf<String>()
            if (RuntimeConstants.SUPPORTED_ABI !in Build.SUPPORTED_ABIS) {
                failures += "CPU ABI is ${Build.SUPPORTED_ABIS.joinToString()} " +
                    "— ${RuntimeConstants.SUPPORTED_ABI} (arm64-v8a) is required"
            }
            if (Build.VERSION.SDK_INT < RuntimeConstants.MIN_ANDROID_SDK) {
                failures += "Android SDK ${Build.VERSION.SDK_INT} is below the minimum " +
                    RuntimeConstants.MIN_ANDROID_SDK
            }
            val freeBytes = try {
                StatFs(context.filesDir.absolutePath).availableBytes
            } catch (e: Exception) {
                Log.e(TAG, "Could not determine free storage", e)
                -1L
            }
            if (freeBytes < 0) {
                failures += "Could not determine free storage"
            } else if (freeBytes < RuntimeConstants.MIN_FREE_BYTES) {
                failures += "Free storage is ${freeBytes / 1024 / 1024} MiB, " +
                    "below the required ${RuntimeConstants.MIN_FREE_BYTES / 1024 / 1024} MiB"
            }
            if (failures.isEmpty()) {
                Result.Success(Unit)
            } else {
                Result.Failure(
                    AppError.RuntimeUnavailable(
                        "Prerequisite check failed: ${failures.joinToString("; ")}",
                    ),
                )
            }
        }

    override suspend fun install(distro: LinuxDistro): Result<Unit> {
        installMutex.withLock {
            installDistro = distro
            auditLogger.log("runtime.install.start")
            val result = runInstall()
            auditLogger.log(
                "runtime.install.finish",
                result = if (result is Result.Success) "ok" else "failed",
                detail = (result as? Result.Failure)?.error?.message,
            )
            return result
        }
    }

    private suspend fun runInstall(): Result<Unit> = withContext(Dispatchers.IO) {
        if (_status.value.state == RuntimeState.READY) {
            return@withContext Result.Success(Unit)
        }
        // v0.17.0: time the install per stage, so Ko's "very
        // slow" has a measured answer instead of a guess.
        beginStageTiming()
        when (val pre = checkPrerequisites()) {
            is Result.Failure -> return@withContext fail(pre.error.message)
            is Result.Success -> Unit
        }
        if (installDistro.rootfsSha256.isBlank()) {
            // Never download from an unverified source. This is a
            // hard stop, not a warning — see RuntimeConstants.
            return@withContext fail(
                "Rootfs checksum not verified — install blocked. " +
                    "Pin a verified SHA-256 in RuntimeConstants first.",
            )
        }

        // 0. Projects directory: v0.3.x kept `<filesDir>/projects` as
        //    a symlink into the old runtime home. Since v0.4.0 it is
        //    a real directory; convert it (moving the files) before
        //    the old runtime is touched, so no project is ever lost.
        when (val migrated = ensureProjectsDirReal()) {
            is Result.Failure -> return@withContext fail(migrated.error.message)
            is Result.Success -> Unit
        }
        recordStage("projects-dir")

        // 1. Download — RESUMABLE (v0.5.8, Ko: "တစ်ခါဒေါင်းပြီးရင်
        //    ပြန်မဒေါင်းချင်ဘူး"). A verified tarball already on
        //    disk (filesDir, or restored from the Downloads
        //    cache) is reused with NO network and NO "Downloading"
        //    state in the UI — the DOWNLOADING state is only
        //    entered when a real download is about to happen.
        if (!hasVerifiedTarball(installDistro)) {
            setStatus(
                RuntimeStatus(
                    state = RuntimeState.DOWNLOADING,
                    progress = 0f,
                    runtimeRoot = runtimeRoot.absolutePath,
                    stepStartedAtMs = System.currentTimeMillis(),
                ),
            )
        }
        val tarball = when (val downloaded = downloadRootfs(installDistro)) {
            is Result.Failure -> return@withContext fail(downloaded.error.message)
            is Result.Success -> downloaded.value
        }
        recordStage("download")

        // 2. Verify hash BEFORE extraction ----------------------------
        val actualSha = try {
            sha256Hex(tarball)
        } catch (e: Exception) {
            return@withContext fail("Could not hash the downloaded rootfs: ${e.message}")
        }
        if (!actualSha.equals(installDistro.rootfsSha256, ignoreCase = true)) {
            tarball.delete()
            return@withContext fail(
                "Rootfs SHA-256 mismatch: expected " +
                    "${installDistro.rootfsSha256}, got $actualSha. " +
                    "The download was deleted and nothing was extracted.",
            )
        }
        // Cache a copy in public Downloads (v0.5.2): uninstalls wipe
        // filesDir, so without this every reinstall re-downloads the
        // tarball. Best-effort — a failure here never fails
        // the install. MediaStore Downloads needs API 29+ (see
        // RootfsDownloadCache).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            RootfsDownloadCache.save(context, tarball, installDistro)
        ) {
            Log.i(TAG, "Rootfs tarball cached in Downloads for future reinstalls.")
        }
        recordStage("verify")

        // 3. Extract — RESUMABLE (v0.5.8). Skipped entirely when
        //    the rootfs is already extracted for this distro and
        //    version (marker file, see RuntimePaths). Re-extracting
        //    on every retry was the hidden cost: it wiped the
        //    package cache, so a retry re-downloaded all the
        //    packages as well as re-writing the whole rootfs.
        //    Switching distros re-extracts by design: the marker
        //    content is the distro's rootfs version, and the two
        //    distros share one rootfs directory.
        if (isRootfsExtracted(installDistro)) {
            Log.i(TAG, "Rootfs already extracted for ${installDistro.rootfsVersion}; skipping extraction.")
        } else {
            setStatus(
                RuntimeStatus(
                    state = RuntimeState.EXTRACTING,
                    progress = 0f,
                    runtimeRoot = runtimeRoot.absolutePath,
                    stepStartedAtMs = System.currentTimeMillis(),
                ),
            )
            when (val extracted = extractRootfs(tarball)) {
                is Result.Failure -> return@withContext fail(extracted.error.message)
                is Result.Success -> Unit
            }
            when (val prepared = prepareGuest(installDistro)) {
                is Result.Failure -> return@withContext fail(prepared.error.message)
                is Result.Success -> Unit
            }
        }
        recordStage("extract")

        // 4. proot smoke probe: the guest must actually start before
        //    apt is attempted. This is where an Android 15+ seccomp
        //    failure (proot killed with SIGSYS) or a W^X problem
        //    shows up — the message says which mechanism failed
        //    instead of leaving apt-get to fail cryptically.
        //    Pre-check (v0.5.1): the proot binaries must exist as
        //    real files in nativeLibraryDir. With AGP 9's default
        //    extractNativeLibs=false they stay inside the APK and
        //    execve fails with ENOENT — check first so the error
        //    names the cause instead of surfacing a raw ENOENT.
        val prootBinary = RuntimePaths.prootBinary(context)
        val prootLoader = RuntimePaths.prootLoader(context)
        if (!prootBinary.isFile || !prootLoader.isFile) {
            return@withContext fail(
                "The proot binaries were not extracted from the APK " +
                    "(${prootBinary.absolutePath} missing). Reinstall " +
                    "the APK — this build may have been packaged " +
                    "without legacy native-library extraction.",
            )
        }
        when (val probe = runner.exec(
            command = listOf("echo", "proot-ok"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = 60_000,
        )) {
            is Result.Failure -> return@withContext fail(
                "The ${installDistro.displayName} guest could not start " +
                    "(${probe.error.message}). The phone refused to run " +
                    "proot — please report this exact message with your " +
                    "Android version.",
            )
            is Result.Success -> {
                if (probe.value.exitCode != 0 || !probe.value.stdout.contains("proot-ok")) {
                    // v0.12.1: on a fresh reinstall the probe died
                    // with exit 182 and NO output at all — neither
                    // proot nor the guest printed anything, so the
                    // bare exit code cannot say WHY. Diagnose where
                    // it breaks (does proot itself run? are the
                    // guest files there? which Android?) and put the
                    // findings in the error, so the wizard shows the
                    // real cause instead of a bare code.
                    val raw = (probe.value.stderr.ifBlank { probe.value.stdout }).trim()
                    val diagnosis = diagnoseSmokeFailure()
                    Log.e(
                        TAG,
                        "Proot smoke probe failed (exit ${probe.value.exitCode}): $diagnosis",
                    )
                    return@withContext fail(
                        "Proot smoke test failed (exit ${probe.value.exitCode}). $diagnosis" +
                            (if (raw.isNotEmpty()) "\nproot said: ${raw.take(300)}" else ""),
                    )
                }
            }
        }

        recordStage("probe")

        // 5. Initialise: install the base packages with the
        //    distro's package manager (apt on Ubuntu, apk on
        //    Alpine — v0.16.0). --------------------------------------
        setStatus(
            RuntimeStatus(
                state = RuntimeState.INITIALIZING,
                progress = null,
                bootstrapVersion = installDistro.rootfsVersion,
                runtimeRoot = runtimeRoot.absolutePath,
                stepStartedAtMs = System.currentTimeMillis(),
            ),
        )
        when (val installed = when (installDistro) {
            LinuxDistro.UBUNTU -> streamAptInstallGroups(
                installDistro.packageGroups,
                updateFirst = true,
            )
            LinuxDistro.ALPINE -> streamApkInstallGroups(
                installDistro.packageGroups,
                updateFirst = true,
            )
        }) {
            is Result.Failure -> return@withContext fail(installed.error.message)
            is Result.Success -> Unit
        }
        recordStage("packages")
        // Alpine only (v0.16.0): the php84 package provides only
        // /usr/bin/php84 — symlink it so `php` works everywhere
        // (terminal, LSP, scripts) the way it does on Ubuntu.
        if (installDistro == LinuxDistro.ALPINE) phpSymlinkBestEffort()

        // 5b. Clean the package cache (v0.5.3, Ko asked how many
        // MB the install uses): the package install leaves every
        // downloaded package in the cache — several hundred MB
        // for this package set on Ubuntu. Cleaning deletes them;
        // the installed packages are unaffected and the manager
        // re-downloads a package only if it is ever reinstalled.
        // Best effort: a failure here never fails the install.
        if (installDistro == LinuxDistro.UBUNTU) {
            aptCleanBestEffort()
        } else {
            apkCacheCleanBestEffort()
        }
        recordStage("clean")

        // 6. Health check ----------------------------------------------
        when (val health = verifyHealth()) {
            is Result.Failure -> return@withContext fail(health.error.message)
            is Result.Success -> Unit
        }
        recordStage("health")

        installedAtMs = System.currentTimeMillis()
        setStatus(
            RuntimeStatus(
                state = RuntimeState.READY,
                bootstrapVersion = installDistro.rootfsVersion,
                prootDistro = installDistro.prootDistro,
                runtimeRoot = runtimeRoot.absolutePath,
            ),
        )
        writeStageTimingsFile(success = true, error = null)
        Result.Success(Unit)
    }

    override suspend fun verifyHealth(): Result<Unit> = withContext(Dispatchers.IO) {
        val failures = mutableListOf<String>()
        for (tool in HEALTH_CHECK_TOOLS) {
            when (val path = toolPath(tool)) {
                is Result.Failure -> failures += "'$tool': ${path.error.message}"
                is Result.Success -> {
                    when (val run = runner.exec(
                        command = listOf(tool, "--version"),
                        target = ProcessTarget.RUNTIME_SHELL,
                        timeoutMs = 30_000,
                    )) {
                        is Result.Failure -> failures += "'$tool --version': ${run.error.message}"
                        is Result.Success -> {
                            if (run.value.exitCode != 0) {
                                failures += "'$tool --version' exited ${run.value.exitCode}: " +
                                    run.value.stderr.trim().take(200)
                            } else if (run.value.stdout.isBlank()) {
                                failures += "'$tool --version' printed nothing"
                            }
                        }
                    }
                }
            }
        }
        if (failures.isEmpty()) {
            Result.Success(Unit)
        } else {
            Result.Failure(
                AppError.RuntimeUnavailable(
                    "Runtime health check failed: ${failures.joinToString("; ")}",
                ),
            )
        }
    }

    /**
     * Grouped apt install (v0.5.7).
     *
     * One `apt-get install` per group, in order. A dpkg failure
     * now names the group that failed (see [installFailureMessage])
     * instead of hiding inside one giant install, and only that
     * group is retried. The full streamed apt output is also
     * written to `<runtime>/logs/<logPrefix>-<epochMs>.log`
     * (best-effort) so a failure can be diagnosed after the fact.
     *
     * Hardening, all learned from Ko's round-8 failure
     * (`dpkg returned an error code (2)`, no package named):
     * - `apt-get install` runs with `--no-install-recommends`:
     *   a minimal container-style install. Recommended packages
     *   (man pages, `less`, …) bring extra maintainer scripts
     *   that are the usual postinst-failure suspects under
     *   proot, and nothing in the default set needs them.
     *   (`git` without `less` falls back to no pager; Ko can
     *   install `less` manually.)
     * - `dpkg --configure -a` runs (best-effort) after the
     *   update: the ubuntu-base tarball may ship a package in a
     *   half-configured state, and configuring it first is
     *   cheaper than failing the install on it.
     * - On a group failure: `dpkg --configure -a`, then retry
     *   that group once. A transient dpkg state heals; a
     *   deterministic postinst failure fails again with the
     *   fresh log tail naming the package.
     */
    private suspend fun streamAptInstallGroups(
        groups: List<List<String>>,
        updateFirst: Boolean,
        logPrefix: String = "apt-bootstrap",
        labelGroups: Boolean = true,
    ): Result<Unit> {
        val aptTracker = AptProgressTracker()
        val aptEmitLock = Any()
        var aptLastEmitMs = 0L
        fun emitAptProgress(force: Boolean = false) {
            val now = System.currentTimeMillis()
            synchronized(aptEmitLock) {
                if (!force && now - aptLastEmitMs < 250) return
                aptLastEmitMs = now
                val snap = aptTracker.snapshot()
                val current = _status.value
                _status.value = current.copy(
                    progress = snap.progress,
                    detail = snap.currentLine.ifBlank { null },
                    logLines = snap.logLines,
                    donePackages = snap.donePackages,
                    totalPackages = snap.totalPackages,
                )
            }
        }
        // Full apt log, best-effort: the streamed lines are the
        // only record that names the failing package (round 8).
        val logWriterLock = Any()
        val logWriter = runCatching {
            val logs = RuntimePaths.logsDir(context).apply { mkdirs() }
            File(logs, "$logPrefix-${System.currentTimeMillis()}.log")
                .bufferedWriter(Charsets.UTF_8)
        }.onFailure { Log.w(TAG, "Could not open apt log file", it) }.getOrNull()
        val onAptLine: (String) -> Unit = { line ->
            synchronized(logWriterLock) {
                runCatching {
                    logWriter?.append(line)?.append('\n')?.flush()
                }
            }
            aptTracker.onLine(line)
            emitAptProgress()
        }
        try {
            if (updateFirst) {
                when (val updated = runAptUpdate(aptTracker, onAptLine)) {
                    is Result.Failure -> return updated
                    is Result.Success -> emitAptProgress(force = true)
                }
                // Half-configured packages shipped in the base
                // image fail the install later; configure them
                // first. Best-effort — a failure here never fails
                // the install on its own.
                dpkgConfigureBestEffort()
            }
            for ((index, group) in groups.withIndex()) {
                val groupLabel = if (labelGroups) {
                    "group ${index + 1}/${groups.size}: ${group.joinToString(" ")}"
                } else {
                    null
                }
                if (groupLabel != null) {
                    // Lands in the live log, the progress detail
                    // and the persisted log file alike.
                    onAptLine("Installing $groupLabel")
                }
                when (val installed = runAptInstallOnce(group, groupLabel, aptTracker, onAptLine)) {
                    is Result.Success -> Unit
                    is Result.Failure -> {
                        // One recovery attempt for a failed group
                        // (v0.5.7 + v0.5.9): re-configure any
                        // half-configured package, fix broken
                        // installs (`apt-get install -f` — the
                        // exact repair for an interrupted dpkg,
                        // e.g. Ko's round-9 half-unpacked
                        // libapt-pkg), then retry only this group.
                        Log.w(TAG, "apt group failed, repairing and retrying once: $groupLabel")
                        dpkgConfigureBestEffort()
                        aptFixBrokenBestEffort(aptTracker, onAptLine)
                        when (val retried = runAptInstallOnce(group, groupLabel, aptTracker, onAptLine)) {
                            is Result.Success -> Unit
                            is Result.Failure -> return retried
                        }
                    }
                }
            }
            aptTracker.markDone()
            emitAptProgress(force = true)
            return Result.Success(Unit)
        } finally {
            runCatching { logWriter?.close() }
        }
    }

    /** One `apt-get update`, streamed; failure carries the log tail. */
    private suspend fun runAptUpdate(
        tracker: AptProgressTracker,
        onLine: (String) -> Unit,
    ): Result<Unit> {
        when (val updated = runner.execStreaming(
            command = listOf("apt-get", "update"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = PACKAGE_UPDATE_TIMEOUT_MS,
            onLine = onLine,
        )) {
            is Result.Failure -> return Result.Failure(updated.error)
            is Result.Success -> {
                if (updated.value.exitCode != 0) {
                    return Result.Failure(
                        AppError.RuntimeUnavailable(
                            installFailureMessage(
                                commandLabel = "`apt-get update`",
                                exitCode = updated.value.exitCode,
                                groupLabel = null,
                                logTail = tracker.snapshot().logLines,
                                stderr = updated.value.stderr,
                            ),
                        ),
                    )
                }
            }
        }
        return Result.Success(Unit)
    }

    /** One `apt-get install` for a single group, streamed. */
    private suspend fun runAptInstallOnce(
        packages: List<String>,
        groupLabel: String?,
        tracker: AptProgressTracker,
        onLine: (String) -> Unit,
    ): Result<Unit> {
        when (val installed = runner.execStreaming(
            command = listOf(
                "apt-get", "install", "-y", "--no-install-recommends",
            ) + packages,
            env = mapOf("DEBIAN_FRONTEND" to "noninteractive"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = PACKAGE_INSTALL_TIMEOUT_MS,
            onLine = onLine,
        )) {
            is Result.Failure -> return Result.Failure(installed.error)
            is Result.Success -> {
                if (installed.value.exitCode != 0) {
                    return Result.Failure(
                        AppError.RuntimeUnavailable(
                            installFailureMessage(
                                commandLabel = "`apt-get install`",
                                exitCode = installed.value.exitCode,
                                groupLabel = groupLabel,
                                logTail = tracker.snapshot().logLines,
                                stderr = installed.value.stderr,
                            ),
                        ),
                    )
                }
            }
        }
        return Result.Success(Unit)
    }

    /** Best-effort `apt-get install -f -y`: repairs a dpkg state
     *  interrupted mid-unpack (v0.5.9, Ko's round-9 half-unpacked
     *  libapt-pkg). Returns true when it exited 0; never fails
     *  the caller. Streams into the shared tracker/log. */
    private suspend fun aptFixBrokenBestEffort(
        tracker: AptProgressTracker,
        onLine: (String) -> Unit,
    ): Boolean {
        onLine("Repairing interrupted packages (apt-get install -f)…")
        return when (val fixed = runner.execStreaming(
            command = listOf("apt-get", "install", "-f", "-y", "--no-install-recommends"),
            env = mapOf("DEBIAN_FRONTEND" to "noninteractive"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = PACKAGE_INSTALL_TIMEOUT_MS,
            onLine = onLine,
        )) {
            is Result.Failure -> {
                Log.w(TAG, "apt-get install -f failed: ${fixed.error.message}")
                false
            }
            is Result.Success -> {
                if (fixed.value.exitCode != 0) {
                    Log.w(
                        TAG,
                        "apt-get install -f exited ${fixed.value.exitCode}: " +
                            installFailureMessage(
                                commandLabel = "`apt-get install -f`",
                                exitCode = fixed.value.exitCode,
                                groupLabel = null,
                                logTail = tracker.snapshot().logLines,
                                stderr = fixed.value.stderr,
                            ).take(500),
                    )
                    false
                } else {
                    true
                }
            }
        }
    }

    /** Best-effort `dpkg --configure -a`: finishes configuring
     *  half-configured packages. Returns true when it exited 0. */
    private suspend fun dpkgConfigureBestEffort(): Boolean {
        return when (val configured = runner.exec(
            command = listOf("dpkg", "--configure", "-a"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = DPKG_CONFIGURE_TIMEOUT_MS,
        )) {
            is Result.Failure -> {
                Log.w(TAG, "dpkg --configure -a failed: ${configured.error.message}")
                false
            }
            is Result.Success -> {
                if (configured.value.exitCode != 0) {
                    Log.w(TAG, "dpkg --configure -a exited ${configured.value.exitCode}")
                    false
                } else {
                    true
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // apk install (Alpine, v0.16.0) — mirrors the apt machinery
    // above, with the same progress shape. apk's differences:
    // - No dpkg, so no `dpkg --configure -a` and no `-f` repair:
    //   a failed group is retried once after a best-effort
    //   `apk fix` (re-installs packages with modified files).
    // - No `--no-install-recommends` flag: apk installs no
    //   recommended packages by default.
    // - Progress comes from `(n/m) Installing pkg (ver)` lines;
    //   the total is known as soon as the first one appears.
    // ------------------------------------------------------------------

    /** Grouped apk install (v0.16.0) — one `apk add` per group, in order. */
    private suspend fun streamApkInstallGroups(
        groups: List<List<String>>,
        updateFirst: Boolean,
        logPrefix: String = "apk-bootstrap",
        labelGroups: Boolean = true,
    ): Result<Unit> {
        val apkTracker = ApkProgressTracker()
        val apkEmitLock = Any()
        var apkLastEmitMs = 0L
        fun emitApkProgress(force: Boolean = false) {
            val now = System.currentTimeMillis()
            synchronized(apkEmitLock) {
                if (!force && now - apkLastEmitMs < 250) return
                apkLastEmitMs = now
                val snap = apkTracker.snapshot()
                val current = _status.value
                _status.value = current.copy(
                    progress = snap.progress,
                    detail = snap.currentLine.ifBlank { null },
                    logLines = snap.logLines,
                    donePackages = snap.donePackages,
                    totalPackages = snap.totalPackages,
                )
            }
        }
        // Full apk log, best-effort: the streamed lines are the
        // only record that names the failing package.
        val logWriterLock = Any()
        val logWriter = runCatching {
            val logs = RuntimePaths.logsDir(context).apply { mkdirs() }
            File(logs, "$logPrefix-${System.currentTimeMillis()}.log")
                .bufferedWriter(Charsets.UTF_8)
        }.onFailure { Log.w(TAG, "Could not open apk log file", it) }.getOrNull()
        val onApkLine: (String) -> Unit = { line ->
            synchronized(logWriterLock) {
                runCatching {
                    logWriter?.append(line)?.append('\n')?.flush()
                }
            }
            apkTracker.onLine(line)
            emitApkProgress()
        }
        try {
            if (updateFirst) {
                when (val updated = runApkUpdate(apkTracker, onApkLine)) {
                    is Result.Failure -> return updated
                    is Result.Success -> emitApkProgress(force = true)
                }
            }
            for ((index, group) in groups.withIndex()) {
                val groupLabel = if (labelGroups) {
                    "group ${index + 1}/${groups.size}: ${group.joinToString(" ")}"
                } else {
                    null
                }
                if (groupLabel != null) {
                    // Lands in the live log, the progress detail
                    // and the persisted log file alike.
                    onApkLine("Installing $groupLabel")
                }
                when (val installed = runApkAddOnce(group, groupLabel, apkTracker, onApkLine)) {
                    is Result.Success -> Unit
                    is Result.Failure -> {
                        // One retry for a failed group: a
                        // best-effort `apk fix` first (re-installs
                        // packages with modified files), then only
                        // this group again. A transient failure
                        // heals; a deterministic one fails again
                        // with the fresh log tail naming the package.
                        Log.w(TAG, "apk group failed, fixing and retrying once: $groupLabel")
                        apkFixBestEffort(apkTracker, onApkLine)
                        when (val retried = runApkAddOnce(group, groupLabel, apkTracker, onApkLine)) {
                            is Result.Success -> Unit
                            is Result.Failure -> return retried
                        }
                    }
                }
            }
            apkTracker.markDone()
            emitApkProgress(force = true)
            return Result.Success(Unit)
        } finally {
            runCatching { logWriter?.close() }
        }
    }

    /** One `apk update`, streamed; failure carries the log tail. */
    private suspend fun runApkUpdate(
        tracker: ApkProgressTracker,
        onLine: (String) -> Unit,
    ): Result<Unit> {
        when (val updated = runner.execStreaming(
            command = listOf("apk", "update"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = PACKAGE_UPDATE_TIMEOUT_MS,
            onLine = onLine,
        )) {
            is Result.Failure -> return Result.Failure(updated.error)
            is Result.Success -> {
                if (updated.value.exitCode != 0) {
                    return Result.Failure(
                        AppError.RuntimeUnavailable(
                            installFailureMessage(
                                commandLabel = "`apk update`",
                                exitCode = updated.value.exitCode,
                                groupLabel = null,
                                logTail = tracker.snapshot().logLines,
                                stderr = updated.value.stderr,
                            ),
                        ),
                    )
                }
            }
        }
        return Result.Success(Unit)
    }

    /** One `apk add` for a single group, streamed. */
    private suspend fun runApkAddOnce(
        packages: List<String>,
        groupLabel: String?,
        tracker: ApkProgressTracker,
        onLine: (String) -> Unit,
    ): Result<Unit> {
        when (val installed = runner.execStreaming(
            command = listOf("apk", "add") + packages,
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = PACKAGE_INSTALL_TIMEOUT_MS,
            onLine = onLine,
        )) {
            is Result.Failure -> return Result.Failure(installed.error)
            is Result.Success -> {
                if (installed.value.exitCode != 0) {
                    return Result.Failure(
                        AppError.RuntimeUnavailable(
                            installFailureMessage(
                                commandLabel = "`apk add`",
                                exitCode = installed.value.exitCode,
                                groupLabel = groupLabel,
                                logTail = tracker.snapshot().logLines,
                                stderr = installed.value.stderr,
                            ),
                        ),
                    )
                }
            }
        }
        return Result.Success(Unit)
    }

    /** Best-effort `apk fix`: re-installs packages with modified
     *  files. Returns true when it exited 0; never fails the
     *  caller. Streams into the shared tracker/log. */
    private suspend fun apkFixBestEffort(
        tracker: ApkProgressTracker,
        onLine: (String) -> Unit,
    ): Boolean {
        onLine("Repairing packages (apk fix)…")
        return when (val fixed = runner.execStreaming(
            command = listOf("apk", "fix"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = PACKAGE_INSTALL_TIMEOUT_MS,
            onLine = onLine,
        )) {
            is Result.Failure -> {
                Log.w(TAG, "apk fix failed: ${fixed.error.message}")
                false
            }
            is Result.Success -> {
                if (fixed.value.exitCode != 0) {
                    Log.w(
                        TAG,
                        "apk fix exited ${fixed.value.exitCode}: " +
                            installFailureMessage(
                                commandLabel = "`apk fix`",
                                exitCode = fixed.value.exitCode,
                                groupLabel = null,
                                logTail = tracker.snapshot().logLines,
                                stderr = fixed.value.stderr,
                            ).take(500),
                    )
                    false
                } else {
                    true
                }
            }
        }
    }

    /** Best-effort `apk cache clean`: deletes the downloaded
     *  .apk cache; never fails the caller. */
    private suspend fun apkCacheCleanBestEffort() {
        when (val cleaned = runner.exec(
            command = listOf("apk", "cache", "clean"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = 60_000,
        )) {
            is Result.Failure -> Log.w(TAG, "apk cache clean failed: ${cleaned.error.message}")
            is Result.Success -> {
                if (cleaned.value.exitCode != 0) {
                    Log.w(TAG, "apk cache clean exited ${cleaned.value.exitCode}")
                }
            }
        }
    }

    /**
     * Best-effort `ln -sf /usr/bin/php84 /usr/bin/php` (Alpine,
     * v0.16.0): the php84 package provides only `/usr/bin/php84`,
     * so without this `php` is not on PATH the way it is on
     * Ubuntu. Never fails the caller.
     */
    private suspend fun phpSymlinkBestEffort() {
        when (val linked = runner.exec(
            command = listOf("ln", "-sf", "/usr/bin/php84", "/usr/bin/php"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = 30_000,
        )) {
            is Result.Failure -> Log.w(TAG, "php symlink failed: ${linked.error.message}")
            is Result.Success -> {
                if (linked.value.exitCode != 0) {
                    Log.w(TAG, "php symlink exited ${linked.value.exitCode}")
                }
            }
        }
    }

    /** Best-effort `apt-get clean`: deletes the downloaded .deb
     *  cache (several hundred MB); never fails the caller. */
    private suspend fun aptCleanBestEffort() {
        when (val cleaned = runner.exec(
            command = listOf("apt-get", "clean"),
            target = ProcessTarget.RUNTIME_SHELL,
            timeoutMs = 60_000,
        )) {
            is Result.Failure -> Log.w(TAG, "apt-get clean failed: ${cleaned.error.message}")
            is Result.Success -> {
                if (cleaned.value.exitCode != 0) {
                    Log.w(TAG, "apt-get clean exited ${cleaned.value.exitCode}")
                }
            }
        }
    }

    /**
     * Guest path of a tool (e.g. "/usr/bin/git"). The path is only
     * meaningful INSIDE the proot guest — it is not executable from
     * the host. The file's existence in the extracted rootfs is
     * checked on the host side.
     */
    override suspend fun toolPath(name: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (name.isBlank() || name.contains('/') || name.contains('\\')) {
                return@withContext Result.Failure(
                    AppError.InvalidPath("'$name' is not a plain tool name."),
                )
            }
            for (dir in listOf("usr/bin", "usr/sbin", "bin", "sbin")) {
                val file = File(rootfsDir, "$dir/$name")
                // v0.19.0: guestEntryExists, not isFile — a tool
                // that is a symlink to an absolute guest target
                // (a busybox applet) dangles on the host.
                if (guestEntryExists(file)) {
                    return@withContext Result.Success("/$dir/$name")
                }
            }
            Result.Failure(
                AppError.RuntimeUnavailable(
                    "Tool '$name' is not installed in the runtime.",
                ),
            )
        }

    override fun environment(): Map<String, String> =
        RuntimePaths.prootEnvironment(context)

    override suspend fun reset(): Result<Unit> {
        installMutex.withLock {
            return withContext(Dispatchers.IO) {
                try {
                    // Projects live in <filesDir>/projects (a real
                    // directory, outside the runtime) since v0.4.0,
                    // so deleting the runtime no longer deletes them.
                    if (runtimeRoot.exists()) {
                        runtimeRoot.deleteRecursively()
                    }
                    installedAtMs = null
                    setStatus(
                        RuntimeStatus(
                            state = RuntimeState.NOT_INSTALLED,
                            runtimeRoot = runtimeRoot.absolutePath,
                        ),
                    )
                    Result.Success(Unit)
                } catch (e: Exception) {
                    Result.Failure(
                        AppError.Unknown("Could not reset the runtime: ${e.message}", e),
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Projects directory migration (v0.3.x -> v0.4.0)
    // ------------------------------------------------------------------

    /**
     * v0.3.x kept `<filesDir>/projects` as a symlink into
     * `<runtime>/home/projects`. Since v0.4.0 it is a real directory.
     * If it is still a symlink, convert it: move the target
     * directory itself into place (same filesystem, so a rename),
     * falling back to copy+delete. A dangling link is simply
     * replaced with an empty directory. No project file is ever
     * deleted by this step.
     */
    private fun ensureProjectsDirReal(): Result<Unit> {
        val projects = RuntimePaths.projectsDir(context)
        return try {
            if (isSymlink(projects)) {
                val targetPath = linkTarget(projects)
                val target = targetPath?.let { File(it) }
                projects.delete() // the link itself, never its target
                if (target != null && target.isDirectory) {
                    if (!target.renameTo(projects)) {
                        target.copyRecursively(projects, overwrite = true)
                        target.deleteRecursively()
                    }
                } else {
                    projects.mkdirs()
                }
            } else if (!projects.exists()) {
                projects.mkdirs()
            }
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Failure(
                AppError.Unknown(
                    "Could not migrate the projects directory: ${e.message}",
                    e,
                ),
            )
        }
    }

    // ------------------------------------------------------------------
    // Download / verify / extract
    // ------------------------------------------------------------------

    /** Downloads the rootfs tarball for [distro] (skipping the
     *  download when a verified copy is already on disk, so a
     *  retry is cheap). */
    private suspend fun downloadRootfs(distro: LinuxDistro): Result<File> {
        val tarball = RuntimePaths.rootfsTarball(context, distro)
        if (tarball.isFile) {
            val existingSha = runCatching { sha256Hex(tarball) }.getOrNull()
            if (existingSha != null &&
                existingSha.equals(distro.rootfsSha256, ignoreCase = true)
            ) {
                Log.i(TAG, "Reusing already-downloaded, verified rootfs tarball.")
                return Result.Success(tarball)
            }
            tarball.delete()
        }
        // v0.5.2: after a reinstall filesDir is empty, but the
        // tarball may still sit in public Downloads (saved there
        // after the previous verified download). Restore it instead
        // of re-downloading. MediaStore Downloads needs
        // API 29+ (see RootfsDownloadCache). The detail line
        // (v0.5.8) makes it visible in the UI whether the file
        // was restored or really downloaded.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            _status.value = _status.value.copy(
                detail = "Looking for the saved runtime file in Downloads…",
            )
            if (RootfsDownloadCache.restore(context, tarball, distro)) {
                Log.i(TAG, "Reusing rootfs tarball restored from Downloads.")
                return Result.Success(tarball)
            }
        }
        _status.value = _status.value.copy(
            detail = "Downloading runtime file (${distro.downloadLabel})…",
        )
        runtimeRoot.mkdirs()
        val request = Request.Builder().url(distro.rootfsUrl).get().build()
        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.Failure(
                        AppError.RuntimeUnavailable(
                            "Rootfs download failed: HTTP ${response.code} " +
                                "from ${distro.rootfsUrl}",
                        ),
                    )
                }
                val body = response.body
                    ?: return Result.Failure(
                        AppError.RuntimeUnavailable("Rootfs download returned an empty body."),
                    )
                val total = body.contentLength().takeIf { it > 0 }
                    ?: distro.rootfsSizeBytes
                var downloaded = 0L
                var lastReportedPercent = -1
                body.byteStream().use { input ->
                    FileOutputStream(tarball).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val percent = ((downloaded * 100) / total).toInt()
                            if (percent != lastReportedPercent) {
                                lastReportedPercent = percent
                                updateProgress(
                                    RuntimeState.DOWNLOADING,
                                    downloaded.toFloat() / total,
                                )
                            }
                        }
                    }
                }
                if (downloaded == 0L) {
                    tarball.delete()
                    return Result.Failure(
                        AppError.RuntimeUnavailable("Rootfs download was empty."),
                    )
                }
                Result.Success(tarball)
            }
        } catch (e: IOException) {
            tarball.delete()
            Result.Failure(
                AppError.RuntimeUnavailable("Rootfs download failed: ${e.message}"),
            )
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            var read: Int
            while (input.read(buffer).also { read = it } >= 0) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Extracts the rootfs tarball into `<runtime>/rootfs`. */
    private fun extractRootfs(tarball: File): Result<Unit> {
        if (rootfsDir.exists()) rootfsDir.deleteRecursively()
        rootfsDir.mkdirs()
        return try {
            var lastReportedPercent = -1
            tarball.inputStream().buffered().use { input ->
                TarGzipExtractor.extract(
                    input = input,
                    targetDir = rootfsDir,
                    totalCompressedBytes = tarball.length(),
                ) { read, total ->
                    val percent = ((read * 100) / total).toInt()
                    if (percent != lastReportedPercent) {
                        lastReportedPercent = percent
                        updateProgress(
                            RuntimeState.EXTRACTING,
                            read.toFloat() / total,
                        )
                    }
                }
            }
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Failure(
                AppError.Unknown("Could not extract the rootfs tarball: ${e.message}", e),
            )
        }
    }

    /**
     * Guest-side preparation after extraction: the /work bind
     * target (proot requires the mount point to exist), the proot
     * temp dir, and a working resolv.conf — the tarball ships an
     * empty one, so DNS would fail without this. Writes the
     * extract marker last (v0.5.8): only a fully prepared guest
     * counts as extracted, so a retry skips the re-extract.
     * The marker content is the distro's rootfs version, so
     * switching distros invalidates the old marker (v0.16.0).
     */
    private fun prepareGuest(distro: LinuxDistro): Result<Unit> {
        return try {
            val work = File(rootfsDir, "work")
            work.mkdirs()
            if (!work.isDirectory) {
                return Result.Failure(
                    AppError.Unknown("Could not create the guest /work directory."),
                )
            }
            RuntimePaths.prootTmpDir(context).mkdirs()
            val resolvConf = File(rootfsDir, "etc/resolv.conf")
            resolvConf.parentFile?.mkdirs()
            resolvConf.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
            RuntimePaths.extractMarkerFile(context)
                .writeText(distro.rootfsVersion + "\n")
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Failure(
                AppError.Unknown("Could not prepare the guest rootfs: ${e.message}", e),
            )
        }
    }

    /**
     * True when the filesDir tarball exists and its SHA-256
     * matches (v0.5.8): the download step is skipped entirely.
     * Hashing 30 MB takes ~1 s on flash; the same check runs
     * again inside [downloadRootfs] as a safety net.
     */
    private fun hasVerifiedTarball(distro: LinuxDistro): Boolean {
        val tarball = RuntimePaths.rootfsTarball(context, distro)
        if (!tarball.isFile) return false
        return runCatching { sha256Hex(tarball) }.getOrNull()
            .equals(distro.rootfsSha256, ignoreCase = true)
    }

    /**
     * True when the rootfs was already extracted AND prepared for
     * the given distro and version (v0.5.8): the marker file
     * (written last by [prepareGuest]) plus a sanity check that
     * the guest shell exists. A killed or half-finished
     * extraction has no valid marker, so it re-extracts as
     * before. Switching distros re-extracts: the marker holds
     * the distro's version and the shell path differs.
     */
    private fun isRootfsExtracted(distro: LinuxDistro): Boolean {
        val marker = RuntimePaths.extractMarkerFile(context)
        if (!marker.isFile) return false
        val content = runCatching { marker.readText() }.getOrNull()
        if (!RuntimePaths.isExtractMarkerValid(content, distro)) return false
        // v0.19.0: guestEntryExists, not isFile (Alpine's shell
        // is a symlink to absolute /bin/busybox — see the helper).
        return guestEntryExists(File(rootfsDir, distro.shellPath))
    }

    /**
     * Where exactly the smoke probe breaks (v0.12.1).
     *
     * The probe runs `proot … echo proot-ok`; on Ko's fresh
     * reinstall it died with exit 182 and no output, so the
     * exit code alone cannot say whether proot itself is
     * broken, the guest files are missing, or the OS killed
     * the process. Android's zygote seccomp filter blocks
     * syscalls proot needs, and the filter changes between
     * Android releases (see docs/RUNTIME.md §4, and the `pr`
     * project's proot-improvement.md — stock Termux proot
     * needs their patches on newer filters). Three cheap
     * checks: 1. `proot --version` with no guest — if proot
     * itself cannot start, the guest is irrelevant. 2. The
     * guest files the probe needs exist. 3. The Android
     * version + ABI, since the filter is per system image.
     */
    private fun diagnoseSmokeFailure(): String {
        val parts = mutableListOf<String>()
        parts += "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), " +
            "ABI ${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"}"
        parts += "proot binary isFile=${RuntimePaths.prootBinary(context).isFile}, " +
            "loader isFile=${RuntimePaths.prootLoader(context).isFile}"
        val rootfs = RuntimePaths.rootfsDir(context)
        // The guest paths are per distro (v0.16.0): Alpine's
        // shell is busybox sh at /bin/sh and its loader is musl's
        // ld-musl, not glibc's ld-linux. Echo lives in /bin on
        // both (busybox) and /usr/bin on Ubuntu.
        // v0.19.0: guestEntryExists, not isFile — Alpine's
        // /bin/echo and /bin/sh are symlinks to absolute
        // /bin/busybox, which dangle on the host.
        parts += "guest echo=${guestEntryExists(File(rootfs, "bin/echo")) || guestEntryExists(File(rootfs, "usr/bin/echo"))}, " +
            "shell=${guestEntryExists(File(rootfs, installDistro.shellPath))}, " +
            "loader=${guestEntryExists(File(rootfs, installDistro.loaderPath))}"
        // v0.12.3: the fork refused `-r <rootfs>` although the
        // files above exist. proot canonicalizes that path with
        // realpath(); report what Java's own canonicalization
        // makes of it, and whether any component of the path is
        // a symlink (a symlink realpath cannot resolve is the
        // prime suspect when stat succeeds but realpath fails).
        parts += "rootfs canonical=" + try {
            rootfs.canonicalPath
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
        parts += "rootfs path symlinks: ${describePathSymlinks(rootfs)}"
        parts += runProotVersionProbe()
        return parts.joinToString(" — ")
    }

    /**
     * Walks the components of [file]'s absolute path and reports
     * the first symlink found (with its target), or "none".
     */
    private fun describePathSymlinks(file: File): String {
        var current: File? = file.absoluteFile
        val chain = ArrayDeque<File>()
        while (current != null) {
            chain.addFirst(current)
            current = current.parentFile
        }
        for (component in chain) {
            if (isSymlink(component)) {
                return "${component.absolutePath} -> ${linkTarget(component) ?: "?"}"
            }
        }
        return "none"
    }

    /**
     * Runs the proot binary with `--version` and no guest: the
     * one probe that distinguishes "proot itself cannot run on
     * this OS" from "the guest will not start". Same clean
     * environment as every guest process.
     */
    private fun runProotVersionProbe(): String {
        return try {
            val builder = ProcessBuilder(
                listOf(RuntimePaths.prootBinary(context).absolutePath, "--version"),
            )
            builder.environment().clear()
            builder.environment().putAll(RuntimePaths.prootEnvironment(context))
            builder.directory(RuntimePaths.rootfsDir(context))
            builder.redirectErrorStream(true)
            val process = builder.start()
            if (!ProcessCompat.waitFor(process, 15_000)) {
                ProcessCompat.destroyForcibly(process)
                return "proot --version: timed out after 15s"
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim().take(200)
            "proot --version: exit ${process.exitValue()}" +
                if (output.isNotEmpty()) " ($output)" else " (no output)"
        } catch (e: Exception) {
            "proot --version: could not start (${e.message})"
        }
    }

    private fun isSymlink(file: File): Boolean = try {
        val stat = Os.lstat(file.absolutePath)
        (stat.st_mode and OsConstants.S_IFMT) == OsConstants.S_IFLNK
    } catch (_: Exception) {
        false
    }

    private fun linkTarget(file: File): String? = try {
        Os.readlink(file.absolutePath)
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val TAG = "RuntimeManager"
        private const val PACKAGE_UPDATE_TIMEOUT_MS: Long = 10 * 60 * 1000
        private const val PACKAGE_INSTALL_TIMEOUT_MS: Long = 30 * 60 * 1000
        private const val DPKG_CONFIGURE_TIMEOUT_MS: Long = 5 * 60 * 1000

        /** Tools that must exist and run for the runtime to be READY. */
        private val HEALTH_CHECK_TOOLS = listOf("git", "node", "python3")
    }
}

/**
 * True when a guest path exists as seen from the HOST (v0.19.0).
 *
 * A plain `File.isFile()` follows symlinks — and the rootfs is
 * full of symlinks with ABSOLUTE targets (Alpine's /bin/sh ->
 * /bin/busybox, every busybox applet). Inside the proot guest
 * those resolve fine; on the host the target does not exist, so
 * the link dangles and `isFile()` says false. That is exactly
 * why a successful Alpine install showed "Runtime files are
 * missing" after an app restart, while Ubuntu (whose shell,
 * usr/bin/bash, is a regular file) never hit it. A symlink
 * counts as existing here — the extract marker plus the smoke
 * probe are what prove the rootfs is really usable.
 *
 * Implementation note: `Os.lstat` would be the direct check,
 * but android.system.Os is a stub on the JVM (and
 * `File#toPath` / java.nio.file need API 26 — this app's min
 * is 24), so this uses the pure-java.io form instead: a
 * dangling symlink still has a real directory entry, so the
 * parent listing names it; a genuinely missing file is not
 * listed. All call sites pass clean paths under filesDir.
 */
internal fun guestEntryExists(file: File): Boolean {
    if (file.exists()) return true
    return file.parentFile?.list()?.contains(file.name) == true
}

/**
 * Formats a stage duration for the install timings (v0.17.0):
 * "48s", "12m 03s", "1h 02m 10s". Pure — unit-tested in
 * InstallTimingsTest.
 */
internal fun formatStageDuration(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000).toInt()
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return when {
        hours > 0 -> "${hours}h ${minutes.toString().padStart(2, '0')}m " +
            seconds.toString().padStart(2, '0') + "s"
        minutes > 0 -> "${minutes}m ${seconds.toString().padStart(2, '0')}s"
        else -> "${seconds}s"
    }
}
