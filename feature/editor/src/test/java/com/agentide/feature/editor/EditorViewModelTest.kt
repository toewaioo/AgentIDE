package com.agentide.feature.editor

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.common.settings.PerformanceProfile
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.EditorTabDao
import com.agentide.core.database.EditorTabEntity
import com.agentide.core.database.ProjectDao
import com.agentide.core.database.ProjectEntity
import com.agentide.core.filesystem.FileChangeEvent
import com.agentide.core.filesystem.FileEntry
import com.agentide.core.filesystem.FileStat
import com.agentide.core.filesystem.WorkspaceService
import com.agentide.editor.lsp.LspOneShotResult
import com.agentide.editor.lsp.LspProcess
import com.agentide.editor.lsp.LspProcessFactory
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** LSP factory that never starts a server: every LSP call fails honestly. */
class FakeLspProcessFactory : LspProcessFactory {
    override fun start(command: List<String>, workingDirectory: String): Result<LspProcess> =
        Result.Failure(AppError.Unknown("No language server in tests."))

    override suspend fun runOneShot(
        command: List<String>,
        workingDirectory: String,
        timeoutMs: Long,
    ): Result<LspOneShotResult> =
        Result.Failure(AppError.Unknown("No language server in tests."))
}

/** In-memory [WorkspaceService]: files and a change stream the test drives. */
class FakeWorkspaceService : WorkspaceService {
    val files = mutableMapOf<String, String>()
    val dirs = mutableSetOf<String>()
    val changes = MutableSharedFlow<FileChangeEvent>(extraBufferCapacity = 64)

    override fun observeChanges(projectRoot: File): Flow<FileChangeEvent> = changes.asSharedFlow()

    override suspend fun listDirectory(projectRoot: File, relativePath: String): Result<List<FileEntry>> {
        val prefix = if (relativePath.isEmpty()) "" else "$relativePath/"
        val children = mutableListOf<FileEntry>()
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
        files[relativePath] = ""
        return Result.Success(entry(relativePath, false))
    }

    override suspend fun createDirectory(projectRoot: File, relativePath: String): Result<FileEntry> {
        dirs += relativePath
        return Result.Success(entry(relativePath, true))
    }

    override suspend fun rename(
        projectRoot: File,
        fromRelativePath: String,
        toRelativePath: String,
    ): Result<FileEntry> {
        val content = files.remove(fromRelativePath)
            ?: return Result.Failure(AppError.NotFound("Not found: $fromRelativePath"))
        files[toRelativePath] = content
        return Result.Success(entry(toRelativePath, false))
    }

    override suspend fun delete(
        projectRoot: File,
        relativePath: String,
        recursive: Boolean,
    ): Result<Unit> {
        if (files.remove(relativePath) != null) return Result.Success(Unit)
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
        statMs[relativePath] = (statMs[relativePath] ?: 0) + 1
        return Result.Success(Unit)
    }

    /** Fake mtimes, bumped on every write. */
    val statMs = mutableMapOf<String, Long>()

    /** Simulates an external edit (agent/terminal): new content + a newer mtime. */
    fun setFile(path: String, content: String) {
        files[path] = content
        statMs[path] = (statMs[path] ?: 0) + 1
    }

    override suspend fun stat(projectRoot: File, relativePath: String): Result<FileStat> {
        val content = files[relativePath]
            ?: return Result.Failure(AppError.NotFound("Not found: $relativePath"))
        return Result.Success(FileStat(content.length.toLong(), statMs[relativePath] ?: 0))
    }

    override suspend fun searchByName(projectRoot: File, query: String): Result<List<FileEntry>> =
        Result.Success(emptyList())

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

class FakeEditorTabDao : EditorTabDao {
    private val _tabs = MutableStateFlow<List<EditorTabEntity>>(emptyList())
    fun seed(tabs: List<EditorTabEntity>) {
        _tabs.value = tabs
    }
    override fun observeForProject(projectId: String): Flow<List<EditorTabEntity>> =
        _tabs.map { list -> list.filter { it.projectId == projectId }.sortedBy { it.position } }
    override suspend fun upsert(tab: EditorTabEntity) {
        _tabs.value = _tabs.value.filter { it.id != tab.id } + tab
    }
    override suspend fun deleteById(id: String) {
        _tabs.value = _tabs.value.filter { it.id != id }
    }
    override suspend fun deleteForProject(projectId: String) {
        _tabs.value = _tabs.value.filter { it.projectId != projectId }
    }
}

class FakeCodeFormatter : CodeFormatter {
    override suspend fun format(language: String, fileName: String, content: String): Result<String> =
        Result.Success(content)
}

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var service: FakeWorkspaceService
    private lateinit var settings: FakeSettingsRepository
    private lateinit var projectDao: FakeProjectDao
    private lateinit var tabDao: FakeEditorTabDao

