package com.agentide.feature.terminal

import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

class FakeTabTerminalSessions : TabTerminalSessions {
    val tabsFlow = MutableStateFlow<List<TerminalTabInfo>>(emptyList())
    private var nextId = 0
    val createCalls = mutableListOf<String?>()
    val closeCalls = mutableListOf<String>()
    val sendInputCalls = mutableListOf<Pair<String, String>>()
    val sendBytesCalls = mutableListOf<Pair<String, ByteArray>>()
    val resizeCalls = mutableListOf<Triple<String, Int, Int>>()

    fun seed(vararg infos: TerminalTabInfo) {
        tabsFlow.value = infos.toList()
        nextId = infos.size
    }

    override fun tabs(projectId: String?): StateFlow<List<TerminalTabInfo>> = tabsFlow
    override fun session(tabId: String): AgentTerminalSession? = null

    override suspend fun createTab(projectId: String?): Result<TerminalTabInfo> {
        createCalls += projectId
        nextId++
        val info = TerminalTabInfo(id = "tab-$nextId", label = "Shell $nextId", isRunning = true)
        tabsFlow.value = tabsFlow.value + info
        return Result.Success(info)
    }

    override suspend fun closeTab(tabId: String) {
        closeCalls += tabId
        tabsFlow.value = tabsFlow.value.filter { it.id != tabId }
    }

    override fun sendInput(tabId: String, text: String) {
        sendInputCalls += tabId to text
    }

    override fun sendBytes(tabId: String, bytes: ByteArray) {
        sendBytesCalls += tabId to bytes
    }

    override fun resize(tabId: String, cols: Int, rows: Int) {
        resizeCalls += Triple(tabId, cols, rows)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TerminalViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var sessions: FakeTabTerminalSessions
    private lateinit var settings: FakePanelSettingsRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        sessions = FakeTabTerminalSessions()
        settings = FakePanelSettingsRepository(AppSettings(currentProjectId = "p1"))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm() = TerminalViewModel(settings, sessions, FakePanelAuditLogger())

    @Test
    fun `init creates a first tab when none exists`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals(listOf("tab-1"), vm.tabs.value.map { it.id })
        assertEquals("tab-1", vm.activeTabId.value)
        assertEquals(listOf("p1"), sessions.createCalls)
    }

    @Test
    fun `init with existing tabs selects the first and creates none`() = runTest(testDispatcher) {
        sessions.seed(
            TerminalTabInfo("tab-1", "Shell 1", true),
            TerminalTabInfo("tab-2", "Shell 2", true),
        )
        val vm = createVm()
        advanceUntilIdle()
        assertEquals("tab-1", vm.activeTabId.value)
        assertTrue(sessions.createCalls.isEmpty())
    }

    @Test
    fun `createTab adds a tab and selects it`() = runTest(testDispatcher) {
        sessions.seed(TerminalTabInfo("tab-1", "Shell 1", true))
        val vm = createVm()
        advanceUntilIdle()

        vm.createTab()
        advanceUntilIdle()
        assertEquals(listOf("tab-1", "tab-2"), vm.tabs.value.map { it.id })
        assertEquals("tab-2", vm.activeTabId.value)
    }

    @Test
    fun `closeTab removes it and selects a neighbour`() = runTest(testDispatcher) {
        sessions.seed(
            TerminalTabInfo("tab-1", "Shell 1", true),
            TerminalTabInfo("tab-2", "Shell 2", true),
        )
        val vm = createVm()
        advanceUntilIdle()
        vm.selectTab("tab-2")
        assertEquals("tab-2", vm.activeTabId.value)

        vm.closeTab("tab-2")
        advanceUntilIdle()
        assertEquals(listOf("tab-1"), vm.tabs.value.map { it.id })
        assertEquals("tab-1", vm.activeTabId.value)

        vm.closeTab("tab-1")
        advanceUntilIdle()
        assertTrue(vm.tabs.value.isEmpty())
        assertNull(vm.activeTabId.value)
    }

    @Test
    fun `restartTab closes the tab and opens a fresh one`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals("tab-1", vm.activeTabId.value)

        vm.restartTab("tab-1")
        advanceUntilIdle()
        assertEquals(listOf("tab-1"), sessions.closeCalls)
        assertEquals(listOf("tab-2"), vm.tabs.value.map { it.id })
        assertEquals("tab-2", vm.activeTabId.value)
    }

    @Test
    fun `dangerous paste is held and never sent`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.writeInput("rm -rf /")
        assertTrue(vm.pendingPaste.value != null)
        assertTrue(sessions.sendInputCalls.isEmpty())
    }

    @Test
    fun `confirmPendingPaste sends the held text`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.writeInput("rm -rf /")
        vm.confirmPendingPaste()
        assertEquals(listOf("tab-1" to "rm -rf /"), sessions.sendInputCalls)
        assertNull(vm.pendingPaste.value)
    }

    @Test
    fun `sendControl bypasses the paste gate`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.sendControl("\u001B[A")
        assertEquals(listOf("tab-1" to "\u001B[A"), sessions.sendInputCalls)
    }

    @Test
    fun `pressExtraKey sends the arrow sequence to the active tab`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.pressExtraKey(ExtraKey.UP)
        assertEquals(listOf("tab-1" to "\u001B[A"), sessions.sendInputCalls)
        vm.pressExtraKey(ExtraKey.PGUP)
        assertEquals(listOf("tab-1" to "\u001B[5~"), sessions.sendInputCalls.drop(1))
    }

    @Test
    fun `ctrl toggle plus a typed letter sends its control code`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.pressExtraKey(ExtraKey.CTRL)
        assertTrue(vm.keyModifiers.value.ctrl)
        vm.writeInput("c")
        assertEquals(listOf("tab-1" to "\u0003"), sessions.sendInputCalls)
        assertFalse(vm.keyModifiers.value.any)
    }

    @Test
    fun `ctrl v requests a clipboard paste instead of sending 0x16`() = runTest(testDispatcher) {
        val vm = createVm()
        advanceUntilIdle()
        vm.pressExtraKey(ExtraKey.CTRL)
        vm.writeInput("v")
        assertTrue(vm.pasteRequested.value)
        assertTrue(sessions.sendInputCalls.isEmpty())
        assertFalse(vm.keyModifiers.value.any)
        vm.clearPasteRequested()
        assertFalse(vm.pasteRequested.value)
    }
}
