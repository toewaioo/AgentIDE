package com.agentide.feature.editor

import android.content.Context
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.runtime.manager.ProcessTarget
import com.agentide.runtime.manager.RuntimePaths
import com.agentide.runtime.manager.RuntimeProcessRunner
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which external formatter handles a language (v0.5.5). */
enum class FormatterKind { PRETTIER, BLACK }

/**
 * Language → formatter mapping (pure, unit-tested).
 * Prettier covers JS/TS/JSON/HTML/CSS/Markdown/YAML and PHP
 * (via @prettier/plugin-php); Black covers Python. Everything
 * else returns null — the editor says so honestly instead of
 * mangling the file with a wrong tool.
 */
fun formatterKindFor(language: String): FormatterKind? = when (language) {
    "javascript", "typescript", "javascriptreact", "typescriptreact",
    "json", "html", "css", "markdown", "yaml", "php" -> FormatterKind.PRETTIER
    "python" -> FormatterKind.BLACK
    else -> null
}

/**
 * Formats code with the guest's real formatters (v0.5.5, Ko:
 * "Formatting လည်းရအောင်လုပ်မယ် language အလိုက်").
 *
 * An interface (v0.6.0) so [EditorViewModel] depends on the
 * abstraction — unit tests use a fake, the app binds
 * [CodeFormatterImpl] in [EditorModule].
 */
interface CodeFormatter {
    suspend fun format(language: String, fileName: String, content: String): Result<String>
}

/**
 * Formats code with the guest's real formatters (v0.5.5, Ko:
 * "Formatting လည်းရအောင်လုပ်မယ် language အလိုက်").
 *
 * The file's content is written to a temp file inside the guest
 * (`<rootfs>/tmp/agentide-format-<uuid>.<ext>`) — the guest's
 * tools read it, the formatted result comes back over stdout
 * (prettier) or by reading the file back (black formats in
 * place) — and the temp file is deleted. No stdin support is
 * needed in the process runner, and the editor keeps its own
 * save/undo flow: formatting only replaces the in-memory text.
 *
 * Formatters are installed lazily on first use (`npm install -g
 * prettier @prettier/plugin-php`, `pip3 install
 * --break-system-packages black` — Ubuntu 24.04's PEP 668
 * refuses a plain `pip3 install`), then reused. Installs need
 * network and can take a minute on a phone.
 */
