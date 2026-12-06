package com.agentide.runtime.manager

import android.system.Os
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Extracts a gzip-compressed ustar tar archive (the Ubuntu base
 * rootfs) into a target directory.
 *
 * Written by hand instead of using a tar library on purpose: the
 * rootfs is a plain ustar archive (verified 2026-11-29: 2,562
 * regular files, 655 dirs, 194 symlinks, 2 hardlinks, no device
 * nodes / fifos / sockets), and a ~150-line reader with no new
 * dependency is easier to audit than a library. Handles regular
 * files (with their Unix mode), directories, symlinks and
 * hardlinks, plus GNU longname ('L'/'K') records and the ustar
 * `prefix` field. Anything else (device nodes, fifos, sockets,
 * unknown types) is skipped — proot binds the host's /dev, /proc
 * and /sys into the guest, so the guest never needs its own
 * device nodes.
 *
 * Safety: every entry is resolved against the target directory's
 * canonical path and rejected if it escapes it (no `../` tricks);
 * symlinks are created verbatim (their targets are guest-relative
 * and resolved inside the guest by proot, so they are not
 * rewritten — that was the Termux-bootstrap failure mode).
 * [onProgress] reports compressed bytes read / total compressed
 * bytes; it is called on the calling thread.
 */
object TarGzipExtractor {

