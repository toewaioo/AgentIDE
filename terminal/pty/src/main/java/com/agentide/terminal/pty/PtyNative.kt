package com.agentide.terminal.pty

/**
 * JNI boundary for the native PTY implementation (terminal/pty/src/main/cpp/pty.cpp).
 *
 * The native side MUST use forkpty(3) / openpty(3) — never
 * Runtime.exec() — so the shell gets a controlling terminal, job
 * control, and correct signal delivery. The Kotlin side owns the
 * lifecycle: [closeSession] kills the process group, closes the
 * master fd, and reaps the child.
 *
 * Phase 1: declarations only. The C++ implementation lands in
 * Phase 6 with the terminal engine. Calling any of these methods
 * before the .so is loaded throws UnsatisfiedLinkError — that is
 * the honest failure mode, not a fake shell.
 */
object PtyNative {

    init {
        System.loadLibrary("agentide_pty")
    }

    /**
     * Forks a PTY and execs [shell] with [args] in [workingDirectory]
     * and [environment] (KEY=VALUE entries). Returns the child pid,
     * or a negative errno on failure.
     */
    @JvmStatic
    external fun startSession(
        shell: String,
        args: Array<String>,
        workingDirectory: String,
        environment: Array<String>,
        cols: Int,
        rows: Int,
    ): Int

    /** Reads up to [maxBytes] from the master fd. Returns bytes read, 0 on EOF, negative errno. */
    @JvmStatic
    external fun readOutput(pid: Int, buffer: ByteArray, maxBytes: Int): Int

    /** Writes bytes to the master fd. Returns bytes written, negative errno. */
    @JvmStatic
    external fun writeInput(pid: Int, data: ByteArray, length: Int): Int

    /** TIOCSWINSZ on the master fd. */
    @JvmStatic
    external fun resize(pid: Int, cols: Int, rows: Int): Int

    /** kill(-pgid, signal): signals the whole foreground process group. */
    @JvmStatic
    external fun sendSignalToGroup(pid: Int, signal: Int): Int

    /** Non-blocking waitpid: returns the exit code, or -1 while still running. */
    @JvmStatic
    external fun pollExit(pid: Int): Int

    /** Kills the process group and closes the master fd. */
    @JvmStatic
    external fun closeSession(pid: Int)
}
