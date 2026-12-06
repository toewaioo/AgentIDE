package com.agentide

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.runtime.manager.LinuxDistro
import com.agentide.runtime.manager.RuntimeManager
import com.agentide.runtime.manager.RuntimeState
import com.agentide.runtime.manager.RuntimeStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One step of the first-run setup wizard. */
enum class SetupStepStatus { PENDING, RUNNING, DONE, FAILED, SKIPPED }

data class SetupStepState(
    val status: SetupStepStatus,
    val error: String? = null,
)

/**
 * First-run setup wizard (v0.12.0, Ko: "ပထမအကြိမ် app စသုံးရင်
 * လိုအပ်တာတွေ မဒေါင်းရသေးရင် step တွေနဲ့အဆင့်ဆင့်လုပ်သွားတာပါထည့်ပေး").
 *
 * On the very first launch the app checks what is still missing
 * and walks through it: the Linux runtime (Ubuntu ~30 MB or
 * Alpine ~4 MB — the terminal and everything else run inside
 * it). There used to be a second step, the OpenCode AI agent —
 * removed in v0.18.0 at Ko's call ("agent install ကအဆင်မပြေဘူး။
 * မရရင်မထည့်တော့ဘူး"): its in-app download kept failing on his
 * connection (curl exit 35, connection reset by peer), and the
 * agent is optional — Ko installs OpenCode himself in the
 * terminal with curl when he wants it. The backend code
 * (:agent:opencode, :feature:agents) is dormant, not deleted;
 * nothing user-facing offers the install any more.
 *
 * The runtime install does NOT start by itself (v0.16.0): Ko
 * picks the distro first — Ubuntu (recommended, tested) or
 * Alpine (much smaller download, newer here) — and the install
 * starts on his tap, with the choice saved as a setting.
 *
 * The wizard appears exactly once: finishing it (or skipping
 * it) sets [com.agentide.core.common.settings.AppSettings.setupDone],
 * and later installs happen from Settings instead. When nothing
 * is missing, [needsSetup] is false and the wizard never shows.
 */
@HiltViewModel
class SetupViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val runtimeManager: RuntimeManager,
) : ViewModel() {

    /** Live runtime status (progress 0–1, current install detail line) while installing. */
    val runtimeStatus: StateFlow<RuntimeStatus> = runtimeManager.status.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RuntimeStatus(state = RuntimeState.NOT_INSTALLED),
    )

    /**
     * The distro the wizard will install (v0.16.0). Persisted
     * as a setting, so the choice survives the wizard and
     * Settings reuses it for later reinstalls.
     */
    val selectedDistro: StateFlow<LinuxDistro> = settingsRepository.settings
        .map { LinuxDistro.fromId(it.linuxDistro) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = LinuxDistro.UBUNTU,
        )

    /** Picks the distro (persisted immediately). */
    fun selectDistro(distro: LinuxDistro) {
        viewModelScope.launch {
            settingsRepository.setLinuxDistro(distro.id)
        }
    }

    /** Null while the first-run check is still running. */
    val needsSetup: StateFlow<Boolean?> get() = _needsSetup
    private val _needsSetup = MutableStateFlow<Boolean?>(null)

    val runtimeStep: StateFlow<SetupStepState> get() = _runtimeStep
    private val _runtimeStep = MutableStateFlow(SetupStepState(SetupStepStatus.PENDING))

    /** True when the runtime step is DONE or SKIPPED — the wizard can close. */
    val allResolved: StateFlow<Boolean> = _runtimeStep
        .map { it.status == SetupStepStatus.DONE || it.status == SetupStepStatus.SKIPPED }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = false,
        )

    private var runtimeInstallRunning = false

    init {
        viewModelScope.launch {
            if (settingsRepository.settings.first().setupDone) {
                _needsSetup.value = false
                return@launch
            }
            val runtimeReady = runtimeManager.status.value.state == RuntimeState.READY
            _runtimeStep.value = SetupStepState(
                if (runtimeReady) SetupStepStatus.DONE else SetupStepStatus.PENDING,
            )
            _needsSetup.value = !runtimeReady
            // v0.16.0: the runtime install does NOT auto-start —
            // Ko picks Ubuntu or Alpine first, then taps Install.
        }
    }

    /** Downloads and installs the Linux runtime for [distro] (resumable, same call Settings uses). */
    fun installRuntime(distro: LinuxDistro) {
        if (runtimeInstallRunning) return
        if (_runtimeStep.value.status == SetupStepStatus.DONE) return
        viewModelScope.launch {
            runtimeInstallRunning = true
            _runtimeStep.value = SetupStepState(SetupStepStatus.RUNNING)
            when (val result = runtimeManager.install(distro)) {
                is Result.Success -> _runtimeStep.value = SetupStepState(SetupStepStatus.DONE)
                is Result.Failure -> _runtimeStep.value = SetupStepState(
                    SetupStepStatus.FAILED,
                    error = runtimeManager.status.value.lastError ?: result.error.message,
                )
            }
            runtimeInstallRunning = false
        }
    }

    /** Skips the runtime. */
    fun skipRuntime() {
        if (runtimeInstallRunning) return
        _runtimeStep.value = SetupStepState(SetupStepStatus.SKIPPED)
    }

    /** Marks the wizard done so it never shows again, and closes it. */
    fun finish() {
        viewModelScope.launch {
            settingsRepository.update { it.copy(setupDone = true) }
            _needsSetup.value = false
        }
    }
}
