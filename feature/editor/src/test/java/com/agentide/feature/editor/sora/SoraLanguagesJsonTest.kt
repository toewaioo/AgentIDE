package com.agentide.feature.editor.sora

import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.provider.FileResolver
import io.github.rosemoe.sora.langs.textmate.registry.reader.LanguageDefinitionReader
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the TextMate grammar assets (v0.23.1).
 *
 * v0.23.0 shipped `textmate/languages.json` as a bare JSON
 * array; [LanguageDefinitionReader] parses it as an object
 * with a `"languages"` field, so the editor crashed on open
 * (Gson: Expected BEGIN_OBJECT but was BEGIN_ARRAY). This
 * test runs the REAL reader over the real asset files, so
 * that shape mistake — or a missing grammar file — fails
 * the build instead of crashing on Ko's phone.
 */
class SoraLanguagesJsonTest {

    private val assetsDir: File by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "src/main/assets/textmate/languages.json")
            if (candidate.isFile) return@lazy File(dir, "src/main/assets")
            dir = dir.parentFile
        }
        error("textmate/languages.json not found under working dir")
    }

    private val resolver = FileResolver { path ->
        File(assetsDir, path).takeIf { it.isFile }?.inputStream()
    }

    @Test
    fun `languages json parses through the real reader`() {
        val registry = FileProviderRegistry.getInstance()
        registry.addFileProvider(resolver)
        try {
            val definitions = LanguageDefinitionReader.read("textmate/languages.json")
            assertEquals(24, definitions.size)
            val scopes = definitions.map { it.scopeName }.toSet()
            assertEquals(24, scopes.size)
            assertTrue(
                scopes.containsAll(
                    listOf(
                        "source.kotlin",
                        "source.python",
                        "source.ts",
                        "source.tsx",
                        "source.js",
                        "source.json",
                        "text.html.basic",
                        "source.java",
                        "source.cpp",
                        "source.go",
                        "source.rust",
                        "text.html.markdown",
                        "source.toml",
                        "source.shell",
                    ),
                ),
            )
            assertTrue(definitions.all { it.name.isNotBlank() })
            // The reader opens every grammar file while
            // parsing, so a successful read proves they all exist.
        } finally {
            registry.removeFileProvider(resolver)
        }
    }

    @Test
    fun `createLanguage without init returns plain text language`() {
        // The registry is never initialized in unit tests
        // (it needs Android assets), so this must fall back
        // to EmptyLanguage instead of throwing.
        assertTrue(SoraLanguage.createLanguage("source.kotlin") is EmptyLanguage)
        assertTrue(SoraLanguage.createLanguage(null) is EmptyLanguage)
    }

    @Test
    fun `scopeForFileName maps common extensions`() {
        assertEquals("source.kotlin", SoraLanguage.scopeForFileName("Main.kt"))
        assertEquals("source.python", SoraLanguage.scopeForFileName("app.py"))
        assertEquals("source.json", SoraLanguage.scopeForFileName("data.json"))
        assertNull(SoraLanguage.scopeForFileName("README"))
    }
}
