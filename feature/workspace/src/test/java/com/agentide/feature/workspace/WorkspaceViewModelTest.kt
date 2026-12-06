package com.agentide.feature.workspace

import android.net.Uri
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
import com.agentide.feature.editor.EditorNavigation
import com.agentide.feature.git.DiffStat
import com.agentide.feature.git.DiffStats
import com.agentide.feature.git.GitBranch
import com.agentide.feature.git.GitCommit
import com.agentide.feature.git.GitService
import com.agentide.feature.git.GitStatus
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** [GitService] fake: only diffNumstat is wired; the rest fail as "not used". */
class FakeWorkspaceGitService : GitService {
    var numstat: DiffStats = DiffStats()
    var numstatFails: Boolean = false
    var numstatCalls: Int = 0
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
    override suspend fun branches(projectRoot: String): Result<List<GitBranch>> =
        Result.Failure(AppError.Unknown("not used in tests"))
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

/** In-memory [WorkspaceService]: files, directories and a change stream the test drives. */
class FakeWorkspaceService : WorkspaceService {
    val files = mutableMapOf<String, String>()
    val dirs = mutableSetOf<String>()
    val changes = MutableSharedFlow<FileChangeEvent>(extraBufferCapacity = 64)
    var failListFor: String? = null

    override fun observeChanges(projectRoot: File): Flow<FileChangeEvent> = changes.asSharedFlow()

    override suspend fun listDirectory(projectRoot: File, relativePath: String): Result<List<FileEntry>> {
        if (failListFor == relativePath) {
            return Result.Failure(AppError.NotFound("Not found: $relativePath"))
        }
        val prefix = if (relativePath.isEmpty()) "" else "$relativePath/"
        val children = mutableListOf<FileEntry>()
        for (path in dirs) {
            if (path != relativePath && path.startsWith(prefix) &&
                !path.removePrefix(prefix).contains('/')
            ) {
                children += FileEntry(path.substringAfterLast('/'), path, true, 0, 0, false)
            }
        }
        for ((path, content) in files) {
            if (path.startsWith(prefix) && !path.removePrefix(prefix).contains('/')) {
                children += FileEntry(
                    path.substringAfterLast('/'), path, false, content.length.toLong(), 0, false,
                )
            }
        }
        return Result.Success(children)
    }

    override suspend fun createFile(projectRoot: File, relativePath: String): Result<FileEntry> {
        if (files.containsKey(relativePath) || dirs.contains(relativePath)) {
            return Result.Failure(AppError.Unknown("Already exists: $relativePath"))
        }
        files[relativePath] = ""
        return Result.Success(entry(relativePath, false))
    }

    override suspend fun createDirectory(projectRoot: File, relativePath: String): Result<FileEntry> {
        if (files.containsKey(relativePath) || dirs.contains(relativePath)) {
            return Result.Failure(AppError.Unknown("Already exists: $relativePath"))
        }
        dirs += relativePath
        return Result.Success(entry(relativePath, true))
    }

    override suspend fun rename(
        projectRoot: File,
        fromRelativePath: String,
        toRelativePath: String,
    ): Result<FileEntry> {
        val content = files.remove(fromRelativePath)
        if (content != null) {
            files[toRelativePath] = content
            return Result.Success(entry(toRelativePath, false))
        }
        if (dirs.remove(fromRelativePath)) {
            dirs += toRelativePath
            val prefix = "$fromRelativePath/"
            for (path in files.keys.filter { it.startsWith(prefix) }.toList()) {
                files[path.replaceFirst(prefix, "$toRelativePath/")] = files.remove(path)!!
            }
            return Result.Success(entry(toRelativePath, true))
        }
        return Result.Failure(AppError.NotFound("Not found: $fromRelativePath"))
    }

    override suspend fun delete(
        projectRoot: File,
        relativePath: String,
        recursive: Boolean,
    ): Result<Unit> {
        if (files.remove(relativePath) != null) return Result.Success(Unit)
        if (dirs.remove(relativePath)) {
            val prefix = "$relativePath/"
            for (path in files.keys.filter { it.startsWith(prefix) }.toList()) files.remove(path)
            for (path in dirs.filter { it.startsWith(prefix) }.toList()) dirs.remove(path)
            return Result.Success(Unit)
        }
        return Result.Failure(AppError.NotFound("Not found: $relativePath"))
    }

