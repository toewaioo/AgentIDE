package com.agentide.agent.opencode.di

import com.agentide.agent.opencode.OpenCodeManager
import com.agentide.agent.opencode.OpenCodeManagerImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Phase 7 DI bindings for :agent:opencode.
 *
 * Only [OpenCodeManager] is bound here. [com.agentide.agent.opencode.OpenCodeClient]
 * is deliberately NOT bound — its binding is owned by another phase —
 * and [OpenCodeManagerImpl] does not depend on it (it probes
 * `/api/info` with its own inline OkHttp call).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class OpenCodeManagerModule {

    @Binds
    @Singleton
    abstract fun bindOpenCodeManager(impl: OpenCodeManagerImpl): OpenCodeManager
}
