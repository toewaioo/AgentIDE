package com.agentide

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.common.settings.PerformanceProfile
import com.agentide.runtime.manager.LinuxDistro

/**
 * Settings screen (Phase 2). Every control writes through to
 * DataStore via [SettingsViewModel] immediately — there is no save
 * button and nothing is held only in memory.
 *
 * Device-test fix (2026-11-29): the runtime section now shows the
 * live install status with a working Install button. Before this,
 * it was hardcoded "NOT INSTALLED" text and the app offered no way
 * to install the runtime at all.
 */
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val runtimeStatus by viewModel.runtimeStatus.collectAsStateWithLifecycle()
    val runtimeError by viewModel.runtimeError.collectAsStateWithLifecycle()
    val isInstalling by viewModel.isInstallingRuntime.collectAsStateWithLifecycle()
    val storageInfo by viewModel.projectStorageInfo.collectAsStateWithLifecycle()
    val storageMessage by viewModel.projectStorageMessage.collectAsStateWithLifecycle()
    val lastInstallTimings by viewModel.lastInstallTimings.collectAsStateWithLifecycle()
    val isMigratingProjects by viewModel.isMigratingProjects.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // The storage state is read on entry and on every resume:
    // returning from the system All-files-access page is how a
    // pending phone-storage migration runs.
    LaunchedEffect(Unit) { viewModel.refreshProjectStorage() }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
            Text(
                "AgentIDE ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SettingsSection("Appearance") {
            RadioOption(
                label = "System default",
                selected = settings.theme == AppTheme.SYSTEM,
                onClick = { viewModel.setTheme(AppTheme.SYSTEM) },
            )
            RadioOption(
                label = "Light",
                selected = settings.theme == AppTheme.LIGHT,
                onClick = { viewModel.setTheme(AppTheme.LIGHT) },
            )
            RadioOption(
                label = "Dark",
                selected = settings.theme == AppTheme.DARK,
                onClick = { viewModel.setTheme(AppTheme.DARK) },
            )
        }

        SettingsSection("Editor") {
            SwitchRow(
                label = "Autosave",
                checked = settings.autoSave,
                onCheckedChange = { viewModel.setAutoSave(it) },
            )
            Text(
                "Autosave delay",
                style = MaterialTheme.typography.bodyMedium,
                color = if (settings.autoSave) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.selectableGroup()) {
                for (delay in listOf(100L, 500L, 1000L, 2000L)) {
                    RadioOption(
                        label = "$delay ms",
                        selected = settings.autoSaveDelayMs == delay,
                        enabled = settings.autoSave,
                        onClick = { viewModel.setAutoSaveDelayMs(delay) },
                    )
                }
            }
            SliderRow(
                label = "Editor font size",
                value = settings.editorFontSize,
                range = 6..20,
                onValueChange = { viewModel.setEditorFontSize(it) },
            )
            FontPreview(
                sample = "def greet(name):\n    return f\"Hello, {name}!\"",
                sizeSp = settings.editorFontSize,
            )
        }

        SettingsSection("Terminal") {
            SliderRow(
                label = "Terminal font size",
                value = settings.terminalFontSize,
                range = 6..20,
                onValueChange = { viewModel.setTerminalFontSize(it) },
            )
            FontPreview(
                sample = "root@localhost:/work# ls",
                sizeSp = settings.terminalFontSize,
                darkBackground = true,
            )
        }

        SettingsSection("Project storage") {
            Text(
                text = "Projects live in",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = storageInfo.effectiveDir.ifBlank { "…" },
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (storageInfo.usePhoneStorage && !storageInfo.phoneAccessGranted) {
                Text(
                    text = "Phone storage is on, but access is off — grant it to see your projects.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = "Phone storage keeps projects in ${storageInfo.phoneDir.ifBlank { "/storage/emulated/0/AgentIDE" }} — they stay on the phone even if the app is uninstalled.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            storageMessage?.let { message ->
                Text(text = message, style = MaterialTheme.typography.bodyMedium)
            }
            if (storageInfo.usePhoneStorage) {
                Button(
                    onClick = { viewModel.moveProjectsToInternal() },
                    enabled = !isMigratingProjects,
                ) {
                    Text(if (isMigratingProjects) "Moving…" else "Move back to internal storage")
                }
            } else if (storageInfo.phoneAccessGranted) {
                Button(
                    onClick = { viewModel.moveProjectsToPhone() },
                    enabled = !isMigratingProjects,
                ) {
                    Text(if (isMigratingProjects) "Moving…" else "Move projects to phone storage")
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Button(
                    onClick = {
                        viewModel.setPendingPhoneStorageMigration()
                        context.startActivity(allFilesAccessIntent(context))
                    },
                    enabled = !isMigratingProjects,
                ) {
                    Text("Allow access to phone storage")
                }
            } else {
                Text(
                    text = "Phone storage needs Android 11 or newer.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SettingsSection("Workspace") {
            SwitchRow(
                label = "Show hidden files",
                checked = settings.showHiddenFiles,
                onCheckedChange = { viewModel.setShowHiddenFiles(it) },
            )
        }

        SettingsSection("Performance") {
            RadioOption(
                label = "Battery saver",
                selected = settings.performanceProfile == PerformanceProfile.BATTERY_SAVER,
                onClick = { viewModel.setPerformanceProfile(PerformanceProfile.BATTERY_SAVER) },
            )
            RadioOption(
                label = "Balanced",
                selected = settings.performanceProfile == PerformanceProfile.BALANCED,
                onClick = { viewModel.setPerformanceProfile(PerformanceProfile.BALANCED) },
            )
            RadioOption(
                label = "Performance",
                selected = settings.performanceProfile == PerformanceProfile.PERFORMANCE,
                onClick = { viewModel.setPerformanceProfile(PerformanceProfile.PERFORMANCE) },
            )
        }

        SettingsSection("Linux runtime") {
            Text(
                text = when (runtimeStatus.state) {
                    com.agentide.runtime.manager.RuntimeState.NOT_INSTALLED ->
                        "Not installed — the terminal, Git and OpenCode all need it."
                    com.agentide.runtime.manager.RuntimeState.DOWNLOADING ->
                        "Downloading runtime… ${((runtimeStatus.progress ?: 0f) * 100).toInt()}%"
                    com.agentide.runtime.manager.RuntimeState.EXTRACTING ->
                        "Extracting… ${((runtimeStatus.progress ?: 0f) * 100).toInt()}%"
                    com.agentide.runtime.manager.RuntimeState.INITIALIZING ->
                        "Setting up packages…"
                    com.agentide.runtime.manager.RuntimeState.READY ->
                        "Installed" + (runtimeStatus.prootDistro?.let { " · proot distro: $it" } ?: "") +
                            (runtimeStatus.bootstrapVersion?.let { " · $it" } ?: "")
                    com.agentide.runtime.manager.RuntimeState.UPDATING ->
                        "Updating…"
                    com.agentide.runtime.manager.RuntimeState.FAILED ->
                        "Install failed — see the error below and retry."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            // Live install progress (v0.5.4): progress bar, packages
            // done/total, elapsed + ETA, current package-manager line, log tail.
            if (runtimeStatus.state == com.agentide.runtime.manager.RuntimeState.DOWNLOADING ||
                runtimeStatus.state == com.agentide.runtime.manager.RuntimeState.EXTRACTING ||
                runtimeStatus.state == com.agentide.runtime.manager.RuntimeState.INITIALIZING ||
                runtimeStatus.state == com.agentide.runtime.manager.RuntimeState.UPDATING
            ) {
                InstallProgressCard(runtimeStatus)
            }
            runtimeError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { viewModel.clearRuntimeError() }) { Text("Dismiss") }
            }
            runtimeStatus.lastError?.takeIf { runtimeError == null }?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // Last install's stage breakdown (v0.17.0): how long
            // each stage took, so a slow install names its stage.
            lastInstallTimings?.let { timings ->
                Text(
                    text = timings,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (runtimeStatus.state != com.agentide.runtime.manager.RuntimeState.READY) {
                Button(
                    onClick = { viewModel.installRuntime() },
                    // Never start a bootstrap while a manual package
                    // install is running (both take the same mutex,
                    // but the button must not even look available).
                    enabled = !isInstalling &&
                        runtimeStatus.state != com.agentide.runtime.manager.RuntimeState.UPDATING,
                ) {
                    Text(if (isInstalling) "Installing…" else "Install runtime")
                }
                Text(
                    "Downloads ${LinuxDistro.fromId(settings.linuxDistro).downloadLabel} " +
                        "(${LinuxDistro.fromId(settings.linuxDistro).displayName}), " +
                        "then verifies and extracts it. Needs internet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Intent for the system All-files-access page for this app, with a fallback to the general page. */
private fun allFilesAccessIntent(context: Context): Intent {
    val appIntent = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    )
    if (appIntent.resolveActivity(context.packageManager) != null) return appIntent
    return Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
}

/**
 * Live install progress card (v0.5.4): progress bar, packages
 * done/total, elapsed time + ETA, the current package-manager line, and a
 * scrolling tail of apt's own output. The elapsed clock is
 * anchored at [RuntimeStatus.stepStartedAtMs] (survives
 * rotation); the ETA is elapsed × remaining/done, shown only
 * once enough progress exists for it to mean anything.
 */
@Composable
private fun InstallProgressCard(status: com.agentide.runtime.manager.RuntimeStatus) {
    val progress = status.progress
    val stepLabel = when (status.state) {
        com.agentide.runtime.manager.RuntimeState.DOWNLOADING -> "Downloading runtime"
        com.agentide.runtime.manager.RuntimeState.EXTRACTING -> "Extracting rootfs"
        com.agentide.runtime.manager.RuntimeState.INITIALIZING -> "Installing packages"
        com.agentide.runtime.manager.RuntimeState.UPDATING -> "Updating runtime"
        else -> "Installing"
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(status.state) {
        while (true) {
            delay(1000)
            nowMs = System.currentTimeMillis()
        }
    }
    val elapsedSec = status.stepStartedAtMs?.let { ((nowMs - it) / 1000).coerceAtLeast(0) }
    val etaSec = if (progress != null && progress > 0.02f && progress < 0.99f &&
        elapsedSec != null && elapsedSec > 5
    ) {
        (elapsedSec * (1f - progress) / progress).toLong()
    } else {
        null
    }
    val logScrollState = rememberScrollState()
    LaunchedEffect(status.logLines.size) {
        logScrollState.scrollTo(logScrollState.maxValue)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stepLabel +
                (if (progress != null) " · ${(progress * 100).toInt()}%" else "") +
                (if (status.totalPackages > 0) {
                    " · ${status.donePackages} / ${status.totalPackages} packages"
                } else {
                    ""
                }),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (elapsedSec != null) {
            Text(
                text = "${formatDuration(elapsedSec)} elapsed" +
                    (if (etaSec != null) " · about ${formatDuration(etaSec)} left" else ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        status.detail?.let { detail ->
            Text(
                text = detail,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (status.logLines.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .verticalScroll(logScrollState),
            ) {
                Text(
                    text = status.logLines.joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Seconds → "m:ss" (e.g. 83 → "1:23"). */
private fun formatDuration(totalSeconds: Long): String {
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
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
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun RadioOption(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                onClick = onClick,
                role = Role.RadioButton,
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, enabled = enabled, onClick = null)
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderRow(label: String, value: Int, range: IntRange, onValueChange: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text("$value sp", style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first - 1).coerceAtLeast(0),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Live font-size preview (v0.9.1): the sample renders at the
 * slider's current size, so the size can be judged here instead
 * of leaving the page and opening the editor or terminal.
 * The terminal preview uses a black box like the terminal canvas.
 */
@Composable
private fun FontPreview(sample: String, sizeSp: Int, darkBackground: Boolean = false) {
    Text(
        text = sample,
        fontFamily = FontFamily.Monospace,
        fontSize = sizeSp.sp,
        color = if (darkBackground) Color(0xFFE6EDF3)
        else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (darkBackground) Color.Black
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            .padding(8.dp),
    )
}
