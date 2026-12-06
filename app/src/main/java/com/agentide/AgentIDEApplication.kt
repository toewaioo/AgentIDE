package com.agentide

import android.app.Application
import com.agentide.feature.editor.StartupWarmUp
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * AgentIDE application entry point.
 *
 * Hilt is the only DI framework in the project. All runtime, filesystem,
 * terminal and agent implementations are bound through Hilt modules
 * (see [com.agentide.di.AppModule]) so every subsystem stays
 * independently testable behind its interface.
 *
 * Phase 12: [SessionRecovery] runs on every start so sessions that
 * died with a killed process are marked interrupted before any UI
 * reads them.
 *
 * v0.9.0: [StartupWarmUp] runs on the same background scope so the
 * first Workspace → Editor switch is already warm (the editor's
 * syntax highlighter compiles its regexes here, not mid-navigation
 * on the UI thread). v0.23.0: the warm-up loads the Sora grammar
 * registry instead (the regex highlighter is deleted).
 */
@HiltAndroidApp
class AgentIDEApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                val entryPoint = EntryPointAccessors.fromApplication(
                    this@AgentIDEApplication,
                    SessionRecoveryEntryPoint::class.java,
                )
                entryPoint.sessionRecovery().recover()
            }
            runCatching { StartupWarmUp.warmUp(this@AgentIDEApplication) }
        }
    }
}

/** Hilt entry point for [SessionRecovery] (Application has no @Inject fields). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface SessionRecoveryEntryPoint {
    fun sessionRecovery(): SessionRecovery
}
