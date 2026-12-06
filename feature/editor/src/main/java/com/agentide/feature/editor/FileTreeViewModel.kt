package com.agentide.feature.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentide.core.common.Result
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.ProjectDao
import com.agentide.core.database.ProjectEntity
import com.agentide.core.filesystem.FileEntry
import com.agentide.core.filesystem.FileStat
import com.agentide.core.filesystem.WorkspaceService
import com.agentide.feature.git.DiffStat
import com.agentide.feature.git.GitService
import com.agentide.feature.git.countUntrackedLines
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One row of the file tree: a file, or a directory with its (loaded) children. */
data class TreeNode(
    val entry: FileEntry,
    val children: List<TreeNode> = emptyList(),
    val expanded: Boolean = false,
)

/**
 * Sums the diff stats of every file under [dirPath] ("src" sums
 * the "src/..." entries; "" sums the whole project). Pure, so the
 * drawer and the tests share it — a folder's badge is its
 * children's total, computed from the flat stats map without
 * loading the folder's children.
 */
fun aggregateDiffStats(stats: Map<String, DiffStat>, dirPath: String): DiffStat {
    val prefix = if (dirPath.isEmpty()) "" else "$dirPath/"
    var added = 0
    var deleted = 0
    for ((path, stat) in stats) {
        if (path.startsWith(prefix)) {
            added += stat.added
            deleted += stat.deleted
        }
    }
    return DiffStat(added, deleted)
}

/**
 * File tree for the Editor's left sidebar (v0.8.0).
 *
 * Directories load lazily — the root loads on entry, a directory's
 * children load when it is expanded — so a big project never pays
 * for a full recursive walk. The tree refreshes live: the same
 * debounced FileObserver stream the Workspace and Editor use
 * (v0.6.0) re-lists every directory the tree currently shows, so
 * a file created by the terminal or the agent appears without
 * reopening anything. A shown directory that was deleted outside
 * the app simply drops out of the tree instead of erroring.
 *
 * Tapping a file opens it in the editor via [EditorNavigation]
 * (the same request the Workspace uses) and marks it selected;
 * tapping a directory expands or collapses it.
 */
