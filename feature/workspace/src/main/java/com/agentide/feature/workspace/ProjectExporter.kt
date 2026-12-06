package com.agentide.feature.workspace

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.filesystem.Gitignore
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the export packed, and what it left out. */
data class ExportStats(
    val files: Int,
    val bytes: Long,
    /** Entries skipped (gitignored files/dirs + default junk). */
    val skipped: Int,
    /** Default-ignored directory names actually found (e.g. node_modules). */
    val skippedDirs: Set<String>,
)

/**
 * Directories that never go into an export, even with no
 * `.gitignore` — dependency and build output that is big, cheap
 * to reinstall, and never part of the project's own source.
 */
val DEFAULT_IGNORED_DIRS: Set<String> = setOf(
    "node_modules", ".git", ".gradle", ".idea", ".vscode",
    "__pycache__", "build", "dist", "out", "target", "vendor",
    ".next", ".turbo", ".cache",
)

/** Junk files that never go into an export. */
val DEFAULT_IGNORED_FILES: Set<String> = setOf(".DS_Store", "Thumbs.db")

/**
 * Zips a project for export (v0.11.0, Ko: "node module လို
 * gitignore fileတွေမပါဘူး အရင် zip လုပ်ပြီးမှထုတ်မယ်").
 *
 * Left out: the default junk above, plus everything matched by
 * the project's `.gitignore` files (root and nested — the
 * deepest file wins, later lines win, `!` re-includes).
 * `.gitignore` files themselves are exported. Files stream
 * straight into the ZIP, so a 10 MB+ asset costs no extra RAM.
 * A failed export deletes the partial ZIP and fails honestly.
 */
internal suspend fun exportProjectToZip(
    projectRoot: File,
    outputFile: File,
): Result<ExportStats> = withContext(Dispatchers.IO) {
    val root = try {
        projectRoot.canonicalFile
    } catch (_: Exception) {
        projectRoot
    }
    if (!root.isDirectory) {
        return@withContext Result.Failure(
            AppError.Unknown("Project directory not found: ${root.absolutePath}"),
        )
    }
    outputFile.parentFile?.mkdirs()
    // .gitignore files by the directory they live in (relative to the root).
    val gitignores = collectGitignores(root)
    val toZip = mutableListOf<File>()
    var skipped = 0
    val skippedDirs = mutableSetOf<String>()
    var bytes = 0L
    fun isIgnoredByGitignore(file: File, isDirectory: Boolean): Boolean {
        var decision: Boolean? = null
        for ((baseDir, gitignore) in gitignores) {
            // Only a .gitignore in the file's own directory or an
            // ancestor applies — a sibling subtree's file must
            // never match (relativeTo would hand back ".." paths).
            if (file == baseDir) continue
            if (!file.path.startsWith(baseDir.path + File.separator)) continue
            val relative = file.relativeTo(baseDir)
            gitignore.isIgnored(
                relativePath = relative.path.replace(File.separatorChar, '/'),
                isDirectory = isDirectory,
            )?.let { decision = it }
        }
        return decision ?: false
    }
    fun walk(dir: File) {
        val children = dir.listFiles()?.sortedBy { it.name } ?: return
        for (child in children) {
            if (child.isDirectory) {
                if (child.name in DEFAULT_IGNORED_DIRS) {
                    skipped++
                    skippedDirs += child.name
                    continue
                }
                if (isIgnoredByGitignore(child, isDirectory = true)) {
                    skipped++
                    continue
                }
                walk(child)
            } else {
                if (child.name in DEFAULT_IGNORED_FILES) {
                    skipped++
                    continue
                }
                if (isIgnoredByGitignore(child, isDirectory = false)) {
                    skipped++
                    continue
                }
                toZip += child
                bytes += child.length()
            }
        }
    }
    walk(root)
    try {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile))).use { zip ->
            for (file in toZip) {
                val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
                val entry = ZipEntry(relative).apply { time = file.lastModified() }
                zip.putNextEntry(entry)
                file.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    } catch (e: Exception) {
        outputFile.delete()
        return@withContext Result.Failure(
            AppError.Unknown("Could not write the ZIP: ${e.message ?: "unknown error"}"),
        )
    }
    Result.Success(
        ExportStats(
            files = toZip.size,
            bytes = bytes,
            skipped = skipped,
            skippedDirs = skippedDirs,
        ),
    )
}

/** Every `.gitignore` under [root] (default-ignored dirs are not descended into). */
private fun collectGitignores(root: File): List<Pair<File, Gitignore>> {
    val found = mutableListOf<Pair<File, Gitignore>>()
    fun walk(dir: File) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                if (child.name !in DEFAULT_IGNORED_DIRS) walk(child)
            } else if (child.name == ".gitignore") {
                val parsed = try {
                    Gitignore.parse(child.readText())
                } catch (_: Exception) {
                    null
                }
                if (parsed != null) found += dir to parsed
            }
        }
    }
    walk(root)
    // Shallow first, so the deepest file's decision wins.
    return found.sortedBy { it.first.path.length }
}