package com.agentide.feature.agents

import com.agentide.agent.opencode.ModelInfo
import com.agentide.agent.opencode.ModelRef
import com.agentide.agent.opencode.OpenCodeClient
import com.agentide.agent.opencode.OpenCodeEvent
import com.agentide.agent.opencode.OpenCodeManager
import com.agentide.agent.opencode.OpenCodeServerState
import com.agentide.agent.opencode.OpenCodeServerStatus
import com.agentide.agent.opencode.PermissionReply
import com.agentide.agent.opencode.ProviderInfo
import com.agentide.agent.opencode.ServerInfo
import com.agentide.agent.opencode.SessionInfo
import com.agentide.agent.opencode.SessionMessage
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.common.settings.PerformanceProfile
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.AgentEventEntity
import com.agentide.core.database.AgentSessionDao
import com.agentide.core.database.AgentSessionEntity
import com.agentide.core.database.ProjectDao
import com.agentide.core.database.ProjectEntity
import com.agentide.core.security.AuditLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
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

class FakeOpenCodeManager : OpenCodeManager {
    private val _status = MutableStateFlow(
        OpenCodeServerStatus(OpenCodeServerState.NOT_INSTALLED),
    )
    override val status: StateFlow<OpenCodeServerStatus> = _status.asStateFlow()

    var detectResult: Result<String?> = Result.Success(null)
    var installResult: Result<String> = Result.Success("2.4.2")
    var startResult: Result<Unit> = Result.Success(Unit)
    var stopResult: Result<Unit> = Result.Success(Unit)
    var startDirectory: String? = null
    var installCalls = 0
    var startCalls = 0

    override suspend fun detectInstalled(): Result<String?> {
        return when (val r = detectResult) {
            is Result.Failure -> r
            is Result.Success -> {
                if (r.value != null) {
                    _status.value = OpenCodeServerStatus(OpenCodeServerState.STOPPED, version = r.value)
                }
                r
            }
        }
    }

    override suspend fun install(): Result<String> {
        installCalls++
        return when (val r = installResult) {
            is Result.Failure -> r
            is Result.Success -> {
                _status.value = OpenCodeServerStatus(OpenCodeServerState.STOPPED, version = r.value)
                r
            }
        }
    }

    override suspend fun start(directory: String): Result<Unit> {
        startCalls++
        startDirectory = directory
        return when (val r = startResult) {
            is Result.Failure -> {
                _status.value = OpenCodeServerStatus(
                    OpenCodeServerState.FAILED,
                    version = _status.value.version,
                    lastError = (r as Result.Failure).error.message,
                )
                r
            }
            is Result.Success -> {
                _status.value = OpenCodeServerStatus(
                    OpenCodeServerState.RUNNING,
                    version = _status.value.version ?: "2.4.2",
                )
                r
            }
        }
    }

    override suspend fun stop(): Result<Unit> {
        return when (val r = stopResult) {
            is Result.Failure -> r
            is Result.Success -> {
                _status.value = OpenCodeServerStatus(
                    OpenCodeServerState.STOPPED,
                    version = _status.value.version,
                )
                r
            }
        }
    }

    override suspend fun restart(directory: String): Result<Unit> {
        stop()
        return start(directory)
    }
}

class FakeOpenCodeClient : OpenCodeClient {
    var getInfoResult: Result<ServerInfo> =
        Result.Failure(AppError.AgentUnavailable("Cannot reach OpenCode server: refused"))
    var listModelsResult: Result<List<ModelInfo>> = Result.Success(emptyList())
    var eventsFlow: Flow<Result<OpenCodeEvent>> = flowOf()

