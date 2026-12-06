package com.agentide.core.filesystem

import com.agentide.core.common.Result
import java.io.File
import kotlinx.coroutines.flow.Flow

/** A file or directory entry in the explorer. Git status is filled in by :feature:git. */
data class FileEntry(
    val name: String,
    /** Path relative to the project root, using '/' separators. */
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isHidden: Boolean,
    val gitStatus: GitFileStatus = GitFileStatus.UNTRACKED_UNKNOWN,
)

enum class GitFileStatus {
    UNTRACKED_UNKNOWN, CLEAN, MODIFIED, STAGED, ADDED, DELETED, IGNORED
}

/** Cheap file identity for the live-update poll (see [WorkspaceService.stat]). */
data class FileStat(val sizeBytes: Long, val lastModifiedMs: Long)

/** One filesystem change event, debounced by the implementation (Phase 4). */
data class FileChangeEvent(
    val relativePath: String,
    val kind: Kind,
) {
    enum class Kind { CREATED, MODIFIED, DELETED, RENAMED }
}

/**
 * Workspace / filesystem service.
 *
 * Phase 4: the real implementation is [WorkspaceServiceImpl] — real
 * `java.io.File` I/O on Dispatchers.IO, every path through
 * [PathValidator]. The implementation works on the runtime's
 * filesystem view (app-side `<filesDir>/projects`, symlinked into the
 * runtime home once installed) — never on arbitrary Android paths.
 * All operations are suspend functions on Dispatchers.IO; none of
 * them touches the main thread.
 */
interface WorkspaceService {

    /** Lists the direct children of [relativePath] ("" = project root). */
    suspend fun listDirectory(projectRoot: File, relativePath: String): Result<List<FileEntry>>

    suspend fun createFile(projectRoot: File, relativePath: String): Result<FileEntry>
    suspend fun createDirectory(projectRoot: File, relativePath: String): Result<FileEntry>
    suspend fun rename(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry>
    suspend fun delete(projectRoot: File, relativePath: String, recursive: Boolean): Result<Unit>
    suspend fun copy(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry>
    suspend fun move(projectRoot: File, fromRelativePath: String, toRelativePath: String): Result<FileEntry>

    suspend fun readText(projectRoot: File, relativePath: String): Result<String>
    suspend fun writeText(projectRoot: File, relativePath: String, content: String): Result<Unit>

    /**
     * Raw bytes of one file (v0.8.8): the editor's image viewer
     * loads pictures this way — text decoding would corrupt
     * them. Same path validation and failure modes as [readText].
     */
    suspend fun readBytes(projectRoot: File, relativePath: String): Result<ByteArray>

    /**
     * Cheap identity of one file — size + last-modified — for the
     * live-update poll (v0.8.3): the editor re-stats its open file
     * every couple of seconds, because the FileObserver stream
     * alone did not surface agent edits on Ko's phone (the agent
     * writes through the proot guest, and whatever inotify misses
     * the poll catches). A stat is one syscall; reading the whole
     * file every poll would not be.
     */
    suspend fun stat(projectRoot: File, relativePath: String): Result<FileStat>

    /** Case-insensitive substring search over file names; content search is a Phase 4 stretch goal. */
    suspend fun searchByName(projectRoot: File, query: String): Result<List<FileEntry>>

    /** Debounced stream of changes under [projectRoot]. */
    fun observeChanges(projectRoot: File): Flow<FileChangeEvent>
}
