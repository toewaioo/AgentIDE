package com.agentide.core.filesystem

import android.os.FileObserver
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext

/**
 * Real [WorkspaceService] implementation (Phase 4).
 *
 * Every operation works on real `java.io.File` I/O on
 * [Dispatchers.IO] and every path goes through [PathValidator] at the
 * time of use — `..` traversal and symlink escapes are rejected with
 * [AppError.InvalidPath], never sanitised. Nothing here invents files
 * or returns fake data: a failure is a [Result.Failure] naming the
 * cause, and a success means the filesystem operation actually ran.
 *
 * Scope note: this implementation works on the app-side project tree
 * (`<filesDir>/projects`, see [WorkspaceRoots]). The runtime shell
 * (Phase 5) sees the same tree through the runtime-home symlink, so
 * files written here are visible to the terminal and to OpenCode.
 */
class WorkspaceServiceImpl : WorkspaceService {

    override suspend fun listDirectory(
        projectRoot: File,
        relativePath: String,
    ): Result<List<FileEntry>> = withContext(Dispatchers.IO) {
        try {
            val dir = resolveOrFail(projectRoot, relativePath)
            if (!dir.exists()) return@withContext Result.Failure(AppError.NotFound("Directory not found: $relativePath"))
            if (!dir.isDirectory) return@withContext Result.Failure(AppError.InvalidPath("Not a directory: $relativePath"))
            val children = dir.listFiles() ?: emptyArray()
            Result.Success(
                children.map { toEntry(projectRoot, it) }
                    .sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() }),
            )
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun createFile(
        projectRoot: File,
        relativePath: String,
    ): Result<FileEntry> = withContext(Dispatchers.IO) {
        try {
            val file = resolveOrFail(projectRoot, relativePath)
            if (file.exists()) return@withContext Result.Failure(AppError.InvalidPath("Already exists: $relativePath"))
            val parent = file.parentFile
                ?: return@withContext Result.Failure(AppError.InvalidPath("No parent directory: $relativePath"))
            if (!parent.exists() && !parent.mkdirs()) {
                return@withContext Result.Failure(AppError.Unknown("Could not create parent directories for: $relativePath"))
            }
            if (!file.createNewFile()) {
                return@withContext Result.Failure(AppError.Unknown("Could not create file: $relativePath"))
            }
            Result.Success(toEntry(projectRoot, file))
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun createDirectory(
        projectRoot: File,
        relativePath: String,
    ): Result<FileEntry> = withContext(Dispatchers.IO) {
        try {
            val dir = resolveOrFail(projectRoot, relativePath)
            if (dir.exists()) return@withContext Result.Failure(AppError.InvalidPath("Already exists: $relativePath"))
            if (!dir.mkdirs()) {
                return@withContext Result.Failure(AppError.Unknown("Could not create directory: $relativePath"))
            }
            Result.Success(toEntry(projectRoot, dir))
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun rename(
        projectRoot: File,
        fromRelativePath: String,
        toRelativePath: String,
    ): Result<FileEntry> = withContext(Dispatchers.IO) {
        moveInternal(projectRoot, fromRelativePath, toRelativePath, copyFirst = false)
    }

    override suspend fun delete(
        projectRoot: File,
        relativePath: String,
        recursive: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val file = resolveOrFail(projectRoot, relativePath)
            if (!file.exists()) return@withContext Result.Failure(AppError.NotFound("Not found: $relativePath"))
            if (file.isDirectory && file.listFiles()?.isNotEmpty() == true && !recursive) {
                return@withContext Result.Failure(
                    AppError.InvalidPath("Directory is not empty: $relativePath (pass recursive=true)"),
                )
            }
            if (!file.deleteRecursively()) {
                return@withContext Result.Failure(AppError.Unknown("Could not delete: $relativePath"))
            }
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun copy(
        projectRoot: File,
        fromRelativePath: String,
        toRelativePath: String,
    ): Result<FileEntry> = withContext(Dispatchers.IO) {
        try {
            val source = resolveOrFail(projectRoot, fromRelativePath)
            val dest = resolveOrFail(projectRoot, toRelativePath)
            if (!source.exists()) return@withContext Result.Failure(AppError.NotFound("Not found: $fromRelativePath"))
            if (dest.exists()) return@withContext Result.Failure(AppError.InvalidPath("Already exists: $toRelativePath"))
            dest.parentFile?.let { if (!it.exists() && !it.mkdirs()) {
                return@withContext Result.Failure(AppError.Unknown("Could not create parent directories for: $toRelativePath"))
            } }
            if (!copyRecursively(source, dest)) {
                return@withContext Result.Failure(AppError.Unknown("Could not copy $fromRelativePath to $toRelativePath"))
            }
            Result.Success(toEntry(projectRoot, dest))
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun move(
        projectRoot: File,
        fromRelativePath: String,
        toRelativePath: String,
    ): Result<FileEntry> = withContext(Dispatchers.IO) {
        moveInternal(projectRoot, fromRelativePath, toRelativePath, copyFirst = true)
    }

    override suspend fun readText(
        projectRoot: File,
        relativePath: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val file = resolveOrFail(projectRoot, relativePath)
            if (!file.exists()) return@withContext Result.Failure(AppError.NotFound("Not found: $relativePath"))
            if (!file.isFile) return@withContext Result.Failure(AppError.InvalidPath("Not a file: $relativePath"))
            Result.Success(file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun readBytes(
        projectRoot: File,
        relativePath: String,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        try {
            val file = resolveOrFail(projectRoot, relativePath)
            if (!file.exists()) return@withContext Result.Failure(AppError.NotFound("Not found: $relativePath"))
            if (!file.isFile) return@withContext Result.Failure(AppError.InvalidPath("Not a file: $relativePath"))
            Result.Success(file.readBytes())
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun writeText(
        projectRoot: File,
        relativePath: String,
        content: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val file = resolveOrFail(projectRoot, relativePath)
            if (file.exists() && !file.isFile) {
                return@withContext Result.Failure(AppError.InvalidPath("Not a file: $relativePath"))
            }
            file.parentFile?.let { if (!it.exists() && !it.mkdirs()) {
                return@withContext Result.Failure(AppError.Unknown("Could not create parent directories for: $relativePath"))
            } }
            file.writeText(content, Charsets.UTF_8)
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun stat(
        projectRoot: File,
        relativePath: String,
    ): Result<FileStat> = withContext(Dispatchers.IO) {
        try {
            val file = resolveOrFail(projectRoot, relativePath)
            if (!file.exists()) return@withContext Result.Failure(AppError.NotFound("Not found: $relativePath"))
            if (!file.isFile) return@withContext Result.Failure(AppError.InvalidPath("Not a file: $relativePath"))
            Result.Success(FileStat(file.length(), file.lastModified()))
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    override suspend fun searchByName(
        projectRoot: File,
        query: String,
    ): Result<List<FileEntry>> = withContext(Dispatchers.IO) {
        try {
            val root = projectRoot.canonicalFile
            if (!root.exists()) return@withContext Result.Failure(AppError.NotFound("Project not found: ${projectRoot.path}"))
            val hits = mutableListOf<FileEntry>()
            root.walkTopDown()
                .onEnter { dir -> PathValidator.isAbsoluteInsideWorkspace(root, dir.path) }
                .forEach { file ->
                    if (hits.size >= SEARCH_RESULT_LIMIT) return@forEach
                    if (file != root && file.name.contains(query, ignoreCase = true)) {
                        hits += toEntry(projectRoot, file)
                    }
                }
            Result.Success(hits.sortedBy { it.relativePath.lowercase() })
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    /**
     * Debounced stream of changes under [projectRoot], backed by real
     * [FileObserver]s — one per directory, registered recursively, with
     * new subdirectories watched as they appear. Emits at most one
     * event per path per debounce window (300 ms).
     */
    override fun observeChanges(projectRoot: File): Flow<FileChangeEvent> =
        callbackFlow {
            val root = try {
                projectRoot.canonicalFile
            } catch (_: Exception) {
                close()
                return@callbackFlow
            }
            val observers = mutableListOf<FileObserver>()
            val lock = Any()

            fun watchDir(dir: File) {
                val observer = object : FileObserver(dir.path, ALL_EVENTS) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path == null) return
                        val child = File(dir, path)
                        val kind = when (event and ALL_EVENTS) {
                            CREATE, MOVED_TO -> FileChangeEvent.Kind.CREATED
                            DELETE, MOVED_FROM -> FileChangeEvent.Kind.DELETED
                            MODIFY, CLOSE_WRITE -> FileChangeEvent.Kind.MODIFIED
                            else -> return
                        }
                        val rel = try {
                            child.canonicalFile.relativeTo(root).path.replace(File.separatorChar, '/')
                        } catch (_: Exception) {
                            return
                        }
                        trySend(FileChangeEvent(rel, kind))
                        // Watch directories created after startup.
                        if (kind == FileChangeEvent.Kind.CREATED && child.isDirectory) {
                            synchronized(lock) { watchDir(child) }
                        }
                    }
                }
                observer.startWatching()
                synchronized(lock) { observers += observer }
            }

            // The walk registers one FileObserver per directory.
            // On a project with many folders that is real work,
            // and this block runs in the collector's context
            // (Main, from the ViewModels) — so it runs here on IO
            // instead. The first Editor entry used to pay for the
            // whole walk on the UI thread, which is why the first
            // Workspace → Editor switch stuttered while later ones
            // (warm, and with the same walk) felt fine.
            withContext(Dispatchers.IO) {
                root.walkTopDown()
                    .onEnter { dir -> dir.isDirectory && PathValidator.isAbsoluteInsideWorkspace(root, dir.path) }
                    .filter { it.isDirectory }
                    .forEach { watchDir(it) }
            }

            awaitClose {
                synchronized(lock) { observers.forEach { it.stopWatching() } }
            }
        }.debounce(CHANGE_DEBOUNCE_MS)

    // -- internals -----------------------------------------------------------

    private fun moveInternal(
        projectRoot: File,
        fromRelativePath: String,
        toRelativePath: String,
        copyFirst: Boolean,
    ): Result<FileEntry> {
        return try {
            val source = resolveOrFail(projectRoot, fromRelativePath)
            val dest = resolveOrFail(projectRoot, toRelativePath)
            if (!source.exists()) return Result.Failure(AppError.NotFound("Not found: $fromRelativePath"))
            if (dest.exists()) return Result.Failure(AppError.InvalidPath("Already exists: $toRelativePath"))
            dest.parentFile?.let { if (!it.exists() && !it.mkdirs()) {
                return Result.Failure(AppError.Unknown("Could not create parent directories for: $toRelativePath"))
            } }
            val moved = source.renameTo(dest) ||
                (copyFirst && copyRecursively(source, dest) && source.deleteRecursively())
            if (!moved) return Result.Failure(AppError.Unknown("Could not move $fromRelativePath to $toRelativePath"))
            Result.Success(toEntry(projectRoot, dest))
        } catch (e: Exception) {
            Result.Failure(mapError(e))
        }
    }

    /** Resolves [relativePath] inside [projectRoot] or throws [InvalidPathException]. */
    private fun resolveOrFail(projectRoot: File, relativePath: String): File {
        val resolved = PathValidator.resolveInsideWorkspace(projectRoot, relativePath)
            ?: throw InvalidPathException("Path escapes the project or is invalid: $relativePath")
        return resolved
    }

    private fun toEntry(projectRoot: File, file: File): FileEntry {
        val root = projectRoot.canonicalFile
        val canonical = file.canonicalFile
        val relative = if (canonical == root) "" else canonical.relativeTo(root).path.replace(File.separatorChar, '/')
        return FileEntry(
            name = file.name,
            relativePath = relative,
            isDirectory = file.isDirectory,
            sizeBytes = if (file.isFile) file.length() else 0L,
            lastModifiedMs = file.lastModified(),
            isHidden = file.name.startsWith("."),
        )
    }

    private fun copyRecursively(source: File, dest: File): Boolean {
        return try {
            if (source.isDirectory) {
                if (!dest.exists() && !dest.mkdirs()) return false
                source.listFiles()?.all { child -> copyRecursively(child, File(dest, child.name)) } ?: true
            } else {
                source.copyTo(dest, overwrite = false)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun mapError(e: Exception): AppError = when (e) {
        is InvalidPathException -> AppError.InvalidPath(e.message ?: "Invalid path")
        is FileNotFoundException -> AppError.NotFound(e.message ?: "Not found")
        is SecurityException -> AppError.PermissionDenied(e.message ?: "Permission denied")
        is IOException -> AppError.Unknown(e.message ?: "I/O error", e)
        else -> AppError.Unknown(e.message ?: "Unexpected error", e)
    }

    private class InvalidPathException(message: String) : Exception(message)

    companion object {
        private const val SEARCH_RESULT_LIMIT = 200
        private const val CHANGE_DEBOUNCE_MS = 300L
        private const val ALL_EVENTS =
            FileObserver.CREATE or FileObserver.DELETE or FileObserver.MODIFY or
                FileObserver.CLOSE_WRITE or FileObserver.MOVED_FROM or
                FileObserver.MOVED_TO or FileObserver.MOVE_SELF
    }
}
