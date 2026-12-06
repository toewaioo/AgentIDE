package com.agentide.agent.opencode

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.security.SecureStorage
import com.agentide.core.security.SecureStorageKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * OkHttp implementation of [OpenCodeClient].
 *
 * Wire shapes are the verified OpenCode v2 shapes (OpenAPI 3.1.0,
 * https://opencode.ai/docs/server): `{data: ...}` response
 * envelopes, `location: {directory}` on session create,
 * `{"decision": ...}` on permission reply, POST
 * /api/session/{id}/interrupt, and a `{"text": ...}` prompt body
 * with no per-prompt model. Nothing returns fake data — every
 * failure is a typed [Result.Failure], and HTTP errors surface
 * their status code.
 *
 * [subscribeEvents] reconnects indefinitely with exponential
 * backoff (1s, 2s, 4s, 8s, 16s, capped at 30s). On each reconnect
 * it emits a LOCAL marker event of type `connection.gap` — this is
 * explicitly a client-side marker, NOT a server event — and then
 * re-lists sessions to resynchronise (a failure of that re-list is
 * emitted as a [Result.Failure], never papered over). Events sent
 * while disconnected are lost (SSE has no replay).
 */
class OkHttpOpenCodeClient(
    private val secureStorage: SecureStorage,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val okHttp: OkHttpClient = defaultClient(),
) : OpenCodeClient {

    companion object {
        /** Local server only. Never point this at a remote host. */
        const val DEFAULT_BASE_URL = "http://127.0.0.1:4096"
        const val AUTH_USER = "opencode"

        /** Client-side marker type emitted on SSE reconnect (not a server event). */
        const val CONNECTION_GAP_EVENT_TYPE = "connection.gap"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS) // SSE stream stays open indefinitely.
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        // Omit nulls from request bodies (the v2 spec marks these fields nullable).
        explicitNulls = false
    }

    private suspend fun password(): Result<String> {
        val stored = secureStorage.get(SecureStorageKeys.OPENCODE_PASSWORD)
        return if (stored.isNullOrBlank()) {
            Result.Failure(AppError.AgentUnavailable("OpenCode password is not configured."))
        } else {
            Result.Success(stored)
        }
    }

    private fun authedRequest(password: String, builder: Request.Builder): Request =
        builder.header("Authorization", Credentials.basic(AUTH_USER, password)).build()

    private fun <T> decode(body: String, deserializer: (String) -> T): Result<T> = try {
        Result.Success(deserializer(body))
    } catch (e: Exception) {
        Result.Failure(AppError.AgentUnavailable("Could not parse OpenCode response: ${e.message}"))
    }

    /**
     * Executes one authed request. Blocking OkHttp call — callers run
     * this on an IO dispatcher. Any non-2xx response is a Failure
     * carrying the HTTP status code; transport errors carry the
     * underlying message. No response body is ever treated as success
     * when the status is an error.
     */
    private suspend fun executeAuthed(builder: Request.Builder): Result<String> {
        val pw = when (val r = password()) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }
        return try {
            okHttp.newCall(authedRequest(pw, builder)).execute().use { response ->
                if (!response.isSuccessful) {
                    Result.Failure(
                        AppError.AgentUnavailable(
                            "OpenCode server returned HTTP ${response.code} for ${builder.build().url}",
                        ),
                    )
                } else {
                    Result.Success(response.body?.string().orEmpty())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Failure(AppError.AgentUnavailable("Cannot reach OpenCode server: ${e.message}"))
        }
    }

    private suspend fun get(path: String): Result<String> =
        executeAuthed(Request.Builder().url("$baseUrl$path").get())

    private suspend fun postJson(path: String, bodyJson: String): Result<String> =
        executeAuthed(
            Request.Builder()
                .url("$baseUrl$path")
                .post(bodyJson.toRequestBody("application/json".toMediaType())),
        )

    /** POST with an empty body (endpoints that take no request body, e.g. interrupt). */
    private suspend fun postEmpty(path: String): Result<String> =
        executeAuthed(
            Request.Builder()
                .url("$baseUrl$path")
                .post(ByteArray(0).toRequestBody()),
        )

    private fun <T> decodeEnvelope(body: String, decode: (String) -> T): Result<T> =
        decode(body, decode)

    override suspend fun getInfo(): Result<ServerInfo> =
        when (val r = get("/api/info")) {
            is Result.Success -> decode(r.value) { json.decodeFromString<ServerInfo>(it) }
            is Result.Failure -> r
        }

    override suspend fun listSessions(): Result<List<SessionInfo>> =
        when (val r = get("/api/session")) {
            is Result.Success -> decodeEnvelope(r.value) {
                json.decodeFromString<DataListEnvelope<SessionInfo>>(it).data
            }
            is Result.Failure -> r
        }

    override suspend fun createSession(
        directory: String,
        title: String?,
        model: ModelRef?,
    ): Result<SessionInfo> {
        val bodyJson = json.encodeToString(
            CreateSessionRequest.serializer(),
            CreateSessionRequest(
                title = title,
                model = model,
                location = directory.takeIf { it.isNotBlank() }?.let { LocationRef(it) },
            ),
        )
        return when (val r = postJson("/api/session", bodyJson)) {
            is Result.Success -> decodeEnvelope(r.value) {
                json.decodeFromString<DataEnvelope<SessionInfo>>(it).data
            }
            is Result.Failure -> r
        }
    }

    override suspend fun sendPrompt(
        sessionId: String,
        prompt: String,
        model: ModelRef?,
    ): Result<PromptResponse> {
        // v2 session.prompt takes no model: the model belongs to the
        // session (set at creation). `model` is ignored by design; see
        // the OpenCodeClient KDoc. The response is {data: Session.Inbox.User};
        // its `id` is the queued message id.
        val bodyJson = json.encodeToString(
            PromptRequest.serializer(),
            PromptRequest(text = prompt),
        )
        return when (val r = postJson("/api/session/$sessionId/prompt", bodyJson)) {
            is Result.Success -> decodeEnvelope(r.value) {
                json.decodeFromString<DataEnvelope<PromptResponse>>(it).data
            }
            is Result.Failure -> r
        }
    }

    override fun subscribeEvents(): Flow<Result<OpenCodeEvent>> = flow {
        val pw = when (val r = password()) {
            is Result.Success -> r.value
            is Result.Failure -> {
                emit(r)
                return@flow
            }
        }
        var backoffAttempt = 0
        var firstAttempt = true
        while (true) {
            if (!firstAttempt) {
                // Reconnect marker: explicitly client-side, never a
                // fake server event. Then resynchronise by re-listing
                // sessions; a failed re-list is emitted honestly.
                emit(
                    Result.Success(
                        OpenCodeEvent(
                            type = CONNECTION_GAP_EVENT_TYPE,
                            rawJson = "{\"gap\":true}",
                        ),
                    ),
                )
                when (val resync = listSessions()) {
                    is Result.Success -> Unit // Sessions re-listed; nothing to emit.
                    is Result.Failure -> emit(resync)
                }
            }
            firstAttempt = false
            try {
                val request = authedRequest(
                    pw,
                    Request.Builder().url("$baseUrl/api/event").get(),
                )
                okHttp.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        emit(
                            Result.Failure(
                                AppError.AgentUnavailable(
                                    "OpenCode event stream returned HTTP ${response.code}",
                                ),
                            ),
                        )
                    } else {
                        val source = response.body?.source()
                        if (source == null) {
                            emit(
                                Result.Failure(
                                    AppError.AgentUnavailable("Empty OpenCode event stream."),
                                ),
                            )
                        } else {
                            // Connected: reset the backoff ladder.
                            backoffAttempt = 0
                            var dataBuffer = StringBuilder()
                            // Multi-line `data:` values accumulate, joined
                            // with "\n" per the SSE spec; ":" lines are
                            // heartbeats/comments; `event:` lines are
                            // ignored (the type lives inside the JSON).
                            while (!source.exhausted()) {
                                val line = source.readUtf8Line() ?: break
                                when {
                                    line.startsWith("data:") -> {
                                        val value = line.removePrefix("data:").trimStart()
                                        if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                                        dataBuffer.append(value)
                                    }
                                    line.isBlank() && dataBuffer.isNotEmpty() -> {
                                        val raw = dataBuffer.toString()
                                        dataBuffer = StringBuilder()
                                        emit(
                                            Result.Success(
                                                OpenCodeEvent(
                                                    type = extractType(raw),
                                                    sessionId = extractSessionId(raw),
                                                    rawJson = raw,
                                                ),
                                            ),
                                        )
                                    }
                                    line.startsWith(":") -> Unit // SSE comment / heartbeat.
                                    else -> Unit // e.g. "event:" lines.
                                }
                            }
                            // Stream ended without an error: the server
                            // closed it (or the connection dropped).
                            // Fall through to backoff + reconnect below.
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Transport failure mid-stream (disconnect, reset).
                // No fake event is emitted; the gap marker on the next
                // loop iteration says a gap may have happened.
            }
            // Exponential backoff: 1s, 2s, 4s, 8s, 16s, then 30s cap.
            val delayMs = min(30_000L, 1_000L shl min(backoffAttempt, 5))
            backoffAttempt++
            delay(delayMs)
        }
    }

    /** Best-effort type extraction; the full payload stays in [OpenCodeEvent.rawJson]. */
    private fun extractType(rawJson: String): String = try {
        val obj = json.parseToJsonElement(rawJson).jsonObject
        (obj["type"] as? JsonPrimitive)?.content ?: "unknown"
    } catch (_: Exception) {
        "unknown"
    }

    /**
     * Best-effort session extraction: v2 events carry the session in
     * `data.sessionID` (top-level `sessionID` as a fallback).
     */
    private fun extractSessionId(rawJson: String): String? = try {
        val obj = json.parseToJsonElement(rawJson).jsonObject
        val data = obj["data"] as? JsonObject
        ((data?.get("sessionID") ?: obj["sessionID"]) as? JsonPrimitive)?.content
    } catch (_: Exception) {
        null
    }

    override suspend fun replyToPermission(
        permissionId: String,
        reply: PermissionReply,
    ): Result<Unit> {
        // Compound id "sessionId/requestId" (see OpenCodeClient KDoc).
        val parts = permissionId.split("/", limit = 2)
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return Result.Failure(
                AppError.AgentUnavailable(
                    "Permission id \"$permissionId\" is not a \"sessionId/requestId\" pair.",
                ),
            )
        }
        val (sessionId, requestId) = parts
        val bodyJson = json.encodeToString(
            PermissionReplyRequest.serializer(),
            PermissionReplyRequest(decision = reply.toWireValue()),
        )
        return when (
            val r = postJson("/api/session/$sessionId/permission/$requestId/reply", bodyJson)
        ) {
            is Result.Success -> Result.Success(Unit)
            is Result.Failure -> r
        }
    }

    override suspend fun interrupt(sessionId: String): Result<Unit> {
        return when (val r = postEmpty("/api/session/$sessionId/interrupt")) {
            is Result.Success -> decode(r.value) {
                json.decodeFromString<SessionInterruptResponse>(it)
            }.map { }
            is Result.Failure -> r
        }
    }

    override suspend fun getSessionMessages(sessionId: String): Result<List<SessionMessage>> =
        when (val r = get("/api/session/$sessionId/message?order=asc&limit=100")) {
            is Result.Success -> decodeEnvelope(r.value) {
                json.decodeFromString<DataListEnvelope<SessionMessage>>(it).data
            }
            is Result.Failure -> r
        }

    override suspend fun listModels(): Result<List<ModelInfo>> =
        when (val r = get("/api/model")) {
            is Result.Success -> decodeEnvelope(r.value) {
                json.decodeFromString<DataListEnvelope<ModelInfo>>(it).data
            }
            is Result.Failure -> r
        }

    override suspend fun listProviders(): Result<List<ProviderInfo>> =
        when (val r = get("/api/provider")) {
            is Result.Success -> decodeEnvelope(r.value) {
                json.decodeFromString<DataListEnvelope<ProviderInfo>>(it).data
            }
            is Result.Failure -> r
        }

    override suspend fun restoreSession(sessionId: String): Result<Unit> =
        when (val r = getSessionMessages(sessionId)) {
            is Result.Success -> Result.Success(Unit)
            is Result.Failure -> r
        }
}