@HiltViewModel
class FileTreeViewModel @Inject constructor(
    private val projectDao: ProjectDao,
    private val settingsRepository: SettingsRepository,
    private val workspaceService: WorkspaceService,
    private val editorNavigation: EditorNavigation,
    private val gitService: GitService,
) : ViewModel() {

    private val _nodes = MutableStateFlow<List<TreeNode>>(emptyList())
    val nodes: StateFlow<List<TreeNode>> = _nodes.asStateFlow()

    private val _selectedPath = MutableStateFlow<String?>(null)
    val selectedPath: StateFlow<String?> = _selectedPath.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /**
     * Uncommitted line stats by repo-relative path (v0.8.8): the
     * tree shows "+N −M" per file, folders aggregate their
     * children via [aggregateDiffStats]. Tracked changes come
     * from `git diff --numstat`; untracked files count as
     * all-added. Empty when the project is not a git repo, the
     * runtime is down, or nothing changed — never an error.
     *
     * Refresh policy (v0.8.9 — the git spawns are proot forks,
     * the heaviest recurring work in the editor, so they only
     * run when the badges can actually be seen and something
     * changed): the refresh runs when the drawer is open AND
     * ([statsDirty] — a filesystem event arrived, or the
     * visible listings' fingerprint changed) OR the call is
     * forced (drawer just opened). Otherwise the poll only
     * re-lists (cheap host-side stats) and skips git entirely.
     */
    private val _fileStats = MutableStateFlow<Map<String, DiffStat>>(emptyMap())
    val fileStats: StateFlow<Map<String, DiffStat>> = _fileStats.asStateFlow()

    /** Current branch for the drawer header (v0.20.0); null when not a git repo. */
    private val _branch = MutableStateFlow<String?>(null)
    val branch: StateFlow<String?> = _branch.asStateFlow()

    private val currentProject: StateFlow<ProjectEntity?> = settingsRepository.settings
        .map { settings -> settings.currentProjectId?.let { projectDao.getById(it) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Loaded listings by relative dir ("" = project root). */
    private val loadedDirs = mutableMapOf<String, List<FileEntry>>()

    /** Relative paths of expanded directories. */
    private val expanded = mutableSetOf<String>()

    /** Last stats refresh (throttle: at most once per poll cadence — git spawns are not free). */
    private var lastStatsRefreshMs = 0L

    /** Fingerprint of the visible listings at the last stats refresh (path + size + mtime). */
    private var lastStatsFingerprint: Set<Triple<String, Long, Long>>? = null

    /** True when something may have changed the stats since the last refresh. */
    private var statsDirty = false

    /** Whether the file drawer is currently open (v0.8.9) — stats are only refreshed while it is. */
    private var drawerOpen = false

    /** Untracked line counts, cached by file stat so unchanged files are not re-read. */
    private val untrackedLineCounts = mutableMapOf<String, Pair<FileStat, Int>>()

    private var currentProjectId: String? = null

    /**
     * Minimum time between stats refreshes. `internal` so tests
     * can set it to 0 — it reads the wall clock, which virtual
     * time cannot advance, so two refreshes in one test would
     * otherwise always hit the throttle.
     */
    internal var statsRefreshMinMs: Long = STATS_REFRESH_MIN_MS

    init {
        viewModelScope.launch {
            currentProject.collect { project ->
                if (project?.id == currentProjectId) return@collect
                currentProjectId = project?.id
                loadedDirs.clear()
                expanded.clear()
                _selectedPath.value = null
                _fileStats.value = emptyMap()
                _branch.value = null
                untrackedLineCounts.clear()
                lastStatsFingerprint = null
                statsDirty = false
                if (project != null) reloadLoadedDirs()
            }
        }
        viewModelScope.launch {
            currentProject.flatMapLatest { project ->
                if (project == null) emptyFlow()
                else workspaceService.observeChanges(File(project.rootPath))
            }.collect {
                // Any change under the project may have changed
                // the stats — including inside a collapsed folder
                // the visible-listings fingerprint cannot see.
                statsDirty = true
                reloadLoadedDirs()
            }
        }
    }

    /**
     * The screen calls this when the file drawer opens or
     * closes (v0.8.9). Opening forces one stats refresh, so
     * the badges are current the moment the drawer is visible;
     * closing stops the background git work until it opens
     * again.
     */
    fun setDrawerOpen(open: Boolean) {
        if (open == drawerOpen) return
        drawerOpen = open
        if (open) viewModelScope.launch { refreshDiffStats(force = true) }
    }

    /** Expands a directory (loading its children) or collapses it. */
    fun toggleDir(path: String) {
        if (path in expanded) {
            expanded.remove(path)
            rebuild()
            return
        }
        viewModelScope.launch {
            val project = currentProject.value ?: return@launch
            when (val listed = workspaceService.listDirectory(File(project.rootPath), path)) {
                is Result.Success -> {
                    loadedDirs[path] = listed.value.sortedWith(TREE_ORDER)
                    expanded.add(path)
                    rebuild()
                }
                is Result.Failure -> _error.value = listed.error.message
            }
        }
    }

    /** Opens a file in the editor and marks it selected in the tree. */
    fun openFile(path: String) {
        _selectedPath.value = path
        editorNavigation.requestOpen(path)
    }

    fun clearError() {
        _error.value = null
    }

    /**
     * Re-lists every directory the tree currently shows (root +
     * expanded) and rebuilds. A directory that no longer exists
     * drops out silently — its children are gone too.
     */
    /**
     * Live-update poll (v0.8.3): re-list the visible directories.
     * Called every 2 s from the Editor screen as a fallback for
     * the FileObserver stream, which did not surface agent edits
     * on Ko's phone. Re-listing is idempotent — the nodes flow
     * only re-emits when a listing actually changed — so the poll
     * is quiet when nothing happened.
     */
    suspend fun pollNow() {
        reloadLoadedDirs()
    }

    private suspend fun reloadLoadedDirs() {
        val project = currentProject.value ?: return
        val root = File(project.rootPath)
        val dirs = listOf("") + expanded.toList()
        for (dir in dirs) {
            when (val listed = workspaceService.listDirectory(root, dir)) {
                is Result.Success -> loadedDirs[dir] = listed.value.sortedWith(TREE_ORDER)
                is Result.Failure -> {
                    loadedDirs.remove(dir)
                    expanded.remove(dir)
                }
            }
        }
        // The poll's safety net for events the FileObserver
        // missed (v0.8.3): a changed size/mtime in the visible
        // listings means the stats may be stale.
        if (fingerprint() != lastStatsFingerprint) statsDirty = true
        refreshDiffStats()
        rebuild()
    }

    /** Path + size + mtime of every entry the tree currently shows. */
    private fun fingerprint(): Set<Triple<String, Long, Long>> =
        loadedDirs.values.flatten()
            .map { Triple(it.relativePath, it.sizeBytes, it.lastModifiedMs) }
            .toSet()

    /**
     * Refreshes [fileStats] from git (v0.8.8, gated v0.8.9).
     * Runs only when the drawer is open and something may have
     * changed ([statsDirty]) — or when forced (drawer just
     * opened). Throttled so an edit burst cannot spawn git more
     * than once per poll cadence. Any git failure (not a repo,
     * runtime down) clears the badges instead of erroring the
     * tree, and still clears [statsDirty] so a dead repo is not
     * retried on every poll.
     * Untracked files count as all-added; their lines are
     * counted once per stat change (files over 1 MiB are
     * skipped — reading them just to count lines is not worth
     * it).
     */
    private suspend fun refreshDiffStats(force: Boolean = false) {
        if (!drawerOpen) return
        val now = System.currentTimeMillis()
        if (!force && !statsDirty) return
        if (!force && now - lastStatsRefreshMs < statsRefreshMinMs) return
        lastStatsRefreshMs = now
        lastStatsFingerprint = fingerprint()
        statsDirty = false
        val project = currentProject.value ?: return
        // Branch (v0.20.0): refreshed only on a forced refresh
        // (drawer just opened) — it barely changes while the
        // drawer is open, so it does not cost a spawn per poll.
        if (force) refreshBranch(project.rootPath)
        val stats = when (val result = gitService.diffNumstat(project.rootPath)) {
            is Result.Failure -> {
                _fileStats.value = emptyMap()
                return
            }
            is Result.Success -> result.value
        }
        val merged = stats.changed.toMutableMap()
        merged += countUntrackedLines(
            workspaceService,
            File(project.rootPath),
            stats.untracked,
            untrackedLineCounts,
            UNTRACKED_COUNT_LIMIT_BYTES,
        )
        _fileStats.value = merged
    }

    /** Current branch for the drawer header (v0.20.0); null when not a git repo. */
    private suspend fun refreshBranch(projectRoot: String) {
        _branch.value = when (val result = gitService.branches(projectRoot)) {
            is Result.Failure -> null
            is Result.Success -> result.value.firstOrNull { it.isCurrent }?.name
        }
    }

    private fun rebuild() {
        _nodes.value = buildNodes("")
    }

    private fun buildNodes(dir: String): List<TreeNode> {
        val entries = loadedDirs[dir] ?: return emptyList()
        return entries.map { entry ->
            if (!entry.isDirectory) {
                TreeNode(entry)
            } else {
                val isExpanded = entry.relativePath in expanded
                TreeNode(
                    entry = entry,
                    children = if (isExpanded) buildNodes(entry.relativePath) else emptyList(),
                    expanded = isExpanded,
                )
            }
        }
    }

    companion object {
        /** Directories first, then files, each alphabetical (same order as the Workspace list). */
        val TREE_ORDER: Comparator<FileEntry> =
            compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() }

        /** Stats refresh at most this often (matches the 2 s live-update poll). */
        const val STATS_REFRESH_MIN_MS: Long = 2_000L

        /** Untracked files larger than this are not line-counted (their badge stays empty). */
        const val UNTRACKED_COUNT_LIMIT_BYTES: Long = 1_048_576L
    }
}
