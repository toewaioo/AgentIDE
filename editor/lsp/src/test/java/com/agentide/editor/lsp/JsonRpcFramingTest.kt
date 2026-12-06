package com.agentide.editor.lsp

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JsonRpcFramingTest {

    @Test
    fun `encode prefixes a Content-Length header in bytes`() {
        val body = """{"jsonrpc":"2.0","id":1,"method":"initialize"}"""
        val encoded = JsonRpcFraming.encode(body)
        val expectedHeader = "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n\r\n"
        assertEquals(expectedHeader, encoded.decodeToString().substring(0, expectedHeader.length))
        assertEquals(body, encoded.decodeToString().substring(expectedHeader.length))
    }

    @Test
    fun `encode counts bytes not characters for multibyte bodies`() {
        val body = """{"message":"héllo"}""" // é is 2 bytes in UTF-8
        val encoded = JsonRpcFraming.encode(body)
        val header = encoded.decodeToString().substringBefore("\r\n\r\n")
        assertEquals("Content-Length: ${body.toByteArray(Charsets.UTF_8).size}", header)
        assertArrayEquals(body.toByteArray(Charsets.UTF_8), encoded.copyOfRange(header.length + 4, encoded.size))
    }

    @Test
    fun `readMessage decodes what encode produced`() {
        val body = """{"jsonrpc":"2.0","result":{}}"""
        val decoded = JsonRpcFraming.readMessage(ByteArrayInputStream(JsonRpcFraming.encode(body)))
        assertEquals(body, decoded)
    }

    @Test
    fun `readMessage reads two back-to-back messages in order`() {
        val first = """{"id":1}"""
        val second = """{"id":2}"""
        val input = ByteArrayInputStream(JsonRpcFraming.encode(first) + JsonRpcFraming.encode(second))
        assertEquals(first, JsonRpcFraming.readMessage(input))
        assertEquals(second, JsonRpcFraming.readMessage(input))
        assertNull(JsonRpcFraming.readMessage(input))
    }

    @Test
    fun `readMessage returns null on clean EOF`() {
        assertNull(JsonRpcFraming.readMessage(ByteArrayInputStream(ByteArray(0))))
    }

    @Test(expected = IOException::class)
    fun `readMessage rejects a message without Content-Length`() {
        val raw = "Content-Type: application/json\r\n\r\n{}".toByteArray(Charsets.US_ASCII)
        JsonRpcFraming.readMessage(ByteArrayInputStream(raw))
    }

    @Test(expected = IOException::class)
    fun `readMessage rejects a truncated body`() {
        val raw = "Content-Length: 100\r\n\r\n{}".toByteArray(Charsets.US_ASCII)
        JsonRpcFraming.readMessage(ByteArrayInputStream(raw))
    }
}
