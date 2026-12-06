package com.agentide.feature.terminal

import com.agentide.terminal.pty.PtyNative
import com.agentide.terminal.pty.PtySession
import com.agentide.terminal.pty.TerminalSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/*
 * Ported from Complete Linux Installer (https://github.com/devwithzachary/LinuxOnAndroid),
 * GPL-2.0-or-later, (c) its authors. Adapted for AgentIDE.
 *
 * Adaptation notes (vs the reference TerminalSession):
 * - No PRootEngine / containers / multi-session / queued commands:
 *   AgentIDE has one session, spawned by TerminalViewModel through
 *   :terminal:pty's TerminalSessionManager with a ShellSpec the VM
 *   already resolved (proot guest or /system/bin/sh fallback).
 * - Input/output go through AgentIDE's PtySession (its output Flow
 *   is already UTF-8-decoded text; its reader reassembles split
 *   multi-byte sequences). The emulator is fed with appendText().
 * - Exit detection: PtySession's output Flow is hot and never
 *   completes, so a watcher polls PtyNative.pollExit() — the native
 *   side caches the exit code after reaping, so the first >= 0
 *   result is the true code (0-255, or 128+signal).
 * - stop() closes the PTY (native closeSession kills the whole
 *   process group) and cancels the session scope.
 */

/**
 * One live terminal: a [PtySession] forked by the ViewModel plus the
 * VT emulator its output feeds. The screen renders [emulator] and
 * re-reads it whenever [refreshTrigger] changes.
 */
class AgentTerminalSession(
    private val pty: PtySession,
) {
    val id: String get() = pty.id
    val pid: Int get() = pty.pid

    val emulator = TerminalEmulator(cols = 80, rows = 24)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _isRunning = MutableStateFlow(true)
    /** False once the shell has exited (or the session was stopped). */
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _refreshTrigger = MutableStateFlow(0L)
    /** Bumped on every output chunk / resize / exit — the Canvas re-reads the emulator. */
    val refreshTrigger: StateFlow<Long> = _refreshTrigger.asStateFlow()

    /** Exit code once the shell has exited (null while running / if unknown). */
    @Volatile
    var exitCode: Int? = null
        private set

    init {
        scope.launch {
            try {
                pty.output.collect { out ->
                    emulator.appendText(out.text)
                    _refreshTrigger.value = System.currentTimeMillis()
                }
            } catch (_: Exception) {
                // Scope cancelled on stop(); the flow itself never completes.
            }
        }
        scope.launch {
            // Exit watcher (see header): pollExit caches the code.
            var code: Int? = null
            while (isActive) {
                val rc = runCatching { PtyNative.pollExit(pty.pid) }.getOrNull() ?: -1
                if (rc >= 0) {
                    code = rc
                    break
                }
                delay(200)
            }
            if (isActive) {
                exitCode = code
                _isRunning.value = false
                _refreshTrigger.value = System.currentTimeMillis()
            }
        }
    }

    /** Sends text to the shell as typed input. Scrolls to the live bottom first. */
    fun sendInput(text: String) {
        emulator.scrollToBottom()
        scope.launch {
            runCatching { pty.writeInput(text) }
        }
    }

    /** Sends raw bytes (e.g. Ctrl+C 0x03, Ctrl+Z 0x1A) straight to the PTY. */
    fun sendBytes(bytes: ByteArray) {
        emulator.scrollToBottom()
        scope.launch {
            runCatching { pty.writeInput(bytes) }
        }
    }

    /** Pastes clipboard text: newlines become carriage returns (what a TTY expects). */
    fun pasteText(text: String) {
        if (text.isNotEmpty()) {
            sendInput(text.replace("\r\n", "\r").replace("\n", "\r"))
        }
    }

    fun resize(cols: Int, rows: Int) {
        if (cols > 0 && rows > 0 && (emulator.cols != cols || emulator.rows != rows)) {
            emulator.resize(cols, rows)
            scope.launch {
                runCatching { pty.resize(TerminalSize(cols, rows)) }
            }
            _refreshTrigger.value = System.currentTimeMillis()
        }
    }

    fun scrollUp(lines: Int = 3) {
        emulator.scrollUp(lines)
        _refreshTrigger.value = System.currentTimeMillis()
    }

    fun scrollDown(lines: Int = 3) {
        emulator.scrollDown(lines)
        _refreshTrigger.value = System.currentTimeMillis()
    }

    fun scrollToBottom() {
        emulator.scrollToBottom()
        _refreshTrigger.value = System.currentTimeMillis()
    }

    fun clearTerminal() {
        emulator.clearTerminal()
        _refreshTrigger.value = System.currentTimeMillis()
    }

    /** Kills the shell's process group, marks the session stopped, cancels the scope. */
    suspend fun stop() {
        _isRunning.value = false
        runCatching { pty.close() }
        scope.cancel()
        _refreshTrigger.value = System.currentTimeMillis()
    }

    fun getScreenText(): String = emulator.getVisibleText()
    fun getAllText(): String = emulator.getAllText()
    fun getSelectedText(startRow: Int, startCol: Int, endRow: Int, endCol: Int): String =
        emulator.getSelectedText(startRow, startCol, endRow, endCol)
    fun getWordAtBuffer(bufferRow: Int, col: Int): Pair<Int, Int> =
        emulator.getWordAtBuffer(bufferRow, col)
}
