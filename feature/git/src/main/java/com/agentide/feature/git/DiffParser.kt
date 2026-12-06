package com.agentide.feature.git

/**
 * Unified-diff parser for the Git diff viewer (v0.15.0).
 *
 * Turns `git diff` output into structured lines with old/new line
 * numbers, so the viewer can colour added/removed/context rows and
 * show the numbers. Pure (no Android APIs, no git) — unit-tested
 * directly. Tolerant of truncated input: a diff cut mid-hunk (the
 * viewer caps text at 10,000 chars) still parses, and anything
 * unrecognised becomes META instead of crashing the viewer.
 */

enum class DiffLineKind {
    /** `diff --git …` — starts a new file's diff. */
    FILE_HEADER,
    /** `@@ -a,b +c,d @@` — starts a hunk and resets the counters. */
    HUNK_HEADER,
    ADDED,
    REMOVED,
    CONTEXT,
    /** `index`, `---`, `+++`, `\ No newline…`, `Binary files…`, anything else. */
    META,
}

data class DiffLine(
    val kind: DiffLineKind,
    /** Full line text, including the leading `+`/`-`/space marker. */
    val text: String,
    /** 1-based line number in the old file, or null. */
    val oldLine: Int? = null,
    /** 1-based line number in the new file, or null. */
    val newLine: Int? = null,
)

private val ANSI_CODE = Regex("\u001B\\[[0-9;]*[A-Za-z]")
private val HUNK_HEADER = Regex("@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@")

/** Parses unified-diff [text] into display lines. */
fun parseDiff(text: String): List<DiffLine> {
    if (text.isBlank()) return emptyList()
    val lines = text.replace(ANSI_CODE, "").split('\n')
        .let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
    val out = ArrayList<DiffLine>(lines.size)
    var oldLine = 0
    var newLine = 0
    var inHunk = false
    for (raw in lines) {
        when {
            raw.startsWith("diff --git ") -> {
                out += DiffLine(DiffLineKind.FILE_HEADER, raw)
                inHunk = false
            }
            raw.startsWith("@@ ") -> {
                val match = HUNK_HEADER.find(raw)
                if (match != null) {
                    oldLine = match.groupValues[1].toInt()
                    newLine = match.groupValues[2].toInt()
                    inHunk = true
                    out += DiffLine(DiffLineKind.HUNK_HEADER, raw)
                } else {
                    out += DiffLine(DiffLineKind.META, raw)
                }
            }
            inHunk && raw.startsWith("+") && !raw.startsWith("+++") -> {
                out += DiffLine(DiffLineKind.ADDED, raw, oldLine = null, newLine = newLine)
                newLine++
            }
            inHunk && raw.startsWith("-") && !raw.startsWith("---") -> {
                out += DiffLine(DiffLineKind.REMOVED, raw, oldLine = oldLine, newLine = null)
                oldLine++
            }
            inHunk && raw.startsWith(" ") -> {
                out += DiffLine(DiffLineKind.CONTEXT, raw, oldLine = oldLine, newLine = newLine)
                oldLine++
                newLine++
            }
            raw.startsWith("\\ ") -> {
                out += DiffLine(DiffLineKind.META, raw)
            }
            else -> {
                out += DiffLine(DiffLineKind.META, raw)
            }
        }
    }
    return out
}
