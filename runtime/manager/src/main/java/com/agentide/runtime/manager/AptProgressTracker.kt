package com.agentide.runtime.manager

/**
 * Parses `apt-get update` / `apt-get install` output (v0.5.4) into
 * live install progress: how many packages are done, how many
 * there are in total, what apt is doing right now, and a tail of
 * the raw output for the live log in Settings.
 *
 * Pure Kotlin, no Android APIs — unit-tested in
 * AptProgressTrackerTest. Feed it one output line at a time via
 * [onLine]; read the current state with [snapshot]. All methods
 * are safe to call from any thread (guarded by one lock).
 *
 * What apt actually prints (Ubuntu 24.04, non-TTY, so lines end
 * with \n; progress redraws use \r, handled by taking the last
 * \r-separated segment):
 * - `0 upgraded, 123 newly installed, 0 to remove and 0 not upgraded.`
 *   → the total, parsed once.
 * - `Need to get 412 MB of archives.` / `Get:1 http://… pkg ver [123 kB]`
 *   → downloading.
 * - `Fetched 412 MB in 12s (34.1 MB/s)` → download finished.
 * - `Unpacking pkg (ver) …` / `Setting up pkg (ver) …`
 *   → one package unpacked / done. `Setting up` is counted once
 *   per package name (a Set dedupes).
 * - `Processing triggers for …` → ignored for counting.
 */
class AptProgressTracker {

    /** What apt is doing right now. */
    enum class Phase {
        READING_LISTS,
        DOWNLOADING,
        UNPACKING,
        SETTING_UP,
        DONE,
    }

    data class Snapshot(
        val totalPackages: Int,
        val donePackages: Int,
        val phase: Phase,
        /** The last meaningful activity line (trimmed, ≤ 200 chars). */
        val currentLine: String,
        /** e.g. "Fetched 412 MB in 12s (34.1 MB/s)", null until seen. */
        val downloadedText: String?,
        /** done/total, null while the total is unknown. */
        val progress: Float?,
        /** Last [MAX_LOG_LINES] raw lines (trimmed, ≤ 200 chars each). */
        val logLines: List<String>,
    )

    companion object {
        const val MAX_LOG_LINES = 40
        const val MAX_LINE_CHARS = 200
        private val NEWLY_INSTALLED_REGEX = Regex("""(\d+) newly installed""")
        private val SETTING_UP_REGEX = Regex("""^Setting up (\S+)""")
        private val UNPACKING_REGEX = Regex("""^Unpacking (\S+)""")
    }

    private val lock = Any()
    private val logLines = ArrayDeque<String>()
    private val donePackagesSet = HashSet<String>()
    private var totalPackages = 0
    private var phase = Phase.READING_LISTS
    private var currentLine = ""
    private var downloadedText: String? = null
    private var finished = false

    /** Feed one raw output line (stdout or stderr). */
    fun onLine(rawLine: String) {
        // apt redraws progress with \r: the last segment is the
        // line's final state; earlier segments are stale redraws.
        val line = rawLine.substringAfterLast('\r').trim()
        if (line.isEmpty()) return
        val clipped = line.take(MAX_LINE_CHARS)
        synchronized(lock) {
            logLines.addLast(clipped)
            while (logLines.size > MAX_LOG_LINES) logLines.removeFirst()
            when {
                line.startsWith("Reading package lists") -> {
                    phase = Phase.READING_LISTS
                    currentLine = clipped
                }
                line.startsWith("Need to get ") -> {
                    phase = Phase.DOWNLOADING
                    currentLine = clipped
                }
                line.startsWith("Get:") -> {
                    phase = Phase.DOWNLOADING
                    currentLine = clipped
                }
                line.startsWith("Fetched ") -> {
                    downloadedText = clipped
                    currentLine = clipped
                }
                UNPACKING_REGEX.containsMatchIn(line) -> {
                    phase = Phase.UNPACKING
                    currentLine = clipped
                }
                SETTING_UP_REGEX.containsMatchIn(line) -> {
                    phase = Phase.SETTING_UP
                    currentLine = clipped
                    val pkg = SETTING_UP_REGEX.find(line)?.groupValues?.get(1)
                    if (pkg != null) donePackagesSet.add(pkg)
                }
                else -> {
                    // Any other line is still activity worth showing
                    // as the current line, but it changes no counts.
                    if (line.length > 3) currentLine = clipped
                }
            }
            if (totalPackages == 0) {
                NEWLY_INSTALLED_REGEX.find(line)?.groupValues?.get(1)
                    ?.toIntOrNull()?.let { totalPackages = it }
            }
        }
    }

    /** Marks the install finished (apt exited 0): all packages done. */
    fun markDone() {
        synchronized(lock) {
            phase = Phase.DONE
            finished = true
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        val done = if (finished) totalPackages else donePackagesSet.size
        Snapshot(
            totalPackages = totalPackages,
            donePackages = done,
            phase = phase,
            currentLine = currentLine,
            downloadedText = downloadedText,
            progress = if (totalPackages > 0) {
                (done.toFloat() / totalPackages).coerceIn(0f, 1f)
            } else {
                null
            },
            logLines = logLines.toList(),
        )
    }
}
