package com.agentide.feature.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.security.AuditLogger
import com.agentide.core.security.DangerousCommandChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A pasted block held for dangerous-command confirmation (Phase 13). */
data class PendingPaste(val text: String, val danger: String)

/**
 * The Terminal tab as a Termux-style multi-tab terminal (v0.8.6).
 *
 * Before v0.8.6 the tab held ONE shared shell per project and a
 * header (status line + Ctrl+C / Ctrl+Z / Restart / Keyboard
 * buttons) above the canvas. Ko asked for Termux instead: the
 * whole top layout is gone — the canvas fills the screen with
 * only the extra-keys bar below it — and a left drawer (swipe
 * from the left edge) lists the tabs, where new ones are added.
 *
 * Each tab is its own shell process, created with "New session"
 * and closed with the row's ×, so the tab can run several
 * things at once. The tabs themselves live in the app-scoped
 * [TabTerminalSessions] — this ViewModel only owns the UI state
 * (which tab is active, the paste gate, the font size). A `cd`
 * in a tab never affects the Editor's panel, and vice versa —
 * the panel has its own [PanelTerminalSessions].
 *
 * The transcript lives in the emulator's memory only, so an
 * interrupted session's scrollback does not survive a killed app.
 */
@HiltViewModel
class TerminalViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val tabSessions: TabTerminalSessions,
    private val auditLogger: AuditLogger,
) : ViewModel() {

    /** Terminal font size (sp) from settings; the screen converts it to pixels. */
    val terminalFontSize: StateFlow<Int> = settingsRepository.settings
        .map { it.terminalFontSize }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 14)

    private val projectIdFlow = MutableStateFlow<String?>(null)

    /** Tabs for the current project, in creation order. */
    val tabs: StateFlow<List<TerminalTabInfo>> = projectIdFlow
        .flatMapLatest { tabSessions.tabs(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _activeTabId = MutableStateFlow<String?>(null)
    val activeTabId: StateFlow<String?> = _activeTabId.asStateFlow()

    /** The active tab's info, or null when there is no tab. */
    val activeTab: StateFlow<TerminalTabInfo?> = combine(tabs, _activeTabId) { list, id ->
        list.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The active tab's session (kept even after exit, so the frozen transcript stays readable). */
    val activeSession: StateFlow<AgentTerminalSession?> = combine(tabs, _activeTabId) { _, id ->
        id?.let { tabSessions.session(it) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _pendingPaste = MutableStateFlow<PendingPaste?>(null)
    /** A pasted block that matched a dangerous-command rule, awaiting confirmation. */
    val pendingPaste: StateFlow<PendingPaste?> = _pendingPaste.asStateFlow()

    private val _pasteRequested = MutableStateFlow(false)
    /**
     * Ctrl+V from the key bar + soft keyboard (v0.18.0): the
     * ViewModel cannot read the clipboard itself, so it raises
     * this flag and the screen reads the clipboard and feeds the
     * text back through [writeInput] (which keeps the paste
     * gate). Cleared by [clearPasteRequested].
     */
    val pasteRequested: StateFlow<Boolean> = _pasteRequested.asStateFlow()

    /** Clears [pasteRequested] after the screen handled it. */
    fun clearPasteRequested() {
        _pasteRequested.value = false
    }

    private val _tabError = MutableStateFlow<String?>(null)

    /** Extra-keys bar state (v0.8.3): one-shot Ctrl/Alt/Shift toggles, shared by all tabs. */
    private val extraKeys = ExtraKeysState()
    val keyModifiers: StateFlow<KeyModifiers> = extraKeys.modifiers

    /** Extra-keys bar chip order (v0.8.5): draggable, persisted in settings. */
    val keyOrder: StateFlow<List<ExtraKey>> = extraKeys.order

    /**
     * Moves a key-bar chip and persists the new order. The
     * settings collector below re-emits the same order, so the
     * panel's bar updates too.
     */
    fun moveKey(from: Int, to: Int) {
        if (!extraKeys.move(from, to)) return
        viewModelScope.launch {
            settingsRepository.setKeyBarOrder(extraKeys.order.value.map { it.name })
        }
    }

    /** Why the last tab creation failed, or null. */
    val tabError: StateFlow<String?> = _tabError.asStateFlow()

    private var currentProjectId: String? = null
    private var isCreating = false

    init {
        // Syncs the key-bar order from settings (v0.8.5): a drag
        // in either terminal persists the order, and both bars
        // follow it. setOrder is a no-op when nothing changed.
        viewModelScope.launch {
            settingsRepository.settings
                .map { ExtraKeysState.normalizeOrder(it.keyBarOrder) }
                .distinctUntilChanged()
                .collect { extraKeys.setOrder(it) }
        }
        viewModelScope.launch {
            val projectId = settingsRepository.settings.first().currentProjectId
            currentProjectId = projectId
            projectIdFlow.value = projectId
            if (tabSessions.tabs(projectId).value.isEmpty()) {
                createTabInternal()
            } else {
                _activeTabId.value = tabSessions.tabs(projectId).value.firstOrNull()?.id
            }
        }
    }

    /** Opens a new tab (no-op while one is already being created). */
    fun createTab() {
        viewModelScope.launch { createTabInternal() }
    }

    private suspend fun createTabInternal() {
        if (isCreating) return
        isCreating = true
        try {
            when (val result = tabSessions.createTab(currentProjectId)) {
                is Result.Failure -> {
                    _tabError.value = "Could not start a terminal: ${result.error.message}"
                }
                is Result.Success -> {
                    _activeTabId.value = result.value.id
                }
            }
        } finally {
            isCreating = false
        }
    }

    /** Closes a tab; if it was active, the first remaining tab becomes active. */
    fun closeTab(tabId: String) {
        viewModelScope.launch { closeTabInternal(tabId) }
    }

    private suspend fun closeTabInternal(tabId: String) {
        tabSessions.closeTab(tabId)
        if (_activeTabId.value == tabId) {
            _activeTabId.value = tabs.value.firstOrNull { it.id != tabId }?.id
        }
    }

    /** Switches to a tab. */
    fun selectTab(tabId: String) {
        _activeTabId.value = tabId
    }

    /** Kills a tab's shell and opens a fresh tab in its place (used for exited tabs). */
    fun restartTab(tabId: String) {
        viewModelScope.launch {
            closeTabInternal(tabId)
            createTabInternal()
        }
    }

    /** Resizes the active tab's PTY (called by the screen when the Canvas size changes). */
    fun resize(cols: Int, rows: Int) {
        val id = _activeTabId.value ?: return
        tabSessions.resize(id, cols, rows)
    }

    /**
     * Writes typed/pasted text to the active tab's shell — the ONLY
     * path for multi-character input. A chunk that matches a
     * dangerous-command rule is held for confirmation instead of
     * going to the shell (Phase 13 gate). Single characters go
     * straight through; control keys use [sendControl].
     */
    fun writeInput(text: String) {
        val id = _activeTabId.value ?: return
        // A pending one-shot modifier (Ctrl/Alt/Shift from the
        // extra-keys bar) applies to a single typed character.
        if (text.length == 1 && extraKeys.modifiers.value.any) {
            // Ctrl+V is paste, not the 0x16 byte (v0.18.0) —
            // the screen reads the clipboard for us.
            if (extraKeys.isPasteChar(text[0])) {
                _pasteRequested.value = true
                return
            }
            tabSessions.sendInput(id, extraKeys.applyToChar(text[0]))
            return
        }
        if (text.length > 1) {
            val danger = DangerousCommandChecker.checkBlock(text)
            if (danger != null) {
                _pendingPaste.value = PendingPaste(text, danger)
                return
            }
        }
        tabSessions.sendInput(id, text)
    }

    /**
     * Control-key input (arrow keys, reset, …): short escape
     * sequences that must NOT go through the paste gate.
     */
    fun sendControl(text: String) {
        val id = _activeTabId.value ?: return
        tabSessions.sendInput(id, text)
    }

    /**
     * One tap on the extra-keys bar (v0.8.3). Modifier keys
     * (Ctrl/Alt/Shift) only toggle — they light up and apply to
     * the next key or typed character; every other key sends its
     * escape sequence at once, with pending modifiers folded in.
     */
    fun pressExtraKey(key: ExtraKey) {
        if (extraKeys.toggleModifier(key)) return
        val sequence = extraKeys.sequenceFor(key)
        if (sequence.isNotEmpty()) sendControl(sequence)
    }

    /** Ctrl+C: ETX through the PTY line discipline → SIGINT to the foreground process group. */
    fun sendInterrupt() {
        val id = _activeTabId.value ?: return
        tabSessions.sendBytes(id, byteArrayOf(0x03))
    }

    /** Ctrl+Z: SUB → SIGTSTP. */
    fun sendSuspend() {
        val id = _activeTabId.value ?: return
        tabSessions.sendBytes(id, byteArrayOf(0x1A))
    }

    /** User confirmed a flagged paste — send it, and audit the decision. */
    fun confirmPendingPaste() {
        val pending = _pendingPaste.value ?: return
        val id = _activeTabId.value ?: return
        _pendingPaste.value = null
        auditLogger.log("terminal.paste.dangerous.confirmed", detail = pending.danger)
        tabSessions.sendInput(id, pending.text)
    }

    /** User cancelled a flagged paste — drop it, and audit the decision. */
    fun cancelPendingPaste() {
        val pending = _pendingPaste.value ?: return
        _pendingPaste.value = null
        auditLogger.log("terminal.paste.dangerous.cancelled", detail = pending.danger)
    }

    /** Dismisses the tab-creation error line. */
    fun clearTabError() {
        _tabError.value = null
    }
}
