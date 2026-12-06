package com.agentide.terminal.pty

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What to exec in a new PTY session. Resolved by the caller
 * (`:feature:terminal`): the runtime shell when the Phase 5 runtime
 * is READY, otherwise the Termux bash, otherwise the system shell.
 * The manager itself knows nothing about the runtime — it only
 * forks what it is given.
 */
data class ShellSpec(
    /** Absolute path of the program to exec (argv[0]). */
    val shell: String,
    /** Arguments after argv[0]. */
    val args: List<String> = emptyList(),
    /** Working directory; the native layer reports failure if it cannot chdir. */
    val workingDirectory: String,
    /** Environment as KEY=VALUE entries (TERM is added if missing). */
    val environment: List<String> = emptyList(),
    /** Human-readable label shown in the UI, e.g. "Ubuntu 24.04 (proot)". */
    val label: String,
)

/**
 * Owns live [PtySession]s (Phase 6).
 *
 * [createSession] forks through [PtyNative] and returns a real
 * session or an honest [Result.Failure] (negative errno from the
 * native layer, or UnsatisfiedLinkError if the .so is missing — a
 * missing native library is reported, never hidden behind a fake
 * shell).
 */
class TerminalSessionManager {

    private val sessionsMap = LinkedHashMap<String, PtySession>()
    private val sessionsFlow = MutableStateFlow<List<PtySession>>(emptyList())

    /** Live sessions, in creation order. */
    val sessions: StateFlow<List<PtySession>> = sessionsFlow.asStateFlow()

    suspend fun createSession(spec: ShellSpec, size: TerminalSize): Result<PtySession> {
        val id = UUID.randomUUID().toString()
        val pid = try {
            PtyNative.startSession(
                shell = spec.shell,
                args = spec.args.toTypedArray(),
                workingDirectory = spec.workingDirectory,
                environment = spec.environment.toTypedArray(),
                cols = size.cols,
                rows = size.rows,
            )
        } catch (e: UnsatisfiedLinkError) {
            return Result.Failure(
                AppError.Unknown("Native PTY library is missing: ${e.message ?: "UnsatisfiedLinkError"}", e),
            )
        } catch (e: Exception) {
            return Result.Failure(AppError.Unknown("Could not start shell: ${e.message ?: "unknown error"}", e))
        }
        if (pid < 0) {
            return Result.Failure(
                AppError.Unknown("Could not start shell \"${spec.shell}\" (errno ${-pid})."),
            )
        }
        val session = PtySessionImpl(id, pid, size)
        synchronized(sessionsMap) {
            sessionsMap[id] = session
            sessionsFlow.value = sessionsMap.values.toList()
        }
        return Result.Success(session)
    }

    fun getSession(id: String): PtySession? = synchronized(sessionsMap) { sessionsMap[id] }

    suspend fun closeSession(id: String) {
        val session = synchronized(sessionsMap) {
            sessionsMap.remove(id)?.also { sessionsFlow.value = sessionsMap.values.toList() }
        } ?: return
        session.close()
    }

    suspend fun closeAll() {
        val all = synchronized(sessionsMap) {
            sessionsMap.values.toList().also {
                sessionsMap.clear()
                sessionsFlow.value = emptyList()
            }
        }
        all.forEach { it.close() }
    }
}
