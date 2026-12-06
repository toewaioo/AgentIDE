package com.agentide.feature.editor

import com.agentide.editor.lsp.LspTextEdit

/**
 * Pure helpers for LSP completion / hover / rename (v0.21.0).
 *
 * Kept free of Android and ViewModel state so unit tests can drive
 * them directly. All positions here are plain text offsets; the
 * ViewModel converts between offsets and LSP's 0-based (line,
 * character) positions.
 */

/** Characters that belong to an identifier in the languages we serve. */
fun isIdentifierChar(c: Char): Boolean =
    c.isLetterOrDigit() || c == '_' || c == '$'

/**
 * Start offset of the identifier prefix ending at [offset] — the
 * word the cursor is completing. Returns [offset] when the cursor
 * does not sit after an identifier character.
 */
fun identifierPrefixStart(text: String, offset: Int): Int {
    var start = offset.coerceIn(0, text.length)
    while (start > 0 && isIdentifierChar(text[start - 1])) start--
    return start
}

/** The identifier prefix ending at [offset], or "" when there is none. */
fun identifierPrefix(text: String, offset: Int): String {
    val start = identifierPrefixStart(text, offset)
    return if (start == offset) "" else text.substring(start, offset)
}

/**
 * The identifier the cursor sits on or just after, as a
 * (start, end-exclusive) offset pair, or null when there is no
 * identifier there. Used by hover and rename, which need the whole
 * word, not just the prefix.
 */
fun wordRangeAt(text: String, offset: Int): Pair<Int, Int>? {
    val at = offset.coerceIn(0, text.length)
    val onChar = at < text.length && isIdentifierChar(text[at])
    val afterChar = at > 0 && isIdentifierChar(text[at - 1])
    if (!onChar && !afterChar) return null
    var start = at
    while (start > 0 && isIdentifierChar(text[start - 1])) start--
    var end = at
    while (end < text.length && isIdentifierChar(text[end])) end++
    if (start == end) return null
    return start to end
}

/** True when [name] is a usable new identifier (rename target). */
fun isValidIdentifier(name: String): Boolean =
    name.isNotEmpty() && (name.first().isLetter() || name.first() == '_') &&
        name.all(::isIdentifierChar)

/**
 * Applies LSP text edits to [text] and returns the result.
 *
 * Edits are applied from the end of the document backwards, so an
 * edit never shifts the offsets of the edits still to apply. An
 * edit whose range does not fit the text (a stale server answer)
 * is skipped rather than corrupting the document; the caller can
 * compare the count of applied edits with the input when it wants
 * to report a partial apply.
 */
fun applyLspTextEdits(text: String, edits: List<LspTextEdit>): String {
    if (edits.isEmpty()) return text
    val withOffsets = edits.mapNotNull { edit ->
        val start = offsetForLineChar(text, edit.range.start.line, edit.range.start.character)
        val end = offsetForLineChar(text, edit.range.end.line, edit.range.end.character)
        if (start == null || end == null || start > end) null else Triple(start, end, edit.newText)
    }
    // Descending by start offset (ties: longer range first, so a
    // zero-width insert at the same spot lands inside, not outside).
    val ordered = withOffsets.sortedWith(
        compareByDescending<Triple<Int, Int, String>> { it.first }.thenByDescending { it.second },
    )
    var result = text
    for ((start, end, newText) in ordered) {
        result = result.replaceRange(start, end, newText)
    }
    return result
}

/**
 * Offset of a 0-based (line, character) position, clamped to the
 * line — or null when the line does not exist. Mirrors
 * [EditorViewModel]'s 1-based `offsetFor`, in 0-based LSP terms.
 */
internal fun offsetForLineChar(text: String, line: Int, character: Int): Int? {
    if (line < 0 || character < 0) return null
    var currentLine = 0
    var i = 0
    while (i < text.length && currentLine < line) {
        if (text[i] == '\n') currentLine++
        i++
    }
    if (currentLine != line) return null
    val lineStart = i
    val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
    return (lineStart + character).coerceAtMost(lineEnd)
}
