package com.agentide.feature.editor.sora

import android.content.res.AssetManager
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * TextMate language setup for the Sora editor (v0.23.0).
 *
 * Grammars are assets, as in Xed-Editor: the registry reads
 * `textmate/languages.json` (trimmed to the 24 languages
 * AgentIDE supports) and each grammar is loaded on demand
 * from `feature/editor/src/main/assets/textmate/`.
 * Call [initGrammarRegistry] once (from the app, on IO)
 * before the first [createLanguage].
 */
object SoraLanguage {

    private val initMutex = Mutex()
    private var initialized = false

    suspend fun initGrammarRegistry(assets: AssetManager) {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            FileProviderRegistry.getInstance()
                .addFileProvider(AssetsFileResolver(assets))
            GrammarRegistry.getInstance()
                .loadGrammars("textmate/languages.json")
            initialized = true
        }
    }

    /** File extension (lowercase, no dot) -> TextMate scope. */
    private val scopesByExtension: Map<String, String> = mapOf(
        "kt" to "source.kotlin",
        "kts" to "source.kotlin",
        "py" to "source.python",
        "ts" to "source.ts",
        "tsx" to "source.tsx",
        "js" to "source.js",
        "jsx" to "source.js.jsx",
        "mjs" to "source.js",
        "cjs" to "source.js",
        "json" to "source.json",
        "jsonc" to "source.json",
        "html" to "text.html.basic",
        "htm" to "text.html.basic",
        "php" to "text.html.php",
        "css" to "source.css",
        "scss" to "source.css.scss",
        "less" to "source.css.less",
        "java" to "source.java",
        "c" to "source.c",
        "h" to "source.c",
        "cpp" to "source.cpp",
        "cc" to "source.cpp",
        "hpp" to "source.cpp",
        "go" to "source.go",
        "rs" to "source.rust",
        "md" to "text.html.markdown",
        "markdown" to "text.html.markdown",
        "xml" to "text.xml",
        "toml" to "source.toml",
        "ini" to "source.ini",
        "properties" to "source.properties",
        "sh" to "source.shell",
        "bash" to "source.shell",
        "zsh" to "source.shell",
    )

    fun scopeForFileName(fileName: String): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return null
        return scopesByExtension[ext]
    }

    /**
     * Creates the language for a scope, or [EmptyLanguage]
     * (plain text, no highlight) when the scope is unknown.
     * `collectIdentifiers = true` gives identifier completion
     * for free.
     */
    fun createLanguage(scope: String?): Language =
        if (scope == null) EmptyLanguage()
        else TextMateLanguage.create(scope, true)
}
