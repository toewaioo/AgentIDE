package com.agentide.feature.terminal

import com.agentide.core.common.Result
import com.agentide.core.database.TerminalSessionDao
import com.agentide.core.database.TerminalSessionEntity
import com.agentide.runtime.manager.RuntimeServiceController
import com.agentide.terminal.pty.TerminalSessionManager
import com.agentide.terminal.pty.TerminalSize
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One tab in the Editor's right terminal panel. */
data class PanelTabInfo(
    val id: String,
    val label: String,
    val isRunning: Boolean,
)

/**
 * The Editor panel's own terminals (v0.8.2) — deliberately
 * INDEPENDENT of the Terminal tab's shared session.
 *
 * In v0.8.0 the panel and the tab showed the same shell (one
 * shell per project). Ko asked for the opposite: the panel is
 * its own terminal, and it should hold MORE than one tab, so he
 * can run something in the panel while the tab runs something
 * else. Each tab is its own shell process; tabs are created
 * with "+" and closed with the chip's ×, and they keep running
 * while the user switches tabs (the sessions live in this
 * app-scoped holder, not in any ViewModel).
 *
 * The fake-friendly interface exists so [PanelTerminalViewModel]
 * can be unit-tested without forking a real PTY.
 */
interface PanelTerminalSessions {
    /** Tabs for the project, in creation order. */
    fun tabs(projectId: String?): StateFlow<List<PanelTabInfo>>

    /** The live (or exited, still readable) session for a tab, or null. */
    fun session(tabId: String): AgentTerminalSession?

    /** Forks a new shell for the project and appends it as a tab. */
    suspend fun createTab(projectId: String?): Result<PanelTabInfo>

    /** Kills the tab's shell and removes the tab. */
    suspend fun closeTab(tabId: String)

    /** Writes text to the tab's shell (no paste gate here — the ViewModel gates). */
    fun sendInput(tabId: String, text: String)

    /** Writes raw bytes (Ctrl+C / Ctrl+Z) to the tab's shell. */
    fun sendBytes(tabId: String, bytes: ByteArray)

    /** Resizes the tab's PTY. */
    fun resize(tabId: String, cols: Int, rows: Int)
}

@Singleton
class PanelTerminalSessionsImpl @Inject constructor(
    private val sessionManager: TerminalSessionManager,
    private val terminalSessionDao: TerminalSessionDao,
    private val keepAlive: RuntimeServiceController,
    private val shellSpec: ShellSpecResolver,
) : PanelTerminalSessions {

    private val mutex = Mutex()
    private val sessions = mutableMapOf<String, AgentTerminalSession>()
    private val tabProjects = mutableMapOf<String, String?>()
    private val counters = mutableMapOf<String?, Int>()
    private val tabsFlows = mutableMapOf<String?, MutableStateFlow<List<PanelTabInfo>>>()
    private val watcherScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun tabs(projectId: String?): StateFlow<List<PanelTabInfo>> =
        synchronized(tabsFlows) {
            tabsFlows.getOrPut(projectId) { MutableStateFlow(emptyList()) }
        }.asStateFlow()

    override fun session(tabId: String): AgentTerminalSession? =
        synchronized(sessions) { sessions[tabId] }

    override suspend fun createTab(projectId: String?): Result<PanelTabInfo> = mutex.withLock {
        val number = (counters[projectId] ?: 0) + 1
        counters[projectId] = number
        val label = "Shell $number"
        val spec = shellSpec.resolve(projectId)
        when (val created = sessionManager.createSession(spec, TerminalSize(80, 24))) {
            is Result.Failure -> created
            is Result.Success -> {
                val session = AgentTerminalSession(created.value)
                synchronized(sessions) { sessions[session.id] = session }
                synchronized(tabProjects) { tabProjects[session.id] = projectId }
                val info = PanelTabInfo(id = session.id, label = label, isRunning = true)
                updateTabs(projectId) { it + info }
                recordStarted(session, projectId, spec.workingDirectory, spec.shell, label)
                keepAlive.acquire()
                watchExit(session, projectId)
                Result.Success(info)
            }
        }
    }

    override suspend fun closeTab(tabId: String) {
        val session = mutex.withLock {
            val projectId = synchronized(tabProjects) { tabProjects.remove(tabId) }
            updateTabs(projectId) { list -> list.filter { it.id != tabId } }
            synchronized(sessions) { sessions.remove(tabId) }
        }
        // The exit watcher does the Room mark + keep-alive release.
        session?.stop()
    }

    override fun sendInput(tabId: String, text: String) {
        synchronized(sessions) { sessions[tabId] }?.sendInput(text)
    }

    override fun sendBytes(tabId: String, bytes: ByteArray) {
        synchronized(sessions) { sessions[tabId] }?.sendBytes(bytes)
    }

    override fun resize(tabId: String, cols: Int, rows: Int) {
        synchronized(sessions) { sessions[tabId] }?.resize(cols, rows)
    }

    private fun updateTabs(projectId: String?, transform: (List<PanelTabInfo>) -> List<PanelTabInfo>) {
        synchronized(tabsFlows) {
            val flow = tabsFlows.getOrPut(projectId) { MutableStateFlow(emptyList()) }
            flow.value = transform(flow.value)
        }
    }

    private fun recordStarted(
        session: AgentTerminalSession,
        projectId: String?,
        workingDirectory: String,
        shell: String,
        label: String,
    ) {
        val now = System.currentTimeMillis()
        watcherScope.launch {
            runCatching {
                terminalSessionDao.upsert(
                    TerminalSessionEntity(
                        id = session.id,
                        projectId = projectId,
                        title = label,
                        workingDirectory = workingDirectory,
                        shell = shell,
                        createdAtMs = now,
                        lastActivityAtMs = now,
                        state = "running",
                        scrollbackFile = null,
                    ),
                )
            }
        }
    }

    private fun watchExit(session: AgentTerminalSession, projectId: String?) {
        watcherScope.launch {
            session.isRunning.filter { !it }.first()
            // The tab stays in the list, marked exited, so the user
            // can still read the frozen transcript and restart it —
            // unless closeTab already removed it.
            updateTabs(projectId) { list ->
                list.map { if (it.id == session.id) it.copy(isRunning = false) else it }
            }
            runCatching {
                terminalSessionDao.markExited(session.id, "exited", session.exitCode)
            }
            keepAlive.release()
        }
    }
}
