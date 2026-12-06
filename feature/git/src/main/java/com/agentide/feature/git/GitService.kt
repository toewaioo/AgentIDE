package com.agentide.feature.git

import com.agentide.core.common.Result

/** One file in `git status --porcelain` output. */
data class GitFileStatus(
    /** Repo-relative path (for renames: the new path). */
    val path: String,
    /** Staged (index) status char: ' ', M, A, D, R, C, U, or '?' for untracked. */
    val staged: Char,
    /** Worktree status char: ' ', M, D, U, or '?' for untracked. */
    val unstaged: Char,
    val isUntracked: Boolean,
    /** Old path for renames, null otherwise. */
    val oldPath: String? = null,
)

data class GitStatus(
    val branch: String?,
    val ahead: Int = 0,
    val behind: Int = 0,
    val files: List<GitFileStatus> = emptyList(),
) {
    val staged: List<GitFileStatus> get() = files.filter { it.staged != ' ' && it.staged != '?' }
    val unstaged: List<GitFileStatus> get() = files.filter { it.unstaged != ' ' && it.unstaged != '?' }
    val untracked: List<GitFileStatus> get() = files.filter { it.isUntracked }
}

data class GitCommit(
    val hash: String,
    val shortHash: String,
    val author: String,
    val date: String,
    val message: String,
)

data class GitBranch(
    val name: String,
    val isCurrent: Boolean,
    val isRemote: Boolean,
)

/** Added / deleted line counts for one file (`git diff --numstat`). */
data class DiffStat(val added: Int, val deleted: Int) {
    operator fun plus(other: DiffStat) = DiffStat(added + other.added, deleted + other.deleted)
}

/**
 * Uncommitted change stats for a project (v0.8.8): tracked files'
 * line counts vs HEAD, plus untracked files. Untracked lines are
 * all additions, but git cannot count them — the caller counts
 * them (or leaves them uncounted). The tree shows "+N −M" per
 * file and aggregates them per folder.
 */
data class DiffStats(
    val changed: Map<String, DiffStat> = emptyMap(),
    val untracked: Set<String> = emptySet(),
)

/**
 * Git operations for one project, via the runtime's `git` binary
 * (Phase 10). Every method runs the real CLI through
 * [com.agentide.runtime.manager.RuntimeProcessRunner] and returns
 * the real exit code / output — never a fake status.
 *
 * Safety rules (spec §10): never auto-commit agent modifications —
 * [commit] only runs from an explicit UI action with a user-typed
 * message. No credentials are ever passed; pull/push fail honestly
 * when the remote needs auth (the stderr is surfaced, not hidden).
 */
interface GitService {

    /** True when [projectRoot] contains a `.git` (checked with `git rev-parse`). */
    suspend fun isRepository(projectRoot: String): Result<Boolean>

    /** `git init -b main`. Fails honestly when the directory is already a repo. */
    suspend fun init(projectRoot: String): Result<Unit>

    /** `git status --porcelain=v1 -b` parsed into [GitStatus]. */
    suspend fun status(projectRoot: String): Result<GitStatus>

    suspend fun stage(projectRoot: String, path: String): Result<Unit>
    suspend fun stageAll(projectRoot: String): Result<Unit>
    suspend fun unstage(projectRoot: String, path: String): Result<Unit>

    /** `git commit -m <message>` — explicit user action only. */
    suspend fun commit(projectRoot: String, message: String): Result<Unit>

    suspend fun branches(projectRoot: String): Result<List<GitBranch>>
    suspend fun checkout(projectRoot: String, branch: String): Result<Unit>
    suspend fun createBranch(projectRoot: String, name: String): Result<Unit>

    /** `git log -n <limit>` (newest first). */
    suspend fun log(projectRoot: String, limit: Int = 50): Result<List<GitCommit>>

    /** `git diff` for one file; [staged] selects `--cached`. */
    suspend fun diff(projectRoot: String, path: String, staged: Boolean): Result<String>

    /**
     * `git diff --numstat HEAD` (staged + unstaged vs HEAD in one
     * shot), falling back to unstaged + staged separately in a
     * repo with no commits yet. Untracked files are listed, not
     * counted. Failure (not a repo, runtime down) is a
     * [Result.Failure] — the tree then shows no badges instead of
     * erroring.
     */
    suspend fun diffNumstat(projectRoot: String): Result<DiffStats>

    /** `git restore [--staged] -- <path>` — discards worktree (or staged) changes. */
    suspend fun restore(projectRoot: String, path: String, staged: Boolean): Result<Unit>

    suspend fun pull(projectRoot: String): Result<String>
    suspend fun push(projectRoot: String): Result<String>
}
