package com.agentide.feature.git

import com.agentide.core.common.Result
import com.agentide.runtime.manager.ProcessResult
import com.agentide.runtime.manager.ProcessTarget
import com.agentide.runtime.manager.RuntimeProcessRunner
import com.agentide.runtime.manager.StartedProcess
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [RuntimeProcessRunner] fake: answers `git` calls from a per-command table. */
private class FakeGitRunner(
    private val respond: (List<String>) -> ProcessResult,
) : RuntimeProcessRunner {
    val commands = mutableListOf<List<String>>()
    override fun isAvailable(): Boolean = true
    override suspend fun exec(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
        timeoutMs: Long,
    ): Result<ProcessResult> {
        commands += command
        return Result.Success(respond(command))
    }
    override suspend fun execStreaming(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
        timeoutMs: Long,
        onLine: (String) -> Unit,
    ): Result<ProcessResult> = Result.Failure(com.agentide.core.common.AppError.Unknown("not used in tests"))
    override suspend fun startLongRunning(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
    ): Result<StartedProcess> = Result.Failure(com.agentide.core.common.AppError.Unknown("not used in tests"))
}

private fun ok(stdout: String) = ProcessResult(0, stdout, "")
private fun failed(stderr: String) = ProcessResult(128, "", stderr)

class GitRepositoryDiffNumstatTest {

    @Test
    fun `HEAD numstat parses, binary skipped, untracked listed`() = runTest {
        val runner = FakeGitRunner { command ->
            when {
                command.contains("diff") -> ok("10\t2\tmain.kt\n3\t0\tsrc/App.kt\n-\t-\tbin.dat\n")
                command.contains("ls-files") -> ok("new.kt\nphoto.png\n")
                else -> ok("")
            }
        }
        val repo = GitRepository(runner)
        when (val result = repo.diffNumstat("/fake/Test")) {
            is Result.Failure -> throw AssertionError("expected success, got $result")
            is Result.Success -> {
                assertEquals(DiffStat(10, 2), result.value.changed["main.kt"])
                assertEquals(DiffStat(3, 0), result.value.changed["src/App.kt"])
                assertTrue("binary file must not appear", "bin.dat" !in result.value.changed)
                assertEquals(setOf("new.kt", "photo.png"), result.value.untracked)
            }
        }
    }

    @Test
    fun `no commits yet falls back to unstaged plus staged`() = runTest {
        val runner = FakeGitRunner { command ->
            when {
                command.contains("HEAD") -> failed("fatal: ambiguous argument 'HEAD'")
                command.contains("--cached") -> ok("2\t0\ta.kt\n")
                command.contains("diff") -> ok("5\t1\ta.kt\n")
                command.contains("ls-files") -> ok("")
                else -> ok("")
            }
        }
        val repo = GitRepository(runner)
        when (val result = repo.diffNumstat("/fake/Test")) {
            is Result.Failure -> throw AssertionError("expected success, got $result")
            is Result.Success -> {
                // Staged (2,0) + unstaged (5,1) sum to the total vs the empty tree.
                assertEquals(DiffStat(7, 1), result.value.changed["a.kt"])
            }
        }
    }

    @Test
    fun `not a repo fails honestly`() = runTest {
        val runner = FakeGitRunner { failed("fatal: not a git repository") }
        val repo = GitRepository(runner)
        val result = repo.diffNumstat("/fake/Test")
        assertTrue(result is Result.Failure)
    }
}
