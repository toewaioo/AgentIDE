package com.agentide.editor.lsp

import com.agentide.core.common.Result
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the real [LspClient] JSON-RPC logic against an in-memory fake
 * server over piped streams — no real language server, no device.
 * The fake server speaks genuine Content-Length framed JSON-RPC: it
 * answers `initialize` and then publishes one diagnostic.
 */
class LspClientHandshakeTest {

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

    /** Fake server: answer initialize, consume `initialized`, publish one diagnostic. */
    private fun startFakeServer(process: FakeLspProcess, uri: String): Thread = thread {
        try {
            // 1. Read the initialize request and answer it.
            val initBody = JsonRpcFraming.readMessage(process.serverInbox) ?: return@thread
            val initJson = json.parseToJsonElement(initBody).jsonObject
            assertEquals("initialize", initJson["method"]?.jsonPrimitive?.content)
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
            // 2. Consume the `initialized` notification the client sends next.
            JsonRpcFraming.readMessage(process.serverInbox)
            // 3. Publish one diagnostic for the document.
            val notification: JsonObject = buildJsonObject {
                put("jsonrpc", JsonPrimitive("2.0"))
                put("method", JsonPrimitive("textDocument/publishDiagnostics"))
                put("params", buildJsonObject {
                    put("uri", JsonPrimitive(uri))
                    put("diagnostics", kotlinx.serialization.json.buildJsonArray {
                        add(buildJsonObject {
                            put("range", buildJsonObject {
                                put("start", buildJsonObject {
                                    put("line", JsonPrimitive(4))
                                    put("character", JsonPrimitive(2))
                                })
                                put("end", buildJsonObject {
                                    put("line", JsonPrimitive(4))
                                    put("character", JsonPrimitive(9))
                                })
                            })
                            put("severity", JsonPrimitive(1))
                            put("message", JsonPrimitive("Undefined variable 'x'"))
                            put("source", JsonPrimitive("pyright"))
                        })
                    })
                })
            }
            process.serverOut.write(JsonRpcFraming.encode(json.encodeToString(JsonObject.serializer(), notification)))
            process.serverOut.flush()
            // 4. Drain any further client messages until the test closes the process.
            while (JsonRpcFraming.readMessage(process.serverInbox) != null) {
                // No-op: the client sends nothing else in this test.
            }
        } catch (_: Exception) {
            // Streams closed by the test teardown; the thread just ends.
        }
    }

    @Test
    fun `initialize handshake succeeds and publishDiagnostics updates the flow`() = runBlocking {
        val uri = "file:///tmp/main.py"
        val process = fakeProcess()
        val serverThread = startFakeServer(process, uri)
        val client = LspClient(process)
        try {
            val result = client.initialize("file:///tmp")
            assertTrue("initialize should succeed, got $result", result is Result.Success)

            val diagnostics = withTimeoutOrNull(5_000) {
                client.diagnostics.first { it.containsKey(uri) }
            }
            assertTrue("diagnostics flow never received the published diagnostic", diagnostics != null)
            val list = diagnostics!!.getValue(uri)
            assertEquals(1, list.size)
            assertEquals(LspDiagnosticSeverity.ERROR, list[0].severity)
            assertEquals("Undefined variable 'x'", list[0].message)
            assertEquals("pyright", list[0].source)
            assertEquals(4, list[0].range.start.line)
            assertEquals(2, list[0].range.start.character)
        } finally {
            client.close()
            serverThread.join(2_000)
        }
    }
}
