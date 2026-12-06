package com.agentide.runtime.manager.di

import com.agentide.runtime.manager.RuntimeManager
import com.agentide.runtime.manager.RuntimeManagerImpl
import com.agentide.runtime.manager.RuntimeProcessRunner
import com.agentide.runtime.manager.RuntimeProcessRunnerImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Phase 5 DI bindings for :runtime:manager.
 *
 * [RuntimeProcessRunnerImpl] takes a `Provider<RuntimeManager>`
 * (not the manager directly) because [RuntimeManagerImpl] itself
 * needs the runner — the provider breaks the construction cycle.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class RuntimeModule {

    @Binds
    @Singleton
    abstract fun bindRuntimeManager(impl: RuntimeManagerImpl): RuntimeManager

    @Binds
    @Singleton
    abstract fun bindRuntimeProcessRunner(impl: RuntimeProcessRunnerImpl): RuntimeProcessRunner
}
