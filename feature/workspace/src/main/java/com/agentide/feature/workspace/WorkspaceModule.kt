package com.agentide.feature.workspace

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** DI bindings for :feature:workspace (v0.6.0). */
@Module
@InstallIn(SingletonComponent::class)
abstract class WorkspaceModule {

    @Binds
    @Singleton
    abstract fun bindProjectManager(impl: ProjectManagerImpl): ProjectManager
}
