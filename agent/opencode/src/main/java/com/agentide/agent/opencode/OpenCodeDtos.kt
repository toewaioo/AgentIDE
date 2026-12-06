package com.agentide.agent.opencode

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * OpenCode HTTP API data transfer objects.
 *
 * Source of truth: OpenCode v2 (OpenAPI 3.1.0, https://opencode.ai/docs/server
 * and https://opencode.ai/docs/openapi.json, verified 2026-11-29).
 * Transport: plain HTTP under /api/ on the local server
 * (`opencode serve --port 4096`), Basic auth user `opencode` with
 * OPENCODE_PASSWORD. Events arrive over Server-Sent Events
 * (GET /api/event) — NOT WebSocket, and the stream has NO replay.
 *
 * Wire-shape corrections vs the Phase 1 (v1-era) research, all verified
 * against the live OpenAPI spec:
 * - Almost every v2 response is an envelope: `{data: ...}` (single
 *   objects) or `{data: [...], cursor: {...}}` (lists). A bare JSON
 *   array is never returned. [DataEnvelope] / [DataListEnvelope]
 *   model that.
 * - Permission reply body is `{"decision": "once"|"always"|"reject"}`,
 *   NOT `{"reply": ...}` (operation `session.permission.reply`,
 *   204 No Content). [PermissionReplyRequest.decision].
 * - Interrupt is POST /api/session/{id}/interrupt (operation
 *   `session.interrupt`, 200 `{interrupted: boolean}`); v1's
 *   `/abort` does not exist in v2.
 * - Session create accepts `location: {directory}` (operation
 *   `session.create`) and an optional `model` (a v2 Model.Ref).
 * - Prompt body is `{"text": ...}` only (operation `session.prompt`,
 *   200 `{data: Session.Inbox.User}`); there is NO per-prompt model
 *   field — the model is fixed when the session is created.
 * - Model.Ref is `{id, providerID, variant?}` — NOT
 *   `{providerID, modelID}`. [ModelRef] maps its `modelId` property
 *   to the wire field `id`.
 * - Message history: GET /api/session/{id}/message returns
 *   SessionMessagesResponse `{data: Session.Message.Info[], cursor}`.
 * - GET /api/model returns `{location, data: Model.Info[]}` and
 *   GET /api/provider returns `{location, data: Provider.Info[]}`.
 *
 * Fields marked nullable are ones the spec does not guarantee, and
 * the client tolerates their absence (ignoreUnknownKeys = true).
 */

@Serializable
data class ServerInfo(
    val version: String? = null,
    val hostname: String? = null,
)

/** A location is just its absolute directory in the v2 API. */
@Serializable
data class LocationRef(
    val directory: String,
)

@Serializable
data class CreateSessionRequest(
    val title: String? = null,
    /** v2 Model.Ref; fixes the session's model at creation time. */
    val model: ModelRef? = null,
    /** The project root; defaults to the server's working directory when omitted. */
    val location: LocationRef? = null,
)

@Serializable
data class SessionInfo(
    val id: String,
    val title: String? = null,
    /** v2 Model.Ref of the session's model, when the server reports one. */
    val model: ModelRef? = null,
    /** ISO-8601 creation time when the server provides it. */
    @SerialName("time") val time: TimeInfo? = null,
    val location: LocationRef? = null,
)

@Serializable
data class TimeInfo(
    /** Milliseconds since the Unix epoch. */
    val created: Long? = null,
    val updated: Long? = null,
)

/**
 * v2 prompt body (operation `session.prompt`). Only `text` is sent:
 * the v2 API has no per-prompt model — the model belongs to the
 * session (see [CreateSessionRequest.model]).
 */
@Serializable
data class PromptRequest(
    val text: String,
)

/**
 * v2 Model.Ref (operation schemas `Model.Ref`): the model id rides
 * in the wire field `id`, together with `providerID`.
 */
@Serializable
data class ModelRef(
    @SerialName("providerID") val providerId: String,
    @SerialName("id") val modelId: String,
    val variant: String? = null,
)

/** The `data` of a successful prompt: the queued inbox item's id. */
@Serializable
data class PromptResponse(
    val id: String? = null,
)

/** One decoded SSE event. `rawJson` is kept for persistence/debugging. */
data class OpenCodeEvent(
    /** e.g. "session.created", "session.text.delta", "permission.asked". */
    val type: String,
    /** Session id the event belongs to, when the payload carries one. */
    val sessionId: String? = null,
    val rawJson: String,
)

/** Permission reply values — the only three the server accepts. */
enum class PermissionReply {
    ONCE, ALWAYS, REJECT;

    fun toWireValue(): String = when (this) {
        ONCE -> "once"
        ALWAYS -> "always"
        REJECT -> "reject"
    }
}

/**
 * Permission reply body (operation `session.permission.reply`).
 * Verified against the OpenAPI spec: the field is `decision`,
 * not `reply` as Phase 1 research recorded.
 */
@Serializable
data class PermissionReplyRequest(
    val decision: String,
    val message: String? = null,
)

/** 200 body of POST /api/session/{id}/interrupt. */
@Serializable
data class SessionInterruptResponse(
    /** False means nothing was running when the interrupt arrived. */
    val interrupted: Boolean = false,
)

/** One entry of GET /api/model (`Model.Info`; only guaranteed fields kept). */
@Serializable
data class ModelInfo(
    val id: String,
    @SerialName("modelID") val modelId: String,
    @SerialName("providerID") val providerId: String,
    val name: String,
)

/** One entry of GET /api/provider (`Provider.Info`; only guaranteed fields kept). */
@Serializable
data class ProviderInfo(
    val id: String,
    val name: String,
    val activation: String? = null,
)

/**
 * One message of GET /api/session/{id}/message (`Session.Message.Info`
 * union). Only the fields common to every variant are modelled
 * strictly; `content` is kept as raw JSON elements because assistant
 * content is a polymorphic array (text / reasoning / tool items).
 * `text` is present on user messages; assistant text lives in
 * `content` items of type "text".
 */
@Serializable
data class SessionMessage(
    val id: String,
    /** "user" | "assistant" | "system" | "shell" | "skill" | "compaction" | "idle" | ... */
    val type: String,
    val time: TimeInfo? = null,
    val text: String? = null,
    val content: List<JsonElement>? = null,
    val model: ModelRef? = null,
)

/** v2 single-object response envelope: `{data: ...}`. */
@Serializable
data class DataEnvelope<T>(
    val data: T,
)

/** v2 list response envelope: `{data: [...], cursor: ...}` (cursor ignored). */
@Serializable
data class DataListEnvelope<T>(
    val data: List<T>,
)
