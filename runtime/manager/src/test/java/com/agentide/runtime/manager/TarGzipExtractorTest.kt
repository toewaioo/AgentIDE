package com.agentide.runtime.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

/**
 * Regression tests for TarGzipExtractor.
 *
 * v0.4.1: the Ubuntu rootfs has 3,413 PAX extended headers ('x'
 * entries with real data). The old extractor skipped only `size`
 * bytes for them and not the 512-byte block padding, so the very
 * first PAX header misaligned the stream — the next header parsed
 * as a file entry with an empty name and `outputStream()` on the
 * target directory failed EISDIR on Ko's phone.
 */
class TarGzipExtractorTest {

    @Test
    fun `pax header before a file extracts the file`() {
        val archive = buildTarGz(
            paxHeader("./PaxHeaders/a.txt", "30 mtime=1713796108.123456789\n"),
            file("a.txt", "hello".toByteArray()),
            dir("sub/"),
            file("sub/b.txt", "world".toByteArray()),
        )
        val target = java.nio.file.Files.createTempDirectory("tar-test").toFile().apply { deleteOnExit() }
        TarGzipExtractor.extract(ByteArrayInputStream(archive), target)
        assertEquals("hello", File(target, "a.txt").readText())
        assertEquals("world", File(target, "sub/b.txt").readText())
        assertTrue(File(target, "sub").isDirectory)
    }

    @Test
    fun `hardlink entry extracts via copy fallback on the JVM`() {
        // On the JVM (unit tests) android.system.Os.link is a stub
        // and throws, so the extractor's copy fallback runs — that
        // path is exactly what this asserts.
        val archive = buildTarGz(
            file("real.txt", "data".toByteArray()),
            hardlink("hard.txt", "real.txt"),
        )
        val target = java.nio.file.Files.createTempDirectory("tar-test").toFile().apply { deleteOnExit() }
        TarGzipExtractor.extract(ByteArrayInputStream(archive), target)
        assertEquals("data", File(target, "hard.txt").readText())
    }

    // NOTE: symlink entries are not asserted here — Os.symlink is
    // an Android stub on the JVM and throws in unit tests. The
    // symlink branch is covered by the real rootfs extraction on
    // device (194 symlinks in ubuntu-base).

    // ------------------------------------------------------------------
    // Minimal tar.gz builder (headers only; the extractor does not
    // verify checksums, so the checksum field is left blank).
    // ------------------------------------------------------------------

    private fun buildTarGz(vararg entries: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            for (entry in entries) gz.write(entry)
            gz.write(ByteArray(1024)) // end-of-archive zero blocks
        }
        return out.toByteArray()
    }

    private fun header(name: String, size: Long, typeflag: Char, linkName: String = ""): ByteArray {
        val h = ByteArray(512)
        putString(h, 0, 100, name)
        putString(h, 100, 8, "0000644\u0000")
        putString(h, 108, 8, "0000000\u0000")
        putString(h, 116, 8, "0000000\u0000")
        putString(h, 124, 12, "%011o\u0000".format(size))
        putString(h, 136, 12, "00000000000\u0000")
        // checksum field (148, 8): spaces — not verified by the reader.
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        h[156] = typeflag.code.toByte()
        putString(h, 157, 100, linkName)
        putString(h, 257, 6, "ustar\u0000")
        putString(h, 263, 2, "00")
        return h
    }

    private fun dataBlock(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(data)
        val padding = (512 - data.size % 512) % 512
        out.write(ByteArray(padding))
        return out.toByteArray()
    }

    private fun paxHeader(name: String, record: String): ByteArray {
        val data = record.toByteArray(Charsets.UTF_8)
        return header(name, data.size.toLong(), 'x') + dataBlock(data)
    }

    private fun file(name: String, content: ByteArray): ByteArray =
        header(name, content.size.toLong(), '0') + dataBlock(content)

    private fun dir(name: String): ByteArray = header(name, 0, '5')

    private fun hardlink(name: String, target: String): ByteArray =
        header(name, 0, '1', target)

    private fun putString(buf: ByteArray, offset: Int, length: Int, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val n = minOf(bytes.size, length)
        bytes.copyInto(buf, offset, 0, n)
    }
}
