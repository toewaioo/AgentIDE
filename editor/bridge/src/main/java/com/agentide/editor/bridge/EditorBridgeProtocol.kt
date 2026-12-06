package com.agentide.editor.bridge

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Editor bridge protocol — typed JSON messages between the Monaco
 * WebView (editor-frontend/src/editor.ts) and Kotlin.
 *
 * Every message carries:
 * - `id`: unique request id (the response echoes it).
 * - `type`: one of the [EditorMessageType] values below.
 * - `payload`: a validated JSON object for that type.
 *
 * Rules:
 * - The WebView may only navigate to local assets
 *   (WebViewAssetLoader, https://appassets.androidplatform.net).
 * - The bridge exposes ONLY the operations below. There is no
 *   generic "run native code" or "read arbitrary path" message.
 * - Every request gets a response: success with a payload, or an
 *   error with a message. Cancellation is signalled by the editor
 *   sending a `cancel` message with the original request id.
 * - Payloads are validated in Kotlin before any filesystem access,
 *   and every path goes through PathValidator.
 */
object EditorBridgeProtocol {

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    /** Message types the WebView may send to Android. */
    enum class EditorMessageType(val wire: String) {
        FILE_READ("file.read"),
        FILE_WRITE("file.write"),
        FILE_LIST("file.list"),
        DIAGNOSTICS_REQUEST("diagnostics.request"),
        CURSOR_CHANGED("cursor.changed"),
        CONTENT_CHANGED("content.changed"),
        CANCEL("cancel"),
        ;

        companion object {
            fun fromWire(wire: String): EditorMessageType? = entries.firstOrNull { it.wire == wire }
        }
    }

    /** Message types Android may send to the WebView. */
    enum class EditorResponseType(val wire: String) {
        FILE_CONTENT("file.content"),
        FILE_SAVED("file.saved"),
        FILE_LIST_RESULT("file.list.result"),
        DIAGNOSTICS("diagnostics"),
        ERROR("error"),
    }

    @Serializable
    data class BridgeMessage(
        val id: String,
        val type: String,
        val payload: JsonObject = JsonObject(emptyMap()),
    )

    @Serializable
    data class FileReadPayload(val path: String)

    @Serializable
    data class FileWritePayload(val path: String, val content: String)

    @Serializable
    data class FileContentPayload(val path: String, val content: String, val language: String)

    /** WebView asks for the latest diagnostics for one file. */
    @Serializable
    data class DiagnosticsRequestPayload(val path: String)

    /**
     * One diagnostic in a `diagnostics` response. Coordinates are
     * 0-based (line, column), exactly as the LSP reports them; the
     * Monaco frontend adds 1 when it builds markers. `severity` is
     * one of "error" | "warning" | "info" | "hint".
     */
    @Serializable
    data class LspDiagnosticDto(
        val path: String,
        val line: Int,
        val column: Int,
        val endLine: Int,
        val endColumn: Int,
        val severity: String,
        val message: String,
        val source: String? = null,
    )

    /** Android answers a diagnostics.request with this payload. */
    @Serializable
    data class DiagnosticsPayload(
        val path: String,
        val diagnostics: List<LspDiagnosticDto> = emptyList(),
    )

    @Serializable
    data class ErrorPayload(val code: String, val message: String)

    /**
     * Parses and validates an incoming bridge message.
     * Returns null when the message is malformed or the type is unknown —
     * the bridge then replies with an `error` message instead of acting.
     */
    fun parse(raw: String): BridgeMessage? = try {
        val message = json.decodeFromString<BridgeMessage>(raw)
        if (message.id.isBlank()) return null
        if (EditorMessageType.fromWire(message.type) == null) return null
        message
    } catch (_: Exception) {
        null
    }

    fun errorResponse(id: String, code: String, message: String): String =
        json.encodeToString(
            BridgeMessage.serializer(),
            BridgeMessage(
                id = id,
                type = EditorResponseType.ERROR.wire,
                payload = json.encodeToJsonElement(
                    ErrorPayload.serializer(),
                    ErrorPayload(code = code, message = message),
                ) as JsonObject,
            ),
        )
}
