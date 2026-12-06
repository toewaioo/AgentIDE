package com.agentide.feature.terminal

import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Ported from Complete Linux Installer (https://github.com/devwithzachary/LinuxOnAndroid),
 * GPL-2.0-or-later, (c) its authors. Adapted for AgentIDE.
 *
 * Adaptation notes (vs the reference FullTerminalView):
 * - No TerminalBridge / multi-session / Ctrl+Alt modifier keys /
 *   hotkey grid: AgentIDE has one session, and all text input goes
 *   through the ViewModel's dangerous-paste gate ([onTextInput]).
 *   Control keys (arrows, reset) go through [onControlInput] so
 *   their escape sequences never hit the gate.
 * - No TerminalFonts / CyberGlyphs: always the system monospace
 *   typeface (the non-monospace width tables are dropped).
 * - No theme package: colors come from the emulator's local
 *   TerminalColors.
 * - The keyboard mechanism is kept exactly: an invisible
 *   BasicTextField captures soft/physical keyboard input into the
 *   PTY; tap focuses it and asks the keyboard controller to show.
 * - Kept: Canvas grid rendering, scrollback drag/wheel scrolling,
 *   long-press word selection, draggable selection handles with
 *   edge auto-scroll, floating selection toolbar (Copy / Select
 *   All / Share / Dismiss), scroll-to-bottom button, right-click
 *   context menu (Copy / Paste / Select All / Clear Buffer /
 *   Reset Terminal).
 */

/**
 * The terminal surface: Canvas rendering of [session]'s emulator
 * plus a hidden text field that captures keyboard input.
 *
 * [onTextInput] is the gated path (typing + paste — the ViewModel
 * holds dangerous multi-char chunks for confirmation).
 * [onControlInput] is the direct path (arrow keys, reset).
 * [onResize] reports the grid size the layout affords.
 */
@Composable
fun TerminalCanvas(
    session: AgentTerminalSession,
    refreshTrigger: Long,
    focusRequester: FocusRequester,
    onTextInput: (String) -> Unit,
    onControlInput: (String) -> Unit,
    onResize: (cols: Int, rows: Int) -> Unit,
    fontSizeSp: Int = 14,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val fontSizePx = with(density) { fontSizeSp.sp.toPx() }
    val keyboardController = LocalSoftwareKeyboardController.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val hapticFeedback = LocalHapticFeedback.current

    var selectionStart by remember { mutableStateOf<Pair<Int, Int>?>(null) } // (bufferRow, col)
    var selectionEnd by remember { mutableStateOf<Pair<Int, Int>?>(null) } // (bufferRow, col)
    var isDraggingStartHandle by remember { mutableStateOf(false) }
    var isDraggingEndHandle by remember { mutableStateOf(false) }
    var activeDragPixelY by remember { mutableFloatStateOf(-1f) }
    var activeDragPixelX by remember { mutableFloatStateOf(-1f) }
    var accumulatedScrollY by remember { mutableFloatStateOf(0f) }
    var showContextMenu by remember { mutableStateOf(false) }
    var contextMenuOffset by remember { mutableStateOf(Offset.Zero) }

    val typeface = remember { Typeface.MONOSPACE }
    val boldTypeface = remember { Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }

    val paint = remember(fontSizePx) {
        Paint().apply {
            this.typeface = Typeface.MONOSPACE
            textSize = fontSizePx
            isAntiAlias = true
        }
    }

    val fontMetrics = paint.fontMetrics
    val charWidth = remember(paint) { paint.measureText("W") }
    val charHeight = fontMetrics.bottom - fontMetrics.top
    val baselineOffset = -fontMetrics.top

    var textFieldValue by remember { mutableStateOf(TextFieldValue("", TextRange.Zero)) }
    var lastText by remember { mutableStateOf("") }

    fun paste(text: String) {
        if (text.isNotEmpty()) {
            onTextInput(text.replace("\r\n", "\r").replace("\n", "\r"))
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(session.emulator.theme.defaultBg)
    ) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }

        val cols = max(20, (widthPx / charWidth).toInt())
        val rows = max(5, (heightPx / charHeight).toInt())

        LaunchedEffect(session.id) {
            selectionStart = null
            selectionEnd = null
            textFieldValue = TextFieldValue("", TextRange.Zero)
            lastText = ""
        }

        LaunchedEffect(session.id, cols, rows) {
            onResize(cols, rows)
        }

        val selStart = selectionStart
        val selEnd = selectionEnd
        val hasSelection = selStart != null && selEnd != null

        val isStartFirst = remember(selStart, selEnd, cols) {
            if (selStart != null && selEnd != null) {
                (selStart.first.toLong() * cols + selStart.second) <= (selEnd.first.toLong() * cols + selEnd.second)
            } else {
                true
            }
        }

        val (fromBufferR, fromC, toBufferR, toC) = remember(selStart, selEnd, cols, isStartFirst) {
            if (selStart != null && selEnd != null) {
                if (isStartFirst) {
                    listOf(selStart.first, selStart.second, selEnd.first, selEnd.second)
                } else {
                    listOf(selEnd.first, selEnd.second, selStart.first, selStart.second)
                }
            } else {
                listOf(0, 0, 0, 0)
            }
        }

        // Auto-scroll ticker when dragging a selection handle near the top or bottom edge.
        val isDraggingAnyHandle = isDraggingStartHandle || isDraggingEndHandle
        LaunchedEffect(isDraggingAnyHandle) {
            if (!isDraggingAnyHandle) return@LaunchedEffect
            while (isActive) {
                val y = activeDragPixelY
                val x = activeDragPixelX
                if (y >= 0f) {
                    val topThreshold = charHeight * 1.5f
                    val bottomThreshold = heightPx - charHeight * 1.5f

                    if (y < topThreshold && session.emulator.scrollback.isNotEmpty()) {
                        session.scrollUp(1)
                        val screenR = (y / charHeight).toInt().coerceIn(0, rows - 1)
                        val newC = (x / charWidth).toInt().coerceIn(0, cols - 1)
                        val newBufferR = session.emulator.screenToBufferRow(screenR)
                        if (isDraggingStartHandle) {
                            if (isStartFirst) selectionStart = Pair(newBufferR, newC) else selectionEnd = Pair(newBufferR, newC)
                        } else if (isDraggingEndHandle) {
                            if (isStartFirst) selectionEnd = Pair(newBufferR, newC) else selectionStart = Pair(newBufferR, newC)
                        }
                    } else if (y > bottomThreshold && session.emulator.scrollOffset > 0) {
                        session.scrollDown(1)
                        val screenR = (y / charHeight).toInt().coerceIn(0, rows - 1)
                        val newC = (x / charWidth).toInt().coerceIn(0, cols - 1)
                        val newBufferR = session.emulator.screenToBufferRow(screenR)
                        if (isDraggingStartHandle) {
                            if (isStartFirst) selectionStart = Pair(newBufferR, newC) else selectionEnd = Pair(newBufferR, newC)
                        } else if (isDraggingEndHandle) {
                            if (isStartFirst) selectionEnd = Pair(newBufferR, newC) else selectionStart = Pair(newBufferR, newC)
                        }
                    }
                }
                delay(100L)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerHoverIcon(PointerIcon.Text)
                .pointerInput(cols, rows) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            if (event.type == PointerEventType.Scroll) {
                                val delta = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                if (session.emulator.isAltBuffer) {
                                    // v0.8.1: a full-screen app (vim, less)
                                    // has no scrollback — a wheel scroll
                                    // moves the app instead: up = Up
                                    // arrows, down = Down arrows. Capped
                                    // so one flick cannot flood the PTY.
                                    val count = max(1, (abs(delta) * 2).toInt()).coerceAtMost(10)
                                    val keys = if (delta < 0) "\u001B[A" else "\u001B[B"
                                    onControlInput(keys.repeat(count))
                                } else if (delta > 0) {
                                    session.scrollDown(max(1, (delta * 2).toInt()))
                                } else if (delta < 0) {
                                    session.scrollUp(max(1, (-delta * 2).toInt()))
                                }
                            } else if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                val change = event.changes.firstOrNull()
                                val position = change?.position ?: Offset.Zero
                                change?.consume()
                                contextMenuOffset = position
                                showContextMenu = true
                            }
                        }
                    }
                }
                .pointerInput(cols, rows) {
                    detectDragGestures(
                        onDragStart = { accumulatedScrollY = 0f },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            accumulatedScrollY += dragAmount.y
                            val threshold = charHeight * 0.75f
                            if (accumulatedScrollY > threshold) {
                                val lines = (accumulatedScrollY / charHeight).toInt().coerceAtLeast(1)
                                if (session.emulator.isAltBuffer) {
                                    // v0.8.1: drag down in a full-screen
                                    // app scrolls the app up (Up arrows) —
                                    // the alt screen has no scrollback.
                                    onControlInput("\u001B[A".repeat(lines))
                                } else {
                                    session.scrollUp(lines)
                                }
                                accumulatedScrollY %= charHeight
                            } else if (accumulatedScrollY < -threshold) {
                                val lines = (-accumulatedScrollY / charHeight).toInt().coerceAtLeast(1)
                                if (session.emulator.isAltBuffer) {
                                    onControlInput("\u001B[B".repeat(lines))
                                } else {
                                    session.scrollDown(lines)
                                }
                                accumulatedScrollY %= charHeight
                            }
                        }
                    )
                }
                .pointerInput(cols, rows) {
                    detectTapGestures(
                        onTap = {
                            if (selectionStart != null || selectionEnd != null) {
                                selectionStart = null
                                selectionEnd = null
                            }
                            focusRequester.requestFocus()
                            keyboardController?.show()
                        },
                        onLongPress = { offset ->
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            val c = (offset.x / charWidth).toInt().coerceIn(0, cols - 1)
                            val r = (offset.y / charHeight).toInt().coerceIn(0, rows - 1)
                            val bufferR = session.emulator.screenToBufferRow(r)
                            val wordRange = session.getWordAtBuffer(bufferR, c)
                            selectionStart = Pair(bufferR, wordRange.first)
                            selectionEnd = Pair(bufferR, wordRange.second)
                            // v0.18.0: a phone has no right-click, so
                            // long-press is the only way to reach the
                            // Copy / Paste menu — open it here too,
                            // at the press point (same coordinates
                            // the right-click branch uses).
                            contextMenuOffset = offset
                            showContextMenu = true
                        }
                    )
                }
        ) {
            // Invisible BasicTextField to capture all soft/physical keyboard inputs directly into PTY.
            BasicTextField(
                value = textFieldValue,
                onValueChange = { newValue ->
                    val oldText = lastText
                    val newText = newValue.text

                    if (newText.contains("\n") || newText.contains("\r")) {
                        onTextInput("\r")
                        textFieldValue = TextFieldValue("", TextRange.Zero)
                        lastText = ""
                    } else if (newText != oldText) {
                        if (newText.length < oldText.length) {
                            val deleteCount = oldText.length - newText.length
                            repeat(deleteCount) {
                                onTextInput("\u007F")
                            }
                            textFieldValue = newValue
                            lastText = newText
                        } else if (newText.startsWith(oldText)) {
                            val addedText = newText.substring(oldText.length)
                            if (addedText.isNotEmpty()) {
                                onTextInput(addedText)
                            }
                            textFieldValue = newValue
                            lastText = newText
                        } else {
                            var prefixLen = 0
                            while (prefixLen < oldText.length && prefixLen < newText.length && oldText[prefixLen] == newText[prefixLen]) {
                                prefixLen++
                            }
                            val deleteCount = oldText.length - prefixLen
                            repeat(deleteCount) {
                                onTextInput("\u007F")
                            }
                            val addedText = newText.substring(prefixLen)
                            if (addedText.isNotEmpty()) {
                                onTextInput(addedText)
                            }
                            textFieldValue = newValue
                            lastText = newText
                        }
                    }
                },
                modifier = Modifier
                    .size(1.dp)
                    .alpha(0.01f)
                    .focusRequester(focusRequester)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown) {
                            val isCtrlOrMeta = event.isCtrlPressed || event.isMetaPressed
                            when {
                                isCtrlOrMeta && (event.key == Key.V || (event.isShiftPressed && event.key == Key.V)) -> {
                                    val clipText = clipboardManager.getText()?.text
                                    if (!clipText.isNullOrEmpty()) {
                                        paste(clipText)
                                    }
                                    true
                                }

                                isCtrlOrMeta && event.isShiftPressed && event.key == Key.C -> {
                                    val text = if (hasSelection) {
                                        session.getSelectedText(fromBufferR, fromC, toBufferR, toC)
                                    } else {
                                        session.getScreenText()
                                    }
                                    if (text.isNotEmpty()) {
                                        clipboardManager.setText(AnnotatedString(text))
                                    }
                                    true
                                }

                                event.key == Key.PageUp -> {
                                    // v0.8.1: in a full-screen app PageUp
                                    // is an app key, not scrollback.
                                    if (session.emulator.isAltBuffer) {
                                        onControlInput("\u001B[5~")
                                    } else {
                                        session.scrollUp(rows / 2)
                                    }
                                    true
                                }

                                event.key == Key.PageDown -> {
                                    if (session.emulator.isAltBuffer) {
                                        onControlInput("\u001B[6~")
                                    } else {
                                        session.scrollDown(rows / 2)
                                    }
                                    true
                                }

                                event.key == Key.Enter -> {
                                    onTextInput("\r")
                                    textFieldValue = TextFieldValue("", TextRange.Zero)
                                    lastText = ""
                                    true
                                }

                                event.key == Key.Backspace -> {
                                    onTextInput("\u007F")
                                    if (lastText.isNotEmpty()) {
                                        val updatedText = lastText.dropLast(1)
                                        lastText = updatedText
                                        textFieldValue = TextFieldValue(updatedText, TextRange(updatedText.length))
                                    }
                                    true
                                }

                                event.key == Key.Tab -> {
                                    onTextInput("\t")
                                    true
                                }

                                event.key == Key.Escape -> {
                                    onTextInput("\u001B")
                                    true
                                }

                                event.key == Key.DirectionUp -> {
                                    onControlInput("\u001B[A")
                                    true
                                }

                                event.key == Key.DirectionDown -> {
                                    onControlInput("\u001B[B")
                                    true
                                }

                                event.key == Key.DirectionLeft -> {
                                    onControlInput("\u001B[D")
                                    true
                                }

                                event.key == Key.DirectionRight -> {
                                    onControlInput("\u001B[C")
                                    true
                                }

                                else -> false
                            }
                        } else {
                            false
                        }
                    },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    // Password input type (v0.8.1): the visible-password
                    // trick Termux uses — it is the only input type
                    // every soft keyboard honours for "no auto-
                    // capitalisation, no suggestions". Ko typed `ls`
                    // and the shell received `Ls` (capital L) under
                    // the old Uri type, so `ls` failed as "command
                    // not found". The field itself is invisible
                    // (1dp, alpha 0.01), so masking is irrelevant.
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Send
                ),
                keyboardActions = KeyboardActions(
                    onSend = {
                        onTextInput("\r")
                        textFieldValue = TextFieldValue("", TextRange.Zero)
                        lastText = ""
                    },
                    onDone = {
                        onTextInput("\r")
                        textFieldValue = TextFieldValue("", TextRange.Zero)
                        lastText = ""
                    },
                    onGo = {
                        onTextInput("\r")
                        textFieldValue = TextFieldValue("", TextRange.Zero)
                        lastText = ""
                    }
                )
            )

            // Terminal Screen & Text Selection Canvas
            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val sessionKey = session.id
                @Suppress("UNUSED_VARIABLE")
                val renderTick = refreshTrigger

                val emulator = session.emulator
                val theme = emulator.theme
                drawRect(color = theme.defaultBg)

                val curX = emulator.cursorX
                val curY = emulator.cursorY
                val cursorVisible = emulator.cursorVisible
                val isScrolledBack = emulator.scrollOffset > 0

                val renderRows = min(rows, emulator.rows)
                val nativeCanvas = drawContext.canvas.nativeCanvas

                for (r in 0 until renderRows) {
                    val rowY = r * charHeight
                    val rowChars = emulator.getRenderRow(r)
                    val actualCols = rowChars.size

                    for (c in 0 until actualCols) {
                        val cell: TerminalChar = rowChars[c]
                        val cellX = c * charWidth

                        val bRow = emulator.screenToBufferRow(r)

                        // Linear multi-line selection check across absolute buffer rows.
                        val isSelected = hasSelection && when {
                            bRow < fromBufferR || bRow > toBufferR -> false
                            fromBufferR == toBufferR -> c in fromC..toC
                            bRow == fromBufferR -> c >= fromC
                            bRow == toBufferR -> c <= toC
                            else -> true
                        }

                        if (isSelected) {
                            paint.color = theme.selectionColor.toArgb()
                            nativeCanvas.drawRect(cellX, rowY, cellX + charWidth, rowY + charHeight, paint)
                        } else if (cell.bgColor != Color.Transparent) {
                            paint.color = cell.bgColor.toArgb()
                            nativeCanvas.drawRect(cellX, rowY, cellX + charWidth, rowY + charHeight, paint)
                        }

                        if (!isScrolledBack && cursorVisible && r == curY && c == curX) {
                            paint.color = theme.cursorColor.toArgb()
                            nativeCanvas.drawRect(cellX, rowY, cellX + charWidth, rowY + charHeight, paint)
                            paint.color = theme.defaultBg.toArgb()
                        } else if (isSelected) {
                            paint.color = theme.defaultFg.toArgb()
                        } else {
                            paint.color = cell.fgColor.toArgb()
                        }

                        paint.typeface = if (cell.bold) boldTypeface else typeface
                        paint.isFakeBoldText = false
                        paint.isUnderlineText = cell.underline

                        if (cell.ch != ' ') {
                            nativeCanvas.drawText(
                                cell.ch.toString(),
                                cellX,
                                rowY + baselineOffset,
                                paint
                            )
                        }
                    }
                }
            }

            // Draggable Text Selection Handles
            if (hasSelection) {
                var dragStartAnchor by remember { mutableStateOf(Offset.Zero) }
                var dragEndAnchor by remember { mutableStateOf(Offset.Zero) }

                val startScreenR = session.emulator.bufferToScreenRow(fromBufferR)
                val endScreenR = session.emulator.bufferToScreenRow(toBufferR)

                // Start Selection Handle (top-left of selection)
                if (startScreenR in 0 until rows) {
                    val startHandlePos = Offset(fromC * charWidth, (startScreenR + 1) * charHeight)
                    TerminalSelectionHandle(
                        position = startHandlePos,
                        isStart = true,
                        onDragStart = {
                            dragStartAnchor = Offset(fromC * charWidth + charWidth * 0.5f, startScreenR * charHeight + charHeight * 0.5f)
                            activeDragPixelX = dragStartAnchor.x
                            activeDragPixelY = dragStartAnchor.y
                            isDraggingStartHandle = true
                        },
                        onDrag = { dragDelta ->
                            val curPixelX = dragStartAnchor.x + dragDelta.x
                            val curPixelY = dragStartAnchor.y + dragDelta.y
                            activeDragPixelX = curPixelX
                            activeDragPixelY = curPixelY
                            if (curPixelY < charHeight * 1.5f && session.emulator.scrollback.isNotEmpty()) {
                                session.scrollUp(1)
                            } else if (curPixelY > heightPx - charHeight * 1.5f && session.emulator.scrollOffset > 0) {
                                session.scrollDown(1)
                            }
                            val screenR = (curPixelY / charHeight).toInt().coerceIn(0, rows - 1)
                            val newC = (curPixelX / charWidth).toInt().coerceIn(0, cols - 1)
                            val newBufferR = session.emulator.screenToBufferRow(screenR)
                            val currentTarget = if (isStartFirst) selectionStart else selectionEnd
                            if (currentTarget == null || currentTarget.first != newBufferR || currentTarget.second != newC) {
                                try { hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove) } catch (_: Exception) {}
                                if (isStartFirst) {
                                    selectionStart = Pair(newBufferR, newC)
                                } else {
                                    selectionEnd = Pair(newBufferR, newC)
                                }
                            }
                        },
                        onDragEnd = {
                            isDraggingStartHandle = false
                            activeDragPixelY = -1f
                        }
                    )
                }

                // End Selection Handle (bottom-right of selection)
                if (endScreenR in 0 until rows) {
                    val endHandlePos = Offset((toC + 1) * charWidth, (endScreenR + 1) * charHeight)
                    TerminalSelectionHandle(
                        position = endHandlePos,
                        isStart = false,
                        onDragStart = {
                            dragEndAnchor = Offset(toC * charWidth + charWidth * 0.5f, endScreenR * charHeight + charHeight * 0.5f)
                            activeDragPixelX = dragEndAnchor.x
                            activeDragPixelY = dragEndAnchor.y
                            isDraggingEndHandle = true
                        },
                        onDrag = { dragDelta ->
                            val curPixelX = dragEndAnchor.x + dragDelta.x
                            val curPixelY = dragEndAnchor.y + dragDelta.y
                            activeDragPixelX = curPixelX
                            activeDragPixelY = curPixelY
                            if (curPixelY < charHeight * 1.5f && session.emulator.scrollback.isNotEmpty()) {
                                session.scrollUp(1)
                            } else if (curPixelY > heightPx - charHeight * 1.5f && session.emulator.scrollOffset > 0) {
                                session.scrollDown(1)
                            }
                            val screenR = (curPixelY / charHeight).toInt().coerceIn(0, rows - 1)
                            val newC = (curPixelX / charWidth).toInt().coerceIn(0, cols - 1)
                            val newBufferR = session.emulator.screenToBufferRow(screenR)
                            val currentTarget = if (isStartFirst) selectionEnd else selectionStart
                            if (currentTarget == null || currentTarget.first != newBufferR || currentTarget.second != newC) {
                                try { hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove) } catch (_: Exception) {}
                                if (isStartFirst) {
                                    selectionEnd = Pair(newBufferR, newC)
                                } else {
                                    selectionStart = Pair(newBufferR, newC)
                                }
                            }
                        },
                        onDragEnd = {
                            isDraggingEndHandle = false
                            activeDragPixelY = -1f
                        }
                    )
                }
            }

            // Floating Selection Toolbar
            AnimatedVisibility(
                visible = hasSelection,
                enter = fadeIn() + slideInVertically { -it / 2 },
                exit = fadeOut() + slideOutVertically { -it / 2 },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val s = selectionStart
                                val e = selectionEnd
                                if (s != null && e != null) {
                                    val text = session.getSelectedText(s.first, s.second, e.first, e.second)
                                    if (text.isNotEmpty()) {
                                        clipboardManager.setText(AnnotatedString(text))
                                    }
                                }
                                selectionStart = null
                                selectionEnd = null
                                focusRequester.requestFocus()
                            },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = "Copy Selection",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Copy", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }

                        TextButton(
                            onClick = {
                                val total = session.emulator.totalBufferRows
                                selectionStart = Pair(0, 0)
                                selectionEnd = Pair((total - 1).coerceAtLeast(0), cols - 1)
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(
                                Icons.Rounded.SelectAll,
                                contentDescription = "Select All",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Select All", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }

                        IconButton(
                            onClick = {
                                val s = selectionStart
                                val e = selectionEnd
                                if (s != null && e != null) {
                                    val text = session.getSelectedText(s.first, s.second, e.first, e.second)
                                    if (text.isNotEmpty()) {
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            putExtra(Intent.EXTRA_TEXT, text)
                                            type = "text/plain"
                                        }
                                        val shareIntent = Intent.createChooser(sendIntent, "Share Terminal Text")
                                        context.startActivity(shareIntent)
                                    }
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Share,
                                contentDescription = "Share Selection",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                selectionStart = null
                                selectionEnd = null
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "Clear Selection",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // Floating "Scroll to Bottom" Button when scrolled up into history
            if (session.emulator.scrollOffset > 0) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = 16.dp, end = 16.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier
                            .clickable { session.scrollToBottom() }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowDownward,
                            contentDescription = "Scroll to Bottom",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Scroll to Bottom (${session.emulator.scrollOffset})",
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Mouse Right-Click Context Menu
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            contextMenuOffset.x.toInt(),
                            contextMenuOffset.y.toInt()
                        )
                    }
                    .size(1.dp)
            ) {
                DropdownMenu(
                    expanded = showContextMenu,
                    onDismissRequest = { showContextMenu = false }
                ) {
                    val hasTextSelected = hasSelection
                    DropdownMenuItem(
                        text = { Text("Copy") },
                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showContextMenu = false
                            if (hasTextSelected) {
                                val text = session.getSelectedText(fromBufferR, fromC, toBufferR, toC)
                                if (text.isNotEmpty()) {
                                    clipboardManager.setText(AnnotatedString(text))
                                }
                                selectionStart = null
                                selectionEnd = null
                            } else {
                                val text = session.getScreenText()
                                if (text.isNotEmpty()) {
                                    clipboardManager.setText(AnnotatedString(text))
                                }
                            }
                            focusRequester.requestFocus()
                        }
                    )
                    val clipText = clipboardManager.getText()?.text
                    DropdownMenuItem(
                        text = { Text("Paste") },
                        enabled = !clipText.isNullOrEmpty(),
                        leadingIcon = { Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showContextMenu = false
                            if (!clipText.isNullOrEmpty()) {
                                paste(clipText)
                            }
                            focusRequester.requestFocus()
                        }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Select All") },
                        leadingIcon = { Icon(Icons.Rounded.SelectAll, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showContextMenu = false
                            val total = session.emulator.totalBufferRows
                            selectionStart = Pair(0, 0)
                            selectionEnd = Pair((total - 1).coerceAtLeast(0), cols - 1)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Clear Buffer") },
                        leadingIcon = { Icon(Icons.Rounded.ClearAll, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showContextMenu = false
                            session.clearTerminal()
                            onControlInput("\u000c")
                            focusRequester.requestFocus()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Reset Terminal") },
                        leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showContextMenu = false
                            onControlInput("\u001Bc")
                            focusRequester.requestFocus()
                        }
                    )
                }
            }
        }
    }
}

/**
 * Draggable touch handle placed at the beginning or end of selected terminal text.
 */
@Composable
private fun TerminalSelectionHandle(
    position: Offset,
    isStart: Boolean,
    onDragStart: () -> Unit,
    onDrag: (dragDelta: Offset) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val handleTouchSize = 44.dp
    val handleTouchSizePx = with(LocalDensity.current) { handleTouchSize.toPx() }
    val primaryColor = MaterialTheme.colorScheme.primary

    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)

    var dragAccumulated by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .offset(
                x = with(LocalDensity.current) { (position.x - (if (isStart) handleTouchSizePx * 0.75f else handleTouchSizePx * 0.25f)).toDp() },
                y = with(LocalDensity.current) { position.y.toDp() }
            )
            .size(handleTouchSize)
            .pointerInput(isStart) {
                detectDragGestures(
                    onDragStart = {
                        dragAccumulated = Offset.Zero
                        currentOnDragStart()
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragAccumulated += dragAmount
                        currentOnDrag(dragAccumulated)
                    },
                    onDragEnd = {
                        currentOnDragEnd()
                    },
                    onDragCancel = {
                        currentOnDragEnd()
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val radius = w * 0.32f
            val anchorX = if (isStart) w * 0.75f else w * 0.25f
            val anchorY = 0f
            val circleCenterX = w * 0.5f
            val circleCenterY = h * 0.55f

            val path = Path().apply {
                if (isStart) {
                    moveTo(anchorX, anchorY)
                    lineTo(anchorX, circleCenterY)
                    arcTo(
                        rect = Rect(circleCenterX - radius, circleCenterY - radius, circleCenterX + radius, circleCenterY + radius),
                        startAngleDegrees = 0f,
                        sweepAngleDegrees = 270f,
                        forceMoveTo = false
                    )
                    close()
                } else {
                    moveTo(anchorX, anchorY)
                    lineTo(anchorX, circleCenterY)
                    arcTo(
                        rect = Rect(circleCenterX - radius, circleCenterY - radius, circleCenterX + radius, circleCenterY + radius),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = -270f,
                        forceMoveTo = false
                    )
                    close()
                }
            }
            drawPath(path, color = primaryColor)
        }
    }
}
