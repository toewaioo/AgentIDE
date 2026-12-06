package com.agentide.feature.editor.sora

import android.content.res.AssetManager
import android.util.Log
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * TextMate language setup for the Sora editor (v0.23.0,
 * hardened in v0.23.1).
 *
 * Grammars are assets, as in Xed-Editor: the registry reads
 * `textmate/languages.json` and each grammar is loaded from
 * `feature/editor/src/main/assets/textmate/`.
 *
 * `languages.json` MUST be an object with a `"languages"`
 * array — [LanguageDefinitionReader] parses it as
 * `LanguageDefinitionList` (`@SerializedName("languages")`).
 * v0.23.0 shipped it as a bare array and the editor crashed
 * on open (Gson: Expected BEGIN_OBJECT but was BEGIN_ARRAY).
 *
 * Loading reads ALL 24 grammar files eagerly (~3 MB —
 * `IGrammarSource.fromInputStream` slurps each stream), so
 * it must run on IO, never on the UI thread. Call
 * [initGrammarRegistry] once (from the app, on IO) before the
 * first [createLanguage].
 *
 * Hard rule (v0.23.1): a grammar problem must NEVER crash
 * the editor. [ensureInitialized] swallows failures and
 * records them; [createLanguage] returns [EmptyLanguage]
 * (plain text) when the registry is not ready. The editor
 * opens unhighlighted instead of crashing.
 */
object SoraLanguage {

    private const val TAG = "SoraLanguage"

    private val initMutex = Mutex()
    @Volatile
    private var initialized = false

    /** True after a load attempt failed — do not retry in-process. */
    @Volatile
    private var initFailed = false

    /** True once the registry loaded successfully. */
    val isInitialized: Boolean get() = initialized

    /** True after a load attempt failed. */
    val hasFailed: Boolean get() = initFailed

    /**
     * Registers the asset file provider and loads
     * `textmate/languages.json` (v0.23.0). Blocking — reads
     * all grammar files eagerly, so call only on IO (or from
     * the controller's background init). Idempotent; a
     * failure is logged and recorded, never thrown.
     */
    fun ensureInitialized(assets: AssetManager) {
        if (initialized || initFailed) return
        synchronized(this) {
            if (initialized || initFailed) return
            runCatching {
                FileProviderRegistry.getInstance()
                    .addFileProvider(AssetsFileResolver(assets))
                GrammarRegistry.getInstance()
                    .loadGrammars("textmate/languages.json")
            }.onSuccess {
                initialized = true
            }.onFailure { error ->
                initFailed = true
                Log.e(TAG, "Failed to load TextMate grammars; editor falls back to plain text", error)
            }
        }
    }

    suspend fun initGrammarRegistry(assets: AssetManager) {
        if (initialized || initFailed) return
        initMutex.withLock {
            if (initialized || initFailed) return
            runCatching {
                withContext(Dispatchers.IO) {
                    FileProviderRegistry.getInstance()
                        .addFileProvider(AssetsFileResolver(assets))
                    GrammarRegistry.getInstance()
                        .loadGrammars("textmate/languages.json")
                }
            }.onSuccess {
                initialized = true
            }.onFailure { error ->
                initFailed = true
                Log.e(TAG, "Failed to load TextMate grammars; editor falls back to plain text", error)
            }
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
     * Language id for a file name — the same mapping the old
     * regex highlighter used. The id drives the formatter
     * ([formatterKindFor]) and the status bar; the TextMate
     * scope above drives highlighting. Unknown → "plaintext".
     */
    fun languageIdForFileName(fileName: String): String =
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "kt", "kts" -> "kotlin"
            "java" -> "java"
            "py" -> "python"
            "js" -> "javascript"
            "ts" -> "typescript"
            "tsx" -> "typescriptreact"
            "jsx" -> "javascriptreact"
            "json" -> "json"
            "html", "htm" -> "html"
            "css" -> "css"
            "rs" -> "rust"
            "go" -> "go"
            "php" -> "php"
            "md" -> "markdown"
            "xml" -> "xml"
            "sh" -> "shell"
            "toml" -> "toml"
            "yaml", "yml" -> "yaml"
            else -> "plaintext"
        }

    /**
     * Creates the language for a scope, or [EmptyLanguage]
     * (plain text, no highlight) when the scope is unknown,
     * the registry is not ready, or creating the TextMate
     * language fails. Never throws — the editor must open
     * even with broken grammars (v0.23.1).
     * `collectIdentifiers = true` gives identifier completion
     * for free.
     */
    fun createLanguage(scope: String?): Language {
        if (scope == null || !initialized || initFailed) return EmptyLanguage()
        return runCatching { TextMateLanguage.create(scope, true) }
            .onFailure { Log.e(TAG, "Failed to create TextMate language for $scope", it) }
            .getOrDefault(EmptyLanguage())
    }
}
