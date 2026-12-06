package com.agentide.editor.lsp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * LSP Content-Length framing (Phase 11).
 *
 * Every JSON-RPC message on stdio is framed as:
 *   Content-Length: <bytes>\r\n\r\n<utf-8 json body>
 * Headers are ASCII; the body length is in bytes, not characters.
 * This object is pure I/O framing with no client state, so unit tests
 * can round-trip messages through it without a server.
 */
object JsonRpcFraming {

    private val HEADER_TERMINATOR = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())

    /** Encodes [bodyJson] as one framed message. */
    fun encode(bodyJson: String): ByteArray {
        val body = bodyJson.toByteArray(Charsets.UTF_8)
        val header = "Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
        return header + body
    }

    /**
     * Reads exactly one framed message from [input] and returns its body
     * as a UTF-8 string.
     *
     * Returns null only on a clean EOF before any header byte (the
     * server exited). Throws [IOException] on EOF mid-message, on a
     * missing/invalid Content-Length header, or on any other framing
     * error — a truncated stream is never silently treated as a message.
     */
    @Throws(IOException::class)
    fun readMessage(input: InputStream): String? {
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        var sawAnyByte = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                if (!sawAnyByte) return null
                throw IOException("EOF while reading LSP message header.")
            }
            sawAnyByte = true
            headerBytes.write(b)
            matched = if (b == HEADER_TERMINATOR[matched].toInt()) {
                matched + 1
            } else if (b == HEADER_TERMINATOR[0].toInt()) {
                1
            } else {
                0
            }
            if (matched == HEADER_TERMINATOR.size) break
        }
        val headerText = headerBytes.toString(Charsets.US_ASCII.name())
        val contentLength = headerText.lineSequence()
            .firstOrNull { it.trimStart().startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(":", "")
            ?.trim()
            ?.toIntOrNull()
            ?: throw IOException("LSP message is missing a valid Content-Length header.")
        if (contentLength < 0) throw IOException("LSP message has a negative Content-Length.")
        val body = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = input.read(body, read, contentLength - read)
            if (n == -1) throw IOException("EOF while reading LSP message body.")
            read += n
        }
        return body.toString(Charsets.UTF_8)
    }
}
