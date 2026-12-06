package com.agentide.terminal.pty

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Real [PtySession] over [PtyNative] (Phase 6).
 *
 * A reader coroutine on Dispatchers.IO blocks in [PtyNative.readOutput]
 * and decodes the byte stream incrementally (a multi-byte UTF-8
 * sequence split across reads is reassembled, not mangled). Output
 * is a hot [MutableSharedFlow]: late collectors see only new output,
 * which matches a terminal — scrollback lives in xterm.js, not here.
 *
 * Created through [TerminalSessionManager]; [close] is idempotent
 * and kills the whole process group via the native layer.
 */
class PtySessionImpl internal constructor(
    override val id: String,
    override val pid: Int,
    initialSize: TerminalSize,
) : PtySession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outputFlow = MutableSharedFlow<PtyOutput>(extraBufferCapacity = 64)
    private val readerJob: Job
    private var closed = false

    override val output: Flow<PtyOutput> = outputFlow.asSharedFlow()

    init {
        readerJob = scope.launch {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            val byteBuffer = ByteBuffer.allocate(READ_CHUNK_BYTES)
            val charBuffer = CharBuffer.allocate(READ_CHUNK_BYTES)
            val byteArray = ByteArray(READ_CHUNK_BYTES)
            while (isActive) {
                val n = withContext(Dispatchers.IO) {
                    PtyNative.readOutput(pid, byteArray, byteArray.size)
                }
                if (n <= 0) break // 0 = EOF (child exited), negative = fd error.
                byteBuffer.clear()
                byteBuffer.put(byteArray, 0, n)
                byteBuffer.flip()
                while (byteBuffer.hasRemaining()) {
                    charBuffer.clear()
                    decoder.decode(byteBuffer, charBuffer, false)
                    charBuffer.flip()
                    if (charBuffer.hasRemaining()) {
                        outputFlow.emit(PtyOutput(id, charBuffer.toString()))
                    }
                }
            }
            // Flush any trailing partial sequence, then complete.
            charBuffer.clear()
            decoder.decode(ByteBuffer.allocate(0), charBuffer, true)
            decoder.flush(charBuffer)
            charBuffer.flip()
            if (charBuffer.hasRemaining()) {
                outputFlow.emit(PtyOutput(id, charBuffer.toString()))
            }
        }
    }

    override suspend fun writeInput(data: ByteArray) {
        withContext(Dispatchers.IO) {
            PtyNative.writeInput(pid, data, data.size)
        }
    }

    override suspend fun resize(size: TerminalSize) {
        withContext(Dispatchers.IO) {
            PtyNative.resize(pid, size.cols, size.rows)
        }
    }

    override suspend fun sendSignal(signal: Int) {
        withContext(Dispatchers.IO) {
            PtyNative.sendSignalToGroup(pid, signal)
        }
    }

    override suspend fun close() {
        if (closed) return
        closed = true
        readerJob.cancel()
        withContext(Dispatchers.IO) {
            PtyNative.closeSession(pid)
        }
        scope.cancel()
    }

    override fun isAlive(): Boolean = PtyNative.pollExit(pid) == -1

    companion object {
        private const val READ_CHUNK_BYTES = 8192
    }
}
