package com.agentide.editor.bridge

import android.webkit.JavascriptInterface
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.filesystem.PathValidator
import com.agentide.core.filesystem.WorkspaceService
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * One diagnostic for one file, in bridge coordinates.
 *
 * Positions are 0-based (line, column), exactly as the LSP reports
 * them. The Monaco frontend adds 1 when it builds markers.
 * `severity` is one of "error" | "warning" | "info" | "hint".
 */
data class EditorDiagnostic(
    val path: String,
    val line: Int,
    val column: Int,
    val endLine: Int,
    val endColumn: Int,
    val severity: String,
    val message: String,
    val source: String? = null,
)

/**
 * Supplies diagnostics for a document. Implemented by
 * `com.agentide.editor.lsp.LspManager` in :editor:lsp; the interface
 * lives here so :editor:bridge never depends on :editor:lsp (which
 * would be a module cycle — :editor:lsp depends on this module).
 *
 * Implementations must never invent diagnostics: when no server runs
 * for the document, emit an empty list.
 */
interface DiagnosticsProvider {
    fun diagnosticsFor(path: String): Flow<List<EditorDiagnostic>>
}

/**
 * The WebView-facing bridge for the Monaco editor.
 *
 * Attached to the editor WebView as `window.AgentIDE` via
 * `addJavascriptInterface`. It exposes exactly ONE method —
 * [postMessage] — which takes a single JSON string and dispatches it
 * through [EditorBridgeProtocol]. No other native API is reachable
 * from JavaScript, and no method accepts an unvalidated path.
 *
 * Responses are delivered by evaluating JavaScript
 * (`window.__agentIDE_onMessage(<json>)`) on the WebView — the
 * [responseSink] is provided by the editor screen (Phase 3).
 *
 * @param diagnosticsProvider optional LSP diagnostics source. When
 *   null, `diagnostics.request` answers with an error instead of
 *   fake diagnostics; the app/feature wiring supplies the real
 *   LspManager here.
 * @param onCursorChanged optional Phase 3 callback: persists the
 *   cursor per tab. [onContentChanged] marks a tab dirty, and
 *   [onFileSaved] clears the dirty mark. Callbacks run on the
 *   bridge's IO scope; callers must switch scope if they touch the UI.
 */
