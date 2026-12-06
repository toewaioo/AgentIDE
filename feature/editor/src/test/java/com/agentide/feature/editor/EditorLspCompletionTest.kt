package com.agentide.feature.editor

import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.core.database.EditorTabEntity
import com.agentide.core.database.ProjectEntity
import com.agentide.editor.lsp.JsonRpcFraming
import com.agentide.editor.lsp.LspOneShotResult
import com.agentide.editor.lsp.LspProcess
import com.agentide.editor.lsp.LspProcessFactory
import com.agentide.feature.editor.sora.SoraCommand
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ViewModel-level tests for LSP completion / hover / rename (v0.21.0,
 * Sora window in v0.23.0).
 *
 * The happy path runs against a scripted in-memory language server
 * (same Content-Length framed JSON-RPC as the real one, over pipes):
 * it answers `initialize`, then serves canned completion labels,
 * hover text and a rename edit. The JSON is built and read with
 * plain strings on purpose — the feature module must not grow a
 * serialization dependency just for tests.
 *
 * Completion is no longer a strip the ViewModel fills: Sora's
 * window asks the ViewModel for labels through [EditorViewModel
 * .lspCompletion], and the ⋮ "Complete" menu emits a
 * [SoraCommand.RequireCompletion] for the editor. So these tests
 * call [EditorViewModel.lspCompletion] directly and check the
 * command the menu emits.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorLspCompletionTest {

    /** In-memory stand-in for a server process, built from two pipes. */
    private class FakeScriptedProcess(
        val serverInbox: PipedInputStream,
        clientStdout: PipedInputStream,
        val serverOut: PipedOutputStream,
    ) : LspProcess {
        override val stdin: OutputStream = PipedOutputStream(serverInbox)
        override val stdout: InputStream = clientStdout
        override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
        @Volatile private var alive = true
        override fun isAlive(): Boolean = alive
        override fun destroy() {
            alive = false
            runCatching { stdin.close() }
            runCatching { stdout.close() }
            runCatching { serverOut.close() }
            runCatching { serverInbox.close() }
        }
    }

    /** Factory whose servers always answer: install checks pass, start works. */
    private class ScriptedLspProcessFactory : LspProcessFactory {
        private val lock = Any()
        val processes = mutableListOf<FakeScriptedProcess>()
        private val threads = mutableListOf<Thread>()

        override fun start(command: List<String>, workingDirectory: String): Result<LspProcess> {
            val serverInbox = PipedInputStream(65_536)
            val clientStdout = PipedInputStream(65_536)
            val process = FakeScriptedProcess(serverInbox, clientStdout, PipedOutputStream(clientStdout))
            synchronized(lock) {
                processes += process
                threads += startScriptedServer(process)
            }
            return Result.Success(process)
        }

        override suspend fun runOneShot(
            command: List<String>,
            workingDirectory: String,
            timeoutMs: Long,
        ): Result<LspOneShotResult> = Result.Success(LspOneShotResult(0, "", ""))

        fun closeAll() {
            // Snapshot under the lock: a server start on an IO
            // thread can still be in flight when tearDown runs,
            // and iterating the live lists threw
            // ConcurrentModificationException (flaked the suite).
            val snapshotProcesses: List<FakeScriptedProcess>
            val snapshotThreads: List<Thread>
            synchronized(lock) {
                snapshotProcesses = processes.toList()
                snapshotThreads = threads.toList()
            }
            snapshotProcesses.forEach { it.destroy() }
            snapshotThreads.forEach { it.join(1_000) }
        }
    }

    companion object {
        private fun extractId(body: String): Int? =
            Regex(""""id"\s*:\s*(\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull()

        private fun extractMethod(body: String): String? =
            Regex(""""method"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1)

        private fun extractString(body: String, key: String): String? =
            Regex(""""$key"\s*:\s*"([^"]*)"""").find(body)?.groupValues?.get(1)

        private fun reply(process: FakeScriptedProcess, id: Int, fragment: String) {
            val body = """{"jsonrpc":"2.0","id":$id,$fragment}"""
            process.serverOut.write(JsonRpcFraming.encode(body))
            process.serverOut.flush()
        }

        /**
         * Scripted server: answers `initialize`, consumes
         * `initialized`, then serves canned completion / hover /
         * rename answers. The rename edit covers the 7-letter word
         * "println" the test renames — the range is the test's side
         * of the contract, not the server guessing.
         */
        private fun startScriptedServer(process: FakeScriptedProcess): Thread = thread {
            try {
                val init = JsonRpcFraming.readMessage(process.serverInbox) ?: return@thread
                reply(process, extractId(init) ?: 0, """"result":{"capabilities":{}}""")
                JsonRpcFraming.readMessage(process.serverInbox) // `initialized`
                while (true) {
                    val body = JsonRpcFraming.readMessage(process.serverInbox) ?: return@thread
                    val id = extractId(body) ?: continue // notification: no reply
                    when (extractMethod(body)) {
                        "textDocument/completion" -> reply(
                            process, id,
                            """"result":[{"label":"print"},{"label":"println"}]""",
                        )
                        "textDocument/hover" -> reply(
                            process, id,
                            """"result":{"contents":"(function) def print(...)"}""",
                        )
                        "textDocument/rename" -> {
                            val uri = extractString(body, "uri") ?: ""
                            val newName = extractString(body, "newName") ?: ""
                            reply(
                                process, id,
                                """"result":{"changes":{"$uri":[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":7}},"newText":"$newName"}]}}""",
                            )
                        }
                        else -> Unit
                    }
                }
            } catch (_: Exception) {
                // Streams closed by teardown; the thread just ends.
            }
        }
    }

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var service: FakeWorkspaceService
    private lateinit var settings: FakeSettingsRepository
    private lateinit var projectDao: FakeProjectDao
    private lateinit var tabDao: FakeEditorTabDao
    private lateinit var scriptedFactory: ScriptedLspProcessFactory

    private val project = ProjectEntity(
        id = "p1", name = "Test", rootPath = "/fake/Test", createdAtMs = 0, lastOpenedAtMs = 0,
    )
    private val tab = EditorTabEntity(
        id = "p1:main.py", projectId = "p1", filePath = "main.py", isActive = true,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        service = FakeWorkspaceService()
        settings = FakeSettingsRepository(AppSettings(currentProjectId = "p1", autoSave = false))
        projectDao = FakeProjectDao()
        projectDao.seed(listOf(project))
        tabDao = FakeEditorTabDao()
        tabDao.seed(listOf(tab))
        service.files["main.py"] = "pri"
        scriptedFactory = ScriptedLspProcessFactory()
    }

    @After
    fun tearDown() {
        scriptedFactory.closeAll()
        Dispatchers.resetMain()
    }

    private fun createVm(factory: LspProcessFactory) =
        EditorViewModel(
            projectDao, tabDao, settings, service, EditorNavigation(),
            FakeCodeFormatter(), factory,
        )

    /**
     * The server runs on Dispatchers.IO (real threads), so virtual
     * time cannot wait for it — poll in real time.
     */
    private fun waitForReal(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }

    @Test
    fun `lspCompletion returns server labels filtered by prefix`() =
        runTest(testDispatcher) {
            val vm = createVm(scriptedFactory)
            advanceUntilIdle()
            assertEquals("pri", vm.text.value)
            assertTrue(
                "server should start, status is ${vm.lspStatus.value}",
                waitForReal { vm.lspStatus.value == "Pyright running" },
            )

            // The cursor is after "prin" (line 0, column 4).
            vm.onSoraTextChanged("prin", 1, 5, 4)
            // lspCompletion's 15 s request timeout must run
            // on real time: called on the test dispatcher it
            // is virtual time, and under load it fires before
            // the real scripted server answers — flaked gate 4
            // (expected [print, println], got null).
            val labels = withContext(Dispatchers.IO) { vm.lspCompletion(0, 4, "prin") }
            assertEquals(listOf("print", "println"), labels)
            val none = withContext(Dispatchers.IO) { vm.lspCompletion(0, 4, "xyz") }
            assertEquals(emptyList<String>(), none)
        }

    @Test
    fun `requestCompletion emits RequireCompletion for the editor`() =
        runTest(testDispatcher) {
            val vm = createVm(scriptedFactory)
            advanceUntilIdle()
            // Subscribe first: the command flow has no replay, so
            // a collector that starts after the emit sees nothing.
            val commands = mutableListOf<SoraCommand>()
            val collectJob = launch { vm.editorCommands.collect { commands += it } }
            advanceUntilIdle()
            vm.requestCompletion()
            advanceUntilIdle()
            assertEquals(listOf(SoraCommand.RequireCompletion), commands)
            collectJob.cancel()
        }

    @Test
    fun `hover shows the server text and rename edits every occurrence`() =
        runTest(testDispatcher) {
            val vm = createVm(scriptedFactory)
            advanceUntilIdle()
            assertTrue(waitForReal { vm.lspStatus.value == "Pyright running" })
            // The user accepted "println" (as Sora's window would
            // insert it); the cursor is at its end.
            vm.onSoraTextChanged("println", 1, 8, 7)

            vm.requestHover()
            assertTrue(
                "hover should arrive, got ${vm.hoverText.value}",
                waitForReal { vm.hoverText.value == "(function) def print(...)" },
            )
            vm.clearHover()
            assertNull(vm.hoverText.value)

            vm.requestRename()
            assertEquals("println", vm.renameWord.value)
            vm.renameSymbol("greet")
            // Wait for the notice: it is the last thing
            // applyRenameEdits sets, so observing the text alone
            // can catch the rename mid-flight (text set, notice
            // not yet) — that flaked the full-suite run.
            assertTrue(
                "rename should apply, text is ${vm.text.value}, notice is ${vm.notice.value}",
                waitForReal { vm.notice.value == "Renamed println to greet in 1 file." },
            )
            assertEquals("greet", vm.text.value)
        }

    @Test
    fun `lspCompletion with no server returns null`() = runTest(testDispatcher) {
        val vm = createVm(FakeLspProcessFactory())
        advanceUntilIdle()
        assertEquals("pri", vm.text.value)
        assertNull(vm.lspCompletion(0, 4, "prin"))
        vm.requestCompletion() // No crash, no server to ask.
        assertNull(vm.error.value)
    }

    @Test
    fun `hover with no server reports an honest error`() = runTest(testDispatcher) {
        val vm = createVm(FakeLspProcessFactory())
        advanceUntilIdle()
        vm.requestHover()
        assertEquals("No language server running for this file.", vm.error.value)
    }

    @Test
    fun `rename with no word under the cursor reports an error`() = runTest(testDispatcher) {
        val vm = createVm(FakeLspProcessFactory())
        advanceUntilIdle()
        vm.onSoraTextChanged("a  b", 1, 3, 2)
        vm.requestRename()
        assertEquals("No symbol under the cursor.", vm.error.value)
        assertNull(vm.renameWord.value)
    }

    @Test
    fun `rename with an invalid name keeps the dialog open`() = runTest(testDispatcher) {
        val vm = createVm(FakeLspProcessFactory())
        advanceUntilIdle()
        vm.onSoraTextChanged("prin", 1, 5, 4)
        vm.requestRename()
        assertEquals("prin", vm.renameWord.value)
        vm.renameSymbol("1bad")
        assertEquals("That is not a valid name.", vm.error.value)
        assertEquals("prin", vm.renameWord.value)
    }
}
