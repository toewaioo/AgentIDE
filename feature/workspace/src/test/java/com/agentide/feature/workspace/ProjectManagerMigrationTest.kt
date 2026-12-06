package com.agentide.feature.workspace

import com.agentide.core.common.Result
import com.agentide.core.database.EditorTabDao
import com.agentide.core.database.EditorTabEntity
import com.agentide.core.database.ProjectEntity
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** In-memory [EditorTabDao]: tabs are a plain list, observed as a snapshot flow. */
class FakeEditorTabDao : EditorTabDao {
    private val tabs = mutableListOf<EditorTabEntity>()

    fun seed(tabs: List<EditorTabEntity>) {
        this.tabs.clear()
        this.tabs += tabs
    }

    fun all(): List<EditorTabEntity> = tabs.toList()

    override fun observeForProject(projectId: String): Flow<List<EditorTabEntity>> =
        MutableStateFlow(tabs.filter { it.projectId == projectId })

    override suspend fun upsert(tab: EditorTabEntity) {
        tabs.removeAll { it.id == tab.id }
        tabs += tab
    }

    override suspend fun deleteById(id: String) {
        tabs.removeAll { it.id == id }
    }

    override suspend fun deleteForProject(projectId: String) {
        tabs.removeAll { it.projectId == projectId }
    }
}

/**
 * The phone-storage move (v0.10.0): real temp directories, so a
 * copy that drops a file or a row that is not repointed fails here
 * instead of on Ko's phone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectManagerMigrationTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var projectDao: FakeProjectDao
    private lateinit var tabDao: FakeEditorTabDao
    private lateinit var sourceRoot: File
    private lateinit var targetRoot: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        projectDao = FakeProjectDao()
        tabDao = FakeEditorTabDao()
        sourceRoot = Files.createTempDirectory("agentide-mig-src").toFile()
        targetRoot = Files.createTempDirectory("agentide-mig-dst").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        sourceRoot.deleteRecursively()
        targetRoot.deleteRecursively()
    }

    private fun seedProject(id: String, name: String): File {
        val dir = File(sourceRoot, name).apply {
            mkdirs()
            File(this, "main.py").writeText("print('hi')\n")
            File(this, "lib").mkdirs()
            File(this, "lib/util.py").writeText("x = 1\n")
        }
        projectDao.seed(
            projectDao.projects() + ProjectEntity(
                id = id, name = name, rootPath = dir.absolutePath,
                createdAtMs = 0, lastOpenedAtMs = 0,
            ),
        )
        return dir
    }

    @Test
    fun `moving repoints the project row and its open tabs`() = runTest(testDispatcher) {
        val dir = seedProject("p1", "demo")
        tabDao.seed(
            listOf(
                EditorTabEntity(id = "t1", projectId = "p1", filePath = "${dir.absolutePath}/main.py"),
                EditorTabEntity(id = "t2", projectId = "p1", filePath = "${dir.absolutePath}/lib/util.py"),
            ),
        )
        val result = moveProjects(sourceRoot, targetRoot, projectDao, tabDao)
        assertTrue(result is Result.Success)
        assertEquals(1, (result as Result.Success).value.moved)
        // The copy is complete and the old directory is gone.
        assertTrue(File(targetRoot, "demo/main.py").isFile)
        assertTrue(File(targetRoot, "demo/lib/util.py").isFile)
        assertFalse(dir.exists())
        // The row and the tabs point at the new location.
        val moved = projectDao.projects().single()
        assertEquals(File(targetRoot, "demo").absolutePath, moved.rootPath)
        assertEquals(
            setOf(
                "${File(targetRoot, "demo").absolutePath}/main.py",
                "${File(targetRoot, "demo").absolutePath}/lib/util.py",
            ),
            tabDao.all().map { it.filePath }.toSet(),
        )
    }

    @Test
    fun `a name collision at the target fails before anything moves`() = runTest(testDispatcher) {
        val dir = seedProject("p1", "demo")
        File(targetRoot, "demo").mkdirs() // already there
        val result = moveProjects(sourceRoot, targetRoot, projectDao, tabDao)
        assertTrue(result is Result.Failure)
        assertTrue((result as Result.Failure).error.message.contains("demo"))
        // Nothing moved: the source and its row are untouched.
        assertTrue(dir.exists())
        assertEquals(dir.absolutePath, projectDao.projects().single().rootPath)
    }

    @Test
    fun `no projects is a no-op success`() = runTest(testDispatcher) {
        val result = moveProjects(sourceRoot, targetRoot, projectDao, tabDao)
        assertTrue(result is Result.Success)
        assertEquals(0, (result as Result.Success).value.moved)
    }

    @Test
    fun `a project outside the source root is left alone`() = runTest(testDispatcher) {
        val elsewhere = Files.createTempDirectory("agentide-mig-else").toFile()
        try {
            val outside = File(elsewhere, "other").apply { mkdirs() }
            projectDao.seed(
                listOf(
                    ProjectEntity(
                        id = "px", name = "other", rootPath = outside.absolutePath,
                        createdAtMs = 0, lastOpenedAtMs = 0,
                    ),
                ),
            )
            seedProject("p1", "demo")
            val result = moveProjects(sourceRoot, targetRoot, projectDao, tabDao)
            assertTrue(result is Result.Success)
            assertEquals(1, (result as Result.Success).value.moved)
            assertTrue(outside.exists())
            assertEquals(
                outside.absolutePath,
                projectDao.projects().single { it.id == "px" }.rootPath,
            )
        } finally {
            elsewhere.deleteRecursively()
        }
    }

    @Test
    fun `same root is a no-op`() = runTest(testDispatcher) {
        seedProject("p1", "demo")
        val result = moveProjects(sourceRoot, sourceRoot, projectDao, tabDao)
        assertTrue(result is Result.Success)
        assertEquals(0, (result as Result.Success).value.moved)
    }
}
