package com.agentide.editor.lsp

import com.agentide.editor.bridge.EditorDiagnostic
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * LSP data model (Phase 11).
 *
 * All positions are 0-based (line, character), exactly as the Language
 * Server Protocol defines them. The bridge-facing [EditorDiagnostic]
 * keeps the same 0-based coordinates; the Monaco frontend adds 1 when
 * it builds markers.
 */

/** LSP DiagnosticSeverity (1–4). Absent severity defaults to Error. */
enum class LspDiagnosticSeverity(val code: Int) {
    ERROR(1),
    WARNING(2),
    INFORMATION(3),
    HINT(4),
    ;

    /** Label used in [EditorDiagnostic.severity] and the frontend. */
    val bridgeLabel: String
        get() = when (this) {
            ERROR -> "error"
            WARNING -> "warning"
            INFORMATION -> "info"
            HINT -> "hint"
        }

    companion object {
        fun fromCode(code: Int?): LspDiagnosticSeverity = when (code) {
            2 -> WARNING
            3 -> INFORMATION
            4 -> HINT
            else -> ERROR // 1, absent, or unknown: never understate a diagnostic.
        }
    }
}

data class LspPosition(val line: Int, val character: Int)

data class LspRange(val start: LspPosition, val end: LspPosition)

data class LspDiagnostic(
    val uri: String,
    val range: LspRange,
    val severity: LspDiagnosticSeverity,
    val message: String,
    val source: String?,
    val code: String?,
) {
    /** Bridge representation; [path] is the workspace-relative path the caller asked about. */
    fun toEditorDiagnostic(path: String): EditorDiagnostic = EditorDiagnostic(
        path = path,
        line = range.start.line,
        column = range.start.character,
        endLine = range.end.line,
        endColumn = range.end.character,
        severity = severity.bridgeLabel,
        message = message,
        source = source,
    )
}

data class LspLocation(val uri: String, val range: LspRange)

data class LspTextEdit(val range: LspRange, val newText: String)

// --- JSON parsing (internal so unit tests can exercise it directly) --------

internal fun JsonObject.stringOrNull(key: String): String? =
    this[key]?.jsonPrimitive?.takeIf { it.isString }?.content

internal fun JsonObject.intOrNull(key: String): Int? =
    this[key]?.jsonPrimitive?.intOrNull

internal fun parseLspPosition(obj: JsonObject): LspPosition = LspPosition(
    line = obj.intOrNull("line") ?: 0,
    character = obj.intOrNull("character") ?: 0,
)

internal fun parseLspRange(obj: JsonObject): LspRange = LspRange(
    start = obj["start"]?.jsonObject?.let(::parseLspPosition) ?: LspPosition(0, 0),
    end = obj["end"]?.jsonObject?.let(::parseLspPosition) ?: LspPosition(0, 0),
)

internal fun parseLspDiagnostic(uri: String, obj: JsonObject): LspDiagnostic = LspDiagnostic(
    uri = uri,
    range = obj["range"]?.jsonObject?.let(::parseLspRange) ?: LspRange(LspPosition(0, 0), LspPosition(0, 0)),
    severity = LspDiagnosticSeverity.fromCode(obj.intOrNull("severity")),
    message = obj.stringOrNull("message") ?: "",
    source = obj.stringOrNull("source"),
    code = obj["code"]?.jsonPrimitive?.takeIf { it.isString }?.content,
)

internal fun parseLspLocation(obj: JsonObject): LspLocation = LspLocation(
    uri = obj.stringOrNull("uri") ?: "",
    range = obj["range"]?.jsonObject?.let(::parseLspRange) ?: LspRange(LspPosition(0, 0), LspPosition(0, 0)),
)

internal fun parseLspTextEdit(obj: JsonObject): LspTextEdit = LspTextEdit(
    range = obj["range"]?.jsonObject?.let(::parseLspRange) ?: LspRange(LspPosition(0, 0), LspPosition(0, 0)),
    newText = obj.stringOrNull("newText") ?: "",
)
