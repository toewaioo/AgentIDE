package com.agentide.feature.editor

import com.agentide.editor.lsp.LspPosition
import com.agentide.editor.lsp.LspRange
import com.agentide.editor.lsp.LspTextEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-function tests for completion / hover / rename helpers (v0.21.0). */
class CompletionHelpersTest {

    // --- identifier prefix -------------------------------------------------

    @Test
    fun `prefix after letters`() {
        assertEquals(0, identifierPrefixStart("print", 5))
        assertEquals("print", identifierPrefix("print", 5))
    }

    @Test
    fun `prefix stops at dot and space`() {
        assertEquals(4, identifierPrefixStart("obj.pri", 7))
        assertEquals("pri", identifierPrefix("obj.pri", 7))
        assertEquals(4, identifierPrefixStart("foo bar", 7))
        assertEquals("bar", identifierPrefix("foo bar", 7))
    }

    @Test
    fun `no prefix when cursor is not after an identifier char`() {
        assertEquals(4, identifierPrefixStart("obj.pri", 4))
        assertEquals("", identifierPrefix("obj.pri", 4))
        assertEquals("", identifierPrefix("foo ", 4))
        assertEquals("", identifierPrefix("", 0))
    }

    @Test
    fun `dollar and underscore belong to identifiers`() {
        assertEquals("my_var$", identifierPrefix("my_var\$", 7))
    }

    // --- word at cursor ----------------------------------------------------

    @Test
    fun `word at cursor covers the whole identifier`() {
        assertEquals(0 to 5, wordRangeAt("print(x)", 2))
        assertEquals(0 to 5, wordRangeAt("print(x)", 5))
        assertEquals(6 to 7, wordRangeAt("print(x)", 6))
    }

    @Test
    fun `cursor just after a word still counts as on that word`() {
        assertEquals(0 to 3, wordRangeAt("foo bar", 3))
        assertEquals(0 to 1, wordRangeAt("a.b", 1))
    }

    @Test
    fun `no word on whitespace or punctuation`() {
        assertNull(wordRangeAt("foo ", 4))
        assertNull(wordRangeAt("a + b", 2))
        assertNull(wordRangeAt("", 0))
    }

    @Test
    fun `valid identifier names`() {
        assertTrue(isValidIdentifier("newName"))
        assertTrue(isValidIdentifier("_private1"))
        assertFalse(isValidIdentifier(""))
        assertFalse(isValidIdentifier("1abc"))
        assertFalse(isValidIdentifier("has space"))
        assertFalse(isValidIdentifier("has-dash"))
    }

    // --- applying LSP text edits -------------------------------------------

    private fun edit(
        startLine: Int, startChar: Int, endLine: Int, endChar: Int, newText: String,
    ) = LspTextEdit(
        LspRange(LspPosition(startLine, startChar), LspPosition(endLine, endChar)),
        newText,
    )

    @Test
    fun `single edit replaces its range`() {
        val text = "hello world\nsecond line\n"
        val result = applyLspTextEdits(text, listOf(edit(0, 6, 0, 11, "there")))
        assertEquals("hello there\nsecond line\n", result)
    }

    @Test
    fun `two edits on one line apply without shifting each other`() {
        val text = "aaa bbb ccc\n"
        val result = applyLspTextEdits(
            text,
            listOf(edit(0, 0, 0, 3, "XXX"), edit(0, 8, 0, 11, "ZZZ")),
        )
        assertEquals("XXX bbb ZZZ\n", result)
    }

    @Test
    fun `insert at a point and multi-line replacement`() {
        val text = "first\nsecond\nthird\n"
        val inserted = applyLspTextEdits(text, listOf(edit(0, 5, 0, 5, "!")))
        assertEquals("first!\nsecond\nthird\n", inserted)
        val replaced = applyLspTextEdits(text, listOf(edit(0, 0, 1, 6, "one\ntwo")))
        assertEquals("one\ntwo\nthird\n", replaced)
    }

    @Test
    fun `an edit past the end of the text is skipped`() {
        val text = "abc\n"
        val result = applyLspTextEdits(text, listOf(edit(5, 0, 5, 3, "x")))
        assertEquals("abc\n", result)
    }

    @Test
    fun `character past the line end clamps to the line end`() {
        val text = "abc\ndef\n"
        val result = applyLspTextEdits(text, listOf(edit(0, 0, 0, 99, "XYZ")))
        assertEquals("XYZ\ndef\n", result)
    }

    @Test
    fun `empty edit list returns the text unchanged`() {
        assertEquals("abc", applyLspTextEdits("abc", emptyList()))
    }
}
