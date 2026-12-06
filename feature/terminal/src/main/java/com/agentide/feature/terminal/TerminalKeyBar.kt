package com.agentide.feature.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

private const val KEYS_PER_ROW = 8
private const val ROW_COUNT = 2

/**
 * The terminal's extra-keys bar (v0.8.3), Termux-style since
 * v0.8.7 (Ko's screenshot): two rows of plain text keys, full
 * width, no chips, no scrolling — the keys a soft keyboard
 * does not have, plus Termux's `/` and `—` text keys. CTRL /
 * ALT / SHIFT are one-shot toggles (lit while held, see
 * [ExtraKeysState]); the rest send their escape sequence (or
 * literal character) at once.
 *
 * Reorder (v0.8.5 — Ko: "key bar က item တွေကိုလည်းနေရာရွေ့လို့ရအောင်လုပ်ပေးပါ"):
 * long-press a key, then drag it — across rows too. The bar
 * is a fixed 2×8 grid (the 16th slot is empty), so the dragged
 * key's slot is computed from its centre in the bar's own
 * coordinates; the other keys shift as it passes them. A plain
 * tap still just presses the key. The order lives in settings,
 * so a rearrangement survives restarts.
 *
 * Pure presentation: the caller owns the [modifiers] and
 * [order] state, forwards taps to `ViewModel.pressExtraKey`
 * and moves to `ViewModel.moveKey`. Used by the Terminal tab
 * ([TerminalContent]) and the Editor's panel ([TerminalPanel])
 * alike.
 */
@Composable
fun TerminalKeyBar(
    modifiers: KeyModifiers,
    order: List<ExtraKey>,
    onKey: (ExtraKey) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val rowHeightPx = with(density) { 44.dp.toPx() }
    var barWidthPx by remember { mutableIntStateOf(0) }
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }

    /** Slot width in px; 0 until the bar is first laid out. */
    val slotW = if (barWidthPx > 0) barWidthPx / KEYS_PER_ROW.toFloat() else 0f
    /** Top-left corner of a slot, in the bar's coordinates. */
    fun slotPos(index: Int): Offset =
        Offset((index % KEYS_PER_ROW) * slotW, (index / KEYS_PER_ROW) * rowHeightPx)
    /** Flat slot index under a point in the bar's coordinates. */
    fun slotAt(point: Offset): Int {
        if (slotW <= 0f) return draggingIndex ?: 0
        val row = (point.y / rowHeightPx).toInt().coerceIn(0, ROW_COUNT - 1)
        val col = (point.x / slotW).toInt().coerceIn(0, KEYS_PER_ROW - 1)
        return (row * KEYS_PER_ROW + col).coerceAtMost(order.size - 1)
    }

    val row0 = order.take(KEYS_PER_ROW)
    val row1 = order.drop(KEYS_PER_ROW)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black)
            .onGloballyPositioned { barWidthPx = it.size.width },
    ) {
        for ((rowIndex, rowKeys) in listOf(row0, row1).withIndex()) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for ((colIndex, key) in rowKeys.withIndex()) {
                    val index = rowIndex * KEYS_PER_ROW + colIndex
                    val isDragging = index == draggingIndex
                    KeyCell(
                        key = key,
                        selected = when (key) {
                            ExtraKey.CTRL -> modifiers.ctrl
                            ExtraKey.ALT -> modifiers.alt
                            ExtraKey.SHIFT -> modifiers.shift
                            else -> false
                        },
                        onKey = onKey,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .zIndex(if (isDragging) 1f else 0f)
                            .graphicsLayer {
                                translationX = if (isDragging) dragOffset.x else 0f
                                translationY = if (isDragging) dragOffset.y else 0f
                            }
                            .pointerInput(key) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        draggingIndex = index
                                        dragOffset = Offset.Zero
                                    },
                                    onDragCancel = {
                                        draggingIndex = null
                                        dragOffset = Offset.Zero
                                    },
                                    onDragEnd = {
                                        draggingIndex = null
                                        dragOffset = Offset.Zero
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        dragOffset += dragAmount
                                        val dragging = draggingIndex
                                            ?: return@detectDragGesturesAfterLongPress
                                        if (slotW <= 0f) return@detectDragGesturesAfterLongPress
                                        val center = slotPos(dragging) +
                                            Offset(slotW / 2f, rowHeightPx / 2f) +
                                            dragOffset
                                        val target = slotAt(center)
                                        if (target != dragging) {
                                            onMove(dragging, target)
                                            // The dragged key's layout
                                            // slot jumps by the move;
                                            // compensate so the key
                                            // stays under the finger.
                                            dragOffset -= slotPos(target) - slotPos(dragging)
                                            draggingIndex = target
                                        }
                                    },
                                )
                            },
                    )
                }
                // The grid is 2×8; the second row has one empty slot.
                repeat(KEYS_PER_ROW - rowKeys.size) {
                    Spacer(modifier = Modifier.weight(1f).height(44.dp))
                }
            }
        }
    }
}

@Composable
private fun KeyCell(
    key: ExtraKey,
    selected: Boolean,
    onKey: (ExtraKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = when (key) {
        ExtraKey.CTRL -> "CTRL"
        ExtraKey.ALT -> "ALT"
        ExtraKey.SHIFT -> "SHIFT"
        ExtraKey.ESC -> "ESC"
        ExtraKey.TAB -> "TAB"
        ExtraKey.HOME -> "HOME"
        ExtraKey.END -> "END"
        ExtraKey.PGUP -> "PGUP"
        ExtraKey.PGDN -> "PGDN"
        ExtraKey.LEFT -> "←"
        ExtraKey.UP -> "↑"
        ExtraKey.DOWN -> "↓"
        ExtraKey.RIGHT -> "→"
        ExtraKey.SLASH -> "/"
        ExtraKey.MINUS -> "—"
    }
    Box(
        modifier = modifier
            .background(
                // The bar is always black like the terminal canvas
                // (Termux look), in either app theme; a held
                // modifier toggle gets a grey tile + primary text.
                if (selected) Color(0xFF333333) else Color.Transparent,
            )
            .clickable { onKey(key) },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                Color.White
            },
        )
    }
}
