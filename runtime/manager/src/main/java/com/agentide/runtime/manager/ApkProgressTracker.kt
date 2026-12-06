package com.agentide.runtime.manager

/**
 * Parses `apk update` / `apk add` output (v0.16.0, Alpine) into
 * live install progress — the apk twin of [AptProgressTracker],
 * same Snapshot shape so the install runner emits progress the
 * same way for both distros.
 *
 * Pure Kotlin, no Android APIs — unit-tested in
 * ApkProgressTrackerTest. Feed it one output line at a time via
 * [onLine]; read the current state with [snapshot]. All methods
 * are safe to call from any thread (guarded by one lock).
 *
 * What apk actually prints (Alpine 3.24, non-TTY):
 * - `fetch https://dl-cdn.alpinelinux.org/…/APKINDEX.tar.gz`
 *   → fetching the index (the update phase).
 * - `OK: 123 MiB in 45 packages` → index fetched / install done.
 * - `(1/12) Installing git (2.47.1-r0)` → package n of m is
 *   *starting* to install, so n-1 are done. The total m comes
 *   from this line, not from a summary like apt's.
 * - `Executing busybox-1.36.1-r29.trigger` → post-install script.
 * - Download lines during install look like the fetch lines
 *   above (apk downloads each .apk as it goes).
 */
class ApkProgressTracker {

    /** What apk is doing right now. */
    enum class Phase {
        FETCHING_INDEX,
        DOWNLOADING,
        INSTALLING,
        DONE,
    }

    data class Snapshot(
        val totalPackages: Int,
        val donePackages: Int,
        val phase: Phase,
        /** The last meaningful activity line (trimmed, ≤ 200 chars). */
        val currentLine: String,
        /** Unused for apk (apk prints no fetch summary); always null. */
        val downloadedText: String?,
        /** done/total, null while the total is unknown. */
        val progress: Float?,
        /** Last [MAX_LOG_LINES] raw lines (trimmed, ≤ 200 chars each). */
        val logLines: List<String>,
    )

    companion object {
        const val MAX_LOG_LINES = 40
        const val MAX_LINE_CHARS = 200
        private val INSTALLING_REGEX = Regex("""^\((\d+)/(\d+)\) Installing (\S+)""")
    }

    private val lock = Any()
    private val logLines = ArrayDeque<String>()
    private var totalPackages = 0
    private var donePackages = 0
    private var phase = Phase.FETCHING_INDEX
    private var currentLine = ""
    private var finished = false

    /** Feed one raw output line (stdout or stderr). */
    fun onLine(rawLine: String) {
        val line = rawLine.substringAfterLast('\r').trim()
        if (line.isEmpty()) return
        val clipped = line.take(MAX_LINE_CHARS)
        synchronized(lock) {
            logLines.addLast(clipped)
            while (logLines.size > MAX_LOG_LINES) logLines.removeFirst()
            when {
                line.startsWith("fetch ") -> {
                    // During `apk update` this is the index;
                    // during `apk add` it is a package download.
                    phase = if (totalPackages > 0) Phase.DOWNLOADING else Phase.FETCHING_INDEX
                    currentLine = clipped
                }
                line.startsWith("OK: ") -> {
                    currentLine = clipped
                }
                INSTALLING_REGEX.containsMatchIn(line) -> {
                    phase = Phase.INSTALLING
                    currentLine = clipped
                    val match = INSTALLING_REGEX.find(line)
                    val n = match?.groupValues?.get(1)?.toIntOrNull()
                    val m = match?.groupValues?.get(2)?.toIntOrNull()
                    if (n != null && m != null) {
                        totalPackages = m
                        // Package n is starting; n-1 are done.
                        donePackages = (n - 1).coerceAtLeast(0)
                    }
                }
                line.startsWith("Executing ") -> {
                    phase = Phase.INSTALLING
                    currentLine = clipped
                }
                else -> {
                    // Any other line is still activity worth showing
                    // as the current line, but it changes no counts.
                    if (line.length > 3) currentLine = clipped
                }
            }
        }
    }

    /** Marks the install finished (apk exited 0): all packages done. */
    fun markDone() {
        synchronized(lock) {
            phase = Phase.DONE
            finished = true
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        val done = if (finished) totalPackages else donePackages
        Snapshot(
            totalPackages = totalPackages,
            donePackages = done,
            phase = phase,
            currentLine = currentLine,
            downloadedText = null,
            progress = if (totalPackages > 0) {
                (done.toFloat() / totalPackages).coerceIn(0f, 1f)
            } else {
                null
            },
            logLines = logLines.toList(),
        )
    }
}
