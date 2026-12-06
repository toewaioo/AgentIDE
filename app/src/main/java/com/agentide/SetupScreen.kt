package com.agentide

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agentide.runtime.manager.LinuxDistro
import com.agentide.runtime.manager.RuntimeState

/**
 * First-run setup wizard (v0.12.0).
 *
 * Shown once, on the first launch, when the Linux runtime has
 * not been downloaded yet. One step: the runtime itself, with
 * a distro choice (Ubuntu or Alpine) since v0.16.0, installed
 * on tap; it can be skipped — the install stays available in
 * Settings afterwards. (v0.18.0 removed the second step, the
 * OpenCode AI agent, at Ko's call: its in-app download kept
 * failing on his connection and the agent is optional — he
 * installs OpenCode himself in the terminal with curl.)
 */
@Composable
fun SetupScreen(viewModel: SetupViewModel) {
    val runtimeStatus by viewModel.runtimeStatus.collectAsStateWithLifecycle()
    val runtimeStep by viewModel.runtimeStep.collectAsStateWithLifecycle()
    val allResolved by viewModel.allResolved.collectAsStateWithLifecycle()
    val selectedDistro by viewModel.selectedDistro.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Welcome to AgentIDE", style = MaterialTheme.typography.headlineMedium)
        Text(
            "First, let's download what the app needs. This only happens once — afterwards everything works offline.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val runtimeDetail = runtimeStatus.detail
                ?: when (runtimeStatus.state) {
                    RuntimeState.DOWNLOADING -> runtimeStatus.progress?.let {
                        "Downloading… ${(it * 100).toInt()}%"
                    }
                    RuntimeState.EXTRACTING -> "Extracting the ${selectedDistro.displayName} rootfs…"
                    RuntimeState.INITIALIZING ->
                        if (runtimeStatus.totalPackages > 0) {
                            "Installing packages… ${runtimeStatus.donePackages} / ${runtimeStatus.totalPackages}"
                        } else {
                            "Installing packages…"
                        }
                    else -> null
                }
            SetupStepCard(
                number = 1,
                title = "Linux runtime",
                description = "With Git, Python, Node.js and PHP. The terminal runs inside it.",
                state = runtimeStep,
                progress = runtimeStatus.progress,
                detail = if (runtimeStep.status == SetupStepStatus.RUNNING) runtimeDetail else null,
                onInstall = { viewModel.installRuntime(selectedDistro) },
                onSkip = { viewModel.skipRuntime() },
                // Distro choice (v0.16.0): pick BEFORE the download
                // starts. Shown while the step is still pending (or
                // failed and retrying) — not while it is running.
                distroPicker = if (runtimeStep.status == SetupStepStatus.PENDING ||
                    runtimeStep.status == SetupStepStatus.FAILED
                ) {
                    {
                        DistroPicker(
                            selected = selectedDistro,
                            onSelect = { viewModel.selectDistro(it) },
                        )
                    }
                } else {
                    null
                },
            )
        }
        Button(
            onClick = { viewModel.finish() },
            enabled = allResolved,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Open Workspace")
        }
        TextButton(
            onClick = { viewModel.finish() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Skip setup — I'll do it later in Settings")
        }
    }
}

@Composable
private fun SetupStepCard(
    number: Int,
    title: String,
    description: String,
    state: SetupStepState,
    progress: Float?,
    detail: String?,
    onInstall: () -> Unit,
    onSkip: () -> Unit,
    installEnabled: Boolean = true,
    installDisabledNote: String? = null,
    /** Optional content between the description and the progress/buttons (e.g. the distro picker). */
    distroPicker: @Composable (() -> Unit)? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StepIcon(number, state.status)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            distroPicker?.invoke()
            if (state.status == SetupStepStatus.RUNNING) {
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                detail?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (state.status == SetupStepStatus.FAILED) {
                state.error?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (state.status == SetupStepStatus.SKIPPED) {
                Text(
                    "Skipped — you can install this later in Settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.status == SetupStepStatus.PENDING ||
                state.status == SetupStepStatus.FAILED
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onInstall,
                        enabled = installEnabled,
                    ) {
                        Text(if (state.status == SetupStepStatus.FAILED) "Retry" else "Install")
                    }
                    TextButton(onClick = onSkip) { Text("Skip") }
                }
                if (!installEnabled) {
                    installDisabledNote?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Distro choice (v0.16.0, Ko: "ubuntuနဲ့ alpine ရွေးလိုရအောင်
 * လုပ်မယ် downloadမလုပ်ခင်"): Ubuntu is the recommended,
 * tested default; Alpine is a much smaller download but newer
 * here (musl instead of glibc). The choice is made BEFORE the
 * download starts and is saved as a setting on tap.
 */
@Composable
private fun DistroPicker(
    selected: LinuxDistro,
    onSelect: (LinuxDistro) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (distro in LinuxDistro.entries) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onSelect(distro) }
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = distro == selected,
                    onClick = { onSelect(distro) },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${distro.displayName} — ${distro.downloadLabel}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        distro.tagline,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepIcon(number: Int, status: SetupStepStatus) {    when (status) {
        SetupStepStatus.DONE -> Icon(
            Icons.Filled.CheckCircle,
            contentDescription = "Done",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(32.dp),
        )
        SetupStepStatus.FAILED -> Icon(
            Icons.Filled.Error,
            contentDescription = "Failed",
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(32.dp),
        )
        SetupStepStatus.RUNNING -> CircularProgressIndicator(
            modifier = Modifier.size(32.dp),
            strokeWidth = 3.dp,
        )
        SetupStepStatus.SKIPPED -> Icon(
            Icons.Filled.RemoveCircleOutline,
            contentDescription = "Skipped",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
        SetupStepStatus.PENDING -> Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
