package com.agentide.feature.agents

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.agentide.agent.opencode.ModelRef
import com.agentide.agent.opencode.OpenCodeServerState
import com.agentide.agent.opencode.PermissionReply
import com.agentide.core.database.AgentSessionEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Agent screen (Phase 9): OpenCode session list + conversation.
 *
 * - Server status header (v0.7.0): install / start / stop live
 *   here — the manager's state drives the button shown, and the
 *   install shows an elapsed timer (npm download, can take
 *   minutes on a slow connection).
 * - Sessions are local Room rows; Continue shows Room-stored events.
 * - Permission cards are shown only for requests actually received
 *   over SSE and are never auto-approved.
 * - The conversation renders only real events / real restored
 *   messages; streaming text deltas are coalesced for display.
 *
 * Wiring note: :app's MainActivity still routes "agent" to its
 * Phase 1 placeholder; replacing that call with this composable is
 * a one-line integration step in :app (outside this module).
 */
@Composable
fun AgentScreen(viewModel: AgentViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsState()
    val selected = state.sessions.firstOrNull { it.id == state.selectedSessionId }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ServerStatusHeader(
            state = state,
            onInstall = { viewModel.installAndStart() },
            onStart = { viewModel.startServer() },
            onStop = { viewModel.stopServer() },
            onRetry = { viewModel.refreshServerStatus() },
        )

        state.errorMessage?.let { message ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { viewModel.clearError() }) { Text("Dismiss") }
                }
            }
        }
        state.streamNotice?.let { notice ->
            Card {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { viewModel.clearStreamNotice() }) { Text("Dismiss") }
                }
            }
        }

        if (selected == null) {
            SessionList(
                state = state,
                onNewTitleChange = { viewModel.onNewSessionTitleChange(it) },
                onNewSession = { viewModel.newSession() },
                onSelect = { viewModel.selectSession(it) },
                onRename = { session, title -> viewModel.renameSession(session, title) },
                onDelete = { viewModel.deleteSession(it) },
            )
        } else {
            ConversationView(
                state = state,
                session = selected,
                onBack = { viewModel.backToSessionList() },
                onSend = { viewModel.sendPrompt(it) },
                onCancel = { viewModel.cancelGeneration() },
                onReply = { permission, reply -> viewModel.replyToPermission(permission, reply) },
                onSelectModel = { viewModel.selectModel(it) },
            )
        }
    }
}

