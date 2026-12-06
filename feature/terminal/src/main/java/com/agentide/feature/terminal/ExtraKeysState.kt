package com.agentide.feature.terminal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One key on the terminal's extra-keys bar (v0.8.3, Ko: "terminal
 * တွေဖွင့်ရင် horizontal shortcut key တွေထည့်ပေး — control,
 * pageup, page down, arrow keys, shift …").
 *
 * The bar is a horizontally scrollable row of chips above the
 * terminal canvas, in both the Terminal tab and the Editor's
 * right panel. CTRL / ALT / SHIFT are one-shot toggles: tap one,
 * then tap a key (or type a letter on the soft keyboard) and the
 * modifier applies to that one press, then clears — the way
 * Termux's extra-keys row works. Tapping a lit toggle again
 * turns it off.
 */
enum class ExtraKey {
    ESC, TAB, CTRL, ALT, SHIFT,
    UP, DOWN, LEFT, RIGHT,
    PGUP, PGDN, HOME, END,
    /** Termux-style text keys (v0.8.7): send the literal character. */
    SLASH, MINUS,
}

/** Which modifier toggles are currently held (one-shot). */
data class KeyModifiers(
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val shift: Boolean = false,
) {
    val any: Boolean get() = ctrl || alt || shift

    /**
     * xterm modifier parameter: 1 + shift(1) + alt(2) + ctrl(4).
     * Ctrl alone = 5, Alt alone = 3, Shift alone = 2, all three = 8.
     */
    val param: Int get() = 1 +
        (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
}

/**
 * State for one extra-keys bar. Pure logic, no Android types —
 * both terminal ViewModels own one instance (the tab's and the
 * panel's bars are independent, like their shells).
 *
 * Sequences follow xterm: arrows `ESC [ A/B/C/D`, PgUp/PgDn
 * `ESC [ 5~/6~`, Home/End `ESC [ H/F`; with modifiers the
 * parameter form is used (`ESC [ 1;5A` = Ctrl+Up).
 */
class ExtraKeysState {
    private val _modifiers = MutableStateFlow(KeyModifiers())
    val modifiers: StateFlow<KeyModifiers> = _modifiers.asStateFlow()

    /**
     * The bar's chip order (v0.8.5 — Ko: "key bar က item တွေကိုလည်းနေရာရွေ့လို့ရအောင်လုပ်ပေးပါ").
     * The order lives in settings ([AppSettings.keyBarOrder]) so a
     * rearrangement survives restarts; both terminal ViewModels
     * sync this flow from settings and persist moves back.
     */
    private val _order = MutableStateFlow(DEFAULT_ORDER)
    val order: StateFlow<List<ExtraKey>> = _order.asStateFlow()

    /** Replaces the order when it actually changed (settings sync; no-op when equal). */
    fun setOrder(order: List<ExtraKey>) {
        if (order != _order.value) _order.value = order
    }

    /**
     * Moves the chip at [from] to [to], shifting the ones between.
     * Returns true when the order changed; out-of-range indices
     * and a no-op move return false.
     */
    fun move(from: Int, to: Int): Boolean {
        val cur = _order.value
        if (from !in cur.indices || to !in cur.indices || from == to) return false
        val next = cur.toMutableList()
        next.add(to, next.removeAt(from))
        _order.value = next
        return true
    }

    companion object {
        /**
         * Default chip order — Termux's default extra-keys
         * layout (v0.8.7, Ko's screenshot): row 1 is ESC / —
         * HOME ↑ END PGUP + SHIFT, row 2 is TAB CTRL ALT ← ↓ →
         * PGDN. The bar renders the flat list as two rows of 8
         * slots (the last slot is empty).
         */
        val DEFAULT_ORDER: List<ExtraKey> = listOf(
            ExtraKey.ESC, ExtraKey.SLASH, ExtraKey.MINUS,
            ExtraKey.HOME, ExtraKey.UP, ExtraKey.END, ExtraKey.PGUP,
            ExtraKey.SHIFT,
            ExtraKey.TAB, ExtraKey.CTRL, ExtraKey.ALT,
            ExtraKey.LEFT, ExtraKey.DOWN, ExtraKey.RIGHT, ExtraKey.PGDN,
        )

        /**
         * Turns stored key names into an order: unknown names are
         * dropped, and any key missing from the stored list is
         * appended in default order (so a stale list never loses
         * a chip).
         */
        fun normalizeOrder(names: List<String>): List<ExtraKey> {
            val known = names.mapNotNull { runCatching { ExtraKey.valueOf(it) }.getOrNull() }
            return (known + DEFAULT_ORDER).distinct()
        }
    }

    /**
     * Toggles a modifier key. Returns true when the press was a
     * toggle (nothing to send); false for action keys.
     */
    fun toggleModifier(key: ExtraKey): Boolean {
        val cur = _modifiers.value
        _modifiers.value = when (key) {
            ExtraKey.CTRL -> cur.copy(ctrl = !cur.ctrl)
            ExtraKey.ALT -> cur.copy(alt = !cur.alt)
            ExtraKey.SHIFT -> cur.copy(shift = !cur.shift)
            else -> return false
        }
        return true
    }

    /**
     * Escape sequence (or literal character) for a bar key
     * press, applying and then clearing any pending modifiers.
     * ESC and TAB ignore modifiers (there is no useful Ctrl+Esc
     * / Ctrl+Tab in a shell); SLASH and MINUS send their literal
     * character (Termux-style text keys); modifier keys never
     * reach here.
     */
    fun sequenceFor(key: ExtraKey): String {
        val mods = _modifiers.value
        _modifiers.value = KeyModifiers()
        return when (key) {
            ExtraKey.ESC -> "\u001B"
            ExtraKey.TAB -> "\t"
            ExtraKey.SLASH -> "/"
            ExtraKey.MINUS -> "-"
            ExtraKey.UP -> arrow('A', mods)
            ExtraKey.DOWN -> arrow('B', mods)
            ExtraKey.RIGHT -> arrow('C', mods)
            ExtraKey.LEFT -> arrow('D', mods)
            ExtraKey.PGUP -> tilde(5, mods)
            ExtraKey.PGDN -> tilde(6, mods)
            ExtraKey.HOME -> homeEnd('H', mods)
            ExtraKey.END -> homeEnd('F', mods)
            else -> ""
        }
    }

    /**
     * Ctrl+V is paste in terminal UX (v0.18.0): the soft keyboard
     * cannot send a real Ctrl+V key event, so key-bar Ctrl + V
     * must paste the clipboard instead of sending the 0x16 byte
     * (which readline swallows as "verbatim insert" — nothing
     * visible happens, which is exactly Ko's "can't paste").
     * Returns true and clears the modifiers when [ch] is that
     * combo; false otherwise, modifiers untouched.
     */
    fun isPasteChar(ch: Char): Boolean {
        if (!_modifiers.value.ctrl || ch.lowercaseChar() != 'v') return false
        _modifiers.value = KeyModifiers()
        return true
    }

    /**
     * Applies pending modifiers to one typed character from the
     * soft keyboard, then clears them. Ctrl+letter becomes the
     * control code (`c` -> 0x03, the same byte Ctrl+C on a real
     * keyboard sends); Alt prefixes ESC; Shift upper-cases a
     * lowercase letter. With no modifier pending the character
     * passes through unchanged.
     */
    fun applyToChar(ch: Char): String {
        val mods = _modifiers.value
        _modifiers.value = KeyModifiers()
        if (!mods.any) return ch.toString()
        if (mods.ctrl) {
            val lower = ch.lowercaseChar()
            if (lower in 'a'..'z') return ((lower - 'a' + 1).toChar()).toString()
            return ch.toString()
        }
        var out = ch.toString()
        if (mods.shift && ch.isLowerCase()) out = ch.uppercaseChar().toString()
        if (mods.alt) out = "\u001B$out"
        return out
    }

    private fun arrow(letter: Char, mods: KeyModifiers): String =
        if (mods.any) "\u001B[1;${mods.param}$letter" else "\u001B[$letter"

    private fun tilde(n: Int, mods: KeyModifiers): String =
        if (mods.any) "\u001B[$n;${mods.param}~" else "\u001B[$n~"

    private fun homeEnd(letter: Char, mods: KeyModifiers): String =
        if (mods.any) "\u001B[1;${mods.param}$letter" else "\u001B[$letter"
}