    private val project = ProjectEntity(
        id = "p1", name = "Test", rootPath = "/fake/Test", createdAtMs = 0, lastOpenedAtMs = 0,
    )
    private val tab = EditorTabEntity(
        id = "p1:main.kt", projectId = "p1", filePath = "main.kt", isActive = true,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        service = FakeWorkspaceService()
        // Autosave off by default in these tests: edits stay dirty
        // until the test saves explicitly.
        settings = FakeSettingsRepository(AppSettings(currentProjectId = "p1", autoSave = false))
        projectDao = FakeProjectDao()
        projectDao.seed(listOf(project))
        tabDao = FakeEditorTabDao()
        tabDao.seed(listOf(tab))
        service.files["main.kt"] = "v1"
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm() =
        EditorViewModel(
            projectDao, tabDao, settings, service, EditorNavigation(),
            FakeCodeFormatter(), FakeLspProcessFactory(),
        )

    @Test
    fun `external modification reloads a clean open file`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals("v1", vm.text.value)

        service.files["main.kt"] = "v2"
        service.changes.emit(FileChangeEvent("main.kt", FileChangeEvent.Kind.MODIFIED))
        advanceUntilIdle()
        assertEquals("v2", vm.text.value)
        assertNull(vm.externalChange.value)
    }

    @Test
    fun `external modification shows a banner when the editor is dirty`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.onSoraTextChanged("v1 edited", 1, 10, 9)
        assertEquals("v1 edited", vm.text.value)

