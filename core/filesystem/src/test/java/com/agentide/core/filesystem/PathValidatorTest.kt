package com.agentide.core.filesystem

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * PathValidator tests (Phase 13 security suite; promised in Phase 4).
 * Pure JVM tests using a real temp directory — symlinks included.
 */
class PathValidatorTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val root: File get() = temp.root

    @Test fun `plain relative path inside the root resolves`() {
        val file = File(root, "a/b.txt").apply { parentFile.mkdirs(); writeText("x") }
        assertNotNull(PathValidator.resolveInsideWorkspace(root, "a/b.txt"))
        assertEqualsPath(file, PathValidator.resolveInsideWorkspace(root, "a/b.txt")!!)
    }

    @Test fun `dotdot traversal escaping the root is rejected`() {
        assertNull(PathValidator.resolveInsideWorkspace(root, "../outside.txt"))
        assertNull(PathValidator.resolveInsideWorkspace(root, "a/../../outside.txt"))
    }

    @Test fun `absolute path outside the root is rejected`() {
        assertFalse(PathValidator.isAbsoluteInsideWorkspace(root, "/etc/passwd"))
        assertFalse(PathValidator.isAbsoluteInsideWorkspace(root, temp.root.parent + "/other"))
    }

    @Test fun `absolute path inside the root is accepted`() {
        val file = File(root, "inside.txt").apply { writeText("x") }
        assertTrue(PathValidator.isAbsoluteInsideWorkspace(root, file.absolutePath))
    }

    @Test fun `symlink escaping the root is rejected`() {
        val outside = File(temp.root.parentFile, "outside-target.txt").apply { writeText("secret") }
        val link = File(root, "link.txt")
        runCatching {
            java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
        }
        if (!java.nio.file.Files.isSymbolicLink(link.toPath())) return // FS without symlinks: skip.
        assertNull(PathValidator.resolveInsideWorkspace(root, "link.txt"))
    }

    @Test fun `symlink staying inside the root is accepted`() {
        val target = File(root, "real.txt").apply { writeText("x") }
        val link = File(root, "alias.txt")
        runCatching {
            java.nio.file.Files.createSymbolicLink(link.toPath(), target.toPath())
        }
        if (!java.nio.file.Files.isSymbolicLink(link.toPath())) return
        assertNotNull(PathValidator.resolveInsideWorkspace(root, "alias.txt"))
    }

    @Test fun `child names reject separators and dotdot`() {
        assertFalse(PathValidator.isSafeChildName(""))
        assertFalse(PathValidator.isSafeChildName(".."))
        assertFalse(PathValidator.isSafeChildName("a/b"))
        assertFalse(PathValidator.isSafeChildName("a\\b"))
        assertTrue(PathValidator.isSafeChildName("MyFile.kt"))
    }

    private fun assertEqualsPath(expected: File, actual: File) {
        assertTrue(
            "expected ${expected.canonicalPath} but was ${actual.canonicalPath}",
            expected.canonicalFile == actual.canonicalFile,
        )
    }
}