@Singleton
class CodeFormatterImpl @Inject constructor(
    private val runner: RuntimeProcessRunner,
    @ApplicationContext private val context: Context,
) : CodeFormatter {
    companion object {
        private const val INSTALL_TIMEOUT_MS = 300_000L
        private const val FORMAT_TIMEOUT_MS = 60_000L
        private const val CHECK_TIMEOUT_MS = 30_000L
    }

    /** Resolved `npm root -g` (for the PHP plugin path); null until resolved. */
    private var npmGlobalRoot: String? = null

    override suspend fun format(language: String, fileName: String, content: String): Result<String> =
        withContext(Dispatchers.IO) {
            val kind = formatterKindFor(language)
                ?: return@withContext Result.Failure(
                    AppError.Unknown("No formatter for $language files yet."),
                )
            if (!runner.isAvailable()) {
                return@withContext Result.Failure(
                    AppError.RuntimeUnavailable(
                        "Runtime is not installed yet — install it in Settings first.",
                    ),
                )
            }
            when (kind) {
                FormatterKind.PRETTIER -> formatWithPrettier(language, fileName, content)
                FormatterKind.BLACK -> formatWithBlack(fileName, content)
            }
        }

    private suspend fun formatWithPrettier(
        language: String,
        fileName: String,
        content: String,
    ): Result<String> {
        when (val ensured = ensurePrettier()) {
            is Result.Failure -> return ensured
            is Result.Success -> Unit
        }
        val ext = fileName.substringAfterLast('.', "")
        val guestPath = when (val written = writeGuestTempFile(ext, content)) {
            is Result.Failure -> return written
            is Result.Success -> written.value
        }
        try {
            val command = if (language == "php") {
                when (val root = npmRoot()) {
                    is Result.Failure -> return root
                    is Result.Success -> listOf(
                        "prettier",
                        "--plugin=${root.value}/@prettier/plugin-php",
                        guestPath,
                    )
                }
            } else {
                listOf("prettier", guestPath)
            }
            return when (
                val run = runner.exec(
                    command = command,
                    workingDirectory = "/",
                    target = ProcessTarget.PROOT_DISTRO,
                    timeoutMs = FORMAT_TIMEOUT_MS,
                )
            ) {
                is Result.Failure -> Result.Failure(run.error)
                is Result.Success -> {
                    if (run.value.exitCode != 0) {
                        Result.Failure(
                            AppError.Unknown(
                                "prettier failed: " +
                                    (run.value.stderr.ifBlank { run.value.stdout })
                                        .trim().take(300),
                            ),
                        )
                    } else {
                        Result.Success(run.value.stdout)
                    }
                }
            }
        } finally {
            deleteGuestTempFile(guestPath)
        }
    }

    private suspend fun formatWithBlack(fileName: String, content: String): Result<String> {
        when (val ensured = ensureBlack()) {
            is Result.Failure -> return ensured
            is Result.Success -> Unit
        }
        val guestPath = when (val written = writeGuestTempFile("py", content)) {
            is Result.Failure -> return written
            is Result.Success -> written.value
        }
        try {
            return when (
                val run = runner.exec(
                    command = listOf("black", "-q", guestPath),
                    workingDirectory = "/",
                    target = ProcessTarget.PROOT_DISTRO,
                    timeoutMs = FORMAT_TIMEOUT_MS,
                )
            ) {
                is Result.Failure -> Result.Failure(run.error)
                is Result.Success -> {
                    if (run.value.exitCode != 0) {
                        Result.Failure(
                            AppError.Unknown(
                                "black failed: " +
                                    (run.value.stderr.ifBlank { run.value.stdout })
                                        .trim().take(300),
                            ),
                        )
                    } else {
                        val formatted = readGuestTempFile(guestPath)
                            ?: return Result.Failure(
                                AppError.RuntimeUnavailable(
                                    "black finished but the formatted file could not be read back.",
                                ),
                            )
                        Result.Success(formatted)
                    }
                }
            }
        } finally {
            deleteGuestTempFile(guestPath)
        }
    }

    /** Runs `prettier --version`; installs it (with the PHP
     *  plugin) when the check fails. Any check failure is treated
     *  as "not installed" — the install's own error is what the
     *  user sees when it really goes wrong. */
    private suspend fun ensurePrettier(): Result<Unit> {
        when (
            val check = runner.exec(
                command = listOf("prettier", "--version"),
                workingDirectory = "/",
                target = ProcessTarget.PROOT_DISTRO,
                timeoutMs = CHECK_TIMEOUT_MS,
            )
        ) {
            is Result.Success -> if (check.value.exitCode == 0) return Result.Success(Unit)
            is Result.Failure -> Unit
        }
        return when (
            val installed = runner.exec(
                command = listOf("npm", "install", "-g", "prettier", "@prettier/plugin-php"),
                workingDirectory = "/",
                target = ProcessTarget.PROOT_DISTRO,
                timeoutMs = INSTALL_TIMEOUT_MS,
            )
        ) {
            is Result.Failure -> Result.Failure(installed.error)
            is Result.Success -> {
                if (installed.value.exitCode != 0) {
                    Result.Failure(
                        AppError.RuntimeUnavailable(
                            "Could not install prettier (exit ${installed.value.exitCode}): " +
                                installed.value.stderr.trim().take(300),
                        ),
                    )
                } else {
                    Result.Success(Unit)
                }
            }
        }
    }

    /** Same pattern as [ensurePrettier], for black. Note the
     *  `--break-system-packages`: Ubuntu 24.04's PEP 668 refuses
     *  a plain `pip3 install` into the system Python. */
    private suspend fun ensureBlack(): Result<Unit> {
        when (
            val check = runner.exec(
                command = listOf("black", "--version"),
                workingDirectory = "/",
                target = ProcessTarget.PROOT_DISTRO,
                timeoutMs = CHECK_TIMEOUT_MS,
            )
        ) {
            is Result.Success -> if (check.value.exitCode == 0) return Result.Success(Unit)
            is Result.Failure -> Unit
        }
        return when (
            val installed = runner.exec(
                command = listOf("pip3", "install", "--break-system-packages", "black"),
                workingDirectory = "/",
                target = ProcessTarget.PROOT_DISTRO,
                timeoutMs = INSTALL_TIMEOUT_MS,
            )
        ) {
            is Result.Failure -> Result.Failure(installed.error)
            is Result.Success -> {
                if (installed.value.exitCode != 0) {
                    Result.Failure(
                        AppError.RuntimeUnavailable(
                            "Could not install black (exit ${installed.value.exitCode}): " +
                                installed.value.stderr.trim().take(300),
                        ),
                    )
                } else {
                    Result.Success(Unit)
                }
            }
        }
    }

    /** Resolves `npm root -g` once (cached) for the PHP plugin
     *  path — prettier 3 does not auto-load global plugins. */
    private suspend fun npmRoot(): Result<String> {
        npmGlobalRoot?.let { return Result.Success(it) }
        return when (
            val root = runner.exec(
                command = listOf("npm", "root", "-g"),
                workingDirectory = "/",
                target = ProcessTarget.PROOT_DISTRO,
                timeoutMs = CHECK_TIMEOUT_MS,
            )
        ) {
            is Result.Failure -> Result.Failure(root.error)
            is Result.Success -> {
                val path = root.value.stdout.trim()
                if (root.value.exitCode != 0 || path.isEmpty()) {
                    Result.Failure(
                        AppError.RuntimeUnavailable("Could not resolve npm global root."),
                    )
                } else {
                    npmGlobalRoot = path
                    Result.Success(path)
                }
            }
        }
    }

    private fun writeGuestTempFile(extension: String, content: String): Result<String> {
        return try {
            val name = "agentide-format-${UUID.randomUUID()}.$extension"
            val hostFile = File(File(RuntimePaths.rootfsDir(context), "tmp"), name)
            hostFile.parentFile?.mkdirs()
            hostFile.writeText(content)
            Result.Success("/tmp/$name")
        } catch (e: Exception) {
            Result.Failure(
                AppError.RuntimeUnavailable(
                    "Could not write temp file for formatting: ${e.message}",
                ),
            )
        }
    }

    private fun readGuestTempFile(guestPath: String): String? {
        return try {
            File(RuntimePaths.rootfsDir(context), guestPath.trimStart('/')).readText()
        } catch (e: Exception) {
            null
        }
    }

    private fun deleteGuestTempFile(guestPath: String) {
        try {
            File(RuntimePaths.rootfsDir(context), guestPath.trimStart('/')).delete()
        } catch (e: Exception) {
            // Best effort — a leftover temp file is harmless.
        }
    }
}
