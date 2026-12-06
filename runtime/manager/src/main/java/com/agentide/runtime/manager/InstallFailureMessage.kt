package com.agentide.runtime.manager

/**
 * Builds the failure message for a failed package-manager step
 * (v0.5.7, apt; v0.16.0 also used for apk — the message is
 * generic, only the command label changes).
 *
 * Pure Kotlin, no Android APIs — unit-tested in
 * InstallFailureMessageTest.
 *
 * Round 8 (Ko, 2026-11-30) showed why this exists: the old
 * message was built from `stderr` alone, and apt puts the
 * useful lines — `dpkg: error processing package X
 * (--configure)` and `Errors were encountered while
 * processing: X` — in the streamed output, not in stderr. The
 * screen showed only the debconf warning plus
 * `E: Sub-process /usr/bin/dpkg returned an error code (2)`,
 * which names no package. The message now carries the tail
 * of the streamed log (the progress tracker's lines),
 * so the next failure names the package that broke.
 */
fun installFailureMessage(
    /** e.g. "`apt-get install`", "`apk add`" or "`apt-get update`". */
    commandLabel: String,
    exitCode: Int,
    /** e.g. "group 3/5: nodejs npm", null for a single install. */
    groupLabel: String?,
    /** Last streamed package-manager lines (newest last). */
    logTail: List<String>,
    stderr: String,
): String {
    val sb = StringBuilder()
    sb.append(commandLabel).append(" failed (exit ").append(exitCode).append(')')
    if (groupLabel != null) sb.append(" — ").append(groupLabel)
    sb.append(':')
    val tail = logTail.filter { it.isNotBlank() }.takeLast(MAX_TAIL_LINES)
    for (line in tail) {
        sb.append('\n').append(line)
    }
    val err = stderr.trim()
    if (err.isNotEmpty()) {
        // The package manager's stderr usually repeats the last
        // log line ("E: Sub-process /usr/bin/dpkg …"); append it
        // only when it adds something the tail does not already say.
        val errHead = err.lineSequence().first().take(60)
        if (tail.none { it.contains(errHead) }) {
            sb.append('\n').append(err.take(MAX_STDERR_CHARS))
        }
    }
    return sb.toString().take(MAX_MESSAGE_CHARS)
}

private const val MAX_TAIL_LINES = 15
private const val MAX_STDERR_CHARS = 300
private const val MAX_MESSAGE_CHARS = 2000