    override suspend fun copy(
        projectRoot: File,
        fromRelativePath: String,
        toRelativePath: String,
    ): Result<FileEntry> {
        val content = files[fromRelativePath]
            ?: return Result.Failure(AppError.NotFound("Not found: $fromRelativePath"))
        files[toRelativePath] = content
        return Result.Success(entry(toRelativePath, false))
    }

    override suspend fun move(
        projectRoot: File,
        fromRelativePath: String,
        toRelativePath: String,
    ): Result<FileEntry> {
        return when (val copied = copy(projectRoot, fromRelativePath, toRelativePath)) {
            is Result.Failure -> copied
            is Result.Success -> {
                delete(projectRoot, fromRelativePath, recursive = true)
                copied
            }
        }
    }

    override suspend fun readText(projectRoot: File, relativePath: String): Result<String> =
        files[relativePath]?.let { Result.Success(it) }
            ?: Result.Failure(AppError.NotFound("Not found: $relativePath"))

    override suspend fun readBytes(projectRoot: File, relativePath: String): Result<ByteArray> =
        files[relativePath]?.toByteArray(Charsets.UTF_8)?.let { Result.Success(it) }
            ?: Result.Failure(AppError.NotFound("Not found: $relativePath"))

    override suspend fun writeText(projectRoot: File, relativePath: String, content: String): Result<Unit> {
        files[relativePath] = content
        return Result.Success(Unit)
    }

    override suspend fun stat(projectRoot: File, relativePath: String): Result<FileStat> {
        val content = files[relativePath]
            ?: return Result.Failure(AppError.NotFound("Not found: $relativePath"))
        return Result.Success(FileStat(content.length.toLong(), 0))
    }

    override suspend fun searchByName(projectRoot: File, query: String): Result<List<FileEntry>> {
        val matches = (files.keys + dirs).filter { it.substringAfterLast('/').contains(query, ignoreCase = true) }
        return Result.Success(matches.map { entry(it, dirs.contains(it)) })
    }

    private fun entry(relativePath: String, isDirectory: Boolean): FileEntry =
        FileEntry(
            name = relativePath.substringAfterLast('/'),
            relativePath = relativePath,
            isDirectory = isDirectory,
            sizeBytes = files[relativePath]?.length?.toLong() ?: 0,
            lastModifiedMs = 0,
            isHidden = false,
        )
}

class FakeSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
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

class FakeProjectDao : ProjectDao {
    private val _projects = MutableStateFlow<List<ProjectEntity>>(emptyList())
    fun seed(projects: List<ProjectEntity>) {
        _projects.value = projects
    }
    fun projects(): List<ProjectEntity> = _projects.value
    override fun observeAll(): Flow<List<ProjectEntity>> = _projects
    override suspend fun getById(id: String): ProjectEntity? = _projects.value.firstOrNull { it.id == id }
    override suspend fun upsert(project: ProjectEntity) {
        _projects.value = _projects.value.filter { it.id != project.id } + project
    }
    override suspend fun delete(project: ProjectEntity) {
        _projects.value = _projects.value.filter { it.id != project.id }
    }
    override suspend fun touchLastOpened(id: String, atMs: Long) {
        _projects.value = _projects.value.map {
            if (it.id == id) it.copy(lastOpenedAtMs = atMs) else it
        }
    }
}

class FakeProjectManager(
    private val projectDao: ProjectDao,
    private val settingsRepository: SettingsRepository,
) : ProjectManager {
    /** Last importFiles call, for the import wiring test. */
    var lastImport: Triple<ProjectEntity, String, List<Uri>>? = null
    var importResult: Result<ImportFilesResult> =
        Result.Success(ImportFilesResult(listOf("imported.txt"), emptyList()))
    override suspend fun importFiles(
        project: ProjectEntity,
        relativeDir: String,
        uris: List<Uri>,
    ): Result<ImportFilesResult> {
        lastImport = Triple(project, relativeDir, uris)
        return importResult
    }
    override suspend fun createProject(name: String): Result<ProjectEntity> {
        val project = ProjectEntity(
            id = UUID.randomUUID().toString(),
            name = name,
            rootPath = "/fake/$name",
            createdAtMs = 0,
            lastOpenedAtMs = 0,
        )
        projectDao.upsert(project)
        settingsRepository.setCurrentProjectId(project.id)
        return Result.Success(project)
    }
    override suspend fun deleteProject(project: ProjectEntity): Result<Unit> {
        projectDao.delete(project)
        if (settingsRepository.settings.firstOrNull()?.currentProjectId == project.id) {
            settingsRepository.setCurrentProjectId(null)
        }
        return Result.Success(Unit)
    }
    override suspend fun importFromSaf(treeUri: Uri, name: String): Result<ProjectEntity> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun moveAllProjectsTo(sourceRoot: File, targetRoot: File): Result<ProjectMoveResult> =
        Result.Success(ProjectMoveResult(0, emptyList()))
    override suspend fun exportProjectZip(project: ProjectEntity): Result<ProjectExport> =
        Result.Failure(AppError.Unknown("not used in tests"))
}

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var service: FakeWorkspaceService
    private lateinit var settings: FakeSettingsRepository
    private lateinit var dao: FakeProjectDao
    private lateinit var git: FakeWorkspaceGitService
    private lateinit var projectManager: FakeProjectManager

