package com.agentide.feature.git

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel

/**
 * Git tab (Phase 10): real status, staging, commits, branches,
 * history and diffs for the current project — all through the
 * runtime's `git` binary. Nothing is faked: an empty list means
 * git reported no changes, and an error banner shows git's own
 * stderr (e.g. when the runtime is not installed or the remote
 * needs authentication).
 *
 * Commits happen only from the Commit button with a typed message.
 * Restore discards real worktree changes — the button label says so.
 */
@Composable
fun GitScreen(viewModel: GitViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsState()
    var commitMessage by remember { mutableStateOf("") }
    var newBranch by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Git" + (state.projectName?.let { " — $it" } ?: ""),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { viewModel.refresh() }) { Text("Refresh") }
        }

        state.error?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = { viewModel.clearError() }) { Text("Dismiss") }
        }
        state.notice?.let { notice ->
            Text(
                text = notice,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (!state.isRepository) {
            Text(
                text = "This project is not a git repository yet.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = { viewModel.initRepository() },
                enabled = !state.isBusy && state.projectName != null,
            ) { Text("Initialise repository") }
            return@Column
        }

        val status = state.status
        if (status != null) {
            Text(
                text = "Branch: ${status.branch ?: "(detached)"}" +
                    (if (status.ahead > 0) " ↑${status.ahead}" else "") +
                    (if (status.behind > 0) " ↓${status.behind}" else ""),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { viewModel.pull() }, enabled = !state.isBusy) { Text("Pull") }
                Button(onClick = { viewModel.push() }, enabled = !state.isBusy) { Text("Push") }
                TextButton(onClick = { viewModel.stageAll() }, enabled = !state.isBusy) {
                    Text("Stage all")
                }
            }

            Text("Staged", style = MaterialTheme.typography.titleMedium)
            if (status.staged.isEmpty()) {
                Text("Nothing staged.", style = MaterialTheme.typography.bodyMedium)
            } else {
                status.staged.forEach { file ->
                    FileRow(
                        file = file,
                        actions = {
                            TextButton(onClick = { viewModel.unstage(file.path) }) { Text("Unstage") }
                            TextButton(onClick = { viewModel.showDiff(file.path, staged = true) }) { Text("Diff") }
                        },
                    )
                }
            }

            Text("Unstaged / untracked", style = MaterialTheme.typography.titleMedium)
            val unstaged = status.unstaged + status.untracked
            if (unstaged.isEmpty()) {
                Text("Working tree clean.", style = MaterialTheme.typography.bodyMedium)
            } else {
                unstaged.forEach { file ->
                    FileRow(
                        file = file,
                        actions = {
                            if (!file.isUntracked) {
                                TextButton(onClick = { viewModel.stage(file.path) }) { Text("Stage") }
                                TextButton(onClick = { viewModel.showDiff(file.path, staged = false) }) { Text("Diff") }
                                TextButton(onClick = { viewModel.restore(file.path, staged = false) }) { Text("Discard") }
                            } else {
                                TextButton(onClick = { viewModel.stage(file.path) }) { Text("Stage") }
                            }
                        },
                    )
                }
            }

            OutlinedTextField(
                value = commitMessage,
                onValueChange = { commitMessage = it },
                label = { Text("Commit message") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                maxLines = 3,
            )
            Button(
                onClick = {
                    viewModel.commit(commitMessage)
                    commitMessage = ""
                },
                enabled = !state.isBusy && commitMessage.isNotBlank() && status.staged.isNotEmpty(),
            ) { Text("Commit") }
            if (status.staged.isEmpty()) {
                Text(
                    "Stage files first — nothing is committed automatically.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        state.selectedDiff?.let { diff ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Diff: ${diff.path} (${if (diff.staged) "staged" else "unstaged"})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { viewModel.clearDiff() }) { Text("Close") }
            }
            if (diff.text.isBlank()) {
                Text("(no differences)", style = MaterialTheme.typography.bodySmall)
            } else {
                DiffViewer(text = diff.text.take(MAX_DIFF_CHARS))
            }
            if (diff.text.length > MAX_DIFF_CHARS) {
                Text("(diff truncated)", style = MaterialTheme.typography.bodySmall)
            }
        }

        Text("Branches", style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.branches.forEach { branch ->
                TextButton(
                    onClick = { if (!branch.isCurrent && !branch.isRemote) viewModel.checkout(branch.name) },
                    enabled = !state.isBusy,
                ) {
                    Text(
                        (if (branch.isCurrent) "* " else "") + branch.name +
                            (if (branch.isRemote) " (remote)" else ""),
                        color = if (branch.isCurrent) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newBranch,
                onValueChange = { newBranch = it },
                label = { Text("New branch") },
                modifier = Modifier.weight(1f),
                singleLine = true,
            )
            TextButton(
                onClick = {
                    viewModel.createBranch(newBranch)
                    newBranch = ""
                },
                enabled = !state.isBusy && newBranch.isNotBlank(),
            ) { Text("Create") }
        }

        Text("History", style = MaterialTheme.typography.titleMedium)
        if (state.commits.isEmpty()) {
            Text("No commits yet.", style = MaterialTheme.typography.bodyMedium)
        } else {
            state.commits.forEach { commit ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "${commit.shortHash} — ${commit.message}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "${commit.author} · ${commit.date}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun FileRow(file: GitFileStatus, actions: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = statusLabel(file) + " " + file.path +
                (file.oldPath?.let { " (was $it)" } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

private fun statusLabel(file: GitFileStatus): String = when {
    file.isUntracked -> "??"
    file.staged != ' ' && file.unstaged != ' ' -> "${file.staged}${file.unstaged}"
    file.staged != ' ' -> "${file.staged} "
    else -> " ${file.unstaged}"
}

private const val MAX_DIFF_CHARS = 10_000
