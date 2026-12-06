package com.agentide.editor.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LspServerRegistryTest {

    @Test
    fun `every registered server has a non-empty runCommand`() {
        assertTrue(LspServerRegistry.all.isNotEmpty())
        LspServerRegistry.all.forEach { definition ->
            assertTrue("${definition.id} has an empty runCommand", definition.runCommand.isNotEmpty())
            assertTrue("${definition.id} runCommand has a blank element", definition.runCommand.none { it.isBlank() })
            assertTrue("${definition.id} has no language ids", definition.languageIds.isNotEmpty())
            assertTrue("${definition.id} has an empty installCheck", definition.installCheck.isNotEmpty())
            assertTrue("${definition.id} has no note", definition.note.isNotBlank())
        }
    }

    @Test
    fun `server ids are unique`() {
        val ids = LspServerRegistry.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `python resolves to pyright-langserver stdio`() {
        val definition = LspServerRegistry.forLanguage("python")
        assertNotNull(definition)
        assertEquals(listOf("pyright-langserver", "--stdio"), definition!!.runCommand)
        assertEquals(listOf("npm", "install", "-g", "pyright"), definition.installCommand)
    }

    @Test
    fun `typescript and javascript share the typescript-language-server`() {
        val ts = LspServerRegistry.forLanguage("typescript")
        val js = LspServerRegistry.forLanguage("javascript")
        assertNotNull(ts)
        assertEquals(ts!!.id, js!!.id)
        assertEquals(listOf("typescript-language-server", "--stdio"), ts.runCommand)
    }

    @Test
    fun `json html and css resolve to their vscode extracted servers`() {
        assertEquals(
            listOf("vscode-json-language-server", "--stdio"),
            LspServerRegistry.forLanguage("json")!!.runCommand,
        )
        assertEquals(
            listOf("vscode-html-language-server", "--stdio"),
            LspServerRegistry.forLanguage("html")!!.runCommand,
        )
        assertEquals(
            listOf("vscode-css-language-server", "--stdio"),
            LspServerRegistry.forLanguage("css")!!.runCommand,
        )
    }

    @Test
    fun `php resolves to intelephense stdio`() {
        val definition = LspServerRegistry.forLanguage("php")
        assertNotNull(definition)
        assertEquals(listOf("intelephense", "--stdio"), definition!!.runCommand)
    }

    @Test
    fun `rust and java have no auto-install command`() {
        assertNull(LspServerRegistry.forLanguage("rust")!!.installCommand)
        assertNull(LspServerRegistry.forLanguage("java")!!.installCommand)
    }

    @Test
    fun `go installs via go install and runs gopls`() {
        val definition = LspServerRegistry.forLanguage("go")
        assertNotNull(definition)
        assertEquals(listOf("go", "install", "golang.org/x/tools/gopls@latest"), definition!!.installCommand)
        assertEquals(listOf("gopls"), definition.runCommand)
    }

    @Test
    fun `unknown language resolves to null`() {
        assertNull(LspServerRegistry.forLanguage("kotlin"))
        assertNull(LspServerRegistry.forLanguage("brainfuck"))
    }

    @Test
    fun `languageIdForPath maps common extensions`() {
        assertEquals("python", LspServerRegistry.languageIdForPath("src/main.py"))
        assertEquals("typescript", LspServerRegistry.languageIdForPath("src/app.ts"))
        assertEquals("typescriptreact", LspServerRegistry.languageIdForPath("src/App.tsx"))
        assertEquals("javascript", LspServerRegistry.languageIdForPath("index.js"))
        assertEquals("rust", LspServerRegistry.languageIdForPath("src/lib.rs"))
        assertNull(LspServerRegistry.languageIdForPath("README.md"))
        assertNull(LspServerRegistry.languageIdForPath("Makefile"))
    }
}
