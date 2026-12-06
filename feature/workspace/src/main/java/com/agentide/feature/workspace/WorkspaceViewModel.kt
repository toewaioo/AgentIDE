package com.agentide.feature.workspace

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.ProjectDao
import com.agentide.core.database.ProjectEntity
import com.agentide.core.filesystem.FileChangeEvent
import com.agentide.core.filesystem.FileEntry
import com.agentide.core.filesystem.FileStat
import com.agentide.core.filesystem.PathValidator
import com.agentide.core.filesystem.WorkspaceService
import com.agentide.feature.editor.EditorNavigation
import com.agentide.feature.git.DiffStat
import com.agentide.feature.git.GitService
import com.agentide.feature.git.countUntrackedLines
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Workspace ViewModel (Phase 2). Owns the project list (Room), the
 * current project (settings), and the file explorer (WorkspaceService).
 *
 * Every filesystem result is shown honestly: a [Result.Failure] from
 * the service becomes an error message, never a fake file list. The
 * service implementation itself lands in Phase 4 — until it is bound,
 * explorer operations report the missing binding instead of
 * pretending to work.
 */
@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val projectDao: ProjectDao,
    private val settingsRepository: SettingsRepository,
    private val workspaceService: WorkspaceService,
    private val projectManager: ProjectManager,
    private val editorNavigation: EditorNavigation,
    private val gitService: GitService,
) : ViewModel() {

    val projects: StateFlow<List<ProjectEntity>> = projectDao.observeAll().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppSettings(),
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

    /** Relative path of the directory shown in the explorer ("" = root). */
    val currentDir: StateFlow<String> get() = _currentDir
    private val _currentDir = MutableStateFlow("")

    /** Children of [currentDir] in the current project (hidden files filtered). */
    val entries: StateFlow<List<FileEntry>> get() = _entries
    private val _entries = MutableStateFlow<List<FileEntry>>(emptyList())

    /** Uncommitted "+N −M" stats by repo-relative path (v0.20.0, VS Code style). */
    val fileStats: StateFlow<Map<String, DiffStat>> get() = _fileStats
    private val _fileStats = MutableStateFlow<Map<String, DiffStat>>(emptyMap())

    /** Last explorer failure, shown inline; null when the last load succeeded. */
    val explorerError: StateFlow<String?> get() = _explorerError
    private val _explorerError = MutableStateFlow<String?>(null)

    val explorerLoading: StateFlow<Boolean> get() = _explorerLoading
    private val _explorerLoading = MutableStateFlow(false)

    /** Name search (WorkspaceService.searchByName); null while not searching. */
    val searchQuery: StateFlow<String> get() = _searchQuery
    private val _searchQuery = MutableStateFlow("")

    val searchResults: StateFlow<List<FileEntry>?> get() = _searchResults
    private val _searchResults = MutableStateFlow<List<FileEntry>?>(null)

    /** One-shot success/error messages, shown as a Snackbar by the screen. */
    val messages: SharedFlow<String> get() = _messages.asSharedFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** True while a project ZIP is being built. */
    val exporting: StateFlow<Boolean> get() = _exporting
    private val _exporting = MutableStateFlow(false)

    /** One-shot share requests (a ZIP or a single file), handled by the screen. */
    val shareRequests: SharedFlow<ShareRequest> get() = _shareRequests.asSharedFlow()
    private val _shareRequests = MutableSharedFlow<ShareRequest>(extraBufferCapacity = 1)

    private var searchJob: Job? = null

    /** Untracked line counts, cached by file stat so unchanged files are not re-read. */
    private val untrackedLineCounts = mutableMapOf<String, Pair<FileStat, Int>>()

    /** Last stats refresh (throttle: git spawns are proot forks). */
    private var lastStatsRefreshMs = 0L

    /** Project the cached stats belong to — a switch clears them so badges never leak across projects. */
    private var statsProjectId: String? = null

    init {
        viewModelScope.launch {
            combine(currentProject, _currentDir) { project, dir -> project to dir }
                .collect { (project, dir) ->
                    if (project == null) {
                        _entries.value = emptyList()
                        _fileStats.value = emptyMap()
                        _explorerError.value = null
                        _searchResults.value = null
                    } else {
                        loadDirectory(project, dir)
                    }
                }
        }
        // Realtime updates (v0.6.0): the service's debounced
        // FileObserver stream fires for changes made outside the
        // app — terminal, git, the agent — so the list refreshes
        // on its own. Our own mutations already reload, and a
        // second reload from the stream is harmless (same content).
        viewModelScope.launch {
            currentProject.flatMapLatest { project ->
                if (project == null) flowOf()
                else workspaceService.observeChanges(File(project.rootPath))
            }.collect { event -> onExternalChange(event) }
        }
    }

    /**
     * One debounced filesystem event from outside this screen.
     * Reloads the current directory (or re-runs the active search)
     * so terminal/agent edits appear without a manual refresh.
     * The reload is unconditional: filtering by parent directory
     * would miss a file moved INTO the current directory.
     */
    private fun onExternalChange(event: FileChangeEvent) {
        val project = currentProject.value ?: return
        if (_searchResults.value != null) {
            val query = _searchQuery.value
            if (query.isNotBlank()) runSearch(project, query)
            return
        }
        loadDirectory(project, _currentDir.value)
    }

    // -- Projects ----------------------------------------------------------

    fun createProject(name: String) {
        viewModelScope.launch {
            when (val result = projectManager.createProject(name.trim())) {
                is Result.Success -> {
                    _currentDir.value = ""
                    emitMessage("Project \"${result.value.name}\" created.")
                }
                is Result.Failure -> emitMessage("Could not create project: ${result.error.message}")
            }
        }
    }

    fun openProject(project: ProjectEntity) {
        viewModelScope.launch {
            settingsRepository.setCurrentProjectId(project.id)
            projectDao.touchLastOpened(project.id, System.currentTimeMillis())
            _currentDir.value = ""
        }
    }

    fun deleteProject(project: ProjectEntity) {
        viewModelScope.launch {
            when (val result = projectManager.deleteProject(project)) {
                is Result.Success -> {
                    _currentDir.value = ""
                    emitMessage("Project \"${project.name}\" deleted.")
                }
                is Result.Failure -> emitMessage("Could not delete project: ${result.error.message}")
            }
        }
    }

    fun importFromSaf(treeUri: Uri, name: String) {
        viewModelScope.launch {
            when (val result = projectManager.importFromSaf(treeUri, name.trim())) {
                is Result.Success -> {
                    _currentDir.value = ""
                    emitMessage("Imported \"${result.value.name}\".")
                }
                is Result.Failure -> emitMessage("Import failed: ${result.error.message}")
            }
        }
    }

    /**
     * Exports a project as a ZIP (v0.11.0): gitignored files and
     * junk are left out, then the share sheet opens with the ZIP.
     */
    fun exportProject(project: ProjectEntity) {
        viewModelScope.launch {
            _exporting.value = true
            when (val result = projectManager.exportProjectZip(project)) {
                is Result.Success -> {
                    val exported = result.value
                    _shareRequests.tryEmit(
                        ShareRequest(
                            file = exported.zipFile,
                            displayName = exported.zipFile.name,
                            mimeType = "application/zip",
                        ),
                    )
                    val stats = exported.stats
                    emitMessage(
                        "Exported ${stats.files} file${if (stats.files == 1) "" else "s"}" +
                            (if (stats.skipped > 0) " (${stats.skipped} skipped)" else "") +
                            ".",
                    )
                }
                is Result.Failure -> emitMessage("Export failed: ${result.error.message}")
            }
            _exporting.value = false
        }
    }

    /**
     * Imports files picked from storage into the current
     * directory (v0.20.0). The list reloads afterwards, so the
     * imported files appear at once (with untracked git badges).
     */
    fun importFiles(uris: List<Uri>) {
        val project = currentProject.value ?: run {
            emitMessage("No project selected.")
            return
        }
        if (uris.isEmpty()) return
        viewModelScope.launch {
            when (val result = projectManager.importFiles(project, _currentDir.value, uris)) {
                is Result.Success -> {
                    val imported = result.value.imported
                    val failed = result.value.failed
                    val message = buildString {
                        append("Imported ${imported.size} file${if (imported.size == 1) "" else "s"}")
                        if (imported.isNotEmpty()) {
                            append(": ${imported.take(3).joinToString(", ")}")
                            if (imported.size > 3) append(", …")
                        }
                        if (failed.isNotEmpty()) {
                            append(". ${failed.size} failed: ${failed.take(2).joinToString("; ")}")
                        }
                        append(".")
                    }
                    emitMessage(message)
                    loadDirectory(project, _currentDir.value)
                }
                is Result.Failure -> emitMessage("Import failed: ${result.error.message}")
            }
        }
    }

    /** Exports a single file (v0.11.0): the share sheet opens with that file. */
    fun exportFile(entry: FileEntry) {
        val project = currentProject.value ?: run {
            emitMessage("No project selected.")
            return
        }
        if (entry.isDirectory) return
        val file = File(project.rootPath, entry.relativePath)
        if (!file.isFile) {
            emitMessage("That file is not on disk anymore.")
            return
        }
        _shareRequests.tryEmit(
            ShareRequest(
                file = file,
                displayName = file.name,
                mimeType = mimeTypeFor(file.name),
            ),
        )
    }

    private fun mimeTypeFor(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "txt", "md", "json", "xml", "html", "htm", "css", "js", "ts",
            "kt", "kts", "java", "py", "php", "yml", "yaml", "toml",
            "gradle", "properties", "csv", "log" -> "text/plain"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }

    // -- Explorer ----------------------------------------------------------

    fun navigateToDir(relativePath: String) {
        _currentDir.value = relativePath
    }

    fun navigateUp() {
        val dir = _currentDir.value
        _currentDir.value = dir.substringBeforeLast('/', "")
    }

    /** Opens a file in the editor, or navigates into a directory. */
    fun openEntry(entry: FileEntry, onOpenFile: () -> Unit) {
        if (entry.isDirectory) {
            _currentDir.value = entry.relativePath
        } else {
            editorNavigation.requestOpen(entry.relativePath)
            onOpenFile()
        }
    }

    fun createFile(name: String) = createEntry(name, isDirectory = false)

    fun createDirectory(name: String) = createEntry(name, isDirectory = true)

    private fun createEntry(name: String, isDirectory: Boolean) {
        val project = currentProject.value ?: run {
            emitMessage("No project selected.")
            return
        }
        if (!PathValidator.isSafeChildName(name.trim())) {
            emitMessage("Name must not be blank and must not contain '/' or NUL characters.")
            return
        }
        val relativePath = joinPath(_currentDir.value, name.trim())
        viewModelScope.launch {
            val result = if (isDirectory) {
                workspaceService.createDirectory(File(project.rootPath), relativePath)
            } else {
                workspaceService.createFile(File(project.rootPath), relativePath)
            }
            when (result) {
                is Result.Success -> {
                    emitMessage("Created \"${result.value.name}\".")
                    loadDirectory(project, _currentDir.value)
                }
                is Result.Failure -> emitMessage("Could not create: ${result.error.message}")
            }
        }
    }

    fun renameEntry(entry: FileEntry, newName: String) {
        val project = currentProject.value ?: run {
            emitMessage("No project selected.")
            return
        }
        if (!PathValidator.isSafeChildName(newName.trim())) {
            emitMessage("Name must not be blank and must not contain '/' or NUL characters.")
            return
        }
        val parent = entry.relativePath.substringBeforeLast('/', "")
        val toPath = joinPath(parent, newName.trim())
        viewModelScope.launch {
            when (val result = workspaceService.rename(File(project.rootPath), entry.relativePath, toPath)) {
                is Result.Success -> {
                    emitMessage("Renamed to \"${result.value.name}\".")
                    loadDirectory(project, _currentDir.value)
                }
                is Result.Failure -> emitMessage("Could not rename: ${result.error.message}")
            }
        }
    }

    fun deleteEntry(entry: FileEntry) {
        val project = currentProject.value ?: run {
            emitMessage("No project selected.")
            return
        }
        viewModelScope.launch {
            when (val result = workspaceService.delete(File(project.rootPath), entry.relativePath, recursive = true)) {
                is Result.Success -> {
                    emitMessage("Deleted \"${entry.name}\".")
                    loadDirectory(project, _currentDir.value)
                }
                is Result.Failure -> emitMessage("Could not delete: ${result.error.message}")
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _searchQuery.value = query
        searchJob?.cancel()
        if (query.isBlank()) {
            _searchResults.value = null
            return
        }
        searchJob = viewModelScope.launch {
            delay(300)
            val project = currentProject.value ?: return@launch
            runSearch(project, query.trim())
        }
    }

    /** Runs a name search now (no typing debounce — used by the realtime refresh). */
    private fun runSearch(project: ProjectEntity, query: String) {
        viewModelScope.launch {
            when (val result = workspaceService.searchByName(File(project.rootPath), query)) {
                is Result.Success -> {
                    val showHidden = settings.value.showHiddenFiles
                    _searchResults.value =
                        result.value.filter { showHidden || !it.isHidden }
                }
                is Result.Failure -> {
                    _searchResults.value = emptyList()
                    emitMessage("Search failed: ${result.error.message}")
                }
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _searchQuery.value = ""
        _searchResults.value = null
    }

    /** Re-lists the current directory (used by the error state's Retry button). */
    fun refreshExplorer() {
        val project = currentProject.value ?: return
        loadDirectory(project, _currentDir.value)
    }

    private fun loadDirectory(project: ProjectEntity, relativePath: String) {
        viewModelScope.launch {
            _explorerLoading.value = true
            when (val result = workspaceService.listDirectory(File(project.rootPath), relativePath)) {
                is Result.Success -> {
                    val showHidden = settings.value.showHiddenFiles
                    _entries.value = result.value
                        .filter { showHidden || !it.isHidden }
                        .sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
                    _explorerError.value = null
                    refreshDiffStats(project)
                }
                is Result.Failure -> {
                    // The directory being viewed was deleted
                    // outside the app (terminal / agent) — walk up
                    // instead of showing a dead error. The
                    // project/dir collector reloads the parent;
                    // the walk ends at the root, where a real
                    // failure is still shown honestly.
                    if (relativePath.isNotEmpty()) {
                        _currentDir.value = relativePath.substringBeforeLast('/', "")
                    } else {
                        _entries.value = emptyList()
                        _explorerError.value = result.error.message
                    }
                }
            }
            _explorerLoading.value = false
        }
    }

    /**
     * Refreshes [fileStats] from git (v0.20.0). Throttled to once
     * per 2 s — git spawns are proot forks, and the list reloads
     * on every debounced filesystem event. A git failure (not a
     * repo, runtime down) clears the badges instead of erroring
     * the list. A project switch resets the throttle and the
     * cache so the new project's badges load at once and the old
     * project's paths never leak into its rows.
     */
    private fun refreshDiffStats(project: ProjectEntity) {
        if (project.id != statsProjectId) {
            statsProjectId = project.id
            untrackedLineCounts.clear()
            lastStatsRefreshMs = 0L
            _fileStats.value = emptyMap()
        }
        val now = System.currentTimeMillis()
        if (now - lastStatsRefreshMs < STATS_REFRESH_MIN_MS) return
        lastStatsRefreshMs = now
        viewModelScope.launch {
            val stats = when (val result = gitService.diffNumstat(project.rootPath)) {
                is Result.Failure -> {
                    _fileStats.value = emptyMap()
                    return@launch
                }
                is Result.Success -> result.value
            }
            val merged = stats.changed.toMutableMap()
            merged += countUntrackedLines(
                workspaceService,
                File(project.rootPath),
                stats.untracked,
                untrackedLineCounts,
            )
            _fileStats.value = merged
        }
    }

    private companion object {
        const val STATS_REFRESH_MIN_MS: Long = 2_000L
    }

    private fun joinPath(dir: String, name: String): String =
        if (dir.isEmpty()) name else "$dir/$name"

    private fun emitMessage(text: String) {
        _messages.tryEmit(text)
    }
}

/** A file the screen should hand to the Android share sheet. */
data class ShareRequest(
    val file: File,
    val displayName: String,
    val mimeType: String,
)
