package com.agentide.feature.terminal

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the ported VT emulator (v0.5.0).
 * The emulator is pure: bytes/text in, grid + cursor out.
 */
class TerminalEmulatorTest {

    @Test
    fun `plain text and CRLF land on the expected rows`() {
        val emulator = TerminalEmulator(cols = 10, rows = 4)
        emulator.appendText("hi\r\nbye")
        val text = emulator.getVisibleText()
        assertTrue(text.startsWith("hi\nbye"))
        assertEquals(3, emulator.cursorX)
        assertEquals(1, emulator.cursorY)
    }

    @Test
    fun `CSI H moves the cursor (1-based)`() {
        val emulator = TerminalEmulator(cols = 10, rows = 4)
        emulator.appendText("\u001B[2;5H")
        assertEquals(4, emulator.cursorX)
        assertEquals(1, emulator.cursorY)
        emulator.appendText("X")
        assertEquals('X', emulator.getRenderRow(1)[4].ch)
    }

    @Test
    fun `SGR 31 paints the cell red`() {
        val emulator = TerminalEmulator(cols = 10, rows = 4)
        emulator.appendText("\u001B[31mX")
        val cell = emulator.getRenderRow(0)[0]
        assertEquals('X', cell.ch)
        assertEquals(Color(0xFFF07167), cell.fgColor)
    }

    @Test
    fun `SGR reset restores the default foreground`() {
        val emulator = TerminalEmulator(cols = 10, rows = 4)
        emulator.appendText("\u001B[31mX\u001B[0mY")
        val y = emulator.getRenderRow(0)[1]
        assertEquals('Y', y.ch)
        assertEquals(TerminalColors.DEFAULT.defaultFg, y.fgColor)
    }

    @Test
    fun `CSI 2J clears the screen`() {
        val emulator = TerminalEmulator(cols = 10, rows = 4)
        emulator.appendText("hello")
        emulator.appendText("\u001B[2J")
        assertEquals("", emulator.getVisibleText())
    }

    @Test
    fun `alt buffer hides primary content until switched back`() {
        val emulator = TerminalEmulator(cols = 10, rows = 4)
        emulator.appendText("main")
        emulator.appendText("\u001B[?1049h")
        emulator.appendText("alt")
        assertTrue(emulator.getVisibleText().startsWith("alt"))
        emulator.appendText("\u001B[?1049l")
        assertTrue(emulator.getVisibleText().startsWith("main"))
    }

    @Test
    fun `alt buffer flag tracks 1049h and 1049l`() {
        val emulator = TerminalEmulator(cols = 10, rows = 4)
        assertTrue(!emulator.isAltBuffer)
        emulator.appendText("\u001B[?1049h")
        assertTrue(emulator.isAltBuffer)
        emulator.appendText("\u001B[?1049l")
        assertTrue(!emulator.isAltBuffer)
    }

    @Test
    fun `scrollUp is a no-op in the alt buffer`() {
        // v0.8.1: a full-screen app (vim, less) has no scrollback,
        // so scrollUp must not move the offset while it runs —
        // the Canvas sends arrow keys to the app instead.
        val emulator = TerminalEmulator(cols = 10, rows = 4)
        emulator.appendText("l0\r\nl1\r\nl2\r\nl3\r\nl4\r\nl5")
        emulator.scrollUp(1)
        assertEquals(1, emulator.scrollOffset)
        emulator.appendText("\u001B[?1049h")
        emulator.scrollUp(5)
        assertEquals(1, emulator.scrollOffset)
        emulator.appendText("\u001B[?1049l")
        emulator.scrollUp(5)
        assertEquals(2, emulator.scrollOffset)
    }
}
