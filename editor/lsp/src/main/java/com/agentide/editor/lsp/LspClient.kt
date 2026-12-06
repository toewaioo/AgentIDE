package com.agentide.editor.lsp

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * JSON-RPC 2.0 client for one LSP server process (Phase 11).
 *
 * Transport: Content-Length framed messages over the server process's
 * stdio (see [JsonRpcFraming]). Requests carry an incrementing `id`;
 * responses are matched on it. A message with a `method` and no `id`
 * is a notification; `textDocument/publishDiagnostics` updates
 * [diagnostics]. A message with a `method` AND an `id` is a request
 * from the server — this client answers it with "method not found"
 * instead of hanging the server.
 *
 * Timeouts: `initialize` 10s, every other request 15s. A timed-out
 * request returns [Result.Failure]; diagnostics are never invented.
 *
 * All JSON is built with kotlinx.serialization's JsonObject builders —
 * no hand-rolled string JSON anywhere.
 *
 * Positions in every method below are 0-based (line, character), as
 * the LSP defines them.
 */
class LspClient(
    private val process: LspProcess,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    companion object {
        const val INITIALIZE_TIMEOUT_MS = 10_000L
        const val REQUEST_TIMEOUT_MS = 15_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonElement?>>()
    private val readerLock = Any()
    private var readerStarted = false
    private var closed = false

    private val _diagnostics = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())

    /** Latest diagnostics per document URI, from publishDiagnostics. */
    val diagnostics: StateFlow<Map<String, List<LspDiagnostic>>> = _diagnostics.asStateFlow()

    /** Completes when the reader loop ends (server exited / client closed). */
    val readerDone: CompletableDeferred<Unit> = CompletableDeferred()

    // --- lifecycle -----------------------------------------------------------

    private fun ensureReader() {
        synchronized(readerLock) {
            if (readerStarted) return
            readerStarted = true
            scope.launch { readerLoop() }
        }
    }

    private suspend fun readerLoop() {
        try {
            while (!closed) {
                val body = try {
                    JsonRpcFraming.readMessage(process.stdout)
                } catch (_: IOException) {
                    break // Stream broke: server died or was destroyed.
                } ?: break // Clean EOF: server exited.
                handleMessage(body)
            }
        } finally {
            // Fail every still-pending request instead of leaving
            // callers hanging on a dead server.
            val error = AppError.Unknown("Language server process ended.")
            pending.values.forEach { it.completeExceptionally(IllegalStateException(error.message)) }
            pending.clear()
            if (!readerDone.isCompleted) readerDone.complete(Unit)
        }
    }

    private fun handleMessage(body: String) {
        val message = try {
            json.parseToJsonElement(body) as? JsonObject ?: return
        } catch (_: Exception) {
            return // Malformed frame: drop it; never crash the reader.
        }
        val id = message["id"]?.jsonPrimitive?.intOrNull
        val method = message["method"]?.jsonPrimitive?.contentOrNull
        when {
            // Response to one of our requests.
            id != null && method == null -> {
                val deferred = pending.remove(id) ?: return
                val error = message["error"]
                if (error != null && error !is JsonNull) {
                    // A non-object error is a protocol violation, not
                    // a reason to kill the reader: report it plainly.
                    val errorObj = error as? JsonObject
                    val code = errorObj?.get("code")?.jsonPrimitive?.intOrNull
                    val detail = errorObj?.get("message")?.jsonPrimitive?.contentOrNull
                        ?: error.toString()
                    deferred.completeExceptionally(
                        IllegalStateException("LSP error $code: $detail"),
                    )
                } else {
                    deferred.complete(message["result"] ?: JsonNull)
                }
            }
            // Notification from the server.
            id == null && method != null -> {
                if (method == "textDocument/publishDiagnostics") {
                    onPublishDiagnostics(message["params"] as? JsonObject)
                }
                // Other notifications (progress, logs, ...) are ignored.
            }
            // Request from the server: answer "method not found".
            id != null && method != null -> {
                sendRaw(
                    buildJsonObject {
                        put("jsonrpc", JsonPrimitive("2.0"))
                        put("id", JsonPrimitive(id))
                        put("error", buildJsonObject {
                            put("code", JsonPrimitive(-32601))
                            put("message", JsonPrimitive("Method not found: $method"))
                        })
                    },
                )
            }
        }
    }

    private fun onPublishDiagnostics(params: JsonObject?) {
        if (params == null) return
        val uri = params["uri"]?.jsonPrimitive?.contentOrNull ?: return
        val list = (params["diagnostics"] as? JsonArray)
            ?.mapNotNull {
                runCatching { parseLspDiagnostic(uri, it.jsonObject) }.getOrNull()
            }
            ?: emptyList()
        _diagnostics.value = _diagnostics.value + (uri to list)
    }

    /** Stops the reader and destroys the server process. */
    fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        try {
            process.stdin.close()
        } catch (_: IOException) {
            // Already gone; nothing to do.
        }
        process.destroy()
    }

    // --- request plumbing ----------------------------------------------------

    private fun sendRaw(message: JsonObject) {
        if (closed) return
        try {
            val bytes = JsonRpcFraming.encode(json.encodeToString(JsonObject.serializer(), message))
            synchronized(process.stdin) {
                process.stdin.write(bytes)
                process.stdin.flush()
            }
        } catch (_: IOException) {
            // Write failed: the reader loop will fail pending requests.
        }
    }

    private fun sendNotification(method: String, params: JsonObject) {
        ensureReader()
        sendRaw(
            buildJsonObject {
                put("jsonrpc", JsonPrimitive("2.0"))
                put("method", JsonPrimitive(method))
                put("params", params)
            },
        )
    }

    /**
     * Sends a request and awaits its `result`, or Failure on timeout /
     * server error / transport failure. Never returns invented data.
     */
    private suspend fun sendRequest(
        method: String,
        params: JsonObject,
        timeoutMs: Long = REQUEST_TIMEOUT_MS,
    ): Result<JsonElement?> {
        ensureReader()
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonElement?>()
        pending[id] = deferred
        sendRaw(
            buildJsonObject {
                put("jsonrpc", JsonPrimitive("2.0"))
                put("id", JsonPrimitive(id))
                put("method", JsonPrimitive(method))
                put("params", params)
            },
        )
        return try {
            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: run {
                    pending.remove(id)
                    return Result.Failure(
                        AppError.Unknown("Language server request timed out: $method"),
                    )
                }
            Result.Success(result)
        } catch (e: CancellationException) {
            pending.remove(id)
            Result.Failure(AppError.Cancelled("Language server request cancelled: $method"))
        } catch (e: Exception) {
            pending.remove(id)
            Result.Failure(AppError.Unknown("Language server request failed: $method: ${e.message}", e))
        }
    }

    // --- LSP methods ---------------------------------------------------------

    /**
     * `initialize` + `initialized`. [rootUri] is a `file://` URI of the
     * project root. Returns the server's capabilities on success.
     */
    suspend fun initialize(rootUri: String): Result<JsonObject> {
        val params = buildJsonObject {
            put("processId", JsonNull)
            put("rootUri", JsonPrimitive(rootUri))
            put("capabilities", buildJsonObject {
                put("textDocument", buildJsonObject {
                    put("synchronization", buildJsonObject { put("didSave", JsonPrimitive(false)) })
                    put("completion", buildJsonObject {
                        put("completionItem", buildJsonObject { put("snippetSupport", JsonPrimitive(true)) })
                    })
                    put("hover", buildJsonObject {})
                    put("definition", buildJsonObject {})
                    put("references", buildJsonObject {})
                    put("formatting", buildJsonObject {})
                    put("rename", buildJsonObject {})
                })
                put("workspace", buildJsonObject {
                    put("workspaceFolders", JsonPrimitive(true))
                })
            })
        }
        return when (val result = sendRequest("initialize", params, INITIALIZE_TIMEOUT_MS)) {
            is Result.Success -> {
                sendNotification("initialized", buildJsonObject {})
                // A server may answer null capabilities: treat it as
                // "no capabilities", never crash on the cast.
                Result.Success(result.value as? JsonObject ?: buildJsonObject {})
            }
            is Result.Failure -> result
        }
    }

    /** `textDocument/didOpen` — full text; this client uses full sync (1). */
    fun didOpen(uri: String, languageId: String, version: Int, text: String) {
        sendNotification(
            "textDocument/didOpen",
            buildJsonObject {
                put("textDocument", buildJsonObject {
                    put("uri", JsonPrimitive(uri))
                    put("languageId", JsonPrimitive(languageId))
                    put("version", JsonPrimitive(version))
                    put("text", JsonPrimitive(text))
                })
            },
        )
    }

    /** `textDocument/didChange` — full document text (sync kind 1). */
    fun didChange(uri: String, version: Int, text: String) {
        sendNotification(
            "textDocument/didChange",
            buildJsonObject {
                put("textDocument", buildJsonObject {
                    put("uri", JsonPrimitive(uri))
                    put("version", JsonPrimitive(version))
                })
                put("contentChanges", buildJsonArray {
                    add(buildJsonObject { put("text", JsonPrimitive(text)) })
                })
            },
        )
    }

    /** `textDocument/didClose`. */
    fun didClose(uri: String) {
        sendNotification(
            "textDocument/didClose",
            buildJsonObject {
                put("textDocument", buildJsonObject { put("uri", JsonPrimitive(uri)) })
            },
        )
    }

    private fun positionParams(uri: String, line: Int, character: Int): JsonObject =
        buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", JsonPrimitive(uri)) })
            put("position", buildJsonObject {
                put("line", JsonPrimitive(line))
                put("character", JsonPrimitive(character))
            })
        }

    /** `textDocument/completion` — returns completion labels only. */
    suspend fun completion(uri: String, line: Int, character: Int): Result<List<String>> =
        when (val result = sendRequest("textDocument/completion", positionParams(uri, line, character))) {
            is Result.Success -> {
                val element = result.value
                val items: JsonArray? = when {
                    element is JsonArray -> element
                    element is JsonObject -> element["items"] as? JsonArray
                    else -> null
                }
                Result.Success(
                    items?.mapNotNull { (it as? JsonObject)?.get("label")?.jsonPrimitive?.contentOrNull }
                        ?: emptyList(),
                )
            }
            is Result.Failure -> result
        }

    /** `textDocument/hover` — returns the hover text, or null when none. */
    suspend fun hover(uri: String, line: Int, character: Int): Result<String?> =
        when (val result = sendRequest("textDocument/hover", positionParams(uri, line, character))) {
            is Result.Success -> {
                // A server may answer null hover legitimately (no
                // symbol here); a null result must come back as a
                // null hover, never as a crash on the cast.
                val contents = (result.value as? JsonObject)?.get("contents")
                val text: String? = when (contents) {
                    is JsonPrimitive -> contents.contentOrNull
                    is JsonObject -> contents["value"]?.jsonPrimitive?.contentOrNull
                    is JsonArray -> contents
                        .mapNotNull {
                            when (it) {
                                is JsonPrimitive -> it.contentOrNull
                                is JsonObject -> it["value"]?.jsonPrimitive?.contentOrNull
                                else -> null
                            }
                        }
                        .joinToString("\n")
                        .takeIf { it.isNotEmpty() }
                    else -> null
                }
                Result.Success(text)
            }
            is Result.Failure -> result
        }

    /** `textDocument/definition` — returns definition locations. */
    suspend fun definition(uri: String, line: Int, character: Int): Result<List<LspLocation>> =
        when (val result = sendRequest("textDocument/definition", positionParams(uri, line, character))) {
            is Result.Success -> Result.Success(parseLocations(result.value))
            is Result.Failure -> result
        }

    /** `textDocument/references` — includes the declaration by default. */
    suspend fun references(uri: String, line: Int, character: Int): Result<List<LspLocation>> {
        val params = buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", JsonPrimitive(uri)) })
            put("position", buildJsonObject {
                put("line", JsonPrimitive(line))
                put("character", JsonPrimitive(character))
            })
            put("context", buildJsonObject { put("includeDeclaration", JsonPrimitive(true)) })
        }
        return when (val result = sendRequest("textDocument/references", params)) {
            is Result.Success -> Result.Success(parseLocations(result.value))
            is Result.Failure -> result
        }
    }

    private fun parseLocations(element: JsonElement?): List<LspLocation> = when (element) {
        is JsonArray -> element.mapNotNull {
            runCatching { parseLspLocation(it.jsonObject) }.getOrNull()
        }
        is JsonObject -> listOfNotNull(runCatching { parseLspLocation(element) }.getOrNull())
        else -> emptyList()
    }

    /** `textDocument/formatting` — tabSize 4, spaces, no trailing trim. */
    suspend fun formatting(uri: String): Result<List<LspTextEdit>> {
        val params = buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", JsonPrimitive(uri)) })
            put("options", buildJsonObject {
                put("tabSize", JsonPrimitive(4))
                put("insertSpaces", JsonPrimitive(true))
            })
        }
        return when (val result = sendRequest("textDocument/formatting", params)) {
            is Result.Success -> {
                val edits = (result.value as? JsonArray)
                    ?.mapNotNull { runCatching { parseLspTextEdit(it.jsonObject) }.getOrNull() }
                    ?: emptyList()
                Result.Success(edits)
            }
            is Result.Failure -> result
        }
    }

    /**
     * `textDocument/rename` — returns workspace edits grouped by
     * document URI. (Intelephense free does not support rename; that
     * server answers with an error, which surfaces here as Failure —
     * never as an invented edit.)
     */
    suspend fun rename(
        uri: String,
        line: Int,
        character: Int,
        newName: String,
    ): Result<Map<String, List<LspTextEdit>>> {
        val params = buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", JsonPrimitive(uri)) })
            put("position", buildJsonObject {
                put("line", JsonPrimitive(line))
                put("character", JsonPrimitive(character))
            })
            put("newName", JsonPrimitive(newName))
        }
        return when (val result = sendRequest("textDocument/rename", params)) {
            is Result.Success -> {
                val changes = (result.value as? JsonObject)?.get("changes") as? JsonObject
                val editsByUri = changes?.entries?.associate { (changeUri, edits) ->
                    changeUri to ((edits as? JsonArray)?.mapNotNull {
                        runCatching { parseLspTextEdit(it.jsonObject) }.getOrNull()
                    } ?: emptyList())
                } ?: emptyMap()
                Result.Success(editsByUri)
            }
            is Result.Failure -> result
        }
    }
}
