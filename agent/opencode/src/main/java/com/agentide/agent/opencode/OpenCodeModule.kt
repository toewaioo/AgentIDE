package com.agentide.agent.opencode

import com.agentide.core.security.SecureStorage
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt bindings for the OpenCode HTTP client (Phase 8).
 *
 * Binds [OpenCodeClient] to [OkHttpOpenCodeClient] as a singleton.
 * A `@Provides` function is used instead of `@Binds` + `@Inject` on
 * the client constructor on purpose: the constructor's `baseUrl` and
 * `okHttp` parameters have defaults that Dagger cannot satisfy, so
 * the provider constructs it with just the injected [SecureStorage]
 * and lets the defaults apply. Deliberately does NOT bind
 * [OpenCodeManager] — its implementation is owned by another agent
 * (Phase 7).
 */
@Module
@InstallIn(SingletonComponent::class)
object OpenCodeModule {

    @Provides
    @Singleton
    fun provideOpenCodeClient(secureStorage: SecureStorage): OpenCodeClient =
        OkHttpOpenCodeClient(secureStorage)
}
