package com.agentide

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.common.settings.PerformanceProfile
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.common.storage.ProjectStorage
import com.agentide.feature.workspace.ProjectManager
import com.agentide.runtime.manager.LinuxDistro
import com.agentide.runtime.manager.RuntimeManager
import com.agentide.runtime.manager.RuntimePaths
import com.agentide.runtime.manager.RuntimeStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Where projects live, as the Settings screen shows it. */
data class ProjectStorageInfo(
    val usePhoneStorage: Boolean,
    val phoneAccessGranted: Boolean,
    /** Absolute path of the projects root actually in effect. */
    val effectiveDir: String,
    /** Absolute path of the phone-storage root. */
    val phoneDir: String,
)

/**
 * Settings screen ViewModel (Phase 2). Every setter writes straight
 * through to the DataStore-backed [SettingsRepository], so a setting
 * persists across restarts as soon as the user changes it — there is
 * no separate "save" step and no in-memory-only state.
 *
 * Device-test fix (2026-11-29): the runtime install had no UI at
 * all — Settings only showed a hardcoded "NOT INSTALLED" line and
 * nothing called [RuntimeManager.install]. The runtime section now
 * shows the live status and an Install button.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val runtimeManager: RuntimeManager,
    private val projectManager: ProjectManager,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings(),
    )

    val runtimeStatus: StateFlow<RuntimeStatus> = runtimeManager.status.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RuntimeStatus(state = com.agentide.runtime.manager.RuntimeState.NOT_INSTALLED),
    )

    private val runtimeErrorFlow = MutableStateFlow<String?>(null)
    val runtimeError: StateFlow<String?> = runtimeErrorFlow.asStateFlow()

    private val installingFlow = MutableStateFlow(false)
    val isInstallingRuntime: StateFlow<Boolean> = installingFlow.asStateFlow()

    /**
     * The last install's stage breakdown (v0.17.0): the content
     * of `<runtime>/logs/last-install-timings.txt`, or null when
     * no install has run yet on this build. Settings shows it
     * under the runtime card — one screenshot names the slow
     * stage. Refreshed on entry and after an install finishes.
     */
    private val lastInstallTimingsFlow = MutableStateFlow<String?>(null)
    val lastInstallTimings: StateFlow<String?> = lastInstallTimingsFlow.asStateFlow()

    /** Re-reads the last install's stage breakdown (call on entry and after an install). */
    fun refreshInstallTimings() {
        lastInstallTimingsFlow.value = runCatching {
            RuntimePaths.installTimingsFile(context)
                .takeIf { it.isFile }
                ?.readText()
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    init {
        refreshInstallTimings()
    }

    private val projectStorageInfoFlow = MutableStateFlow(
        ProjectStorageInfo(
            usePhoneStorage = false,
            phoneAccessGranted = false,
            effectiveDir = "",
            phoneDir = "",
        ),
    )
    val projectStorageInfo: StateFlow<ProjectStorageInfo> = projectStorageInfoFlow.asStateFlow()

    private val projectStorageMessageFlow = MutableStateFlow<String?>(null)
    val projectStorageMessage: StateFlow<String?> = projectStorageMessageFlow.asStateFlow()

    private val migratingProjectsFlow = MutableStateFlow(false)
    val isMigratingProjects: StateFlow<Boolean> = migratingProjectsFlow.asStateFlow()

    /** Re-reads where projects live (call on entry and on resume). */
    fun refreshProjectStorage() {
        projectStorageInfoFlow.value = ProjectStorageInfo(
            usePhoneStorage = ProjectStorage.usePhoneStorage(context),
            phoneAccessGranted = ProjectStorage.hasPhoneStorageAccess(),
            effectiveDir = ProjectStorage.projectsDir(context).absolutePath,
            phoneDir = ProjectStorage.phoneProjectsDir().absolutePath,
        )
    }

    /**
     * Called on resume: refresh, and if the user tapped "Allow
     * access" and granted it in system settings, run the pending
     * move to phone storage by itself.
     */
    fun onResume() {
        refreshProjectStorage()
        if (ProjectStorage.pendingPhoneMigration(context) &&
            ProjectStorage.hasPhoneStorageAccess()
        ) {
            ProjectStorage.setPendingPhoneMigration(context, false)
            moveProjectsToPhone()
        }
    }

    /** The user is going to the system All-files-access page; the move runs when they return. */
    fun setPendingPhoneStorageMigration() {
        ProjectStorage.setPendingPhoneMigration(context, true)
    }

    /** Moves every project to phone storage and flips the switch. */
    fun moveProjectsToPhone() {
        if (migratingProjectsFlow.value) return
        if (ProjectStorage.usePhoneStorage(context)) {
            projectStorageMessageFlow.value = "Phone storage is already on."
            refreshProjectStorage()
            return
        }
        if (!ProjectStorage.hasPhoneStorageAccess()) {
            projectStorageMessageFlow.value = "Grant access to phone storage first."
            refreshProjectStorage()
            return
        }
        viewModelScope.launch {
            migratingProjectsFlow.value = true
            projectStorageMessageFlow.value = null
            val target = ProjectStorage.phoneProjectsDir()
            when (val result = projectManager.moveAllProjectsTo(
                ProjectStorage.internalProjectsDir(context),
                target,
            )) {
                is Result.Success -> {
                    ProjectStorage.setUsePhoneStorage(context, true)
                    val moved = result.value.moved
                    projectStorageMessageFlow.value = buildString {
                        append(
                            if (moved == 0) "Phone storage is on — no projects to move."
                            else "Moved $moved project${if (moved == 1) "" else "s"} to ${target.absolutePath}.",
                        )
                        if (result.value.notes.isNotEmpty()) {
                            append(" " + result.value.notes.joinToString(" "))
                        }
                    }
                }
                is Result.Failure -> {
                    projectStorageMessageFlow.value = result.error.message
                }
            }
            migratingProjectsFlow.value = false
            refreshProjectStorage()
        }
    }

    /** Moves every project back to internal storage and flips the switch off. */
    fun moveProjectsToInternal() {
        if (migratingProjectsFlow.value) return
        if (!ProjectStorage.usePhoneStorage(context)) {
            projectStorageMessageFlow.value = "Projects are already in internal storage."
            refreshProjectStorage()
            return
        }
        viewModelScope.launch {
            migratingProjectsFlow.value = true
            projectStorageMessageFlow.value = null
            val target = ProjectStorage.internalProjectsDir(context)
            when (val result = projectManager.moveAllProjectsTo(
                ProjectStorage.phoneProjectsDir(),
                target,
            )) {
                is Result.Success -> {
                    ProjectStorage.setUsePhoneStorage(context, false)
                    val moved = result.value.moved
                    projectStorageMessageFlow.value = buildString {
                        append(
                            if (moved == 0) "Back to internal storage — no projects to move."
                            else "Moved $moved project${if (moved == 1) "" else "s"} back to internal storage.",
                        )
                        if (result.value.notes.isNotEmpty()) {
                            append(" " + result.value.notes.joinToString(" "))
                        }
                    }
                }
                is Result.Failure -> {
                    projectStorageMessageFlow.value = result.error.message
                }
            }
            migratingProjectsFlow.value = false
            refreshProjectStorage()
        }
    }

    /** Downloads and installs the Linux runtime for the distro
     *  picked in the wizard (Ubuntu by default, Alpine is the
     *  smaller alternative). Shows progress via [runtimeStatus]. */
    fun installRuntime() {
        if (installingFlow.value) return
        viewModelScope.launch {
            installingFlow.value = true
            runtimeErrorFlow.value = null
            when (val result = runtimeManager.install(LinuxDistro.fromId(settings.value.linuxDistro))) {
                is Result.Success -> Unit
                is Result.Failure -> runtimeErrorFlow.value = result.error.message
            }
            installingFlow.value = false
            refreshInstallTimings()
        }
    }

    fun clearRuntimeError() {
        runtimeErrorFlow.value = null
    }

    fun setTheme(theme: AppTheme) {
        viewModelScope.launch { settingsRepository.setTheme(theme) }
    }

    fun setAutoSave(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoSave(enabled) }
    }

    fun setAutoSaveDelayMs(delayMs: Long) {
        viewModelScope.launch { settingsRepository.setAutoSaveDelayMs(delayMs) }
    }

    fun setEditorFontSize(size: Int) {
        viewModelScope.launch { settingsRepository.setEditorFontSize(size) }
    }

    fun setTerminalFontSize(size: Int) {
        viewModelScope.launch { settingsRepository.setTerminalFontSize(size) }
    }

    fun setShowHiddenFiles(show: Boolean) {
        viewModelScope.launch { settingsRepository.setShowHiddenFiles(show) }
    }

    fun setPerformanceProfile(profile: PerformanceProfile) {
        viewModelScope.launch { settingsRepository.setPerformanceProfile(profile) }
    }
}