class EditorBridge(
    private val workspaceService: WorkspaceService,
    private val projectRoot: File,
    private val responseSink: (String) -> Unit,
    private val diagnosticsProvider: DiagnosticsProvider? = null,
    private val onCursorChanged: ((path: String, line: Int, column: Int) -> Unit)? = null,
    private val onContentChanged: ((path: String) -> Unit)? = null,
    private val onFileSaved: ((path: String) -> Unit)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val protocol = EditorBridgeProtocol

    companion object {
        /** How long a diagnostics.request waits for the provider's latest value. */
        private const val DIAGNOSTICS_TIMEOUT_MS = 5_000L

        /** Files larger than 1 MiB are refused (plain-text fallback is not implemented yet). */
        const val MAX_FILE_SIZE_BYTES: Long = 1_048_576L
    }

    @JavascriptInterface
    fun postMessage(rawJson: String) {
        val message = protocol.parse(rawJson)
        if (message == null) {
            responseSink(protocol.errorResponse("unknown", "bad_message", "Malformed bridge message."))
            return
        }
        scope.launch {
            when (EditorBridgeProtocol.EditorMessageType.fromWire(message.type)) {
                EditorBridgeProtocol.EditorMessageType.FILE_READ -> handleFileRead(message)
                EditorBridgeProtocol.EditorMessageType.FILE_WRITE -> handleFileWrite(message)
                EditorBridgeProtocol.EditorMessageType.DIAGNOSTICS_REQUEST -> handleDiagnosticsRequest(message)
                EditorBridgeProtocol.EditorMessageType.CURSOR_CHANGED -> handleCursorChanged(message)
                EditorBridgeProtocol.EditorMessageType.CONTENT_CHANGED -> handleContentChanged(message)
                EditorBridgeProtocol.EditorMessageType.CANCEL -> {
                    // Phase 3: cancel the in-flight request with this id.
                    // No request tracking exists yet; acknowledged, not faked.
                }
                else -> responseSink(
                    protocol.errorResponse(
                        message.id,
                        "unsupported",
                        "Message type ${message.type} is not implemented yet.",
                    ),
                )
            }
        }
    }

    /**
     * Handles a `cursor.changed` message: invokes [onCursorChanged]
     * and acks (the frontend awaits a response for every request, so
     * the ack keeps the pending promise from leaking).
     */
    private fun handleCursorChanged(message: EditorBridgeProtocol.BridgeMessage) {
        val payload = message.payload
        val path = (payload["path"] as? JsonPrimitive)?.contentOrNull
        val line = (payload["line"] as? JsonPrimitive)?.intOrNull
        val column = (payload["column"] as? JsonPrimitive)?.intOrNull
        if (path != null && line != null && column != null) {
            onCursorChanged?.invoke(path, line, column)
        }
        responseSink(ack(message))
    }

    /**
     * Handles a `content.changed` message: invokes [onContentChanged]
     * (marks the tab dirty) and acks. The content itself is not
     * carried — the editor holds it and saves via `file.write`.
     */
    private fun handleContentChanged(message: EditorBridgeProtocol.BridgeMessage) {
        val path = (message.payload["path"] as? JsonPrimitive)?.contentOrNull
        if (path != null) {
            onContentChanged?.invoke(path)
        }
        responseSink(ack(message))
    }

    /** Minimal success ack: same id and type, empty payload. */
    private fun ack(message: EditorBridgeProtocol.BridgeMessage): String =
        protocol.json.encodeToString(
            EditorBridgeProtocol.BridgeMessage.serializer(),
            EditorBridgeProtocol.BridgeMessage(
                id = message.id,
                type = message.type,
                payload = JsonObject(emptyMap()),
            ),
        )

    private suspend fun handleFileRead(message: EditorBridgeProtocol.BridgeMessage) {
        val payload = try {
            protocol.json.decodeFromString<EditorBridgeProtocol.FileReadPayload>(
                message.payload.toString(),
            )
        } catch (_: Exception) {
            responseSink(protocol.errorResponse(message.id, "bad_payload", "file.read needs {path}."))
            return
        }
        val file = PathValidator.resolveInsideWorkspace(projectRoot, payload.path)
            ?: run {
                responseSink(
                    protocol.errorResponse(message.id, "invalid_path", "Path is outside the workspace."),
                )
                return
            }
        // Large-file guard (Phase 3): refuse files over 1 MiB instead
        // of loading them into Monaco. The length check is best-effort
        // when the file is not a real Android file (runtime FS); the
        // content-length check below is the backstop.
        if (file.exists() && file.length() > MAX_FILE_SIZE_BYTES) {
            responseSink(
                protocol.errorResponse(
                    message.id,
                    "file_too_large",
                    "File is too large to open (over 1 MB) — plain-text fallback not implemented yet.",
                ),
            )
            return
        }
        when (val result = workspaceService.readText(projectRoot, payload.path)) {
            is Result.Success -> {
                if (result.value.length > MAX_FILE_SIZE_BYTES) {
                    responseSink(
                        protocol.errorResponse(
                            message.id,
                            "file_too_large",
                            "File is too large to open (over 1 MB) — plain-text fallback not implemented yet.",
                        ),
                    )
                    return
                }
                val payloadJson = protocol.json.encodeToJsonElement(
                    EditorBridgeProtocol.FileContentPayload.serializer(),
                    EditorBridgeProtocol.FileContentPayload(
                        path = payload.path,
                        content = result.value,
                        language = languageFor(file.name),
                    ),
                ) as kotlinx.serialization.json.JsonObject
                responseSink(
                    protocol.json.encodeToString(
                        EditorBridgeProtocol.BridgeMessage.serializer(),
                        EditorBridgeProtocol.BridgeMessage(
                            id = message.id,
                            type = EditorBridgeProtocol.EditorResponseType.FILE_CONTENT.wire,
                            payload = payloadJson,
                        ),
                    ),
                )
            }
            is Result.Failure -> responseSink(
                protocol.errorResponse(message.id, "read_failed", describe(result.error)),
            )
        }
    }

    private suspend fun handleFileWrite(message: EditorBridgeProtocol.BridgeMessage) {
        val payload = try {
            protocol.json.decodeFromString<EditorBridgeProtocol.FileWritePayload>(
                message.payload.toString(),
            )
        } catch (_: Exception) {
            responseSink(protocol.errorResponse(message.id, "bad_payload", "file.write needs {path, content}."))
            return
        }
        if (PathValidator.resolveInsideWorkspace(projectRoot, payload.path) == null) {
            responseSink(protocol.errorResponse(message.id, "invalid_path", "Path is outside the workspace."))
            return
        }
        when (val result = workspaceService.writeText(projectRoot, payload.path, payload.content)) {
            is Result.Success -> {
                onFileSaved?.invoke(payload.path)
                responseSink(
                    protocol.json.encodeToString(
                        EditorBridgeProtocol.BridgeMessage.serializer(),
                        EditorBridgeProtocol.BridgeMessage(
                            id = message.id,
                            type = EditorBridgeProtocol.EditorResponseType.FILE_SAVED.wire,
                        ),
                    ),
                )
            }
            is Result.Failure -> responseSink(
                protocol.errorResponse(message.id, "write_failed", describe(result.error)),
            )
        }
    }

    private suspend fun handleDiagnosticsRequest(message: EditorBridgeProtocol.BridgeMessage) {
        val payload = try {
            protocol.json.decodeFromString<EditorBridgeProtocol.DiagnosticsRequestPayload>(
                message.payload.toString(),
            )
        } catch (_: Exception) {
            responseSink(protocol.errorResponse(message.id, "bad_payload", "diagnostics.request needs {path}."))
            return
        }
        if (PathValidator.resolveInsideWorkspace(projectRoot, payload.path) == null) {
            responseSink(
                protocol.errorResponse(message.id, "invalid_path", "Path is outside the workspace."),
            )
            return
        }
        val provider = diagnosticsProvider
        if (provider == null) {
            // No LSP wired in: say so honestly instead of inventing
            // an empty-or-not diagnostics answer.
            responseSink(
                protocol.errorResponse(message.id, "diagnostics_unavailable", "No diagnostics provider is configured."),
            )
            return
        }
        // The provider's flow always has a current value (StateFlow);
        // an empty list means "no server / no diagnostics", which is
        // an honest answer, not a fake one.
        val diagnostics = withTimeoutOrNull(DIAGNOSTICS_TIMEOUT_MS) {
            provider.diagnosticsFor(payload.path).first()
        }
        if (diagnostics == null) {
            responseSink(
                protocol.errorResponse(message.id, "diagnostics_timeout", "Timed out waiting for diagnostics."),
            )
            return
        }
        val payloadJson = protocol.json.encodeToJsonElement(
            EditorBridgeProtocol.DiagnosticsPayload.serializer(),
            EditorBridgeProtocol.DiagnosticsPayload(
                path = payload.path,
                diagnostics = diagnostics.map {
                    EditorBridgeProtocol.LspDiagnosticDto(
                        path = it.path,
                        line = it.line,
                        column = it.column,
                        endLine = it.endLine,
                        endColumn = it.endColumn,
                        severity = it.severity,
                        message = it.message,
                        source = it.source,
                    )
                },
            ),
        ) as kotlinx.serialization.json.JsonObject
        responseSink(
            protocol.json.encodeToString(
                EditorBridgeProtocol.BridgeMessage.serializer(),
                EditorBridgeProtocol.BridgeMessage(
                    id = message.id,
                    type = EditorBridgeProtocol.EditorResponseType.DIAGNOSTICS.wire,
                    payload = payloadJson,
                ),
            ),
        )
    }

    private fun describe(error: AppError): String = error.message

    private fun languageFor(fileName: String): String = when (fileName.substringAfterLast('.', "")) {
        "kt", "kts" -> "kotlin"
        "java" -> "java"
        "py" -> "python"
        "js" -> "javascript"
        "ts" -> "typescript"
        "tsx" -> "typescriptreact"
        "jsx" -> "javascriptreact"
        "json" -> "json"
        "html", "htm" -> "html"
        "css" -> "css"
        "rs" -> "rust"
        "go" -> "go"
        "php" -> "php"
        "md" -> "markdown"
        "xml" -> "xml"
        "sh" -> "shell"
        "toml" -> "toml"
        "yaml", "yml" -> "yaml"
        else -> "plaintext"
    }
}
