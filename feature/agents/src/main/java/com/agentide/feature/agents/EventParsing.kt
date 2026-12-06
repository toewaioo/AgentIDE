package com.agentide.feature.agents

import com.agentide.agent.opencode.OpenCodeEvent
import com.agentide.core.database.AgentEventEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Best-effort parsing of OpenCode SSE payloads for display.
 *
 * Everything here is derived ONLY from event JSON actually received
 * from the server (or from rows the user really sent / restored
 * from the server). Nothing is invented: when a payload cannot be
 * parsed, the caller shows the raw event type (and, for permission
 * cards, the raw JSON) instead of guessing content.
 *
 * Verified v2 event shapes (OpenAPI 3.1.0, https://opencode.ai/docs/server):
 * - `permission.asked`: `{id, created, type, data: {id, sessionID,
 *   action, resources[], save[]?, source?, message?}}`.
 * - `session.text.delta`: `{data: {sessionID, text}}` — one fragment
 *   of the streaming assistant reply.
 * - `session.tool.called` / `.success` / `.failed`: tool activity;
 *   the tool name rides in `data` when the server sends it.
 * - `session.execution.started` / `.succeeded` / `.failed` /
 *   `.interrupted`, `session.idle`: generation lifecycle.
 * - `server.connected`: first event of a stream.
 */

/** Payload of a locally recorded "the user sent this prompt" row. */
@Serializable
data class PromptSentPayload(val text: String)

private val lenientJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

private fun parseObject(rawJson: String): JsonObject? = try {
    lenientJson.parseToJsonElement(rawJson).jsonObject
} catch (_: Exception) {
    null
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.content

private fun JsonObject.stringList(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()

/** The `data` object of an event payload, or the payload itself when it has no `data`. */
private fun eventData(rawJson: String): JsonObject? {
    val obj = parseObject(rawJson) ?: return null
    return (obj["data"] as? JsonObject) ?: obj
}

/** One pending permission request, parsed from a `permission.asked` event. */
data class PendingPermission(
    val sessionId: String,
    val requestId: String,
    val action: String,
    val resources: List<String>,
    val message: String?,
    /** True when id + sessionID + action were all present in the payload. */
    val wellFormed: Boolean,
    /** Full raw event JSON, shown when the payload was not well-formed. */
    val rawJson: String,
) {
    /** Compound id for [com.agentide.agent.opencode.OpenCodeClient.replyToPermission]. */
    val compoundId: String get() = "$sessionId/$requestId"

    /** Human-readable one-liner for the card (never invented: falls back to the action). */
    val description: String get() = message?.takeIf { it.isNotBlank() } ?: action
}

/**
 * Parses a `permission.asked` event into a [PendingPermission].
 * Returns null only when no request id can be found anywhere in the
 * payload — in that case the UI cannot answer it and shows the raw
 * event instead. [fallbackSessionId] (the selected session's server
 * id) is used when the payload omits `sessionID`.
 */
fun parsePendingPermission(event: OpenCodeEvent, fallbackSessionId: String?): PendingPermission? {
    val data = eventData(event.rawJson) ?: return null
    val requestId = data.string("id") ?: data.string("requestID") ?: return null
    val sessionId = data.string("sessionID") ?: fallbackSessionId.orEmpty()
    val action = data.string("action").orEmpty()
    return PendingPermission(
        sessionId = sessionId,
        requestId = requestId,
        action = action,
        resources = data.stringList("resources"),
        message = data.string("message"),
        wellFormed = sessionId.isNotBlank() && action.isNotBlank(),
        rawJson = event.rawJson,
    )
}

/** Extracts a `requestID` from a `permission.replied` event payload, if present. */
fun parsePermissionRepliedRequestId(rawJson: String): String? =
    eventData(rawJson)?.string("requestID")

/** One row of the conversation view, derived from stored events. */
sealed interface ConversationRow {
    data class UserText(val text: String) : ConversationRow
    data class AgentText(val text: String) : ConversationRow
    data class ToolLine(val text: String) : ConversationRow
    data class StatusLine(val text: String) : ConversationRow
}

/** Extracts displayable text from an event payload, best-effort. */
private fun extractText(rawJson: String): String? {
    val obj = parseObject(rawJson) ?: return null
    // v2 text delta / restored user message: data.text or top-level text.
    (obj["data"] as? JsonObject)?.string("text")?.takeIf { it.isNotEmpty() }?.let { return it }
    obj.string("text")?.takeIf { it.isNotEmpty() }?.let { return it }
    // v1-style part payload, kept for tolerance: {part: {text}}.
    ((obj["part"] as? JsonObject)?.string("text"))?.takeIf { it.isNotEmpty() }?.let { return it }
    return null
}

/** Joins the text items of an assistant message's `content` array. */
private fun extractAssistantContentText(rawJson: String): String? {
    val obj = parseObject(rawJson) ?: return null
    val content = (obj["content"] as? JsonArray) ?: return null
    val texts = content.mapNotNull { item ->
        val part = item as? JsonObject ?: return@mapNotNull null
        if (part.string("type") == "text") part.string("text") else null
    }
    return texts.joinToString("\n\n").takeIf { it.isNotBlank() }
}

/** Tool name from a tool event payload, best-effort. */
private fun extractToolName(rawJson: String): String? {
    val data = eventData(rawJson) ?: return null
    return data.string("tool")
        ?: data.string("name")
        ?: (data["source"] as? JsonObject)?.string("id")
        ?: data.string("id")
}

/**
 * Builds the conversation rows for one session from its stored
 * events (oldest first). Consecutive `session.text.delta` fragments
 * are coalesced into a single [ConversationRow.AgentText] — display
 * only; the individual events stay stored untouched. Rows are built
 * exclusively from real events: no text is ever invented.
 */
fun buildConversationRows(events: List<AgentEventEntity>): List<ConversationRow> {
    val rows = mutableListOf<ConversationRow>()
    val textAccumulator = StringBuilder()
    fun flushText() {
        if (textAccumulator.isNotEmpty()) {
            rows += ConversationRow.AgentText(textAccumulator.toString())
            textAccumulator.clear()
        }
    }

    for (event in events) {
        when (event.type) {
            "prompt.sent" -> {
                flushText()
                extractText(event.payloadJson)?.let { rows += ConversationRow.UserText(it) }
                    ?: rows.add(ConversationRow.StatusLine("Prompt sent"))
            }
            "session.text.started" -> {
                flushText()
            }
            "session.text.delta" -> {
                extractText(event.payloadJson)?.let { textAccumulator.append(it) }
            }
            "session.text.ended" -> flushText()
            "session.execution.started" -> {
                flushText()
                rows += ConversationRow.StatusLine("Agent started working")
            }
            "session.execution.succeeded" -> {
                flushText()
                rows += ConversationRow.StatusLine("Agent finished")
            }
            "session.execution.failed" -> {
                flushText()
                rows += ConversationRow.StatusLine("Agent run failed")
            }
            "session.execution.interrupted" -> {
                flushText()
                rows += ConversationRow.StatusLine("Agent run interrupted")
            }
            "session.idle" -> {
                flushText()
                rows += ConversationRow.StatusLine("Idle")
            }
            "server.connected" -> rows += ConversationRow.StatusLine("Connected to OpenCode server")
            "connection.gap" -> rows += ConversationRow.StatusLine(
                "Connection dropped and reconnected — events sent while " +
                    "disconnected may have been missed.",
            )
            "permission.asked" -> {
                flushText()
                val data = eventData(event.payloadJson)
                val action = data?.string("action")
                rows += ConversationRow.StatusLine(
                    if (action.isNullOrBlank()) "Permission requested — see the card above"
                    else "Permission requested: $action — see the card above",
                )
            }
            "permission.replied" -> {
                val data = eventData(event.payloadJson)
                val reply = data?.string("reply")
                rows += ConversationRow.StatusLine(
                    if (reply.isNullOrBlank()) "Permission answered"
                    else "Permission answered: $reply",
                )
            }
            else -> {
                when {
                    event.type.startsWith("message.restored.") -> {
                        flushText()
                        when (event.type.removePrefix("message.restored.")) {
                            "user" -> extractText(event.payloadJson)?.let {
                                rows += ConversationRow.UserText(it)
                            }
                            "assistant" -> extractAssistantContentText(event.payloadJson)?.let {
                                rows += ConversationRow.AgentText(it)
                            }
                            else -> rows += ConversationRow.StatusLine(event.type)
                        }
                    }
                    // High-frequency deltas that add no readable row.
                    event.type == "session.step.streamed" ||
                        event.type == "session.step.first-token" ||
                        event.type == "session.reasoning.delta" ||
                        event.type == "session.tool.input.delta" ||
                        event.type == "session.compaction.delta" -> Unit
                    event.type.contains("tool") -> {
                        flushText()
                        val name = extractToolName(event.payloadJson)
                        val status = event.type.substringAfterLast(".")
                        rows += ConversationRow.ToolLine(
                            if (name.isNullOrBlank()) "Tool: $status" else "Tool $name: $status",
                        )
                    }
                    event.type.startsWith("session.step.") -> {
                        rows += ConversationRow.StatusLine(event.type)
                    }
                    else -> rows += ConversationRow.StatusLine(event.type)
                }
            }
        }
    }
    flushText()
    return rows
}
