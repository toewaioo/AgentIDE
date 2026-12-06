package com.agentide.feature.workspace

import com.agentide.core.common.Result
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Project export (v0.11.0): the ZIP holds the source and leaves
 * the junk behind — node_modules, .git, gitignored files.
 */
class ProjectExporterTest {

    private lateinit var projectRoot: File
    private lateinit var outputZip: File

    @Before
    fun setUp() {
        projectRoot = Files.createTempDirectory("agentide-export-src").toFile()
        outputZip = File(
            Files.createTempDirectory("agentide-export-out").toFile(),
            "demo.zip",
        )
    }

    @After
    fun tearDown() {
        projectRoot.deleteRecursively()
        outputZip.parentFile?.deleteRecursively()
    }

    private fun zipEntries(): List<String> {
        ZipFile(outputZip).use { zip ->
            return zip.entries().toList().map { it.name }.sorted()
        }
    }

    @Test
    fun `export leaves out node_modules git and gitignored files`() = runTest {
        File(projectRoot, "main.py").writeText("print('hi')\n")
        File(projectRoot, "debug.log").writeText("noise\n")
        File(projectRoot, "keep.log").writeText("keep me\n")
        File(projectRoot, ".gitignore").writeText("*.log\n!keep.log\nsecret.txt\n")
        File(projectRoot, "secret.txt").writeText("no\n")
        File(projectRoot, "node_modules/react").mkdirs()
        File(projectRoot, "node_modules/react/index.js").writeText("x\n")
        File(projectRoot, ".git/objects").mkdirs()
        File(projectRoot, ".git/objects/pack").writeText("x\n")
        File(projectRoot, "src").mkdirs()
        File(projectRoot, "src/app.py").writeText("x\n")

        val result = exportProjectToZip(projectRoot, outputZip)
        assertTrue(result is Result.Success)
        val stats = (result as Result.Success).value
        assertEquals(listOf(".gitignore", "keep.log", "main.py", "src/app.py"), zipEntries())
        assertEquals(4, stats.files)
        assertTrue(stats.skipped > 0)
        assertTrue(stats.skippedDirs.contains("node_modules"))
        assertTrue(stats.skippedDirs.contains(".git"))
    }

    @Test
    fun `a nested gitignore applies to its own subtree only`() = runTest {
        File(projectRoot, "top.txt").writeText("x\n")
        File(projectRoot, "sub").mkdirs()
        File(projectRoot, "sub/.gitignore").writeText("temp/\n")
        File(projectRoot, "sub/keep.txt").writeText("x\n")
        File(projectRoot, "sub/temp").mkdirs()
        File(projectRoot, "sub/temp/junk.txt").writeText("x\n")
        File(projectRoot, "temp").mkdirs()
        File(projectRoot, "temp/root.txt").writeText("x\n")

        val result = exportProjectToZip(projectRoot, outputZip)
        assertTrue(result is Result.Success)
        assertEquals(
            listOf("sub/.gitignore", "sub/keep.txt", "temp/root.txt", "top.txt"),
            zipEntries(),
        )
    }

    @Test
    fun `an empty project exports an empty zip`() = runTest {
        val result = exportProjectToZip(projectRoot, outputZip)
        assertTrue(result is Result.Success)
        assertEquals(emptyList<String>(), zipEntries())
        assertEquals(0, (result as Result.Success).value.files)
    }

    @Test
    fun `a missing project directory fails honestly`() = runTest {
        val result = exportProjectToZip(File(projectRoot, "nope"), outputZip)
        assertTrue(result is Result.Failure)
    }
}
