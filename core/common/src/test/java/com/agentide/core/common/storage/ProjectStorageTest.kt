package com.agentide.core.common.storage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectStorageTest {

    @Test
    fun `phone projects live in AgentIDE on shared storage`() {
        val dir = ProjectStorage.phoneProjectsDir(File("/storage/emulated/0"))
        assertEquals("AgentIDE", dir.name)
        assertEquals("/storage/emulated/0/AgentIDE", dir.absolutePath)
    }

    @Test
    fun `phone dir is a plain File path the runtime can bind`() {
        // The proot bind is `-b <projects>:/work` — it needs a real
        // filesystem path, not a content URI.
        val dir: File = ProjectStorage.phoneProjectsDir(File("/storage/emulated/0"))
        assertTrue(dir.absolutePath.startsWith("/storage/emulated/0/"))
    }
}
