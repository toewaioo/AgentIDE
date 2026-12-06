package com.agentide.agent.opencode

import com.agentide.core.common.Result
import kotlinx.coroutines.flow.Flow

/**
 * OpenCode client — the single boundary between AgentIDE and the
 * locally-running OpenCode server.
 *
 * Transport (verified against the live OpenAPI 3.1.0 spec,
 * https://opencode.ai/docs/server, 2026-11-29): HTTP under /api/,
 * Basic auth (user `opencode`, password from SecureStorage), SSE
 * event stream (GET /api/event, no replay, no WebSocket). There is
 * NO Kotlin SDK for OpenCode — this client is raw OkHttp +
 * kotlinx.serialization. Almost every v2 response is a `{data: ...}`
 * envelope; see OpenCodeDtos.kt for the verified wire shapes.
 *
 * Lifecycle contract:
 * - The server is started/stopped by [com.agentide.runtime.manager.RuntimeManager]
 *   via OpenCodeManager (Phase 7/8); this client only talks HTTP.
 * - If the SSE stream drops, events sent while disconnected are LOST
 *   (no replay). The client reconnects with backoff, emits an
 *   explicit client-side `connection.gap` marker (never a fake server
 *   event), and re-lists sessions to resynchronise.
 * - Permission requests must be answered by the user; the client
 *   never auto-approves.
 */
interface OpenCodeClient {

    /** GET /api/info — also serves as the server health check. */
    suspend fun getInfo(): Result<ServerInfo>

    /** GET /api/session — list sessions known to the server. */
    suspend fun listSessions(): Result<List<SessionInfo>>

    /**
     * POST /api/session — create a session in [directory] (the project
     * root), sent as `location: {directory}`. [model] fixes the
     * session's model at creation; null uses the server default.
     */
    suspend fun createSession(
        directory: String,
        title: String? = null,
        model: ModelRef? = null,
    ): Result<SessionInfo>

    /**
     * POST /api/session/{id}/prompt — send a prompt; returns once the
     * message is queued, NOT when the agent finishes (the reply
     * arrives over SSE). The v2 prompt body carries no model: [model]
     * is accepted for source compatibility but ignored — the model
     * belongs to the session, set at creation via [createSession].
     */
    suspend fun sendPrompt(
        sessionId: String,
        prompt: String,
        model: ModelRef? = null,
    ): Result<PromptResponse>

    /**
     * Subscribe to the SSE event stream (GET /api/event). Cold flow;
     * one active subscription. Reconnects indefinitely with
     * exponential backoff while collected; on each reconnect it emits
     * a client-side `connection.gap` marker event, then re-lists
     * sessions to resynchronise. Cancellation ends the flow.
     */
    fun subscribeEvents(): Flow<Result<OpenCodeEvent>>

    /**
     * Reply to a permission request: once | always | reject.
     *
     * POST /api/session/{sessionID}/permission/{requestID}/reply with
     * body `{"decision": "once"|"always"|"reject"}` (204 on success).
     * [permissionId] is the compound string `"sessionId/requestId"`
     * — the permission event payload (`permission.asked`) carries
     * both parts, and the UI layer joins them; a value without "/"
     * fails with [com.agentide.core.common.AppError.AgentUnavailable].
     */
    suspend fun replyToPermission(permissionId: String, reply: PermissionReply): Result<Unit>

    /**
     * Cancel the in-flight generation for [sessionId].
     * POST /api/session/{id}/interrupt (200 `{interrupted: boolean}`).
     * Success means the request was accepted; `interrupted=false`
     * (nothing was running) is still success.
     */
    suspend fun interrupt(sessionId: String): Result<Unit>

    /**
     * GET /api/session/{id}/message — list a session's messages,
     * oldest first, for restoring a conversation after a restart.
     * Returns the raw messages; callers decide how to display them.
     */
    suspend fun getSessionMessages(sessionId: String): Result<List<SessionMessage>>

    /** GET /api/model — list available chat models. */
    suspend fun listModels(): Result<List<ModelInfo>>

    /** GET /api/provider — list available AI providers. */
    suspend fun listProviders(): Result<List<ProviderInfo>>

    /**
     * Restore a session after a restart: verifies the session still
     * exists on the server by fetching its message history
     * ([getSessionMessages]). Success means the session is restorable;
     * the messages themselves come from [getSessionMessages].
     */
    suspend fun restoreSession(sessionId: String): Result<Unit>
}
