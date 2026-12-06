package com.agentide.editor.lsp

import com.agentide.core.common.Result
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the real [LspClient] completion / hover / rename parsing
 * against an in-memory fake server over piped streams — no real
 * language server, no device. The fake server answers `initialize`
 * and then serves canned answers per method from the test's script.
 */
class LspClientCompletionTest {

    private val json = Json { ignoreUnknownKeys = true }

    /** In-memory stand-in for a server process, built from two pipes. */
    private class FakeLspProcess(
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

    private fun fakeProcess(): FakeLspProcess {
        val serverInbox = PipedInputStream(65_536)
        val clientStdout = PipedInputStream(65_536)
        val serverOut = PipedOutputStream(clientStdout)
        return FakeLspProcess(serverInbox, clientStdout, serverOut)
    }

    /**
     * Fake server: answer `initialize`, consume `initialized`, then
     * answer every request with [script][method] (a full response
     * body — usually `{"result": …}`, or `{"error": …}` to simulate
     * an unsupported method). Notifications get no reply.
     */
    private fun startFakeServer(
        process: FakeLspProcess,
        script: Map<String, (JsonObject) -> JsonObject>,
    ): Thread = thread {
        try {
            val initBody = JsonRpcFraming.readMessage(process.serverInbox) ?: return@thread
            val initJson = json.parseToJsonElement(initBody).jsonObject
            val id = initJson["id"]?.jsonPrimitive?.int ?: 0
            val response: JsonObject = buildJsonObject {
                put("jsonrpc", JsonPrimitive("2.0"))
                put("id", JsonPrimitive(id))
                put("result", buildJsonObject {
                    put("capabilities", buildJsonObject {})
                })
            }
            process.serverOut.write(JsonRpcFraming.encode(json.encodeToString(JsonObject.serializer(), response)))
            process.serverOut.flush()
            JsonRpcFraming.readMessage(process.serverInbox) // `initialized`
            while (true) {
                val body = JsonRpcFraming.readMessage(process.serverInbox) ?: return@thread
                val message = json.parseToJsonElement(body).jsonObject
                val requestId = message["id"]?.jsonPrimitive?.int ?: continue // notification
                val method = message["method"]?.jsonPrimitive?.content ?: continue
                val handler = script[method] ?: continue
                val replyBody = handler(message["params"]?.jsonObject ?: buildJsonObject {})
                val reply: JsonObject = buildJsonObject {
                    put("jsonrpc", JsonPrimitive("2.0"))
                    put("id", JsonPrimitive(requestId))
                    replyBody.entries.forEach { (key, value) -> put(key, value) }
                }
                process.serverOut.write(JsonRpcFraming.encode(json.encodeToString(JsonObject.serializer(), reply)))
                process.serverOut.flush()
            }
        } catch (_: Exception) {
            // Streams closed by the test teardown; the thread just ends.
        }
    }

    private fun resultBody(result: JsonElement): JsonObject = buildJsonObject {
        put("result", result)
    }

    private fun errorBody(message: String): JsonObject = buildJsonObject {
        put("error", buildJsonObject {
            put("code", JsonPrimitive(-32601))
            put("message", JsonPrimitive(message))
        })
    }

    @Test
    fun `completion array form returns labels in order`() = runBlocking {
        val process = fakeProcess()
        val serverThread = startFakeServer(process, mapOf(
            "textDocument/completion" to { _ ->
                resultBody(buildJsonArray {
                    add(buildJsonObject { put("label", JsonPrimitive("print")) })
                    add(buildJsonObject { put("label", JsonPrimitive("println")) })
                    add(buildJsonObject { put("label", JsonPrimitive("printf")) })
                })
            },
        ))
        val client = LspClient(process)
        try {
            assertTrue(client.initialize("file:///tmp") is Result.Success)
            val result = client.completion("file:///tmp/main.py", 0, 3)
            assertTrue("completion should succeed, got $result", result is Result.Success)
            assertEquals(listOf("print", "println", "printf"), (result as Result.Success).value)
        } finally {
            client.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun `completion object form reads the items array`() = runBlocking {
        val process = fakeProcess()
        val serverThread = startFakeServer(process, mapOf(
            "textDocument/completion" to { _ ->
                resultBody(buildJsonObject {
                    put("isIncomplete", JsonPrimitive(false))
                    put("items", buildJsonArray {
                        add(buildJsonObject { put("label", JsonPrimitive("open")) })
                    })
                })
            },
        ))
        val client = LspClient(process)
        try {
            assertTrue(client.initialize("file:///tmp") is Result.Success)
            val result = client.completion("file:///tmp/main.py", 0, 2)
            assertEquals(listOf("open"), (result as Result.Success).value)
        } finally {
            client.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun `hover string contents come back as text`() = runBlocking {
        val process = fakeProcess()
        val serverThread = startFakeServer(process, mapOf(
            "textDocument/hover" to { _ ->
                resultBody(buildJsonObject {
                    put("contents", JsonPrimitive("(function) def print(...)"))
                })
            },
        ))
        val client = LspClient(process)
        try {
            assertTrue(client.initialize("file:///tmp") is Result.Success)
            val result = client.hover("file:///tmp/main.py", 0, 2)
            assertEquals("(function) def print(...)", (result as Result.Success).value)
        } finally {
            client.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun `hover null result means no information`() = runBlocking {
        val process = fakeProcess()
        val serverThread = startFakeServer(process, mapOf(
            "textDocument/hover" to { _ -> resultBody(JsonPrimitive(null as String?)) },
        ))
        val client = LspClient(process)
        try {
            assertTrue(client.initialize("file:///tmp") is Result.Success)
            val result = client.hover("file:///tmp/main.py", 0, 0)
            assertEquals(null, (result as Result.Success).value)
        } finally {
            client.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun `rename returns edits grouped by uri`() = runBlocking {
        val uri = "file:///tmp/main.py"
        val process = fakeProcess()
        val serverThread = startFakeServer(process, mapOf(
            "textDocument/rename" to { params ->
                assertEquals("newName", params["newName"]?.jsonPrimitive?.content)
                resultBody(buildJsonObject {
                    put("changes", buildJsonObject {
                        put(uri, buildJsonArray {
                            add(buildJsonObject {
                                put("range", buildJsonObject {
                                    put("start", buildJsonObject {
                                        put("line", JsonPrimitive(0))
                                        put("character", JsonPrimitive(0))
                                    })
                                    put("end", buildJsonObject {
                                        put("line", JsonPrimitive(0))
                                        put("character", JsonPrimitive(3))
                                    })
                                })
                                put("newText", JsonPrimitive("newName"))
                            })
                        })
                    })
                })
            },
        ))
        val client = LspClient(process)
        try {
            assertTrue(client.initialize("file:///tmp") is Result.Success)
            val result = client.rename(uri, 0, 1, "newName")
            assertTrue("rename should succeed, got $result", result is Result.Success)
            val edits = (result as Result.Success).value[uri]
            assertEquals(1, edits?.size)
            assertEquals("newName", edits?.first()?.newText)
            assertEquals(0, edits?.first()?.range?.start?.line)
            assertEquals(3, edits?.first()?.range?.end?.character)
        } finally {
            client.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun `server error on rename surfaces as failure, never invented edits`() = runBlocking {
        val process = fakeProcess()
        val serverThread = startFakeServer(process, mapOf(
            "textDocument/rename" to { _ -> errorBody("Method not found") },
        ))
        val client = LspClient(process)
        try {
            assertTrue(client.initialize("file:///tmp") is Result.Success)
            val result = client.rename("file:///tmp/main.php", 0, 1, "newName")
            assertTrue("rename should fail, got $result", result is Result.Failure)
        } finally {
            client.close()
            serverThread.join(2_000)
        }
    }
}
