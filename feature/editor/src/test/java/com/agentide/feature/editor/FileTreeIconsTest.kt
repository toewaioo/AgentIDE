package com.agentide.feature.editor

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class FileTreeIconsTest {

    @Test
    fun `directories show open folder while expanded`() {
        assertEquals(FileIconKind.FOLDER, fileIconKindFor("src", true, false))
        assertEquals(FileIconKind.FOLDER_OPEN, fileIconKindFor("src", true, true))
    }

    @Test
    fun `code extensions map to CODE`() {
        for (name in listOf("Main.kt", "App.java", "main.py", "index.js", "app.ts", "lib.rs", "index.php", "style.css", "data.json")) {
            assertEquals(name, FileIconKind.CODE, fileIconKindFor(name, false, false))
        }
    }

    @Test
    fun `text and image extensions map by kind`() {
        assertEquals(FileIconKind.TEXT, fileIconKindFor("README.md", false, false))
        assertEquals(FileIconKind.TEXT, fileIconKindFor("notes.txt", false, false))
        assertEquals(FileIconKind.IMAGE, fileIconKindFor("photo.png", false, false))
        assertEquals(FileIconKind.IMAGE, fileIconKindFor("PHOTO.JPG", false, false))
    }

    @Test
    fun `unknown and extensionless files map to FILE`() {
        assertEquals(FileIconKind.FILE, fileIconKindFor("archive.zip", false, false))
        assertEquals(FileIconKind.FILE, fileIconKindFor("LICENSE", false, false))
    }

    @Test
    fun `viewable images are the decodable kinds, not svg`() {
        for (name in listOf("photo.png", "PHOTO.JPG", "a.jpeg", "anim.gif", "pic.webp", "b.bmp")) {
            assertEquals(name, true, isViewableImage(name))
        }
        assertEquals(false, isViewableImage("logo.svg"))
        assertEquals(false, isViewableImage("Main.kt"))
        assertEquals(false, isViewableImage("noext"))
    }

    @Test
    fun `language colours are distinct per extension family`() {
        assertEquals(Color(0xFF7F52FF), fileIconColorFor("Main.kt"))
        assertEquals(Color(0xFF7F52FF), fileIconColorFor("build.gradle.kts"))
        assertEquals(Color(0xFFE76F00), fileIconColorFor("App.java"))
        assertEquals(Color(0xFFD9A404), fileIconColorFor("main.py"))
        assertEquals(Color(0xFFD9A404), fileIconColorFor("index.js"))
        assertEquals(Color(0xFF3178C6), fileIconColorFor("app.ts"))
        assertEquals(Color(0xFF3178C6), fileIconColorFor("App.tsx"))
        assertEquals(Color(0xFFE34C26), fileIconColorFor("index.html"))
        assertEquals(Color(0xFF1572B6), fileIconColorFor("style.css"))
        assertEquals(Color(0xFFB58900), fileIconColorFor("data.json"))
        assertEquals(Color(0xFF519ABA), fileIconColorFor("README.md"))
        assertEquals(Color(0xFF26A69A), fileIconColorFor("photo.png"))
    }

    @Test
    fun `text and unknown files are neutral grey`() {
        assertEquals(Color(0xFF8A8A8A), fileIconColorFor("notes.txt"))
        assertEquals(Color(0xFF8A8A8A), fileIconColorFor("archive.zip"))
        assertEquals(Color(0xFF8A8A8A), fileIconColorFor("LICENSE"))
    }
}
