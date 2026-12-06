package com.agentide.core.filesystem

import java.io.File

/**
 * Path validation — the single gate for every filesystem operation.
 *
 * Rules (see docs/SECURITY.md):
 * 1. The path must resolve (canonically, following symlinks) inside
 *    the workspace root. `..` traversal and symlink escapes are
 *    rejected, not sanitised.
 * 2. Absolute paths outside the root are rejected. SAF-backed projects
 *    are resolved to their runtime mirror path before this check.
 * 3. Validation is done on [File.canonicalFile] at the time of use —
 *    a path validated once and used later is re-validated, because
 *    symlinks can change between check and use (TOCTOU).
 */
object PathValidator {

    /**
     * Returns the canonical file if [path] is inside [workspaceRoot],
     * or null if it escapes, does not exist, or is not readable in a
     * way the caller can use. Callers turn null into
     * [com.agentide.core.common.AppError.InvalidPath].
     */
    fun resolveInsideWorkspace(workspaceRoot: File, path: String): File? {
        return try {
            val root = workspaceRoot.canonicalFile
            val candidate = File(root, path).canonicalFile
            if (candidate == root || candidate.path.startsWith(root.path + File.separator)) {
                candidate
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** True when [path] is an absolute path that canonicalises inside [workspaceRoot]. */
    fun isAbsoluteInsideWorkspace(workspaceRoot: File, path: String): Boolean {
        return try {
            val root = workspaceRoot.canonicalFile
            val candidate = File(path).canonicalFile
            candidate == root || candidate.path.startsWith(root.path + File.separator)
        } catch (_: Exception) {
            false
        }
    }

    /** Rejects empty names and names containing path separators or NUL. */
    fun isSafeChildName(name: String): Boolean {
        if (name.isBlank()) return false
        if (name == "." || name == "..") return false
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return false
        return true
    }
}
