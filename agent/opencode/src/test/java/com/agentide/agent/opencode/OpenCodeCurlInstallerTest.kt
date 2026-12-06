package com.agentide.agent.opencode

import com.agentide.core.common.Result
import com.agentide.runtime.manager.ProcessResult
import com.agentide.runtime.manager.ProcessTarget
import com.agentide.runtime.manager.RuntimeProcessRunner
import com.agentide.runtime.manager.StartedProcess
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun okResult(stdout: String = "") = ProcessResult(exitCode = 0, stdout = stdout, stderr = "")

private fun failResult(exitCode: Int, stderr: String) =
    ProcessResult(exitCode = exitCode, stdout = "", stderr = stderr)

/** Records every exec call and answers from a per-command script. */
private class FakeRunner(
    private val respond: (List<String>) -> Result<ProcessResult>,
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
        return respond(command)
    }

    override suspend fun execStreaming(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
        timeoutMs: Long,
        onLine: (String) -> Unit,
    ): Result<ProcessResult> = Result.Failure(
        com.agentide.core.common.AppError.Unknown("not used in tests"),
    )

    override suspend fun startLongRunning(
        command: List<String>,
        workingDirectory: String?,
        env: Map<String, String>,
        target: ProcessTarget,
    ): Result<StartedProcess> = Result.Failure(
        com.agentide.core.common.AppError.Unknown("not used in tests"),
    )
}

class OpenCodeCurlInstallerTest {

    private fun happyRunner(): FakeRunner = FakeRunner { command ->
        when (command.firstOrNull()) {
            "curl" -> Result.Success(okResult())
            "tar" -> Result.Success(okResult("opencode\n"))
            "chmod", "rm" -> Result.Success(okResult())
            else -> Result.Failure(com.agentide.core.common.AppError.Unknown("unexpected: $command"))
        }
    }

    @Test
    fun `install downloads extracts and verifies with curl, not npm`() = runTest {
        val runner = happyRunner()
        val installer = OpenCodeCurlInstaller(runner)

        val result = installer.install("2.4.2") { Result.Success("2.4.2") }

        assertEquals(Result.Success("2.4.2"), result)
        val expectedUrl =
            "https://github.com/anomalyco/opencode/releases/download/v2.4.2/opencode-linux-arm64.tar.gz"
        assertEquals(
            listOf(
                listOf(
                    "curl", "-fsSL", "--retry", "3", "-C", "-",
                    "-o", "/tmp/opencode-2.4.2.tar.gz", expectedUrl,
                ),
                listOf("tar", "-tzf", "/tmp/opencode-2.4.2.tar.gz"),
                listOf("tar", "-xzf", "/tmp/opencode-2.4.2.tar.gz", "-C", "/usr/local/bin"),
                listOf("chmod", "+x", "/usr/local/bin/opencode"),
                listOf("rm", "-f", "/tmp/opencode-2.4.2.tar.gz"),
            ),
            runner.commands,
        )
        assertTrue(runner.commands.none { it.contains("npm") })
    }

    @Test
    fun `a failed curl download stops the install`() = runTest {
        val runner = FakeRunner { command ->
            if (command.firstOrNull() == "curl") {
                Result.Success(failResult(7, "Failed to connect"))
            } else {
                Result.Failure(com.agentide.core.common.AppError.Unknown("should not run: $command"))
            }
        }
        val installer = OpenCodeCurlInstaller(runner)

        val result = installer.install("2.4.2") { Result.Success("2.4.2") }

        assertTrue(result is Result.Failure)
        assertEquals(1, runner.commands.size)
    }

    @Test
    fun `a corrupt tarball is deleted and the install fails`() = runTest {
        val runner = FakeRunner { command ->
            when (command.firstOrNull()) {
                "curl" -> Result.Success(okResult())
                "tar" -> Result.Success(failResult(2, "gzip: stdin: unexpected end of file"))
                "rm" -> Result.Success(okResult())
                else -> Result.Failure(com.agentide.core.common.AppError.Unknown("unexpected: $command"))
            }
        }
        val installer = OpenCodeCurlInstaller(runner)

        val result = installer.install("2.4.2") { Result.Success("2.4.2") }

        assertTrue(result is Result.Failure)
        assertEquals(
            listOf("rm", "-f", "/tmp/opencode-2.4.2.tar.gz"),
            runner.commands.last(),
        )
    }

    @Test
    fun `a version mismatch after install fails verification`() = runTest {
        val runner = happyRunner()
        val installer = OpenCodeCurlInstaller(runner)

        val result = installer.install("2.4.2") { Result.Success("2.4.1") }

        assertTrue(result is Result.Failure)
    }
}
