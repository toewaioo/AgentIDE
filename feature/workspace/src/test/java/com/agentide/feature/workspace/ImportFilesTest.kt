package com.agentide.feature.workspace

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ImportFilesTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("agentide-import").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `unused name returns as-is`() {
        assertEquals("photo.png", uniqueImportName(dir, "photo.png"))
    }

    @Test
    fun `colliding name gets a number before the extension`() {
        File(dir, "photo.png").writeText("x")
        assertEquals("photo (1).png", uniqueImportName(dir, "photo.png"))
        File(dir, "photo (1).png").writeText("x")
        assertEquals("photo (2).png", uniqueImportName(dir, "photo.png"))
    }

    @Test
    fun `extensionless and dotfiles keep their shape`() {
        File(dir, "LICENSE").writeText("x")
        assertEquals("LICENSE (1)", uniqueImportName(dir, "LICENSE"))
        File(dir, ".gitignore").writeText("x")
        assertEquals(".gitignore (1)", uniqueImportName(dir, ".gitignore"))
    }
}
