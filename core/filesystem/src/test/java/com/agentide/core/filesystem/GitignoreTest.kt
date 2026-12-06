package com.agentide.core.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitignoreTest {

    @Test
    fun `star matches the basename at any depth`() {
        val ignore = Gitignore.parse("*.log\n")
        assertEquals(true, ignore.isIgnored("a/b/c.log", false))
        assertEquals(true, ignore.isIgnored("debug.log", false))
        assertNull(ignore.isIgnored("a/b/c.txt", false))
    }

    @Test
    fun `a directory rule ignores the whole subtree`() {
        val ignore = Gitignore.parse("node_modules/\n")
        assertEquals(true, ignore.isIgnored("node_modules", true))
        assertEquals(true, ignore.isIgnored("node_modules/react/index.js", false))
        assertEquals(true, ignore.isIgnored("src/node_modules/x.js", false))
        assertNull(ignore.isIgnored("src/index.js", false))
    }

    @Test
    fun `a leading slash anchors the pattern to the root`() {
        val ignore = Gitignore.parse("/build\n")
        assertEquals(true, ignore.isIgnored("build", true))
        assertNull(ignore.isIgnored("a/build", true))
    }

    @Test
    fun `a slash inside anchors the pattern`() {
        val ignore = Gitignore.parse("docs/*.md\n")
        assertEquals(true, ignore.isIgnored("docs/readme.md", false))
        assertNull(ignore.isIgnored("other/docs/readme.md", false))
    }

    @Test
    fun `negation re-includes and the last rule wins`() {
        val ignore = Gitignore.parse("*.log\n!important.log\n")
        assertEquals(true, ignore.isIgnored("debug.log", false))
        assertEquals(false, ignore.isIgnored("important.log", false))
        val reversed = Gitignore.parse("!important.log\n*.log\n")
        assertEquals(true, reversed.isIgnored("important.log", false))
    }

    @Test
    fun `double star crosses directories`() {
        val ignore = Gitignore.parse("**/temp\n")
        assertEquals(true, ignore.isIgnored("temp", true))
        assertEquals(true, ignore.isIgnored("a/b/temp", true))
        assertEquals(true, ignore.isIgnored("a/b/temp/x.txt", false))
        assertNull(ignore.isIgnored("a/b/template", true))
    }

    @Test
    fun `question mark matches one character`() {
        val ignore = Gitignore.parse("?.txt\n")
        assertEquals(true, ignore.isIgnored("a.txt", false))
        assertNull(ignore.isIgnored("ab.txt", false))
    }

    @Test
    fun `comments and blank lines are ignored`() {
        val ignore = Gitignore.parse("# a comment\n\n*.log\n")
        assertEquals(true, ignore.isIgnored("x.log", false))
        assertNull(ignore.isIgnored("# a comment", false))
    }
}