        service.files["main.kt"] = "v2"
        service.changes.emit(FileChangeEvent("main.kt", FileChangeEvent.Kind.MODIFIED))
        advanceUntilIdle()
        // Never clobber unsaved edits.
        assertEquals("v1 edited", vm.text.value)
        val change = vm.externalChange.value
        assertEquals("main.kt", change?.path)
        assertEquals(ExternalFileChange.Kind.MODIFIED, change?.kind)
    }

    @Test
    fun `keep mine dismisses the banner and suppresses further banners until save`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.onSoraTextChanged("v1 edited", 1, 10, 9)
        service.files["main.kt"] = "v2"
        service.changes.emit(FileChangeEvent("main.kt", FileChangeEvent.Kind.MODIFIED))
        advanceUntilIdle()
        assertEquals(ExternalFileChange.Kind.MODIFIED, vm.externalChange.value?.kind)

        vm.keepMyEdits()
        assertNull(vm.externalChange.value)

        service.files["main.kt"] = "v3"
        service.changes.emit(FileChangeEvent("main.kt", FileChangeEvent.Kind.MODIFIED))
        advanceUntilIdle()
        assertNull(vm.externalChange.value)
        assertEquals("v1 edited", vm.text.value)
    }

    @Test
    fun `reload replaces the text with the disk content`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.onSoraTextChanged("v1 edited", 1, 10, 9)
        service.files["main.kt"] = "v2"
        service.changes.emit(FileChangeEvent("main.kt", FileChangeEvent.Kind.MODIFIED))
        advanceUntilIdle()
        assertEquals(ExternalFileChange.Kind.MODIFIED, vm.externalChange.value?.kind)

        vm.reloadExternalChange()
        advanceUntilIdle()
        assertEquals("v2", vm.text.value)
        assertNull(vm.externalChange.value)
    }

    @Test
    fun `deleted file shows a banner and save recreates it`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals("v1", vm.text.value)

        service.files.remove("main.kt")
        service.changes.emit(FileChangeEvent("main.kt", FileChangeEvent.Kind.DELETED))
        advanceUntilIdle()
        assertEquals(ExternalFileChange.Kind.DELETED, vm.externalChange.value?.kind)

        vm.recreateDeletedFile()
        advanceUntilIdle()
        assertEquals("v1", service.files["main.kt"])
        assertNull(vm.externalChange.value)
    }

    @Test
    fun `our own save does not trigger a reload or a banner`() = runTest(testDispatcher) {
        // Autosave on for this test: the edit saves itself, and the
        // observer event for our own write must be ignored.
        settings = FakeSettingsRepository(
            AppSettings(currentProjectId = "p1", autoSave = true, autoSaveDelayMs = 100),
        )
        val vm = createVm()
        advanceUntilIdle()
        vm.onSoraTextChanged("v1 edited", 1, 10, 9)
        advanceUntilIdle() // autosave fires and writes "v1 edited"
        assertEquals("v1 edited", service.files["main.kt"])

        service.changes.emit(FileChangeEvent("main.kt", FileChangeEvent.Kind.MODIFIED))
        advanceUntilIdle()
        assertEquals("v1 edited", vm.text.value)
        assertNull(vm.externalChange.value)
    }

    // -- Live-update poll (v0.8.3): no observer event is emitted in
    // these tests — the poll alone must catch the change.

    @Test
    fun `poll adopts an external edit with no observer event`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals("v1", vm.text.value)

        service.setFile("main.kt", "v2") // agent edit: new content + newer mtime
        vm.pollNow()
        advanceUntilIdle()
        assertEquals("v2", vm.text.value)
        assertNull(vm.externalChange.value)
    }

    @Test
    fun `poll shows a banner for a dirty editor and never clobbers it`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.onSoraTextChanged("v1 edited", 1, 10, 9)

        service.setFile("main.kt", "v2")
        vm.pollNow()
        advanceUntilIdle()
        assertEquals("v1 edited", vm.text.value)
        assertEquals(ExternalFileChange.Kind.MODIFIED, vm.externalChange.value?.kind)
    }

    @Test
    fun `poll notices a deleted file with no observer event`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        service.files.remove("main.kt")

        vm.pollNow()
        advanceUntilIdle()
        assertEquals(ExternalFileChange.Kind.DELETED, vm.externalChange.value?.kind)
    }

    @Test
    fun `poll with no change is a no-op`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.pollNow()
        advanceUntilIdle()
        assertEquals("v1", vm.text.value)
        assertNull(vm.externalChange.value)
    }

    // -- Large files and images (v0.8.8).

    @Test
    fun `a 2 MB file opens now that the limit is 10 MB`() = runTest(testDispatcher) {
        service.files["big.kt"] = "x".repeat(2_000_000)
        val vm = createVm()
        advanceUntilIdle()
        vm.openFile("big.kt")
        advanceUntilIdle()
        assertEquals(2_000_000, vm.text.value.length)
        assertNull(vm.error.value)
    }

    @Test
    fun `a file over 10 MB is refused`() = runTest(testDispatcher) {
        service.files["huge.kt"] = "x".repeat(11_000_000)
        val vm = createVm()
        advanceUntilIdle()
        vm.openFile("huge.kt")
        advanceUntilIdle()
        assertEquals("v1", vm.text.value)
        assertTrue(vm.error.value?.contains("10 MB") == true)
    }

    @Test
    fun `an image file loads bytes instead of text`() = runTest(testDispatcher) {
        service.files["photo.png"] = "PNGDATA"
        val vm = createVm()
        advanceUntilIdle()
        vm.openFile("photo.png")
        advanceUntilIdle()
        assertEquals("PNGDATA", vm.imageBytes.value?.decodeToString())
        assertEquals("", vm.text.value)
        assertNull(vm.error.value)
    }

    @Test
    fun `an svg file is refused honestly`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.openFile("logo.svg")
        assertTrue(vm.error.value?.contains(".svg") == true)
    }

    // -- Zoom limits (v0.9.1): the minimum is 6 sp now.

    @Test
    fun `zoom out stops at 6 sp`() = runTest(testDispatcher) {
        settings = FakeSettingsRepository(
            AppSettings(currentProjectId = "p1", autoSave = false, editorFontSize = 8),
        )
        val vm = createVm()
        // Keep the VM's settings flow subscribed, or it falls
        // back to the default size while no one collects it.
        val collectJob = launch { vm.settings.collect { } }
        advanceUntilIdle()
        vm.zoomOut() // 8 -> 6
        advanceUntilIdle()
        assertEquals(6, vm.settings.value.editorFontSize)
        vm.zoomOut() // stays 6, never below
        advanceUntilIdle()
        assertEquals(6, vm.settings.value.editorFontSize)
        collectJob.cancel()
    }
}
