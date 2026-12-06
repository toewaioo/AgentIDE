package com.agentide.feature.editor

import com.agentide.editor.lsp.LspProcessFactory
import com.agentide.editor.lsp.RuntimeLspProcessFactory
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** DI bindings for :feature:editor (v0.6.0). */
@Module
@InstallIn(SingletonComponent::class)
abstract class EditorModule {

    @Binds
    @Singleton
    abstract fun bindCodeFormatter(impl: CodeFormatterImpl): CodeFormatter

    /** The factory that starts language servers inside the proot guest (v0.14.0). */
    @Binds
    @Singleton
    abstract fun bindLspProcessFactory(impl: RuntimeLspProcessFactory): LspProcessFactory
}
