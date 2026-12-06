package com.agentide.feature.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.EditorTabDao
import com.agentide.core.database.EditorTabEntity
import com.agentide.core.database.ProjectDao
import com.agentide.core.database.ProjectEntity
import com.agentide.core.filesystem.FileChangeEvent
import com.agentide.core.filesystem.FileStat
import com.agentide.core.filesystem.WorkspaceService
import com.agentide.editor.bridge.EditorDiagnostic
import com.agentide.editor.lsp.LspManager
import com.agentide.editor.lsp.LspProcessFactory
import com.agentide.editor.lsp.LspServerRegistry
import com.agentide.editor.lsp.LspTextEdit
import com.agentide.feature.editor.sora.SoraCommand
import com.agentide.feature.editor.sora.SoraLanguage
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Editor ViewModel — Sora editor (v0.23.0).
 *
 * The editor is a Sora [CodeEditor] (vendored SoraX) hosted in
 * an `AndroidView`. The editor owns the document text and the
 * rendering (highlighting, completion window, diagnostics
 * display); this ViewModel owns the file, the tabs, the language
 * server and the find state.
 *
 * - Editor → ViewModel: [onSoraTextChanged] /
 *   [onSoraSelectionChanged] report every keystroke and cursor
 *   move (via [SoraEditorController]), so the tab is marked
 *   dirty, the cursor is persisted, autosave runs and the text
 *   reaches the language server.
 * - ViewModel → editor: [editorCommands] carries one-shot
 *   [SoraCommand]s (load, format, rename, find, go-to-definition)
 *   that the controller applies to the editor. The plain text
 *   lives in [text]; the cursor in [cursor].
 *
 * The v0.22.0 virtualized chunk editor is gone: Sora only draws
 * visible lines, so a keystroke no longer lays out the whole
 * document. Typing transforms (Tab expansion, auto-indent) are
 * Sora's own now (language tab size + indent advance), and the
 * completion strip is gone — Sora's completion window shows
 * [lspCompletion] results directly (see
 * [com.agentide.feature.editor.sora.AgentIdeLanguage]).
 *
 * Tabs are persisted in [EditorTabDao]: opening, activating,
 * closing, dirty state and cursor position all survive leaving
 * the Editor destination.
 *
 * Large-file guard: files over [MAX_FILE_SIZE_BYTES] are refused
 * with an honest error (no truncation, no crash).
 *
 * Switching tabs saves the previous file first when it has
 * unsaved edits, so in-memory text is never silently lost. If
 * autosave is on (the default), edits are also saved
 * [AppSettings.autoSaveDelayMs] after the last keystroke.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class EditorViewModel @Inject constructor(
    private val projectDao: ProjectDao,
    private val editorTabDao: EditorTabDao,
    private val settingsRepository: SettingsRepository,
    private val workspaceService: WorkspaceService,
    private val editorNavigation: EditorNavigation,
    private val codeFormatter: CodeFormatter,
    private val lspProcessFactory: LspProcessFactory,
) : ViewModel() {

    companion object {
        /**
         * Files larger than 10 MiB are refused (v0.8.8 — was 1 MiB;
         * Ko asked for more).
         */
        const val MAX_FILE_SIZE_BYTES: Long = 10_485_760L

        /** Tab is expanded to this many spaces (never a raw tab character). */
        const val TAB_WIDTH_SPACES: Int = 4

        /** Editor zoom limits (sp) — matches the Settings slider (6..20). */
        const val MIN_FONT_SIZE_SP: Int = 6
        const val MAX_FONT_SIZE_SP: Int = 20

        /** One zoom step (sp) — toolbar buttons and pinch alike. */
        const val ZOOM_STEP_SP: Int = 2

        /** Most completion labels returned to the Sora window. */
        const val COMPLETION_MAX_ITEMS: Int = 20
    }

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings(),
    )

    /** All projects, so the current one can be resolved from settings. */
    private val projects: StateFlow<List<ProjectEntity>> = projectDao.observeAll().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    /** The project selected in settings, or null when none is selected. */
    val currentProject: StateFlow<ProjectEntity?> =
        combine(settings, projects) { appSettings, all ->
            all.firstOrNull { it.id == appSettings.currentProjectId }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    /** Open tabs for the current project, in tab order. */
    val tabs: StateFlow<List<EditorTabEntity>> = currentProject
        .flatMapLatest { project ->
            if (project == null) flowOf(emptyList())
            else editorTabDao.observeForProject(project.id)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    val activeTab: StateFlow<EditorTabEntity?> =
        tabs.map { all -> all.firstOrNull { it.isActive } ?: all.firstOrNull() }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = null,
            )

    /** Last editor error, shown by the screen until dismissed. */
    val error: StateFlow<String?> get() = _error
    private val _error = MutableStateFlow<String?>(null)

    /** Last format result, shown by the screen until the next edit. */
    val formatMessage: StateFlow<String?> get() = _formatMessage
    private val _formatMessage = MutableStateFlow<String?>(null)

    /**
     * Diagnostics for the loaded file, from the language server
     * (v0.14.0). Empty when no server runs for the file — never
     * invented. The screen pushes these to the Sora editor, which
     * draws the squiggles.
     */
    val diagnostics: StateFlow<List<EditorDiagnostic>> get() = _diagnostics.asStateFlow()
    private val _diagnostics = MutableStateFlow<List<EditorDiagnostic>>(emptyList())

    /** Human-readable language-server state for the Problems sheet. */
    val lspStatus: StateFlow<String> get() = _lspStatus.asStateFlow()
    private val _lspStatus = MutableStateFlow("Off")

    /** Hover text for the symbol at the cursor (v0.21.0). Null = dialog closed. */
    val hoverText: StateFlow<String?> get() = _hoverText.asStateFlow()
    private val _hoverText = MutableStateFlow<String?>(null)

    /** Word the rename dialog is editing (v0.21.0). Null = dialog closed. */
    val renameWord: StateFlow<String?> get() = _renameWord.asStateFlow()
    private val _renameWord = MutableStateFlow<String?>(null)

    /** One-line success notice (rename applied, …), shown muted like the format message. */
    val notice: StateFlow<String?> get() = _notice.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)

    /**
     * A change to the open file made outside the editor (v0.6.0) —
     * terminal, git, the agent. Null when the disk content matches
     * what the editor shows. The screen renders this as a banner
     * with Reload / Keep mine (modified) or Save to recreate /
     * Dismiss (deleted).
     */
    val externalChange: StateFlow<ExternalFileChange?> get() = _externalChange.asStateFlow()
    private val _externalChange = MutableStateFlow<ExternalFileChange?>(null)

    /**
     * Path for which the user chose "Keep mine" / "Dismiss" — the
     * banner stays hidden for it until the next save, so an
     * unresolved disk difference does not nag on every event.
     */
    private var suppressExternalBannerFor: String? = null

    /** True while a format (or its lazy formatter install) is running. */
    val isFormatting: StateFlow<Boolean> get() = _isFormatting
    private val _isFormatting = MutableStateFlow(false)

    /** Plain text of the file currently in the editor. */
    val text: StateFlow<String> get() = _text.asStateFlow()
    private val _text = MutableStateFlow("")

    /** Cursor position in the editor (1-based line/column, 0-based offset). */
    val cursor: StateFlow<CursorPosition> get() = _cursor.asStateFlow()
    private val _cursor = MutableStateFlow(CursorPosition(1, 1, 0))

    /**
     * One-shot commands for the Sora editor (v0.23.0): load,
     * format, rename, find, go-to-definition. The controller
     * collects these and applies them. No replay — a command
     * emitted before the editor attaches is lost, and the editor
     * reads the current [text] / [cursor] when it attaches.
     */
    val editorCommands: SharedFlow<SoraCommand> get() = _editorCommands.asSharedFlow()
    private val _editorCommands = MutableSharedFlow<SoraCommand>(extraBufferCapacity = 64)

    /** Language id of the loaded file (for the formatter + status bar), or null when nothing is loaded. */
    val editorLanguage: StateFlow<String?> get() = _editorLanguage.asStateFlow()
    private val _editorLanguage = MutableStateFlow<String?>(null)

    /**
     * Raw bytes of the loaded image file (v0.8.8), or null when
     * the active tab is text / nothing is loaded. The screen
     * decodes these with BitmapFactory — the ViewModel stays
     * JVM-testable by never touching android.graphics itself.
     */
    val imageBytes: StateFlow<ByteArray?> get() = _imageBytes.asStateFlow()
    private val _imageBytes = MutableStateFlow<ByteArray?>(null)

    /** True while a file is being read from disk. */
    val editorLoading: StateFlow<Boolean> get() = _editorLoading.asStateFlow()
    private val _editorLoading = MutableStateFlow(false)

    /** Relative path of the loaded file, or null. */
    private var loadedPath: String? = null

    /** Disk content of the loaded file the last time it was saved or loaded. */
    private var lastSavedText: String = ""

    /**
     * Size + mtime of the loaded file the last time it was saved,
     * loaded, or adopted from disk (v0.8.3). The live-update poll
     * compares against this: an external edit changes the stat,
     * an own save refreshes it, so own saves never trigger a
     * reload. Null when nothing is loaded or the stat failed.
     */
    private var lastKnownStat: FileStat? = null

    private var loadJob: Job? = null
    private var autoSaveJob: Job? = null
    private var lastCursorWriteMs = 0L

    // --- Language server (v0.14.0) ------------------------------------------
    // One LspManager per project root (the manager is bound to the
    // root it was built with); switching projects closes the old
    // servers. The manager is created lazily, only when a file with
    // a registered language opens.
    private var lspManager: LspManager? = null
    private var lspProjectRoot: String? = null
    private val lspOpenPaths = mutableSetOf<String>()
    private var lspDiagnosticsJob: Job? = null
    private var lspChangeJob: Job? = null
    /** Jump to apply once a file finishes loading (cross-file go-to-definition). */
    private var pendingJump: Triple<String, Int, Int>? = null // path, 0-based line, 0-based char

    /** How long typing must pause before the new text is sent to the server. */
    private val lspChangeDebounceMs = 800L

    init {
        // Open-file requests from the Workspace (buffered while the
        // Editor destination does not exist yet).
        viewModelScope.launch {
            editorNavigation.openFileRequests.collect { path -> openFile(path) }
        }
        // Load a file's content whenever the active tab changes. The
        // first active tab loads here too, so no separate restore step
        // is needed.
        viewModelScope.launch {
            activeTab.collect { tab ->
                if (tab == null) {
                    loadJob?.cancel()
                    loadedPath?.let { lspCloseDocument(it) }
                    loadedPath = null
                    lastSavedText = ""
                    lastKnownStat = null
                    _editorLanguage.value = null
                    _imageBytes.value = null
                    _text.value = ""
                    _cursor.value = CursorPosition(1, 1, 0)
                    return@collect
                }
                if (tab.filePath == loadedPath) return@collect
                loadJob?.cancel()
                loadJob = launch { loadFile(tab) }
            }
        }
        // Realtime updates (v0.6.0): the service's debounced
        // FileObserver stream fires for changes made outside the
        // editor — terminal, git, the agent — so an agent edit to
        // the open file appears (or asks) instead of sitting stale
        // until the next tab switch.
        viewModelScope.launch {
            currentProject.flatMapLatest { project ->
                if (project == null) emptyFlow()
                else workspaceService.observeChanges(File(project.rootPath))
            }.collect { event -> onExternalFileEvent(event) }
        }
    }

    fun setError(message: String?) {
        _error.value = message
    }

    fun clearError() {
        _error.value = null
    }

    fun clearFormatMessage() {
        _formatMessage.value = null
    }

    private fun emitCommand(command: SoraCommand) {
        if (!_editorCommands.tryEmit(command)) {
            viewModelScope.launch { _editorCommands.emit(command) }
        }
    }

    // -- External changes (realtime, v0.6.0) -------------------------------

    /**
     * One debounced filesystem event for the current project.
     * Only the loaded file matters here; anything else belongs to
     * the workspace list. Our own saves/autosaves also produce
     * events — they are recognised by content (disk == editor
     * text) and ignored, never reloaded.
     */
    private suspend fun onExternalFileEvent(event: FileChangeEvent) {
        val path = loadedPath ?: return
        if (event.relativePath != path) return
        if (isViewableImage(path)) {
            // Image tabs have no edits to lose: a change reloads
            // the bytes silently, a deletion clears the viewer.
            when (event.kind) {
                FileChangeEvent.Kind.DELETED, FileChangeEvent.Kind.RENAMED -> {
                    _imageBytes.value = null
                    _error.value = "$path was deleted on disk."
                }
                FileChangeEvent.Kind.CREATED, FileChangeEvent.Kind.MODIFIED -> reloadImage(path)
            }
            return
        }
        when (event.kind) {
            FileChangeEvent.Kind.DELETED -> onExternalFileDeleted(path)
            FileChangeEvent.Kind.CREATED, FileChangeEvent.Kind.MODIFIED ->
                onExternalFileModified(path)
            FileChangeEvent.Kind.RENAMED -> onExternalFileDeleted(path)
        }
    }

    /** Re-reads an image file's bytes after an external change (silent — nothing to lose). */
    private suspend fun reloadImage(path: String) {
        val project = currentProject.value ?: return
        when (val result = workspaceService.readBytes(File(project.rootPath), path)) {
            is Result.Success -> {
                _imageBytes.value = result.value
                lastKnownStat = refreshStat(path)
            }
            is Result.Failure -> {
                if (result.error is AppError.NotFound) {
                    _imageBytes.value = null
                    _error.value = "$path was deleted on disk."
                }
            }
        }
    }

    private suspend fun onExternalFileModified(path: String) {
        if (suppressExternalBannerFor == path) return
        val project = currentProject.value ?: return
        when (val result = workspaceService.readText(File(project.rootPath), path)) {
            is Result.Failure -> {
                // The file vanished between the event and the read.
                onExternalFileDeleted(path)
            }
            is Result.Success -> {
                val diskText = result.value
                val current = _text.value
                if (diskText == current) return // Our own save — nothing to do.
                if (current == lastSavedText && diskText.length <= MAX_FILE_SIZE_BYTES) {
                    // Clean editor: adopt the disk content silently,
                    // keeping the cursor on its line.
                    adoptDiskContent(path, diskText)
                } else {
                    // Unsaved edits (or a file too large to adopt):
                    // never clobber — ask with a banner.
                    _externalChange.value = ExternalFileChange(path, ExternalFileChange.Kind.MODIFIED)
                }
            }
        }
    }

    /**
     * Live-update poll (v0.8.3): re-stat the open file. Called
     * every 2 s from the Editor screen as a fallback for the
     * FileObserver stream, which did not surface agent edits on
     * Ko's phone (the agent writes through the proot guest).
     * A changed stat runs the same path as an observer MODIFIED
     * event — a clean editor adopts silently, a dirty editor
     * gets the banner; a vanished file runs the DELETED path.
     * Own saves refresh [lastKnownStat], so they never trigger
     * a reload here.
     */
    suspend fun pollNow() {
        val path = loadedPath ?: return
        val project = currentProject.value ?: return
        when (val result = workspaceService.stat(File(project.rootPath), path)) {
            is Result.Failure -> {
                // The file vanished between polls — treat it as a
                // deletion. Any other failure (e.g. it became a
                // directory) is not a deletion; leave the editor
                // alone rather than discarding its text.
                if (result.error is AppError.NotFound) {
                    if (isViewableImage(path)) {
                        _imageBytes.value = null
                        _error.value = "$path was deleted on disk."
                    } else {
                        onExternalFileDeleted(path)
                    }
                }
            }
            is Result.Success -> {
                if (result.value != lastKnownStat) {
                    if (isViewableImage(path)) reloadImage(path) else onExternalFileModified(path)
                }
            }
        }
    }

    private fun onExternalFileDeleted(path: String) {
        if (suppressExternalBannerFor == path) return
        _externalChange.value = ExternalFileChange(path, ExternalFileChange.Kind.DELETED)
    }

    /** Banner action: reload the open file from disk, discarding in-memory edits. */
    fun reloadExternalChange() {
        val change = _externalChange.value ?: return
        if (change.kind != ExternalFileChange.Kind.MODIFIED) return
        viewModelScope.launch {
            val project = currentProject.value ?: return@launch
            when (val result = workspaceService.readText(File(project.rootPath), change.path)) {
                is Result.Failure -> {
                    _error.value = "Could not reload ${change.path}: ${result.error.message}"
                }
                is Result.Success -> {
                    val diskText = result.value
                    if (diskText.length > MAX_FILE_SIZE_BYTES) {
                        _error.value = "File is too large to open (over 10 MB)."
                        return@launch
                    }
                    adoptDiskContent(change.path, diskText)
                }
            }
            _externalChange.value = null
            suppressExternalBannerFor = null
        }
    }

    /** Banner action: keep the in-memory text; stop nagging about this file until the next save. */
    fun keepMyEdits() {
        val change = _externalChange.value ?: return
        suppressExternalBannerFor = change.path
        _externalChange.value = null
    }

    /** Banner action: save the in-memory text back, recreating a file deleted on disk. */
    fun recreateDeletedFile() {
        val change = _externalChange.value ?: return
        if (change.kind != ExternalFileChange.Kind.DELETED) return
        viewModelScope.launch {
            if (saveNow(change.path, _text.value)) {
                _externalChange.value = null
                suppressExternalBannerFor = null
            }
        }
    }

    /** Banner action: dismiss the deleted-file banner; the file stays deleted until the next save. */
    fun dismissExternalChange() {
        val change = _externalChange.value ?: return
        suppressExternalBannerFor = change.path
        _externalChange.value = null
    }

    /** Re-reads the loaded file's size + mtime; null when the stat fails. */
    private suspend fun refreshStat(path: String): FileStat? {
        val project = currentProject.value ?: return null
        return when (val result = workspaceService.stat(File(project.rootPath), path)) {
            is Result.Success -> result.value
            is Result.Failure -> null
        }
    }

    /**
     * Replaces the editor text with [diskText] (already read and
     * size-checked), keeping the cursor on its line, and marks the
     * tab clean. The server is sent the new text, since its
     * document is now stale.
     */
    private suspend fun adoptDiskContent(path: String, diskText: String) {
        val (line, column) = lineColFor(_cursor.value.offset, _text.value)
        lastSavedText = diskText
        lastKnownStat = refreshStat(path)
        _editorLanguage.value = SoraLanguage.languageIdForFileName(path.substringAfterLast('/'))
        _text.value = diskText
        val offset = offsetFor(line, column, diskText)
        _cursor.value = CursorPosition(line, column, offset)
        markDirty(path, false)
        emitCommand(SoraCommand.SetText(diskText, line, column))
        lspFlushChange(path, diskText, async = true)
    }

    /** Zoom in one step (toolbar A+ / pinch out). */
    fun zoomIn() = adjustFontSize(ZOOM_STEP_SP)

    /** Zoom out one step (toolbar A- / pinch in). */
    fun zoomOut() = adjustFontSize(-ZOOM_STEP_SP)

    /**
     * Sets the editor font size in sp (v0.23.0: Sora's built-in
     * pinch zoom reports its size through the controller, so the
     * Settings slider stays in sync). Clamped to the zoom limits.
     */
    fun setEditorFontSizeSp(sizeSp: Float) {
        val next = sizeSp.toInt().coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
        if (next == settings.value.editorFontSize) return
        viewModelScope.launch { settingsRepository.setEditorFontSize(next) }
    }

    private fun adjustFontSize(delta: Int) {
        val next = (settings.value.editorFontSize + delta)
            .coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
        if (next == settings.value.editorFontSize) return
        viewModelScope.launch { settingsRepository.setEditorFontSize(next) }
    }

    /**
     * Formats the open file with its language's formatter
     * (prettier for JS/TS/JSON/HTML/CSS/Markdown/YAML/PHP, black
     * for Python). The formatter is installed into the runtime on
     * first use. Only the in-memory text is replaced — saving
     * still goes through the normal path (autosave included), and
     * the cursor stays on its line. Languages without a formatter
     * fail honestly instead of mangling the file.
     */
    fun formatCurrentFile() {
        val path = loadedPath ?: return
        if (isViewableImage(path)) return // Images have no formatter.
        val language = _editorLanguage.value ?: "plaintext"
        if (formatterKindFor(language) == null) {
            _error.value = "No formatter for ${path.substringAfterLast('.', "")} files yet."
            return
        }
        if (_isFormatting.value) return
        viewModelScope.launch {
            _isFormatting.value = true
            _formatMessage.value = "Formatting…"
            when (
                val result = codeFormatter.format(
                    language = language,
                    fileName = path.substringAfterLast('/'),
                    content = _text.value,
                )
            ) {
                is Result.Success -> {
                    val formatted = result.value
                    val current = _text.value
                    if (formatted == current) {
                        _formatMessage.value = "Already formatted."
                    } else {
                        val (line, column) = lineColFor(
                            _cursor.value.offset.coerceIn(0, formatted.length),
                            formatted,
                        )
                        setTextFromVm(formatted, line, column)
                        val tool = if (formatterKindFor(language) == FormatterKind.BLACK) "black"
                        else "prettier"
                        _formatMessage.value = "Formatted with $tool."
                    }
                }
                is Result.Failure -> {
                    _error.value = result.error.message
                    _formatMessage.value = null
                }
            }
            _isFormatting.value = false
        }
    }

    /**
     * Opens [path] (relative to the current project root): creates or
     * reuses the tab and activates it; the content loads when the
     * active tab changes. Files over 10 MiB are refused with an
     * honest error. Image files open in the viewer; SVG is the one
     * image kind Android cannot decode, so it is refused honestly
     * instead of showing binary garbage as text.
     */
    fun openFile(path: String) {
        val project = currentProject.value ?: run {
            _error.value = "No project selected — create or open one in Workspace."
            return
        }
        if (fileIconKindFor(path.substringAfterLast('/'), isDirectory = false, expanded = false) == FileIconKind.IMAGE &&
            !isViewableImage(path)
        ) {
            _error.value = "Image preview isn't supported for .svg files yet."
            return
        }
        viewModelScope.launch {
            // Large-file guard, via the entry's size from listDirectory.
            val parentDir = path.substringBeforeLast('/', "")
            when (val listed = workspaceService.listDirectory(File(project.rootPath), parentDir)) {
                is Result.Success -> {
                    val entry = listed.value.firstOrNull { it.relativePath == path }
                    if (entry != null && !entry.isDirectory && entry.sizeBytes > MAX_FILE_SIZE_BYTES) {
                        _error.value = "File is too large to open (over 10 MB)."
                        return@launch
                    }
                    if (entry == null) {
                        _error.value = "File not found: $path"
                        return@launch
                    }
                    if (entry.isDirectory) {
                        _error.value = "Cannot open a directory as a file: $path"
                        return@launch
                    }
                }
                is Result.Failure -> {
                    // Cannot verify the size; proceed and let the read
                    // surface the real error instead of guessing.
                }
            }
            activateTabInDb(project.id, path)
        }
    }

    /** Activates the tab for [path] (creating it if needed). */
    fun activateTab(tab: EditorTabEntity) {
        val project = currentProject.value ?: return
        viewModelScope.launch {
            activateTabInDb(project.id, tab.filePath)
        }
    }

    fun closeTab(tab: EditorTabEntity) {
        viewModelScope.launch {
            // Save the file being closed first, so closing a dirty tab
            // never drops edits.
            if (tab.filePath == loadedPath && _text.value != lastSavedText) {
                saveNow(tab.filePath, _text.value)
            }
            lspCloseDocument(tab.filePath)
            val wasActive = tab.isActive
            editorTabDao.deleteById(tab.id)
            if (wasActive) {
                val remaining = tabs.value.filter { it.id != tab.id }
                    .sortedBy { it.position }
                val next = remaining.lastOrNull()
                if (next != null) {
                    activateTabInDb(next.projectId, next.filePath)
                }
            }
        }
    }

    // -- Sora editor bridge (v0.23.0) --------------------------------------

    /**
     * Called by the controller for every content change in the
     * Sora editor (a keystroke, a paste, an IME commit). Marks
     * the tab dirty, persists the cursor (throttled) and
     * schedules autosave + the language-server change.
     */
    fun onSoraTextChanged(text: String, line: Int, column: Int, offset: Int) {
        onTextEdited(text, line, column, offset)
    }

    /** Called by the controller when the cursor moves without a text change (tap, selection handle). */
    fun onSoraSelectionChanged(line: Int, column: Int, offset: Int) {
        val path = loadedPath ?: return
        _cursor.value = CursorPosition(line, column, offset)
        onCursorChanged(path, line, column)
    }

    /**
     * The shared edit pipeline: a new text (from the editor or
     * from the ViewModel) updates the state, the dirty mark, the
     * autosave timer and the language-server change. Called by
     * [onSoraTextChanged] and by [setTextFromVm] /
     * [replaceRangeFromVm] — never by a load or an adopt, which
     * set the state directly (the text is already on disk).
     */
    private fun onTextEdited(text: String, line: Int, column: Int, offset: Int) {
        val path = loadedPath ?: return
        val oldText = _text.value
        _text.value = text
        _cursor.value = CursorPosition(line, column, offset)
        onCursorChanged(path, line, column)
        if (text != oldText) {
            _formatMessage.value = null
            _notice.value = null
            markDirty(path, text != lastSavedText)
            autoSaveJob?.cancel()
            if (settings.value.autoSave && text != lastSavedText) {
                autoSaveJob = viewModelScope.launch {
                    delay(settings.value.autoSaveDelayMs)
                    saveNow(path, _text.value)
                }
            }
            lspScheduleChange(path)
        }
    }

    /** A ViewModel-initiated whole-text change (format, rename, replace-all): runs the edit pipeline and tells the editor. */
    private fun setTextFromVm(text: String, line: Int, column: Int) {
        val offset = offsetFor(line, column, text)
        onTextEdited(text, line, column, offset)
        emitCommand(SoraCommand.SetText(text, line, column))
    }

    /** A ViewModel-initiated surgical edit (Tab/outdent, replace-current): runs the edit pipeline and tells the editor. */
    private fun replaceRangeFromVm(startOffset: Int, endOffset: Int, newText: String, cursorOffset: Int) {
        val text = _text.value
        val start = startOffset.coerceIn(0, text.length)
        val end = endOffset.coerceIn(start, text.length)
        val newFullText = text.replaceRange(start, end, newText)
        val safeCursor = cursorOffset.coerceIn(0, newFullText.length)
        val (line, column) = lineColFor(safeCursor, newFullText)
        onTextEdited(newFullText, line, column, safeCursor)
        emitCommand(SoraCommand.ReplaceRange(start, end, newText, safeCursor))
    }

    /** Saves the loaded file now (Save button). */
    fun saveFile() {
        val path = loadedPath ?: return
        viewModelScope.launch { saveNow(path, _text.value) }
    }

    /** Inserts [TAB_WIDTH_SPACES] spaces at the cursor (hardware Tab key). */
    fun insertTab() {
        val offset = _cursor.value.offset
        replaceRangeFromVm(
            offset,
            offset,
            " ".repeat(TAB_WIDTH_SPACES),
            offset + TAB_WIDTH_SPACES,
        )
    }

    /** Removes up to [TAB_WIDTH_SPACES] spaces before the cursor (Shift+Tab). */
    fun outdent() {
        val text = _text.value
        val offset = _cursor.value.offset
        val lineStart = text.lastIndexOf('\n', (offset - 1).coerceAtLeast(0))
            .let { if (it < 0) 0 else it + 1 }
        val before = text.substring(lineStart, offset)
        val remove = before.reversed().takeWhile { it == ' ' }.length.coerceAtMost(TAB_WIDTH_SPACES)
        if (remove == 0) return
        replaceRangeFromVm(offset - remove, offset, "", offset - remove)
    }

    /** Selects the next match of [query] after the cursor, wrapping to the top. */
    fun findNext(query: String) {
        val text = _text.value
        if (query.isEmpty() || text.isEmpty()) return
        val from = _cursor.value.offset
        var idx = text.indexOf(query, from, ignoreCase = true)
        if (idx < 0) idx = text.indexOf(query, 0, ignoreCase = true)
        if (idx >= 0) selectMatch(idx, query.length, text)
    }

    /** Selects the previous match of [query] before the cursor, wrapping to the bottom. */
    fun findPrevious(query: String) {
        val text = _text.value
        if (query.isEmpty() || text.isEmpty()) return
        val from = _cursor.value.offset - query.length - 1
        var idx = if (from >= 0) text.lastIndexOf(query, from, ignoreCase = true) else -1
        if (idx < 0) idx = text.lastIndexOf(query, text.length, ignoreCase = true)
        if (idx >= 0) selectMatch(idx, query.length, text)
    }

    /** Selects the match at [index] (cursor = match start, as the old editor did). */
    private fun selectMatch(index: Int, length: Int, text: String) {
        val (startLine, startColumn) = lineColFor(index, text)
        val (endLine, endColumn) = lineColFor(index + length, text)
        _cursor.value = CursorPosition(startLine, startColumn, index)
        loadedPath?.let { onCursorChanged(it, startLine, startColumn) }
        emitCommand(SoraCommand.SetSelectionRange(startLine, startColumn, endLine, endColumn))
    }

    /**
     * Replaces the match at the cursor (when the text there equals
     * [query]) and jumps to the next one.
     */
    fun replaceCurrent(query: String, replacement: String) {
        if (query.isEmpty()) return
        val text = _text.value
        val from = _cursor.value.offset
        val idx = text.indexOf(query, from, ignoreCase = true)
        if (idx == from) {
            replaceRangeFromVm(idx, idx + query.length, replacement, idx + replacement.length)
        }
        findNext(query)
    }

    /** Replaces every occurrence of [query] (case-insensitive). Returns the count. */
    fun replaceAll(query: String, replacement: String): Int {
        if (query.isEmpty()) return 0
        val text = _text.value
        val count = Regex(Regex.escape(query), RegexOption.IGNORE_CASE).findAll(text).count()
        if (count == 0) return 0
        val newText = text.replace(query, replacement, ignoreCase = true)
        setTextFromVm(newText, 1, 1)
        return count
    }

    /** Marks a tab dirty/clean (no-op when the state is unchanged). */
    fun markDirty(path: String, dirty: Boolean) {
        val project = currentProject.value ?: return
        val tab = tabs.value.firstOrNull { it.projectId == project.id && it.filePath == path } ?: return
        if (tab.isDirty == dirty) return
        viewModelScope.launch {
            editorTabDao.upsert(tab.copy(isDirty = dirty))
        }
    }

    /** Persists the cursor for a tab (throttled: at most one write per second). */
    fun onCursorChanged(path: String, line: Int, column: Int) {
        val project = currentProject.value ?: return
        val tab = tabs.value.firstOrNull { it.projectId == project.id && it.filePath == path } ?: return
        if (tab.cursorLine == line && tab.cursorColumn == column) return
        val now = System.currentTimeMillis()
        if (now - lastCursorWriteMs < 1_000) return
        lastCursorWriteMs = now
        viewModelScope.launch {
            editorTabDao.upsert(tab.copy(cursorLine = line, cursorColumn = column))
        }
    }

    /**
     * Moves the cursor to a 1-based (line, column), clamped to the text.
     */
    fun jumpToLine(line: Int, column: Int) {
        val text = _text.value
        val offset = offsetFor(line, column, text)
        val (clampedLine, clampedColumn) = lineColFor(offset, text)
        _cursor.value = CursorPosition(clampedLine, clampedColumn, offset)
        loadedPath?.let { onCursorChanged(it, clampedLine, clampedColumn) }
        emitCommand(SoraCommand.SetSelection(clampedLine, clampedColumn))
    }

    /**
     * Asks the language server for the definition at the cursor and
     * jumps to it. A target in another file opens that file first
     * (the jump applies once it loads). Failures are reported as an
     * editor error, never as a fake jump.
     */
    fun goToDefinition() {
        val path = loadedPath ?: return
        val project = currentProject.value ?: return
        val manager = lspManager ?: run {
            _error.value = "No language server running for this file."
            return
        }
        val cursor = _cursor.value
        viewModelScope.launch(Dispatchers.IO) {
            when (val result = manager.definition(path, cursor.line - 1, cursor.column - 1)) {
                is Result.Success -> {
                    val location = result.value.firstOrNull()
                    if (location == null) {
                        _error.value = "No definition found here."
                        return@launch
                    }
                    val hostPath = manager.hostPathForUri(location.uri)
                    if (hostPath == null) {
                        _error.value = "Definition is outside this project."
                        return@launch
                    }
                    val root = File(project.rootPath)
                    val rel = File(hostPath).relativeTo(root).path
                    val targetLine = location.range.start.line
                    val targetChar = location.range.start.character
                    if (rel == path) {
                        jumpToLine(targetLine + 1, targetChar + 1)
                    } else {
                        pendingJump = Triple(rel, targetLine, targetChar)
                        openFile(rel)
                    }
                }
                is Result.Failure -> {
                    _error.value = "Go to definition failed: ${shortMessage(result.error.message)}"
                }
            }
        }
    }

    // --- Completion / hover / rename (v0.21.0, Sora window in v0.23.0) ------

    /** Explicit completion request (⋮ menu): shows Sora's completion window now. */
    fun requestCompletion() {
        emitCommand(SoraCommand.RequireCompletion)
    }

    /**
     * Completion labels for the Sora window, from the language
     * server (v0.23.0 — called by
     * [com.agentide.feature.editor.sora.AgentIdeLanguage] on
     * Sora's worker thread, with a 1.5 s timeout there). The
     * current text is sent to the server first, so the
     * completion is against the line as typed. Null when no
     * server is open for this file (Kotlin has none) — the
     * window then falls back to the TextMate identifiers.
     */
    suspend fun lspCompletion(line: Int, column: Int, prefix: String): List<String>? {
        val path = loadedPath ?: return null
        if (path !in lspOpenPaths) return null
        val manager = lspManager ?: return null
        lspFlushChange(path, _text.value)
        return when (val result = manager.completion(path, line, column)) {
            is Result.Success -> result.value
                .filter { it.startsWith(prefix, ignoreCase = true) }
                .take(COMPLETION_MAX_ITEMS)
            is Result.Failure -> null
        }
    }

    /** Shows the server's hover text for the symbol at the cursor, or an honest "none". */
    fun requestHover() {
        val path = loadedPath ?: return
        val manager = lspManager ?: run {
            _error.value = "No language server running for this file."
            return
        }
        if (path !in lspOpenPaths) {
            _error.value = "No language server running for this file."
            return
        }
        val cursor = _cursor.value
        viewModelScope.launch(Dispatchers.IO) {
            lspFlushChange(path, _text.value)
            when (val result = manager.hover(path, cursor.line - 1, cursor.column - 1)) {
                is Result.Success -> {
                    val text = result.value
                    if (text.isNullOrBlank()) _error.value = "No information here."
                    else _hoverText.value = text
                }
                is Result.Failure -> {
                    _error.value = "Hover failed: ${shortMessage(result.error.message)}"
                }
            }
        }
    }

    fun clearHover() {
        _hoverText.value = null
    }

    /** Opens the rename dialog for the word at the cursor, if there is one. */
    fun requestRename() {
        val text = _text.value
        val range = wordRangeAt(text, _cursor.value.offset)
        if (range == null) {
            _error.value = "No symbol under the cursor."
            return
        }
        _renameWord.value = text.substring(range.first, range.second)
    }

    fun cancelRename() {
        _renameWord.value = null
    }

    fun clearNotice() {
        _notice.value = null
    }

    /**
     * Renames the symbol at the cursor to [newName] everywhere the
     * server reports it. The open file is edited in memory (dirty,
     * autosave applies as usual); other files are read, edited and
     * written back on disk. A server that does not support rename
     * (Intelephense free) fails honestly with the server's error.
     */
    fun renameSymbol(newName: String) {
        val path = loadedPath ?: return
        if (!isValidIdentifier(newName)) {
            _error.value = "That is not a valid name."
            return
        }
        val manager = lspManager ?: run {
            _error.value = "No language server running for this file."
            return
        }
        if (path !in lspOpenPaths) {
            _error.value = "No language server running for this file."
            return
        }
        val oldWord = _renameWord.value
        _renameWord.value = null
        val cursor = _cursor.value
        viewModelScope.launch(Dispatchers.IO) {
            lspFlushChange(path, _text.value)
            when (val result = manager.rename(path, cursor.line - 1, cursor.column - 1, newName)) {
                is Result.Success -> applyRenameEdits(path, result.value, newName, oldWord)
                is Result.Failure -> {
                    _error.value = "Rename failed: ${shortMessage(result.error.message)}"
                }
            }
        }
    }

    private suspend fun applyRenameEdits(
        path: String,
        editsByUri: Map<String, List<LspTextEdit>>,
        newName: String,
        oldWord: String?,
    ) {
        val project = currentProject.value ?: return
        val manager = lspManager ?: return
        val root = File(project.rootPath)
        var filesChanged = 0
        var filesFailed = 0
        for ((uri, edits) in editsByUri) {
            val hostPath = manager.hostPathForUri(uri)
            val rel = hostPath?.let {
                try {
                    File(it).relativeTo(root).path
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            if (rel == null) {
                filesFailed++
                continue
            }
            if (rel == path) {
                val newText = applyLspTextEdits(_text.value, edits)
                val (line, column) = lineColFor(
                    _cursor.value.offset.coerceIn(0, newText.length),
                    newText,
                )
                setTextFromVm(newText, line, column)
                // The server's document is now stale: send the new text.
                lspFlushChange(path, newText)
                filesChanged++
            } else {
                when (val read = workspaceService.readText(root, rel)) {
                    is Result.Success -> {
                        val newText = applyLspTextEdits(read.value, edits)
                        when (workspaceService.writeText(root, rel, newText)) {
                            is Result.Success -> filesChanged++
                            is Result.Failure -> filesFailed++
                        }
                    }
                    is Result.Failure -> filesFailed++
                }
            }
        }
        val plural = if (filesChanged == 1) "" else "s"
        if (filesChanged == 0 && filesFailed > 0) {
            _error.value = "Rename failed: could not apply the edits."
        } else if (filesFailed > 0) {
            _notice.value = "Renamed in $filesChanged file$plural ($filesFailed skipped)."
        } else {
            _notice.value = "Renamed ${oldWord ?: "symbol"} to $newName in $filesChanged file$plural."
        }
    }

    private fun shortMessage(message: String): String =
        message.lineSequence().firstOrNull().orEmpty().take(80)

    private fun lspManagerFor(projectRoot: String): LspManager {
        if (lspManager == null || lspProjectRoot != projectRoot) {
            lspCloseAll()
            lspManager = LspManager(lspProcessFactory, File(projectRoot))
            lspProjectRoot = projectRoot
        }
        return lspManager!!
    }

    private fun lspCloseAll() {
        lspDiagnosticsJob?.cancel()
        lspDiagnosticsJob = null
        lspChangeJob?.cancel()
        lspChangeJob = null
        lspManager?.close()
        lspManager = null
        lspProjectRoot = null
        lspOpenPaths.clear()
        _diagnostics.value = emptyList()
    }

    /**
     * Opens [path] in its language server (starting — and, when the
     * binary is missing, installing — the server first). Runs in the
     * background; the editor stays usable while a server installs.
     * A file with no registered language, or a failed server, leaves
     * diagnostics empty and only changes the status line.
     */
    private fun lspOpenDocument(path: String, text: String) {
        val project = currentProject.value ?: return
        val languageId = LspServerRegistry.languageIdForPath(path)
        if (languageId == null) {
            _lspStatus.value = "No language server"
            return
        }
        val definition = LspServerRegistry.forLanguage(languageId) ?: run {
            _lspStatus.value = "No language server"
            return
        }
        val manager = lspManagerFor(project.rootPath)
        if (path in lspOpenPaths) {
            collectLspDiagnostics(manager, path)
            return
        }
        _lspStatus.value = "Starting ${definition.name}…"
        viewModelScope.launch(Dispatchers.IO) {
            when (val result = manager.openDocument(path, text)) {
                is Result.Success -> {
                    lspOpenPaths += path
                    _lspStatus.value = "${definition.name} running"
                    collectLspDiagnostics(manager, path)
                }
                is Result.Failure -> {
                    _lspStatus.value = "Unavailable: ${shortMessage(result.error.message)}"
                }
            }
        }
    }

    private fun collectLspDiagnostics(manager: LspManager, path: String) {
        lspDiagnosticsJob?.cancel()
        lspDiagnosticsJob = viewModelScope.launch {
            manager.diagnosticsFor(path).collect { _diagnostics.value = it }
        }
    }

    /** Sends the current text to the server after typing pauses. */
    private fun lspScheduleChange(path: String) {
        if (path !in lspOpenPaths) return
        lspChangeJob?.cancel()
        lspChangeJob = viewModelScope.launch(Dispatchers.IO) {
            delay(lspChangeDebounceMs)
            lspManager?.changeDocument(path, _text.value)
        }
    }

    /**
     * Sends the current text to the server now. Synchronous by
     * default — completion / hover / rename call it on an IO
     * coroutine and need the didChange to reach the server before
     * their request. [async] sends it on Dispatchers.IO instead:
     * the client's didChange does a blocking write of the whole
     * document to the server process, and autosave used to do
     * that on the main thread (v0.21.1).
     */
    private fun lspFlushChange(path: String, text: String, async: Boolean = false) {
        if (path !in lspOpenPaths) return
        lspChangeJob?.cancel()
        if (async) {
            lspChangeJob = viewModelScope.launch(Dispatchers.IO) {
                lspManager?.changeDocument(path, text)
            }
        } else {
            lspManager?.changeDocument(path, text)
        }
    }

    private fun lspCloseDocument(path: String) {
        if (path !in lspOpenPaths) return
        lspOpenPaths -= path
        lspManager?.closeDocument(path)
        if (path == loadedPath) _diagnostics.value = emptyList()
    }

    override fun onCleared() {
        lspCloseAll()
        super.onCleared()
    }

    private suspend fun loadFile(tab: EditorTabEntity) {
        _externalChange.value = null
        suppressExternalBannerFor = null
        val prevPath = loadedPath
        if (prevPath != null && prevPath != tab.filePath && _text.value != lastSavedText) {
            saveNow(prevPath, _text.value)
        }
        val project = currentProject.value ?: return
        _editorLoading.value = true
        // Never show the previous tab's image under this tab's
        // name: clear it before either branch loads.
        _imageBytes.value = null
        if (isViewableImage(tab.filePath)) {
            when (val result = workspaceService.readBytes(File(project.rootPath), tab.filePath)) {
                is Result.Success -> {
                    val bytes = result.value
                    if (bytes.size > MAX_FILE_SIZE_BYTES) {
                        _error.value = "File is too large to open (over 10 MB)."
                        _editorLoading.value = false
                        return
                    }
                    loadedPath = tab.filePath
                    lastSavedText = ""
                    lastKnownStat = refreshStat(tab.filePath)
                    _editorLanguage.value = null
                    _text.value = ""
                    _cursor.value = CursorPosition(1, 1, 0)
                    _imageBytes.value = bytes
                    markDirty(tab.filePath, false)
                    _diagnostics.value = emptyList()
                    _lspStatus.value = "Off"
                }
                is Result.Failure -> {
                    _error.value = "Could not open ${tab.filePath}: ${result.error.message}"
                }
            }
            _editorLoading.value = false
            return
        }
        when (val result = workspaceService.readText(File(project.rootPath), tab.filePath)) {
            is Result.Success -> {
                val text = result.value
                if (text.length > MAX_FILE_SIZE_BYTES) {
                    _error.value = "File is too large to open (over 10 MB)."
                    _editorLoading.value = false
                    return
                }
                loadedPath = tab.filePath
                lastSavedText = text
                lastKnownStat = refreshStat(tab.filePath)
                _editorLanguage.value = SoraLanguage.languageIdForFileName(tab.filePath.substringAfterLast('/'))
                val offset = offsetFor(tab.cursorLine, tab.cursorColumn, text)
                _text.value = text
                _cursor.value = CursorPosition(tab.cursorLine, tab.cursorColumn, offset)
                markDirty(tab.filePath, false)
                emitCommand(SoraCommand.SetText(text, tab.cursorLine, tab.cursorColumn))
                lspOpenDocument(tab.filePath, text)
                pendingJump?.let { (jumpPath, jumpLine, jumpChar) ->
                    if (jumpPath == tab.filePath) {
                        pendingJump = null
                        jumpToLine(jumpLine + 1, jumpChar + 1)
                    }
                }
            }
            is Result.Failure -> {
                _error.value = "Could not open ${tab.filePath}: ${result.error.message}"
            }
        }
        _editorLoading.value = false
    }

    /** Writes [text] to [path]; on success clears the dirty mark. */
    private suspend fun saveNow(path: String, text: String): Boolean {
        val project = currentProject.value ?: return false
        return when (val result = workspaceService.writeText(File(project.rootPath), path, text)) {
            is Result.Success -> {
                if (path == loadedPath) {
                    lastSavedText = text
                    lastKnownStat = refreshStat(path)
                }
                if (suppressExternalBannerFor == path) suppressExternalBannerFor = null
                if (_externalChange.value?.path == path) _externalChange.value = null
                markDirty(path, false)
                // Async: the flush is a blocking full-document
                // write to the server process — off the main
                // thread (v0.21.1). saveNow runs on Main.
                lspFlushChange(path, text, async = true)
                true
            }
            is Result.Failure -> {
                _error.value = "Could not save $path: ${result.error.message}"
                false
            }
        }
    }

    private suspend fun activateTabInDb(projectId: String, path: String) {
        val all = tabs.value
        val existing = all.firstOrNull { it.projectId == projectId && it.filePath == path }
        val maxPosition = all.maxOfOrNull { it.position } ?: -1
        // Deactivate the others first so exactly one tab is active.
        for (tab in all) {
            if (tab.isActive) editorTabDao.upsert(tab.copy(isActive = false))
        }
        val tab = existing?.copy(isActive = true)
            ?: EditorTabEntity(
                id = "$projectId:$path",
                projectId = projectId,
                filePath = path,
                position = maxPosition + 1,
                isActive = true,
            )
        editorTabDao.upsert(tab)
    }

    /** 1-based (line, column) for an offset in [text]. */
    private fun lineColFor(offset: Int, text: String): Pair<Int, Int> {
        val safeOffset = offset.coerceIn(0, text.length)
        var line = 1
        var lineStart = 0
        var i = 0
        while (i < safeOffset) {
            if (text[i] == '\n') {
                line++
                lineStart = i + 1
            }
            i++
        }
        return line to (safeOffset - lineStart + 1)
    }

    /** Offset for a 1-based (line, column), clamped to the text. */
    private fun offsetFor(line: Int, column: Int, text: String): Int {
        var currentLine = 1
        var i = 0
        while (i < text.length && currentLine < line) {
            if (text[i] == '\n') currentLine++
            i++
        }
        val lineStart = i
        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        return (lineStart + (column - 1).coerceAtLeast(0)).coerceAtMost(lineEnd)
    }
}

/** Cursor position in the editor: 1-based line/column, 0-based char offset. */
data class CursorPosition(
    val line: Int,
    val column: Int,
    val offset: Int,
)

/**
 * A change to the open file made outside the editor (v0.6.0).
 * MODIFIED: the disk content differs from the editor — the banner
 * offers Reload / Keep mine. DELETED: the file is gone — the banner
 * offers Save to recreate / Dismiss.
 */
data class ExternalFileChange(
    val path: String,
    val kind: Kind,
) {
    enum class Kind { MODIFIED, DELETED }
}
