package com.agentide.feature.editor

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.common.settings.PerformanceProfile
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.ProjectDao
import com.agentide.core.database.ProjectEntity
import com.agentide.core.filesystem.FileChangeEvent
import com.agentide.core.filesystem.FileEntry
import com.agentide.core.filesystem.FileStat
import com.agentide.core.filesystem.WorkspaceService
import com.agentide.feature.git.DiffStat
import com.agentide.feature.git.DiffStats
import com.agentide.feature.git.GitBranch
import com.agentide.feature.git.GitCommit
import com.agentide.feature.git.GitService
import com.agentide.feature.git.GitStatus
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FakeTreeWorkspaceService : WorkspaceService {
    /** Listings by relative dir ("" = project root). Missing dir = listDirectory fails. */
    val dirs = mutableMapOf<String, List<FileEntry>>()
    /** File contents, for the untracked line-count path. */
    val files = mutableMapOf<String, String>()
    val changes = MutableSharedFlow<FileChangeEvent>(extraBufferCapacity = 64)

    override suspend fun listDirectory(projectRoot: File, relativePath: String): Result<List<FileEntry>> =
        dirs[relativePath]?.let { Result.Success(it) }
            ?: Result.Failure(AppError.NotFound("no such directory: $relativePath"))

    override fun observeChanges(projectRoot: File): Flow<FileChangeEvent> = changes

    override suspend fun createFile(projectRoot: File, relativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun createDirectory(projectRoot: File, relativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun rename(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun delete(projectRoot: File, relativePath: String, recursive: Boolean): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun copy(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun move(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun readText(projectRoot: File, relativePath: String): Result<String> =
        files[relativePath]?.let { Result.Success(it) }
            ?: Result.Failure(AppError.NotFound("Not found: $relativePath"))
    override suspend fun readBytes(projectRoot: File, relativePath: String): Result<ByteArray> =
        files[relativePath]?.toByteArray(Charsets.UTF_8)?.let { Result.Success(it) }
            ?: Result.Failure(AppError.NotFound("Not found: $relativePath"))
    override suspend fun writeText(projectRoot: File, relativePath: String, content: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun stat(projectRoot: File, relativePath: String): Result<FileStat> =
        files[relativePath]?.let { Result.Success(FileStat(it.length.toLong(), 0)) }
            ?: Result.Failure(AppError.NotFound("Not found: $relativePath"))
    override suspend fun searchByName(projectRoot: File, query: String): Result<List<FileEntry>> =
        Result.Success(emptyList())
}

/** [GitService] fake: only diffNumstat is wired; the rest fail as "not used". */
class FakeGitService : GitService {
    var numstat: DiffStats = DiffStats()
    var numstatFails: Boolean = false
    var numstatCalls: Int = 0
    var branchesList: List<GitBranch> = emptyList()
    var branchesCalls: Int = 0
    override suspend fun isRepository(projectRoot: String): Result<Boolean> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun init(projectRoot: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun status(projectRoot: String): Result<GitStatus> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun stage(projectRoot: String, path: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun stageAll(projectRoot: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun unstage(projectRoot: String, path: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun commit(projectRoot: String, message: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun branches(projectRoot: String): Result<List<GitBranch>> {
        branchesCalls++
        return Result.Success(branchesList)
    }
    override suspend fun checkout(projectRoot: String, branch: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun createBranch(projectRoot: String, name: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun log(projectRoot: String, limit: Int): Result<List<GitCommit>> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun diff(projectRoot: String, path: String, staged: Boolean): Result<String> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun diffNumstat(projectRoot: String): Result<DiffStats> {
        numstatCalls++
        return if (numstatFails) Result.Failure(AppError.Unknown("not a git repository"))
        else Result.Success(numstat)
    }
    override suspend fun restore(projectRoot: String, path: String, staged: Boolean): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun pull(projectRoot: String): Result<String> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun push(projectRoot: String): Result<String> =
        Result.Failure(AppError.Unknown("not used in tests"))
}

class FakeTreeProjectDao : ProjectDao {
    private val _projects = MutableStateFlow<List<ProjectEntity>>(emptyList())
    fun seed(projects: List<ProjectEntity>) {
        _projects.value = projects
    }
    override fun observeAll(): Flow<List<ProjectEntity>> = _projects
    override suspend fun getById(id: String): ProjectEntity? = _projects.value.firstOrNull { it.id == id }
    override suspend fun upsert(project: ProjectEntity) {
        _projects.value = _projects.value.filter { it.id != project.id } + project
    }
    override suspend fun delete(project: ProjectEntity) {
        _projects.value = _projects.value.filter { it.id != project.id }
    }
    override suspend fun touchLastOpened(id: String, atMs: Long) = Unit
}

class FakeTreeSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
    private val _settings = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = _settings
    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        _settings.value = transform(_settings.value)
    }
    override suspend fun setTheme(theme: AppTheme) = update { it.copy(theme = theme) }
    override suspend fun setAutoSave(enabled: Boolean) = update { it.copy(autoSave = enabled) }
    override suspend fun setAutoSaveDelayMs(delayMs: Long) = update { it.copy(autoSaveDelayMs = delayMs) }
    override suspend fun setTerminalFontSize(size: Int) = update { it.copy(terminalFontSize = size) }
    override suspend fun setEditorFontSize(size: Int) = update { it.copy(editorFontSize = size) }
    override suspend fun setShowHiddenFiles(show: Boolean) = update { it.copy(showHiddenFiles = show) }
    override suspend fun setPerformanceProfile(profile: PerformanceProfile) =
        update { it.copy(performanceProfile = profile) }
    override suspend fun setCurrentProjectId(id: String?) = update { it.copy(currentProjectId = id) }
    override suspend fun setKeyBarOrder(order: List<String>) = update { it.copy(keyBarOrder = order) }

    override suspend fun setLinuxDistro(id: String) = update { it.copy(linuxDistro = id) }
}

private fun entry(name: String, path: String, isDir: Boolean) =
    FileEntry(name, path, isDir, 0, 0, false)

@OptIn(ExperimentalCoroutinesApi::class)
class FileTreeViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var service: FakeTreeWorkspaceService
    private lateinit var projectDao: FakeTreeProjectDao
    private lateinit var settings: FakeTreeSettingsRepository
    private lateinit var navigation: EditorNavigation
    private lateinit var git: FakeGitService

    private val project = ProjectEntity(
        id = "p1", name = "Test", rootPath = "/fake/Test", createdAtMs = 0, lastOpenedAtMs = 0,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        service = FakeTreeWorkspaceService()
        service.dirs[""] = listOf(
            entry("src", "src", true),
            entry("main.kt", "main.kt", false),
            entry("README.md", "README.md", false),
        )
        service.dirs["src"] = listOf(entry("Main.kt", "src/Main.kt", false))
        projectDao = FakeTreeProjectDao()
        projectDao.seed(listOf(project))
        settings = FakeTreeSettingsRepository(AppSettings(currentProjectId = "p1"))
        navigation = EditorNavigation()
        git = FakeGitService()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm() = FileTreeViewModel(projectDao, settings, service, navigation, git)
        .also { it.statsRefreshMinMs = 0 } // Wall-clock throttle off in tests.

    @Test
    fun `root loads on init, directories first`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals(listOf("src", "main.kt", "README.md"), vm.nodes.value.map { it.entry.name })
    }

    @Test
    fun `toggleDir expands and collapses`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()

        vm.toggleDir("src")
        advanceUntilIdle()
        val expanded = vm.nodes.value.first { it.entry.relativePath == "src" }
        assertTrue(expanded.expanded)
        assertEquals(listOf("Main.kt"), expanded.children.map { it.entry.name })

        vm.toggleDir("src")
        advanceUntilIdle()
        val collapsed = vm.nodes.value.first { it.entry.relativePath == "src" }
        assertFalse(collapsed.expanded)
        assertTrue(collapsed.children.isEmpty())
    }

    @Test
    fun `external CREATED event reloads the tree`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        service.dirs[""] = service.dirs[""]!! + entry("new.kt", "new.kt", false)
        service.changes.emit(FileChangeEvent("new.kt", FileChangeEvent.Kind.CREATED))
        advanceUntilIdle()
        assertEquals(
            listOf("src", "main.kt", "new.kt", "README.md"),
            vm.nodes.value.map { it.entry.name },
        )
    }

    @Test
    fun `poll picks up a new file with no observer event`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        service.dirs[""] = service.dirs[""]!! + entry("agent.kt", "agent.kt", false)

        vm.pollNow()
        advanceUntilIdle()
        assertEquals(
            listOf("src", "agent.kt", "main.kt", "README.md"),
            vm.nodes.value.map { it.entry.name },
        )
    }

    @Test
    fun `openFile requests the editor and marks selection`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        var requested: String? = null
        val job = launch { navigation.openFileRequests.collect { requested = it } }
        advanceUntilIdle() // Let the collector subscribe first — the
        // request flow has replay 0, so an emit with no subscriber is dropped.
        vm.openFile("main.kt")
        advanceUntilIdle()
        assertEquals("main.kt", requested)
        assertEquals("main.kt", vm.selectedPath.value)
        job.cancel()
    }

    @Test
    fun `deleted expanded dir drops out of the tree`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.toggleDir("src")
        advanceUntilIdle()
        assertTrue(vm.nodes.value.first { it.entry.relativePath == "src" }.expanded)

        service.dirs.remove("src")
        service.dirs[""] = listOf(
            entry("main.kt", "main.kt", false),
            entry("README.md", "README.md", false),
        )
        service.changes.emit(FileChangeEvent("src", FileChangeEvent.Kind.DELETED))
        advanceUntilIdle()
        assertEquals(listOf("main.kt", "README.md"), vm.nodes.value.map { it.entry.name })
    }

    @Test
    fun `diff stats resolve per file and untracked counts as all-added`() = runTest(testDispatcher) {
        git.numstat = DiffStats(
            changed = mapOf(
                "main.kt" to DiffStat(10, 2),
                "src/Main.kt" to DiffStat(3, 1),
            ),
            untracked = setOf("new.kt"),
        )
        service.dirs[""] = service.dirs[""]!! + entry("new.kt", "new.kt", false)
        service.files["new.kt"] = "a\nb\nc"
        val vm = createVm()
        advanceUntilIdle()
        vm.setDrawerOpen(true)
        advanceUntilIdle()
        assertEquals(
            mapOf(
                "main.kt" to DiffStat(10, 2),
                "src/Main.kt" to DiffStat(3, 1),
                "new.kt" to DiffStat(3, 0),
            ),
            vm.fileStats.value,
        )
    }

    @Test
    fun `git failure shows no stats instead of erroring the tree`() = runTest(testDispatcher) {
        git.numstatFails = true
        val vm = createVm()
        advanceUntilIdle()
        vm.setDrawerOpen(true)
        advanceUntilIdle()
        assertTrue(vm.fileStats.value.isEmpty())
        assertEquals(listOf("src", "main.kt", "README.md"), vm.nodes.value.map { it.entry.name })
    }

    @Test
    fun `no git call while the drawer is closed`() = runTest(testDispatcher) {
        git.numstat = DiffStats(changed = mapOf("main.kt" to DiffStat(10, 2)))
        val vm = createVm()
        advanceUntilIdle()
        vm.pollNow()
        advanceUntilIdle()
        assertEquals(0, git.numstatCalls)
        assertTrue(vm.fileStats.value.isEmpty())
    }

    @Test
    fun `opening the drawer refreshes once, an idle poll does not call git again`() = runTest(testDispatcher) {
        git.numstat = DiffStats(changed = mapOf("main.kt" to DiffStat(10, 2)))
        val vm = createVm()
        advanceUntilIdle()
        vm.setDrawerOpen(true)
        advanceUntilIdle()
        assertEquals(1, git.numstatCalls)
        assertEquals(mapOf("main.kt" to DiffStat(10, 2)), vm.fileStats.value)

        vm.pollNow()
        advanceUntilIdle()
        assertEquals(1, git.numstatCalls)
    }

    @Test
    fun `opening the drawer loads the current branch`() = runTest(testDispatcher) {
        git.branchesList = listOf(
            GitBranch("dev", isCurrent = false, isRemote = false),
            GitBranch("main", isCurrent = true, isRemote = false),
        )
        val vm = createVm()
        advanceUntilIdle()
        assertNull(vm.branch.value)
        vm.setDrawerOpen(true)
        advanceUntilIdle()
        assertEquals("main", vm.branch.value)
        assertEquals(1, git.branchesCalls)
    }

    @Test
    fun `a filesystem event refreshes the stats`() = runTest(testDispatcher) {
        git.numstat = DiffStats(changed = mapOf("main.kt" to DiffStat(10, 2)))
        val vm = createVm()
        advanceUntilIdle()
        vm.setDrawerOpen(true)
        advanceUntilIdle()
        assertEquals(1, git.numstatCalls)

        service.changes.emit(FileChangeEvent("main.kt", FileChangeEvent.Kind.MODIFIED))
        advanceUntilIdle()
        assertEquals(2, git.numstatCalls)
    }

    @Test
    fun `aggregateDiffStats sums a folder and the whole project`() {
        val stats = mapOf(
            "main.kt" to DiffStat(10, 2),
            "src/Main.kt" to DiffStat(3, 1),
            "src/Util.kt" to DiffStat(0, 4),
            "new.kt" to DiffStat(3, 0),
        )
        assertEquals(DiffStat(3, 5), aggregateDiffStats(stats, "src"))
        assertEquals(DiffStat(16, 7), aggregateDiffStats(stats, ""))
        assertEquals(DiffStat(0, 0), aggregateDiffStats(stats, "docs"))
    }
}
