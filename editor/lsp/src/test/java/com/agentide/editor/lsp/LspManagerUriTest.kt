package com.agentide.editor.lsp

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Factory that never starts a process — the URI tests never call it. */
private object FailingLspProcessFactory : LspProcessFactory {
    override fun start(command: List<String>, workingDirectory: String): Result<LspProcess> =
        Result.Failure(AppError.Unknown("Not started in tests."))

    override suspend fun runOneShot(
        command: List<String>,
        workingDirectory: String,
        timeoutMs: Long,
    ): Result<LspOneShotResult> =
        Result.Failure(AppError.Unknown("Not run in tests."))
}

/**
 * Host ↔ guest URI mapping (v0.14.0): the server runs inside proot,
 * where the projects dir is bound at `/work`, so URIs must name
 * guest paths for the server to read the real files.
 */
class LspManagerUriTest {

    private val root = File("/tmp/projects/MyApp")
    private val manager = LspManager(FailingLspProcessFactory, root)

    @Test
    fun `relative path becomes a guest work URI`() {
        assertEquals("file:///work/MyApp/main.py", manager.uriFor("main.py"))
    }

    @Test
    fun `absolute project path becomes a guest work URI`() {
        assertEquals(
            "file:///work/MyApp/src/a.py",
            manager.uriFor("/tmp/projects/MyApp/src/a.py"),
        )
    }

    @Test
    fun `path outside the project keeps its host URI`() {
        assertEquals("file:///etc/passwd", manager.uriFor("/etc/passwd"))
    }

    @Test
    fun `guest root URI is the work dir`() {
        assertEquals("file:///work/MyApp", manager.guestRootUri())
    }

    @Test
    fun `guest work URI maps back to the host path`() {
        assertEquals(
            "/tmp/projects/MyApp/src/a.py",
            manager.hostPathForUri("file:///work/MyApp/src/a.py"),
        )
    }

    @Test
    fun `guest URI for another project maps to null`() {
        assertNull(manager.hostPathForUri("file:///work/Other/x.py"))
    }

    @Test
    fun `stdlib URI outside the project maps to null`() {
        assertNull(manager.hostPathForUri("file:///usr/lib/python3.11/os.py"))
    }

    @Test
    fun `host URI under the project maps back as-is`() {
        assertEquals(
            "/tmp/projects/MyApp/main.py",
            manager.hostPathForUri("file:///tmp/projects/MyApp/main.py"),
        )
    }
}
