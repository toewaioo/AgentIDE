package com.agentide.terminal.pty

import kotlinx.coroutines.flow.Flow

/** One chunk of PTY output (raw bytes decoded as UTF-8, lossy on split sequences). */
data class PtyOutput(val sessionId: String, val text: String)

/** Terminal size in columns × rows. */
data class TerminalSize(val cols: Int, val rows: Int)

/**
 * A single PTY session: a real forked shell (bash) attached to a
 * pseudo-terminal, managed through JNI ([PtyNative]).
 *
 * Contract:
 * - Output is a cold [Flow] of real bytes from the PTY master fd.
 * - Input is written to the master fd (the shell reads it as keyboard input).
 * - [resize] issues TIOCSWINSZ so full-screen programs reflow.
 * - [close] kills the whole process GROUP (not just the shell) so
 *   children do not survive a closed tab.
 * - Nothing here synthesises output. If the native layer is missing,
 *   [PtyNative] throws and the session reports failure — it never
 *   pretends a shell is running.
 */
interface PtySession {
    val id: String
    val pid: Int
    val output: Flow<PtyOutput>
    suspend fun writeInput(data: ByteArray)
    suspend fun writeInput(text: String) = writeInput(text.toByteArray(Charsets.UTF_8))
    suspend fun resize(size: TerminalSize)
    /** Sends a signal to the foreground process group (e.g. SIGINT for Ctrl+C). */
    suspend fun sendSignal(signal: Int)
    suspend fun close()
    /** True while the underlying process is alive (checked via waitpid WNOHANG). */
    fun isAlive(): Boolean
}

/** Signals used by the terminal UI. Values are the Linux signal numbers. */
object PtySignals {
    const val SIGINT = 2 // Ctrl+C
    const val SIGTERM = 15
    const val SIGKILL = 9
    const val SIGTSTP = 20 // Ctrl+Z
    const val SIGCONT = 18
}
