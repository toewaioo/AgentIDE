package com.agentide.agent.opencode

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.runtime.manager.ProcessTarget
import com.agentide.runtime.manager.RuntimeProcessRunner

/**
 * OpenCode install via curl (v0.8.3), extracted from
 * [OpenCodeManagerImpl] so the command sequence is unit-testable
 * without an Android Context.
 *
 * History: v0.7.0 installed with `npm install -g @opencode/cli`,
 * which kept failing on Ko's phone — npm's postinstall downloads
 * the same binary through npm's machinery, and any hiccup aborts
 * the whole install. Ko asked to install with curl instead, so
 * the release binary is fetched straight from GitHub.
 *
 * Verified 2026-11-30 against the real v2.4.2 asset:
 * `opencode-linux-arm64.tar.gz` is ~123 MB compressed, one file
 * inside (`opencode`), a dynamically linked glibc aarch64 ELF —
 * the right binary for the Ubuntu proot guest. It lands in
 * `/usr/local/bin`, which is on the guest PATH (RuntimePaths), so
 * `opencode --version` finds it. The binary itself is ~257 MB
 * on disk — the runtime grows by that much after this install.
 */
class OpenCodeCurlInstaller(
    private val runner: RuntimeProcessRunner,
) {

    /**
     * Downloads [version]'s release tarball with curl, verifies
     * it, extracts the binary to /usr/local/bin and verifies the
     * installed version via [detectVersion]. Returns the version
     * on success.
     *
     * The download resumes (`-C -`) instead of restarting ~123 MB
     * after a dropped connection, and retries transient failures
     * (`--retry 3`). A corrupt download is deleted so the next
     * attempt re-downloads cleanly instead of resuming the
     * corrupt bytes.
     */
    suspend fun install(
        version: String,
        detectVersion: suspend () -> Result<String?>,
    ): Result<String> {
        val tarball = "/tmp/opencode-$version.tar.gz"
        val url = "https://github.com/anomalyco/opencode/releases/download/" +
            "v$version/opencode-linux-arm64.tar.gz"

        when (val download = runner.exec(
            command = listOf("curl", "-fsSL", "--retry", "3", "-C", "-", "-o", tarball, url),
            target = ProcessTarget.PROOT_DISTRO,
            timeoutMs = DOWNLOAD_TIMEOUT_MS,
        )) {
            is Result.Failure -> return download
            is Result.Success -> {
                if (download.value.exitCode != 0) {
                    return Result.Failure(
                        AppError.AgentUnavailable(
                            "`curl` download of the OpenCode release failed " +
                                "(exit ${download.value.exitCode}): " +
                                download.value.stderr.trim().take(300),
                        ),
                    )
                }
            }
        }

        when (val check = runner.exec(
            command = listOf("tar", "-tzf", tarball),
            target = ProcessTarget.PROOT_DISTRO,
            timeoutMs = 60_000,
        )) {
            is Result.Failure -> return check
            is Result.Success -> {
                if (check.value.exitCode != 0) {
                    runner.exec(
                        command = listOf("rm", "-f", tarball),
                        target = ProcessTarget.PROOT_DISTRO,
                        timeoutMs = 30_000,
                    )
                    return Result.Failure(
                        AppError.AgentUnavailable(
                            "The downloaded OpenCode file is corrupt (tar could not list it) — " +
                                "it has been deleted; tap Install to download it again.",
                        ),
                    )
                }
            }
        }

        when (val extract = runner.exec(
            command = listOf("tar", "-xzf", tarball, "-C", "/usr/local/bin"),
            target = ProcessTarget.PROOT_DISTRO,
            timeoutMs = 120_000,
        )) {
            is Result.Failure -> return extract
            is Result.Success -> {
                if (extract.value.exitCode != 0) {
                    return Result.Failure(
                        AppError.AgentUnavailable(
                            "Extracting the OpenCode release failed " +
                                "(exit ${extract.value.exitCode}): " +
                                extract.value.stderr.trim().take(300),
                        ),
                    )
                }
            }
        }

        runner.exec(
            command = listOf("chmod", "+x", "/usr/local/bin/opencode"),
            target = ProcessTarget.PROOT_DISTRO,
            timeoutMs = 30_000,
        )
        // Best-effort: drop the ~123 MB tarball now that the
        // binary is installed. A failure here is ignored.
        runner.exec(
            command = listOf("rm", "-f", tarball),
            target = ProcessTarget.PROOT_DISTRO,
            timeoutMs = 30_000,
        )

        return when (val verified = detectVersion()) {
            is Result.Failure -> verified
            is Result.Success -> {
                if (verified.value == version) {
                    Result.Success(version)
                } else {
                    Result.Failure(
                        AppError.AgentUnavailable(
                            "OpenCode install verification failed: installed version " +
                                "is ${verified.value}, expected $version",
                        ),
                    )
                }
            }
        }
    }

    companion object {
        /** ~123 MB on a slow line; curl resumes, so this is a ceiling, not a wait. */
        private const val DOWNLOAD_TIMEOUT_MS: Long = 30 * 60 * 1000
    }
}