@Composable
private fun ServerStatusHeader(
    state: AgentUiState,
    onInstall: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
) {
    // Elapsed timer while the install runs (v0.7.0).
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.isInstalling) {
        while (state.isInstalling) {
            delay(1000)
            nowMs = System.currentTimeMillis()
        }
    }
    val installElapsedSec = state.installStartedAtMs?.let { ((nowMs - it) / 1000).toInt() }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("OpenCode server", style = MaterialTheme.typography.titleMedium)
                    when {
                        state.isInstalling -> Text(
                            "Installing OpenCode… ${formatElapsed(installElapsedSec)}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        state.serverState == OpenCodeServerState.NOT_INSTALLED -> Text(
                            "Not installed yet.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        state.serverState == OpenCodeServerState.STOPPED -> Text(
                            "OpenCode ${state.installedVersion ?: ""} installed — server stopped."
                                .trim(),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        state.serverState == OpenCodeServerState.STARTING -> Text(
                            "Starting server…",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        state.serverState == OpenCodeServerState.RUNNING -> Text(
                            "Running — version ${state.serverVersion ?: state.installedVersion ?: "?"}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        state.serverState == OpenCodeServerState.FAILED -> Text(
                            "Server failed to start: ${state.serverStateError ?: "unknown error"}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        else -> Text(
                            if (!state.serverChecked) "Checking server…"
                            else state.serverError ?: "Server not running.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                when {
                    state.isInstalling || state.serverState == OpenCodeServerState.STARTING -> Unit
                    state.serverState == OpenCodeServerState.NOT_INSTALLED ->
                        Button(onClick = onInstall) { Text("Install") }
                    state.serverState == OpenCodeServerState.STOPPED ->
                        Button(onClick = onStart) { Text("Start") }
                    state.serverState == OpenCodeServerState.RUNNING ->
                        TextButton(onClick = onStop) { Text("Stop") }
                    state.serverState == OpenCodeServerState.FAILED ->
                        TextButton(onClick = onStart) { Text("Retry") }
                    state.serverVersion == null && state.serverChecked ->
                        TextButton(onClick = onRetry) { Text("Retry") }
                }
            }
            if (state.isInstalling) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    "Downloading the OpenCode CLI (~123 MB) — once. " +
                        "This can take a while on a slow connection; " +
                        "if it drops, the download resumes instead of restarting.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (state.serverState == OpenCodeServerState.NOT_INSTALLED) {
                Text(
                    "Install downloads the OpenCode CLI once, then the server runs on this phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatElapsed(seconds: Int?): String {
    if (seconds == null) return ""
    val minutes = seconds / 60
    val secs = seconds % 60
    return "%d:%02d".format(minutes, secs)
}

private fun formatTime(epochMs: Long): String =
    SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(epochMs))

@Composable
private fun SessionList(
    state: AgentUiState,
    onNewTitleChange: (String) -> Unit,
    onNewSession: () -> Unit,
    onSelect: (String) -> Unit,
    onRename: (AgentSessionEntity, String) -> Unit,
    onDelete: (AgentSessionEntity) -> Unit,
) {
    var sessionToDelete by remember { mutableStateOf<AgentSessionEntity?>(null) }
    var sessionToRename by remember { mutableStateOf<AgentSessionEntity?>(null) }
    var renameText by remember { mutableStateOf("") }

    val serverDown = state.serverVersion == null

    OutlinedTextField(
        value = state.newSessionTitle,
        onValueChange = onNewTitleChange,
        label = { Text("New session title (optional)") },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
    )
    Button(
        onClick = onNewSession,
        enabled = !serverDown && state.projectRoot != null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("New session")
    }
    if (serverDown) {
        Text(
            "New sessions need the OpenCode server running.",
            style = MaterialTheme.typography.bodySmall,
        )
    } else if (state.projectRoot == null) {
        Text(
            "New sessions need a project selected in Workspace.",
            style = MaterialTheme.typography.bodySmall,
        )
    } else {
        Text(
            "Project: ${state.projectName ?: state.projectRoot}",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    if (state.sessions.isEmpty()) {
        Text(
            "No sessions yet. Create one above to start coding with the agent.",
            style = MaterialTheme.typography.bodyMedium,
        )
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.sessions, key = { it.id }) { session ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(session.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            buildString {
                                val model = listOfNotNull(session.providerId, session.modelId)
                                    .joinToString("/")
                                append(if (model.isEmpty()) "Default model" else "Model: $model")
                                append("  •  ")
                                append(formatTime(session.updatedAtMs))
                                append("  •  ")
                                append(session.state)
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onSelect(session.id) }) { Text("Continue") }
                            OutlinedButton(onClick = {
                                renameText = session.title
                                sessionToRename = session
                            }) { Text("Rename") }
                            OutlinedButton(onClick = { sessionToDelete = session }) {
                                Text("Delete")
                            }
                        }
                    }
                }
            }
        }
    }

    sessionToDelete?.let { session ->
        AlertDialog(
            onDismissRequest = { sessionToDelete = null },
            title = { Text("Delete session?") },
            text = {
                Text(
                    "“${session.title}” will be removed from AgentIDE, including its " +
                        "stored events. The server-side session is kept.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(session)
                    sessionToDelete = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { sessionToDelete = null }) { Text("Cancel") }
            },
        )
    }
    sessionToRename?.let { session ->
        AlertDialog(
            onDismissRequest = { sessionToRename = null },
            title = { Text("Rename session") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Title") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRename(session, renameText)
                    sessionToRename = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { sessionToRename = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ConversationView(
    state: AgentUiState,
    session: AgentSessionEntity,
    onBack: () -> Unit,
    onSend: (String) -> Unit,
    onCancel: () -> Unit,
    onReply: (PendingPermission, PermissionReply) -> Unit,
    onSelectModel: (com.agentide.agent.opencode.ModelInfo) -> Unit,
) {
    var promptText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(state.rows.size) {
        if (state.rows.isNotEmpty()) {
            listState.animateScrollToItem(state.rows.lastIndex)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = onBack) { Text("← Sessions") }
        Text(session.title, style = MaterialTheme.typography.titleMedium)
    }

    // Pending permissions first: prominent, never auto-answered.
    for (permission in state.pendingPermissions) {
        PermissionCard(permission = permission, onReply = onReply)
    }

    if (state.rows.isEmpty()) {
        Text(
            "No messages yet. Send a prompt below — the agent's reply streams here.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.weight(1f).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(state.rows) { row ->
            when (row) {
                is ConversationRow.UserText -> Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        row.text,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                is ConversationRow.AgentText -> Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        row.text,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                is ConversationRow.ToolLine -> Text(
                    row.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
                is ConversationRow.StatusLine -> Text(
                    row.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    ModelSelector(
        models = state.models,
        selectedModel = state.selectedModel,
        onSelectModel = onSelectModel,
    )

    val serverDown = state.serverVersion == null
    val sendDisabledReason = when {
        serverDown -> "Server not running — prompts cannot be sent."
        state.isGenerating || state.isSending -> "Waiting for the agent…"
        else -> null
    }
    OutlinedTextField(
        value = promptText,
        onValueChange = { promptText = it },
        label = { Text("Ask the agent…") },
        modifier = Modifier.fillMaxWidth(),
        minLines = 2,
        maxLines = 5,
        enabled = !serverDown && !state.isGenerating && !state.isSending,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = {
                onSend(promptText)
                promptText = ""
            },
            enabled = promptText.isNotBlank() && sendDisabledReason == null,
            modifier = Modifier.weight(1f),
        ) {
            Text(if (state.isSending) "Sending…" else "Send")
        }
        if (state.isGenerating) {
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
    }
    sendDisabledReason?.let {
        Text(it, style = MaterialTheme.typography.bodySmall)
    }
    Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun ModelSelector(
    models: List<com.agentide.agent.opencode.ModelInfo>,
    selectedModel: ModelRef?,
    onSelectModel: (com.agentide.agent.opencode.ModelInfo) -> Unit,
) {
    if (models.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val label = selectedModel?.let { "${it.providerId}/${it.modelId}" } ?: "Default model"
    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Model: $label")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            models.forEach { model ->
                DropdownMenuItem(
                    text = { Text("${model.name} (${model.providerId}/${model.modelId})") },
                    onClick = {
                        onSelectModel(model)
                        expanded = false
                    },
                )
            }
        }
        Text(
            "Applies to newly created sessions. The current session keeps its own model.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun PermissionCard(
    permission: PendingPermission,
    onReply: (PendingPermission, PermissionReply) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Permission requested", style = MaterialTheme.typography.titleMedium)
            Text(permission.description, style = MaterialTheme.typography.bodyMedium)
            if (permission.resources.isNotEmpty()) {
                Text(
                    "Resources: ${permission.resources.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (!permission.wellFormed) {
                Text(
                    "The request could not be fully parsed — raw event:",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    permission.rawJson,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onReply(permission, PermissionReply.ONCE) }) {
                    Text("Approve once")
                }
                OutlinedButton(onClick = { onReply(permission, PermissionReply.ALWAYS) }) {
                    Text("Always allow")
                }
                OutlinedButton(onClick = { onReply(permission, PermissionReply.REJECT) }) {
                    Text("Reject")
                }
            }
        }
    }
}
