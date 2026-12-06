package com.agentide.feature.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtraKeysStateTest {

    @Test
    fun `plain arrow and page keys send their sequences`() {
        val state = ExtraKeysState()
        assertEquals("\u001B[A", state.sequenceFor(ExtraKey.UP))
        assertEquals("\u001B[B", state.sequenceFor(ExtraKey.DOWN))
        assertEquals("\u001B[C", state.sequenceFor(ExtraKey.RIGHT))
        assertEquals("\u001B[D", state.sequenceFor(ExtraKey.LEFT))
        assertEquals("\u001B[5~", state.sequenceFor(ExtraKey.PGUP))
        assertEquals("\u001B[6~", state.sequenceFor(ExtraKey.PGDN))
        assertEquals("\u001B[H", state.sequenceFor(ExtraKey.HOME))
        assertEquals("\u001B[F", state.sequenceFor(ExtraKey.END))
        assertEquals("\u001B", state.sequenceFor(ExtraKey.ESC))
        assertEquals("\t", state.sequenceFor(ExtraKey.TAB))
    }

    @Test
    fun `ctrl toggle makes the next arrow a ctrl arrow and clears`() {
        val state = ExtraKeysState()
        assertTrue(state.toggleModifier(ExtraKey.CTRL))
        assertTrue(state.modifiers.value.ctrl)
        assertEquals("\u001B[1;5A", state.sequenceFor(ExtraKey.UP))
        assertFalse(state.modifiers.value.any)
        // Next press is plain again.
        assertEquals("\u001B[A", state.sequenceFor(ExtraKey.UP))
    }

    @Test
    fun `ctrl plus alt fold into the xterm parameter`() {
        val state = ExtraKeysState()
        state.toggleModifier(ExtraKey.CTRL)
        state.toggleModifier(ExtraKey.ALT)
        assertEquals("\u001B[1;7A", state.sequenceFor(ExtraKey.UP))
        // One-shot: the modifiers cleared after the first press,
        // so they must be held again for the next key.
        state.toggleModifier(ExtraKey.CTRL)
        state.toggleModifier(ExtraKey.ALT)
        assertEquals("\u001B[5;7~", state.sequenceFor(ExtraKey.PGUP))
    }

    @Test
    fun `tapping a lit toggle turns it off`() {
        val state = ExtraKeysState()
        state.toggleModifier(ExtraKey.CTRL)
        assertTrue(state.toggleModifier(ExtraKey.CTRL))
        assertFalse(state.modifiers.value.ctrl)
        assertEquals("\u001B[A", state.sequenceFor(ExtraKey.UP))
    }

    @Test
    fun `ctrl plus a typed letter becomes its control code`() {
        val state = ExtraKeysState()
        state.toggleModifier(ExtraKey.CTRL)
        assertEquals("\u0003", state.applyToChar('c'))
        assertFalse(state.modifiers.value.any)
    }

    @Test
    fun `alt prefixes a typed character with ESC and shift uppercases it`() {
        val state = ExtraKeysState()
        state.toggleModifier(ExtraKey.ALT)
        assertEquals("\u001Bx", state.applyToChar('x'))

        state.toggleModifier(ExtraKey.SHIFT)
        assertEquals("A", state.applyToChar('a'))
    }

    @Test
    fun `no pending modifier passes a character through`() {
        val state = ExtraKeysState()
        assertEquals("z", state.applyToChar('z'))
    }

    @Test
    fun `ctrl plus v is a paste request, not the 0x16 byte`() {
        val state = ExtraKeysState()
        state.toggleModifier(ExtraKey.CTRL)
        assertTrue(state.isPasteChar('v'))
        assertFalse(state.modifiers.value.any)
        // Uppercase V (Ctrl+Shift+V) pastes too.
        state.toggleModifier(ExtraKey.CTRL)
        state.toggleModifier(ExtraKey.SHIFT)
        assertTrue(state.isPasteChar('V'))
        assertFalse(state.modifiers.value.any)
    }

    @Test
    fun `isPasteChar leaves other ctrl letters alone`() {
        val state = ExtraKeysState()
        state.toggleModifier(ExtraKey.CTRL)
        assertFalse(state.isPasteChar('c'))
        assertTrue(state.modifiers.value.ctrl)
        assertEquals("\u0003", state.applyToChar('c'))
    }

    @Test
    fun `v without ctrl is not a paste request`() {
        val state = ExtraKeysState()
        assertFalse(state.isPasteChar('v'))
    }

    @Test
    fun `default order is Termux layout with fifteen keys`() {
        val state = ExtraKeysState()
        assertEquals(
            listOf(
                ExtraKey.ESC, ExtraKey.SLASH, ExtraKey.MINUS,
                ExtraKey.HOME, ExtraKey.UP, ExtraKey.END, ExtraKey.PGUP,
                ExtraKey.SHIFT,
                ExtraKey.TAB, ExtraKey.CTRL, ExtraKey.ALT,
                ExtraKey.LEFT, ExtraKey.DOWN, ExtraKey.RIGHT, ExtraKey.PGDN,
            ),
            state.order.value,
        )
    }

    @Test
    fun `move shifts a chip to its new position`() {
        val state = ExtraKeysState()
        assertTrue(state.move(0, 3))
        val order = state.order.value
        assertEquals(ExtraKey.ESC, order[3])
        assertEquals(ExtraKey.SLASH, order[0])
        assertEquals(15, order.size)
    }

    @Test
    fun `move ignores out-of-range indices and a no-op move`() {
        val state = ExtraKeysState()
        val before = state.order.value
        assertFalse(state.move(0, 0))
        assertFalse(state.move(-1, 2))
        assertFalse(state.move(0, 15))
        assertEquals(before, state.order.value)
    }

    @Test
    fun `slash and minus send their literal character`() {
        val state = ExtraKeysState()
        assertEquals("/", state.sequenceFor(ExtraKey.SLASH))
        assertEquals("-", state.sequenceFor(ExtraKey.MINUS))
    }

    @Test
    fun `normalizeOrder drops unknown names and appends missing keys`() {
        val order = ExtraKeysState.normalizeOrder(listOf("UP", "BOGUS", "CTRL"))
        assertEquals(ExtraKey.UP, order[0])
        assertEquals(ExtraKey.CTRL, order[1])
        assertEquals(15, order.size)
        assertEquals(ExtraKeysState.DEFAULT_ORDER.toSet(), order.toSet())
    }

    @Test
    fun `setOrder is a no-op when the order is unchanged`() {
        val state = ExtraKeysState()
        val before = state.order.value
        state.setOrder(before)
        assertEquals(before, state.order.value)
    }
}