    /**
     * Extracts [input] (a .tar.gz stream) into [targetDir].
     * [totalCompressedBytes] is the size of the .tar.gz file for
     * progress reporting (0 = unknown, progress not reported).
     */
    fun extract(
        input: InputStream,
        targetDir: File,
        totalCompressedBytes: Long = 0L,
        onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
    ) {
        targetDir.mkdirs()
        val canonicalTarget = targetDir.canonicalPath
        val counting = CountingInputStream(input) { read ->
            if (totalCompressedBytes > 0) onProgress?.invoke(read, totalCompressedBytes)
        }
        // v0.17.0: GZIPInputStream's default buffer is 512 bytes,
        // which feeds the inflater in tiny chunks — ~60k inflate
        // calls for a 30 MB rootfs. A 64 KiB buffer feeds it in
        // large chunks instead; file writes are buffered the same
        // way. Both are safe, behaviour-preserving speedups for
        // the extract stage (Ko: the install is very slow).
        GZIPInputStream(counting, 64 * 1024).use { gz ->
            var pendingLongName: String? = null
            var pendingLongLink: String? = null
            while (true) {
                val header = ByteArray(512)
                if (!readFully(gz, header)) break // EOF at a block boundary
                if (header.all { it == 0.toByte() }) break // end-of-archive marker
                val name = pendingLongName ?: readName(header)
                val linkName = pendingLongLink ?: readLinkName(header)
                pendingLongName = null
                pendingLongLink = null
                val size = parseOctal(header, 124, 12)
                val mode = parseOctal(header, 100, 8)
                val typeflag = header[156].toInt().toChar()
                when (typeflag) {
                    'L', 'K' -> {
                        // GNU long name/link: the data block IS the name.
                        val text = readDataAsString(gz, size)
                        if (typeflag == 'L') pendingLongName = text else pendingLongLink = text
                    }
                    '0', '\u0000' -> {
                        // Defensive: a zeroed header (empty name) only
                        // happens on a misaligned stream — fail with a
                        // clear message instead of the raw EISDIR from
                        // opening the target directory as a file.
                        if (name.isEmpty()) {
                            throw IOException(
                                "Tar stream misaligned: file entry with empty name"
                            )
                        }
                        val file = resolve(canonicalTarget, name)
                        if (file.isDirectory) {
                            throw IOException(
                                "Tar entry is a directory but marked as a file: $name"
                            )
                        }
                        file.parentFile?.mkdirs()
                        file.outputStream().buffered(64 * 1024).use { out ->
                            copyExact(gz, out, size)
                        }
                        skipPadding(gz, size)
                        applyMode(file, mode)
                    }
                    '5' -> {
                        resolve(canonicalTarget, name).mkdirs()
                        // Directories carry no data, but skip any just
                        // in case so a future archive cannot misalign
                        // the stream (see the 'x' bug below).
                        skipData(gz, size)
                    }
                    '2' -> {
                        val link = resolve(canonicalTarget, name)
                        link.parentFile?.mkdirs()
                        if (link.exists() || isSymlink(link)) link.delete()
                        Os.symlink(linkName, link.absolutePath)
                        skipData(gz, size)
                    }
                    '1' -> {
                        // Hard link: linkname is the archive-internal
                        // path of the file already extracted.
                        val link = resolve(canonicalTarget, name)
                        val existing = resolve(canonicalTarget, linkName)
                        link.parentFile?.mkdirs()
                        try {
                            Os.link(existing.absolutePath, link.absolutePath)
                        } catch (_: Exception) {
                            // Target not extracted yet (out-of-order
                            // archive) or filesystem refused: copy.
                            if (existing.isFile) existing.copyTo(link, overwrite = true)
                        }
                        skipData(gz, size)
                    }
                    else -> {
                        // PAX extended headers ('x'/'g'), device
                        // nodes, fifos, sockets, …: skip the data.
                        // NOTE (v0.4.1 bug): this MUST skip the
                        // 512-byte block padding too. The old code
                        // skipped only `size` bytes, so after the
                        // first PAX header (3413 of them in the
                        // Ubuntu rootfs) the next header read was
                        // misaligned, parsed as a file entry with
                        // an empty name, and `outputStream()` on
                        // the target directory failed EISDIR.
                        skipData(gz, size)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Header parsing
    // ------------------------------------------------------------------

    private fun readName(header: ByteArray): String {
        val prefix = readString(header, 345, 155)
        val name = readString(header, 0, 100)
        return if (prefix.isNotEmpty()) "$prefix/$name" else name
    }

    private fun readLinkName(header: ByteArray): String = readString(header, 157, 100)

    private fun readString(header: ByteArray, offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    /** Octal ASCII field; returns 0 for a blank/malformed field. */
    private fun parseOctal(header: ByteArray, offset: Int, length: Int): Long {
        val text = readString(header, offset, length).trim()
        if (text.isEmpty()) return 0L
        // GNU tar can store base-256 sizes (high bit set); the
        // ubuntu-base archive uses plain octal, so reject others.
        return text.toLongOrNull(8) ?: 0L
    }

    // ------------------------------------------------------------------
    // Entry handling
    // ------------------------------------------------------------------

    /** Resolves [entryName] under [canonicalTarget], rejecting escapes. */
    private fun resolve(canonicalTarget: String, entryName: String): File {
        val target = File(canonicalTarget, entryName)
        val canonical = target.canonicalPath
        if (canonical != canonicalTarget && !canonical.startsWith("$canonicalTarget/")) {
            throw IOException("Tar entry escapes the target directory: $entryName")
        }
        return File(canonical)
    }

    private fun applyMode(file: File, mode: Long) {
        if (mode == 0L) return
        try {
            Os.chmod(file.absolutePath, (mode and 0x1FF).toInt())
        } catch (_: Exception) {
            // Best effort: a missing +x is caught by the health check.
        }
    }

    private fun isSymlink(file: File): Boolean = try {
        val stat = Os.lstat(file.absolutePath)
        (stat.st_mode and 0xF000) == 0xA000 // S_IFLNK
    } catch (_: Exception) {
        false
    }

    // ------------------------------------------------------------------
    // Stream helpers
    // ------------------------------------------------------------------

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val n = input.read(buffer, offset, buffer.size - offset)
            if (n < 0) {
                if (offset == 0) return false // clean EOF at a block boundary
                throw IOException("Truncated tar header")
            }
            offset += n
        }
        return true
    }

    private fun readDataAsString(input: InputStream, size: Long): String {
        val bytes = ByteArray(size.toInt())
        var offset = 0
        while (offset < bytes.size) {
            val n = input.read(bytes, offset, bytes.size - offset)
            if (n < 0) break
            offset += n
        }
        skipPadding(input, size)
        return String(bytes, 0, offset, Charsets.UTF_8).trimEnd('\u0000')
    }

    private fun copyExact(input: InputStream, output: java.io.OutputStream, size: Long) {
        val buffer = ByteArray(64 * 1024)
        var remaining = size
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n < 0) throw IOException("Unexpected end of tar stream")
            output.write(buffer, 0, n)
            remaining -= n
        }
    }

    private fun skipPadding(input: InputStream, size: Long) {
        val padding = (512 - size % 512) % 512
        skipExact(input, padding)
    }

    /** Skips an entry's data block including its 512-byte padding. */
    private fun skipData(input: InputStream, size: Long) {
        skipExact(input, size)
        skipPadding(input, size)
    }

    private fun skipExact(input: InputStream, bytes: Long) {
        var remaining = bytes
        val buffer = ByteArray(8192)
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n < 0) return
            remaining -= n
        }
    }

    /** Counts compressed bytes read (for progress reporting). */
    private class CountingInputStream(
        private val wrapped: InputStream,
        private val onRead: (Long) -> Unit,
    ) : InputStream() {
        private var total = 0L
        override fun read(): Int {
            val n = wrapped.read()
            if (n >= 0) {
                total++
                onRead(total)
            }
            return n
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = wrapped.read(b, off, len)
            if (n > 0) {
                total += n
                onRead(total)
            }
            return n
        }

        override fun close() = wrapped.close()
    }
}
