package com.agentide.feature.terminal

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Binds the Terminal tab's session holder (v0.8.6). */
@Module
@InstallIn(SingletonComponent::class)
abstract class TabTerminalModule {

    @Binds
    @Singleton
    abstract fun bindTabTerminalSessions(
        impl: TabTerminalSessionsImpl,
    ): TabTerminalSessions
}