    override suspend fun getInfo(): Result<ServerInfo> = getInfoResult
    override suspend fun listSessions(): Result<List<SessionInfo>> = Result.Success(emptyList())
    override suspend fun createSession(
        directory: String,
        title: String?,
        model: ModelRef?,
    ): Result<SessionInfo> = Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun sendPrompt(
        sessionId: String,
        text: String,
        model: ModelRef?,
    ): Result<com.agentide.agent.opencode.PromptResponse> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override fun subscribeEvents(): Flow<Result<OpenCodeEvent>> = eventsFlow
    override suspend fun replyToPermission(
        permissionId: String,
        reply: PermissionReply,
    ): Result<Unit> = Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun interrupt(sessionId: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun getSessionMessages(sessionId: String): Result<List<SessionMessage>> =
        Result.Success(emptyList())
    override suspend fun listModels(): Result<List<ModelInfo>> = listModelsResult
    override suspend fun listProviders(): Result<List<ProviderInfo>> = Result.Success(emptyList())
    override suspend fun restoreSession(sessionId: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
}

class FakeAgentSessionDao : AgentSessionDao {
    private val _sessions = MutableStateFlow<List<AgentSessionEntity>>(emptyList())
    override fun observeAll(): Flow<List<AgentSessionEntity>> = _sessions
    override suspend fun getById(id: String): AgentSessionEntity? =
        _sessions.value.firstOrNull { it.id == id }
    override suspend fun upsert(session: AgentSessionEntity) {
        _sessions.value = _sessions.value.filter { it.id != session.id } + session
    }
    override suspend fun deleteById(id: String) {
        _sessions.value = _sessions.value.filter { it.id != id }
    }
    override suspend fun markActiveInterrupted() = Unit
    override fun observeEvents(sessionId: String): Flow<List<AgentEventEntity>> = flowOf(emptyList())
    override suspend fun insertEvent(event: AgentEventEntity) = Unit
    override suspend fun deleteEventsForSession(sessionId: String) = Unit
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

class FakeAuditLogger : AuditLogger {
    override fun log(action: String, target: String?, result: String?, detail: String?) = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class AgentViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var client: FakeOpenCodeClient
    private lateinit var manager: FakeOpenCodeManager
    private lateinit var sessionDao: FakeAgentSessionDao
    private lateinit var projectDao: FakeProjectDao
    private lateinit var settings: FakeSettingsRepository

    private val project = ProjectEntity(
        id = "p1", name = "Test", rootPath = "/fake/Test", createdAtMs = 0, lastOpenedAtMs = 0,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        client = FakeOpenCodeClient()
        manager = FakeOpenCodeManager()
        sessionDao = FakeAgentSessionDao()
        projectDao = FakeProjectDao()
        projectDao.seed(listOf(project))
        settings = FakeSettingsRepository(AppSettings(currentProjectId = "p1"))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm() =
        AgentViewModel(client, manager, sessionDao, projectDao, settings, FakeAuditLogger())

    @Test
    fun `init detects an installed OpenCode`() = runTest(testDispatcher) {
        manager.detectResult = Result.Success("2.4.2")
        val vm = createVm()
        advanceUntilIdle()
        assertEquals(OpenCodeServerState.STOPPED, vm.uiState.value.serverState)
        assertEquals("2.4.2", vm.uiState.value.installedVersion)
    }

    @Test
    fun `init with nothing installed stays NOT_INSTALLED`() = runTest(testDispatcher) {
        manager.detectResult = Result.Success(null)
        val vm = createVm()
        advanceUntilIdle()
        assertEquals(OpenCodeServerState.NOT_INSTALLED, vm.uiState.value.serverState)
        assertNull(vm.uiState.value.installedVersion)
    }

    @Test
    fun `installAndStart installs then starts the server`() = runTest(testDispatcher) {
        manager.detectResult = Result.Success(null)
        val vm = createVm()
        advanceUntilIdle()
        assertEquals("/fake/Test", vm.uiState.value.projectRoot)

        vm.installAndStart()
        advanceUntilIdle()
        assertEquals(1, manager.installCalls)
        assertEquals(1, manager.startCalls)
        assertEquals("/fake/Test", manager.startDirectory)
        assertEquals(OpenCodeServerState.RUNNING, vm.uiState.value.serverState)
        assertFalse(vm.uiState.value.isInstalling)
        assertNull(vm.uiState.value.installStartedAtMs)
    }

    @Test
    fun `install failure shows an error and never starts`() = runTest(testDispatcher) {
        manager.detectResult = Result.Success(null)
        manager.installResult = Result.Failure(
            AppError.AgentUnavailable("`npm install -g @opencode/cli@2.4.2` failed (exit 1)"),
        )
        val vm = createVm()
        advanceUntilIdle()

        vm.installAndStart()
        advanceUntilIdle()
        assertEquals(1, manager.installCalls)
        assertEquals(0, manager.startCalls)
        assertFalse(vm.uiState.value.isInstalling)
        assertTrue(vm.uiState.value.errorMessage?.contains("Could not install OpenCode") == true)
    }

    @Test
    fun `start without a project shows an error`() = runTest(testDispatcher) {
        settings = FakeSettingsRepository(AppSettings(currentProjectId = null))
        val vm = createVm()
        advanceUntilIdle()
        assertNull(vm.uiState.value.projectRoot)

        vm.startServer()
        advanceUntilIdle()
        assertEquals(0, manager.startCalls)
        assertTrue(vm.uiState.value.errorMessage?.contains("No project selected") == true)
    }

    @Test
    fun `SSE failure is silent while the server is down`() = runTest(testDispatcher) {
        manager.detectResult = Result.Success(null)
        client.eventsFlow = flow {
            emit(
                Result.Failure(
                    AppError.AgentUnavailable("OpenCode password is not configured."),
                ),
            )
        }
        val vm = createVm()
        advanceUntilIdle()
        // collectEvents runs on Dispatchers.IO (a real thread), so
        // give it a moment in real time before asserting.
        Thread.sleep(300)
        assertNull(vm.uiState.value.errorMessage)
    }
}
