package com.agentide.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Unit tests for [formatterKindFor] (v0.5.5 editor formatting). */
class CodeFormatterTest {

    @Test
    fun `prettier languages map to PRETTIER`() {
        listOf(
            "javascript", "typescript", "javascriptreact", "typescriptreact",
            "json", "html", "css", "markdown", "yaml", "php",
        ).forEach { assertEquals(it, FormatterKind.PRETTIER, formatterKindFor(it)) }
    }

    @Test
    fun `python maps to BLACK`() {
        assertEquals(FormatterKind.BLACK, formatterKindFor("python"))
    }

    @Test
    fun `unsupported languages map to null`() {
        listOf("kotlin", "java", "rust", "go", "shell", "xml", "toml", "plaintext")
            .forEach { assertNull(it, formatterKindFor(it)) }
    }
}
