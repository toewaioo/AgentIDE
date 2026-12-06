package com.agentide.feature.terminal

import androidx.compose.runtime.Composable
import androidx.hilt.navigation.compose.hiltViewModel

/**
 * Terminal tab (v0.5.0): our own PTY + ported VT emulator rendered
 * on a Compose Canvas — no Termux, no WebView, no xterm.js.
 *
 * The UI lives in [TerminalContent]; this screen is only the tab
 * entry point. Since v0.8.6 the tab is Termux-style multi-tab:
 * the sessions live in the app-scoped [TabTerminalSessions]
 * (listed in a left drawer), so they keep running while you
 * switch tabs, and this tab re-attaches to them on return.
 */
@Composable
fun TerminalScreen(viewModel: TerminalViewModel = hiltViewModel()) {
    TerminalContent(viewModel = viewModel)
}
