package com.agentide.di

import android.content.Context
import com.agentide.core.common.settings.DataStoreSettingsRepository
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.AgentIdeDatabase
import com.agentide.core.database.DatabaseProvider
import com.agentide.core.filesystem.WorkspaceService
import com.agentide.core.filesystem.WorkspaceServiceImpl
import com.agentide.core.security.AuditLogger
import com.agentide.core.security.FileAuditLogger
import com.agentide.core.security.KeystoreSecureStorage
import com.agentide.terminal.pty.TerminalSessionManager
import com.agentide.core.security.SecureStorage
import java.io.File
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Phase 1 DI bindings: only what exists today.
 *
 * Each subsystem module (runtime, agent, terminal, editor) adds its
 * own Hilt module in its phase, binding the interface to the real
 * implementation. Nothing is bound to a fake or mock here — an
 * unimplemented binding is simply absent until its phase lands,
 * and any code that needs it fails at compile time, not silently
 * at runtime.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AgentIdeDatabase =
        DatabaseProvider.create(context)

    @Provides
    @Singleton
    fun provideProjectDao(database: AgentIdeDatabase) = database.projectDao()

    @Provides
    @Singleton
    fun provideEditorTabDao(database: AgentIdeDatabase) = database.editorTabDao()

    @Provides
    @Singleton
    fun provideAgentSessionDao(database: AgentIdeDatabase) = database.agentSessionDao()

    @Provides
    @Singleton
    fun provideTerminalSessionDao(database: AgentIdeDatabase) = database.terminalSessionDao()

    @Provides
    @Singleton
    fun provideRuntimeInstallationDao(database: AgentIdeDatabase) = database.runtimeInstallationDao()

    @Provides
    @Singleton
    fun provideSettingsRepository(@ApplicationContext context: Context): SettingsRepository =
        DataStoreSettingsRepository(context)

    @Provides
    @Singleton
    fun provideSecureStorage(@ApplicationContext context: Context): SecureStorage =
        KeystoreSecureStorage(context)

    @Provides
    @Singleton
    fun provideWorkspaceService(): WorkspaceService = WorkspaceServiceImpl()

    @Provides
    @Singleton
    fun provideAuditLogger(@ApplicationContext context: Context): AuditLogger =
        FileAuditLogger(File(context.filesDir, "audit"))

    @Provides
    @Singleton
    fun provideTerminalSessionManager(): TerminalSessionManager = TerminalSessionManager()
}
