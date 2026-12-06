package com.agentide.feature.git

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.filesystem.FileChangeEvent
import com.agentide.core.filesystem.FileEntry
import com.agentide.core.filesystem.FileStat
import com.agentide.core.filesystem.WorkspaceService
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [WorkspaceService] fake: only stat/readText are wired; the rest fail as "not used". */
private class FakeCountingService(
    val contents: MutableMap<String, String> = mutableMapOf(),
    val sizes: MutableMap<String, Long> = mutableMapOf(),
) : WorkspaceService {
    val readCalls = mutableListOf<String>()
    override suspend fun stat(projectRoot: File, relativePath: String): Result<FileStat> {
        val size = sizes[relativePath] ?: contents[relativePath]?.length?.toLong()
            ?: return Result.Failure(AppError.NotFound("Not found: $relativePath"))
        return Result.Success(FileStat(size, 0))
    }
    override suspend fun readText(projectRoot: File, relativePath: String): Result<String> {
        readCalls += relativePath
        return contents[relativePath]?.let { Result.Success(it) }
            ?: Result.Failure(AppError.NotFound("Not found: $relativePath"))
    }
    override fun observeChanges(projectRoot: File): Flow<FileChangeEvent> = flowOf()
    override suspend fun listDirectory(projectRoot: File, relativePath: String): Result<List<FileEntry>> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun createFile(projectRoot: File, relativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun createDirectory(projectRoot: File, relativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun rename(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun delete(projectRoot: File, relativePath: String, recursive: Boolean): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun copy(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun move(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun writeText(projectRoot: File, relativePath: String, content: String): Result<Unit> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun readBytes(projectRoot: File, relativePath: String): Result<ByteArray> =
        Result.Failure(AppError.Unknown("not used in tests"))
    override suspend fun searchByName(projectRoot: File, query: String): Result<List<FileEntry>> =
        Result.Failure(AppError.Unknown("not used in tests"))
}

class DiffStatsHelperTest {

    @Test
    fun `untracked files count lines, empty counts zero, oversize is skipped`() = runTest {
        val service = FakeCountingService(
            contents = mutableMapOf("a.kt" to "x\ny\nz", "empty.kt" to ""),
            sizes = mutableMapOf("big.kt" to 2_000_000L),
        )
        val cache = mutableMapOf<String, Pair<FileStat, Int>>()
        val out = countUntrackedLines(
            service, File("/fake/Test"), setOf("a.kt", "empty.kt", "big.kt"), cache,
        )
        assertEquals(mapOf("a.kt" to DiffStat(3, 0)), out)
        assertTrue("oversize file must not be read", "big.kt" !in service.readCalls)
        assertTrue("empty file is cached as zero", cache.containsKey("empty.kt"))
    }

    @Test
    fun `unchanged files are not re-read, changed files are`() = runTest {
        val service = FakeCountingService(contents = mutableMapOf("a.kt" to "x\ny"))
        val cache = mutableMapOf<String, Pair<FileStat, Int>>()
        val root = File("/fake/Test")
        countUntrackedLines(service, root, setOf("a.kt"), cache)
        assertEquals(listOf("a.kt"), service.readCalls)
        countUntrackedLines(service, root, setOf("a.kt"), cache)
        assertEquals("second call must use the cache", listOf("a.kt"), service.readCalls)
        service.contents["a.kt"] = "x\ny\nz\nw"
        countUntrackedLines(service, root, setOf("a.kt"), cache)
        assertEquals("changed content must re-read", listOf("a.kt", "a.kt"), service.readCalls)
    }

    @Test
    fun `cache is pruned to the untracked set`() = runTest {
        val service = FakeCountingService(contents = mutableMapOf("a.kt" to "x", "b.kt" to "y"))
        val cache = mutableMapOf<String, Pair<FileStat, Int>>()
        val root = File("/fake/Test")
        countUntrackedLines(service, root, setOf("a.kt", "b.kt"), cache)
        assertEquals(setOf("a.kt", "b.kt"), cache.keys)
        countUntrackedLines(service, root, setOf("a.kt"), cache)
        assertEquals(setOf("a.kt"), cache.keys)
    }
}
