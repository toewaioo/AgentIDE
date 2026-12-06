package com.agentide.feature.terminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import kotlinx.coroutines.launch

/**
 * The Terminal tab, Termux-style (v0.8.6).
 *
 * Before v0.8.6 there was a header above the canvas — a status
 * line plus Ctrl+C / Ctrl+Z / Restart / Keyboard buttons. Ko
 * asked for all of it gone ("terminal အပေါ် layout အကုန်ဖျက်လိုက်ပါ"): now the canvas fills
 * the whole screen, with only the extra-keys bar below it
 * (directly above the soft keyboard — the root Column carries
 * `imePadding`, and the bottom NavigationBar hides while the
 * keyboard is open, v0.8.5).
 *
 * Sessions live in a left drawer, like Termux: swipe from the
 * left edge (or the drawer opens on a left-edge drag) to see
 * the tabs, tap one to switch, × to close it, "New session"
 * to add one. An exited tab stays readable (frozen transcript)
 * with a Restart action in its drawer row. The tabs
 * themselves live in the app-scoped [TabTerminalSessions] —
 * they keep running while the user switches tabs or leaves
 * the screen.
 *
 * Tapping the terminal focuses the hidden input field and
 * shows the keyboard (the v0.4.1 fix); Ctrl+C / Ctrl+Z are
 * on the key bar (Ctrl then `c` / `z`).
 */
@Composable
fun TerminalContent(
    viewModel: TerminalViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
) {
    val tabs by viewModel.tabs.collectAsState()
    val activeTabId by viewModel.activeTabId.collectAsState()
    val activeTab by viewModel.activeTab.collectAsState()
    val activeSession by viewModel.activeSession.collectAsState()
    val fontSizeSp by viewModel.terminalFontSize.collectAsState()
    val pendingPaste by viewModel.pendingPaste.collectAsState()
    val pasteRequested by viewModel.pasteRequested.collectAsState()
    val tabError by viewModel.tabError.collectAsState()
    val keyModifiers by viewModel.keyModifiers.collectAsState()
    val keyOrder by viewModel.keyOrder.collectAsState()
    val focusRequester = remember { FocusRequester() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    // Ctrl+V from the key bar + soft keyboard (v0.18.0): the VM
    // raises pasteRequested and this screen does the clipboard
    // read, feeding the text back through the normal gated
    // writeInput. (The hardware-keyboard Ctrl+V path lives in
    // the Canvas itself.)
    LaunchedEffect(pasteRequested) {
        if (pasteRequested) {
            val clipText = clipboardManager.getText()?.text
            if (!clipText.isNullOrEmpty()) viewModel.writeInput(clipText)
            viewModel.clearPasteRequested()
        }
    }

    // Swipe re-enabled (v0.23.4, Ko): v0.23.3 turned the
    // gestures off on both drawers, but the terminal's left
    // drawer is opened by swiping and Ko wants that back.
    // The terminal view does not fight the swipe the way the
    // editor's scrolling did, so the default stays on here.
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Text(
                    "Sessions",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
                tabError?.let { message ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { viewModel.clearTabError() }) {
                            Text("Dismiss")
                        }
                    }
                }
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(tabs, key = { it.id }) { tab ->
                        SessionDrawerRow(
                            tab = tab,
                            selected = tab.id == activeTabId,
                            onSelect = {
                                viewModel.selectTab(tab.id)
                                scope.launch { drawerState.close() }
                            },
                            onClose = { viewModel.closeTab(tab.id) },
                            onRestart = { viewModel.restartTab(tab.id) },
                        )
                    }
                }
                HorizontalDivider()
                Button(
                    onClick = {
                        viewModel.createTab()
                        scope.launch { drawerState.close() }
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text("New session")
                }
            }
        },
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxSize().imePadding()) {
            // Phase 13: a pasted block that matched a
            // dangerous-command rule is held here until the user
            // confirms it. Nothing is sent to the shell while
            // this dialog is open.
            pendingPaste?.let { pending ->
                AlertDialog(
                    onDismissRequest = { viewModel.cancelPendingPaste() },
                    title = { Text("Dangerous command pasted") },
                    text = {
                        Text(
                            "This paste looks dangerous: ${pending.danger}.\n\n" +
                                pending.text.take(300) +
                                "\n\nSend it to the shell anyway?",
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { viewModel.confirmPendingPaste() }) {
                            Text("Send anyway")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { viewModel.cancelPendingPaste() }) {
                            Text("Cancel")
                        }
                    },
                )
            }

            val active = activeSession
            if (active != null) {
                val refreshTrigger by active.refreshTrigger.collectAsState()
                TerminalCanvas(
                    session = active,
                    refreshTrigger = refreshTrigger,
                    focusRequester = focusRequester,
                    onTextInput = viewModel::writeInput,
                    onControlInput = viewModel::sendControl,
                    onResize = viewModel::resize,
                    fontSizeSp = fontSizeSp,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            } else {
                // No session: either no tab exists yet, or the
                // active tab exited (its frozen transcript is
                // gone with it — the drawer row offers Restart).
                val tab = activeTab
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (tab != null) {
                                "${tab.label} exited."
                            } else {
                                "No terminal open."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (tab != null) {
                            Button(onClick = { viewModel.restartTab(tab.id) }) {
                                Text("Restart")
                            }
                        } else {
                            Button(onClick = { viewModel.createTab() }) {
                                Text("New session")
                            }
                        }
                    }
                }
            }

            // Extra-keys bar (v0.8.3, below the canvas since
            // v0.8.4): Ctrl/Alt/Shift toggles plus the keys a
            // soft keyboard does not have — Esc, Tab, Home/End,
            // PgUp/PgDn, arrows. It sits at the bottom, directly
            // above the soft keyboard when it is open.
            TerminalKeyBar(
                modifiers = keyModifiers,
                order = keyOrder,
                onKey = viewModel::pressExtraKey,
                onMove = viewModel::moveKey,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SessionDrawerRow(
    tab: TerminalTabInfo,
    selected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onRestart: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                tab.label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (!tab.isRunning) {
                Text(
                    "exited",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (!tab.isRunning) {
            TextButton(onClick = onRestart) { Text("Restart") }
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, contentDescription = "Close ${tab.label}")
        }
    }
}
