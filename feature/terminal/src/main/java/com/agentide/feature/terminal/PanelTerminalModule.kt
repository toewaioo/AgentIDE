package com.agentide.feature.terminal

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** v0.8.2 DI bindings for the Editor panel's multi-tab terminals. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PanelTerminalModule {

    @Binds
    @Singleton
    abstract fun bindPanelTerminalSessions(impl: PanelTerminalSessionsImpl): PanelTerminalSessions
}