    private val project = ProjectEntity(
        id = "p1", name = "Test", rootPath = "/fake/Test", createdAtMs = 0, lastOpenedAtMs = 0,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        service = FakeWorkspaceService()
        settings = FakeSettingsRepository(AppSettings(currentProjectId = "p1"))
        dao = FakeProjectDao()
        dao.seed(listOf(project))
        git = FakeWorkspaceGitService()
        projectManager = FakeProjectManager(dao, settings)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm() =
        WorkspaceViewModel(dao, settings, service, projectManager, EditorNavigation(), git)

    @Test
    fun `import with no files calls nothing`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.importFiles(emptyList())
        advanceUntilIdle()
        assertNull(projectManager.lastImport)
    }

    @Test
    fun `diff stats load with the file list, untracked counted as added`() = runTest(testDispatcher) {
        git.numstat = DiffStats(
            changed = mapOf("a.txt" to DiffStat(10, 2)),
            untracked = setOf("b.txt"),
        )
        service.files["a.txt"] = "hello"
        service.files["b.txt"] = "x\ny\nz"
        val vm = createVm()
        advanceUntilIdle()
        assertEquals(
            mapOf("a.txt" to DiffStat(10, 2), "b.txt" to DiffStat(3, 0)),
            vm.fileStats.value,
        )
    }

    @Test
    fun `external change reloads the file list`() = runTest(testDispatcher) {
        service.files["a.txt"] = "hello"
        val vm = createVm()
        advanceUntilIdle()
        assertEquals(listOf("a.txt"), vm.entries.value.map { it.name })

        service.files["b.txt"] = "world"
        service.changes.emit(FileChangeEvent("b.txt", FileChangeEvent.Kind.CREATED))
        advanceUntilIdle()
        assertEquals(listOf("a.txt", "b.txt"), vm.entries.value.map { it.name })
    }

    @Test
    fun `deleted current directory walks up to the parent`() = runTest(testDispatcher) {
        service.dirs += "sub"
        service.files["sub/y.txt"] = "y"
        service.files["x.txt"] = "x"
        val vm = createVm()
        advanceUntilIdle()
        // Root holds the "sub" directory and x.txt (directories first).
        assertEquals(listOf("sub", "x.txt"), vm.entries.value.map { it.name })

        vm.navigateToDir("sub")
        advanceUntilIdle()
        assertEquals(listOf("y.txt"), vm.entries.value.map { it.name })

        // The terminal deletes the directory out from under us.
        service.failListFor = "sub"
        service.dirs -= "sub"
        service.files.remove("sub/y.txt")
        service.changes.emit(FileChangeEvent("sub", FileChangeEvent.Kind.DELETED))
        advanceUntilIdle()
        assertEquals("", vm.currentDir.value)
        assertEquals(listOf("x.txt"), vm.entries.value.map { it.name })
        assertNull(vm.explorerError.value)
    }

    @Test
    fun `external change re-runs the active search`() = runTest(testDispatcher) {
        service.files["apple.txt"] = "1"
        service.files["banana.txt"] = "2"
        val vm = createVm()
        advanceUntilIdle()

        vm.onSearchQueryChange("apple")
        advanceUntilIdle()
        assertEquals(listOf("apple.txt"), vm.searchResults.value?.map { it.name })

        service.files["apple2.txt"] = "3"
        service.changes.emit(FileChangeEvent("apple2.txt", FileChangeEvent.Kind.CREATED))
        advanceUntilIdle()
        assertEquals(listOf("apple.txt", "apple2.txt"), vm.searchResults.value?.map { it.name })
    }
}
