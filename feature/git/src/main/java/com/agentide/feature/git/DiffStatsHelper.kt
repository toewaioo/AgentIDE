package com.agentide.feature.git

import com.agentide.core.common.Result
import com.agentide.core.filesystem.FileStat
import com.agentide.core.filesystem.WorkspaceService
import java.io.File

/**
 * Counts added lines for untracked files (v0.20.0, shared by
 * the editor drawer and the workspace list so both show the
 * same "+N" for the same file).
 *
 * Untracked files are all additions, but git cannot count
 * them — each file is read once and its lines counted ('\n'
 * + 1, empty file = 0). Counts are cached by [FileStat] so an
 * unchanged file is not re-read on the next refresh; files
 * over [limitBytes] are skipped (reading a 1 MiB file just to
 * count lines is not worth it). Returns only files with lines
 * > 0, and prunes the cache to [untracked] so deleted files
 * do not linger.
 */
suspend fun countUntrackedLines(
    workspaceService: WorkspaceService,
    root: File,
    untracked: Set<String>,
    cache: MutableMap<String, Pair<FileStat, Int>>,
    limitBytes: Long = 1_048_576L,
): Map<String, DiffStat> {
    val out = mutableMapOf<String, DiffStat>()
    for (path in untracked) {
        val stat = when (val s = workspaceService.stat(root, path)) {
            is Result.Success -> s.value
            is Result.Failure -> continue
        }
        if (stat.sizeBytes > limitBytes) continue
        val cached = cache[path]
        val lines = if (cached != null && cached.first == stat) {
            cached.second
        } else {
            when (val read = workspaceService.readText(root, path)) {
                is Result.Failure -> continue
                is Result.Success -> {
                    val count = if (read.value.isEmpty()) 0
                    else read.value.count { it == '\n' } + 1
                    cache[path] = stat to count
                    count
                }
            }
        }
        if (lines > 0) out[path] = DiffStat(lines, 0)
    }
    cache.keys.retainAll(untracked)
    return out
}
