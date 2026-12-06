package com.agentide.feature.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unified-diff parser tests (v0.15.0). */
class DiffParserTest {

    private val sample = """
        diff --git a/main.py b/main.py
        index 1234567..89abcde 100644
        --- a/main.py
        +++ b/main.py
        @@ -1,3 +1,4 @@
         import os
        -print("old")
        +print("new")
        +print("extra")
         context line
        @@ -10,2 +11,1 @@ def f():
        -removed here
         context2
        \ No newline at end of file
    """.trimIndent()

    @Test
    fun `file header and meta lines are classified`() {
        val lines = parseDiff(sample)
        assertEquals(DiffLineKind.FILE_HEADER, lines[0].kind)
        assertEquals("diff --git a/main.py b/main.py", lines[0].text)
        assertEquals(DiffLineKind.META, lines[1].kind) // index
        assertEquals(DiffLineKind.META, lines[2].kind) // ---
        assertEquals(DiffLineKind.META, lines[3].kind) // +++
    }

    @Test
    fun `first hunk numbers track old and new lines`() {
        val lines = parseDiff(sample)
        assertEquals(DiffLineKind.HUNK_HEADER, lines[4].kind)
        // " import os" — context, old 1 / new 1
        assertEquals(DiffLine(DiffLineKind.CONTEXT, " import os", 1, 1), lines[5])
        // "-print(old)" — removed, old 2
        assertEquals(DiffLine(DiffLineKind.REMOVED, "-print(\"old\")", 2, null), lines[6])
        // "+print(new)" — added, new 2
        assertEquals(DiffLine(DiffLineKind.ADDED, "+print(\"new\")", null, 2), lines[7])
        // "+print(extra)" — added, new 3
        assertEquals(DiffLine(DiffLineKind.ADDED, "+print(\"extra\")", null, 3), lines[8])
        // " context line" — context, old 3 / new 4
        assertEquals(DiffLine(DiffLineKind.CONTEXT, " context line", 3, 4), lines[9])
    }

    @Test
    fun `second hunk resets the counters`() {
        val lines = parseDiff(sample)
        assertEquals(DiffLineKind.HUNK_HEADER, lines[10].kind)
        assertEquals(DiffLine(DiffLineKind.REMOVED, "-removed here", 10, null), lines[11])
        assertEquals(DiffLine(DiffLineKind.CONTEXT, " context2", 11, 11), lines[12])
        assertEquals(DiffLineKind.META, lines[13].kind) // \ No newline at end of file
    }

    @Test
    fun `empty input parses to nothing`() {
        assertTrue(parseDiff("").isEmpty())
        assertTrue(parseDiff("   \n").isEmpty())
    }

    @Test
    fun `truncated input mid-hunk still parses`() {
        val cut = sample.substring(0, sample.indexOf("+print(\"new\")"))
        val lines = parseDiff(cut)
        assertTrue(lines.any { it.kind == DiffLineKind.REMOVED })
        assertTrue(lines.none { it.kind == DiffLineKind.ADDED })
    }

    @Test
    fun `binary file line is meta`() {
        val binary = """
            diff --git a/logo.png b/logo.png
            index 1111111..2222222 100644
            Binary files a/logo.png and b/logo.png differ
        """.trimIndent()
        val lines = parseDiff(binary)
        assertEquals(DiffLineKind.FILE_HEADER, lines[0].kind)
        assertEquals(DiffLineKind.META, lines[2].kind)
    }

    @Test
    fun `ansi colour codes are stripped`() {
        val coloured = "\u001B[32m+added\u001B[0m\n\u001B[31m-removed\u001B[0m\n"
        // Outside a hunk these are META, but the escape codes must be gone.
        val lines = parseDiff(coloured)
        assertTrue(lines.all { !it.text.contains('\u001B') })
    }
}
