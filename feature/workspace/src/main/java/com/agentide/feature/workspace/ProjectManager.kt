package com.agentide.feature.workspace

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.core.common.settings.SettingsRepository
import com.agentide.core.database.EditorTabDao
import com.agentide.core.database.ProjectDao
import com.agentide.core.database.ProjectEntity
import com.agentide.core.filesystem.PathValidator
import com.agentide.core.filesystem.WorkspaceRoots
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext

/**
 * A free name inside [dir] for [name] (v0.20.0): returns [name]
 * when unused, else "name (1).ext", "name (2).ext", and so on —
 * an import never overwrites an existing file silently. Pure,
 * so it is unit-testable.
 */
internal fun uniqueImportName(dir: File, name: String): String {
    if (!File(dir, name).exists()) return name
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var n = 1
    while (true) {
        val candidate = "$base ($n)$ext"
        if (!File(dir, candidate).exists()) return candidate
        n++
    }
}

/**
 * Creates, deletes and imports projects (Phase 2/4).
 *
 * A project is a directory under [WorkspaceRoots.projectsDir] plus a
 * [ProjectEntity] row. Nothing here invents files: every operation
 * works on the real directory and returns an honest [Result].
 * [WorkspaceRoots] itself is provided by the Phase 4 filesystem work;
 * until it exists this class does not compile — that is intentional,
 * not something to work around with a local copy.
 *
 * An interface (v0.6.0) so [WorkspaceViewModel] depends on the
 * abstraction — unit tests use a fake, the app binds
 * [ProjectManagerImpl] in [WorkspaceModule].
 */
interface ProjectManager {
    /** Creates a new empty project directory and its Room row. */
    suspend fun createProject(name: String): Result<ProjectEntity>

    /** Deletes the project directory (recursively) and its Room row. */
    suspend fun deleteProject(project: ProjectEntity): Result<Unit>

    /**
     * Moves every project whose directory sits under [sourceRoot]
     * into [targetRoot] (v0.10.0, phone-storage switch): the
     * directory is copied and verified, the Room row is repointed,
     * open editor tabs are repointed the same way, and only then
     * is the old directory removed. A name collision at the
     * target fails the whole move BEFORE anything is copied, so
     * a failed move never leaves half-moved projects behind.
     */
    suspend fun moveAllProjectsTo(sourceRoot: File, targetRoot: File): Result<ProjectMoveResult>

    /**
     * Zips [project] for export (v0.11.0): gitignored files and
     * junk (node_modules, .git, build output…) are left out.
     * The ZIP is written to the app cache and returned with its
     * stats, ready to share.
     */
    suspend fun exportProjectZip(project: ProjectEntity): Result<ProjectExport>

    /**
     * Copies the contents of a SAF tree ([treeUri]) into a new project
     * directory. Files are copied recursively; directories are
     * recreated. If any entry fails, the copy continues with the rest
     * and the result is an honest [Result.Failure] naming the failed
     * entries — the partial directory is removed so a failed import
     * never leaves a half-copied project behind.
     */
    suspend fun importFromSaf(treeUri: Uri, name: String): Result<ProjectEntity>

    /**
     * Copies files picked from storage (SAF document [uris]) into a
     * directory of an existing project (v0.20.0) — [relativeDir] is
     * "" for the project root. Files are copied as bytes (any type,
     * not just text). A name that already exists in the directory is
     * never overwritten: it lands as "name (1).ext", "name (2).ext",
     * and so on. The copy continues past failures; [ImportFilesResult]
     * reports what came in and what failed.
     */
    suspend fun importFiles(
        project: ProjectEntity,
        relativeDir: String,
        uris: List<Uri>,
    ): Result<ImportFilesResult>
}

/** What an [ProjectManager.importFiles] call brought in, and what it could not. */
data class ImportFilesResult(
    /** Names as stored (after de-duplication), in pick order. */
    val imported: List<String>,
    /** Display names (or Uris) of the files that failed. */
    val failed: List<String>,
)

/** How many projects moved, plus non-fatal notes (e.g. an old copy that could not be removed). */
data class ProjectMoveResult(val moved: Int, val notes: List<String>)

/** The exported ZIP plus what went into it. */
data class ProjectExport(val zipFile: File, val stats: ExportStats)

@Singleton
class ProjectManagerImpl @Inject constructor(
    private val projectDao: ProjectDao,
    private val editorTabDao: EditorTabDao,
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ProjectManager {

    /** Creates a new empty project directory and its Room row. */
    override suspend fun createProject(name: String): Result<ProjectEntity> =
        withContext(Dispatchers.IO) {
            val validationError = validateProjectName(name)
            if (validationError != null) return@withContext Result.Failure(validationError)

            val projectsDir = WorkspaceRoots.projectsDir(context)
            val dir = File(projectsDir, name)
            if (dir.exists()) {
                return@withContext Result.Failure(
                    AppError.Unknown("A project named \"$name\" already exists."),
                )
            }
            if (!dir.mkdirs()) {
                return@withContext Result.Failure(
                    AppError.Unknown("Could not create the project directory for \"$name\"."),
                )
            }
            val now = System.currentTimeMillis()
            val project = ProjectEntity(
                id = UUID.randomUUID().toString(),
                name = name,
                rootPath = dir.absolutePath,
                createdAtMs = now,
                lastOpenedAtMs = now,
            )
            return@withContext try {
                projectDao.upsert(project)
                settingsRepository.setCurrentProjectId(project.id)
                Result.Success(project)
            } catch (e: Exception) {
                dir.deleteRecursively()
                Result.Failure(
                    AppError.Unknown("Could not save project \"$name\": ${e.message ?: "unknown error"}"),
                )
            }
        }

    /** Deletes the project directory (recursively) and its Room row. */
    override suspend fun deleteProject(project: ProjectEntity): Result<Unit> =
        withContext(Dispatchers.IO) {
            return@withContext try {
                val dir = File(project.rootPath)
                if (dir.exists() && !dir.deleteRecursively()) {
                    return@withContext Result.Failure(
                        AppError.Unknown("Could not delete the directory for \"${project.name}\"."),
                    )
                }
                projectDao.delete(project)
                val currentId = settingsRepository.settings.firstOrNull()?.currentProjectId
                if (currentId == project.id) {
                    settingsRepository.setCurrentProjectId(null)
                }
                Result.Success(Unit)
            } catch (e: Exception) {
                Result.Failure(
                    AppError.Unknown("Could not delete project \"${project.name}\": ${e.message ?: "unknown error"}"),
                )
            }
        }

    /** Moves every project under [sourceRoot] to [targetRoot]. */
    override suspend fun moveAllProjectsTo(
        sourceRoot: File,
        targetRoot: File,
    ): Result<ProjectMoveResult> =
        moveProjects(sourceRoot, targetRoot, projectDao, editorTabDao)

    /** Zips the project into the app cache, ready to share. */
    override suspend fun exportProjectZip(project: ProjectEntity): Result<ProjectExport> =
        withContext(Dispatchers.IO) {
            val dir = File(project.rootPath)
            if (!dir.isDirectory) {
                return@withContext Result.Failure(
                    AppError.Unknown("Project directory not found."),
                )
            }
            val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val zipFile = File(exportsDir, "${project.name}.zip")
            if (zipFile.exists()) zipFile.delete()
            when (val result = exportProjectToZip(dir, zipFile)) {
                is Result.Success -> Result.Success(ProjectExport(zipFile, result.value))
                is Result.Failure -> result
            }
        }

    /**
     * Copies the contents of a SAF tree ([treeUri]) into a new project
     * directory. Files are copied recursively; directories are
     * recreated. If any entry fails, the copy continues with the rest
     * and the result is an honest [Result.Failure] naming the failed
     * entries — the partial directory is removed so a failed import
     * never leaves a half-copied project behind.
     */
    override suspend fun importFromSaf(treeUri: Uri, name: String): Result<ProjectEntity> =
        withContext(Dispatchers.IO) {
            val validationError = validateProjectName(name)
            if (validationError != null) return@withContext Result.Failure(validationError)

            val projectsDir = WorkspaceRoots.projectsDir(context)
            val dir = File(projectsDir, name)
            if (dir.exists()) {
                return@withContext Result.Failure(
                    AppError.Unknown("A project named \"$name\" already exists."),
                )
            }
            if (!dir.mkdirs()) {
                return@withContext Result.Failure(
                    AppError.Unknown("Could not create the project directory for \"$name\"."),
                )
            }
            val failures = mutableListOf<String>()
            try {
                copyTree(
                    resolver = context.contentResolver,
                    treeUri = treeUri,
                    parentDocumentId = DocumentsContract.getTreeDocumentId(treeUri),
                    targetDir = dir,
                    failures = failures,
                )
            } catch (e: Exception) {
                failures += "tree root: ${e.message ?: "unknown error"}"
            }
            if (failures.isNotEmpty()) {
                dir.deleteRecursively()
                return@withContext Result.Failure(
                    AppError.Unknown(
                        "Import of \"$name\" failed for ${failures.size} entr${if (failures.size == 1) "y" else "ies"}: " +
                            failures.take(3).joinToString("; "),
                    ),
                )
            }
            val now = System.currentTimeMillis()
            val project = ProjectEntity(
                id = UUID.randomUUID().toString(),
                name = name,
                rootPath = dir.absolutePath,
                createdAtMs = now,
                lastOpenedAtMs = now,
                safTreeUri = treeUri.toString(),
            )
            return@withContext try {
                projectDao.upsert(project)
                settingsRepository.setCurrentProjectId(project.id)
                Result.Success(project)
            } catch (e: Exception) {
                dir.deleteRecursively()
                Result.Failure(
                    AppError.Unknown("Could not save imported project \"$name\": ${e.message ?: "unknown error"}"),
                )
            }
        }

    /**
     * Copies picked storage files into a project directory
     * (v0.20.0). Same byte-copy as [importFromSaf], but into an
     * existing directory, and a colliding name is de-duplicated
     * instead of failing the import. A failed file is deleted
     * (no half-copied file is left) and the copy continues with
     * the rest; an all-failed import is a [Result.Failure].
     */
    override suspend fun importFiles(
        project: ProjectEntity,
        relativeDir: String,
        uris: List<Uri>,
    ): Result<ImportFilesResult> = withContext(Dispatchers.IO) {
        val targetDir = if (relativeDir.isEmpty()) File(project.rootPath) else File(project.rootPath, relativeDir)
        if (!targetDir.isDirectory) {
            return@withContext Result.Failure(
                AppError.NotFound("Directory \"${relativeDir.ifEmpty { "/" }}\" not found in \"${project.name}\"."),
            )
        }
        val resolver = context.contentResolver
        val imported = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (uri in uris) {
            val displayName = displayNameFor(resolver, uri)
            if (displayName == null || !PathValidator.isSafeChildName(displayName)) {
                failed += displayName ?: uri.toString()
                continue
            }
            val name = uniqueImportName(targetDir, displayName)
            val target = File(targetDir, name)
            try {
                resolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                } ?: run {
                    failed += displayName
                    continue
                }
                imported += name
            } catch (e: Exception) {
                target.delete()
                failed += "$displayName: ${e.message ?: "unknown error"}"
            }
        }
        if (imported.isEmpty() && failed.isNotEmpty()) {
            return@withContext Result.Failure(
                AppError.Unknown("Import failed: " + failed.take(3).joinToString("; ")),
            )
        }
        Result.Success(ImportFilesResult(imported, failed))
    }

    private fun displayNameFor(resolver: ContentResolver, uri: Uri): String? {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val name = cursor.getString(index)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    private fun validateProjectName(name: String): AppError? {
        if (!PathValidator.isSafeChildName(name)) {
            return AppError.InvalidPath(
                "Project name must not be blank and must not contain '/' or NUL characters.",
            )
        }
        return null
    }

    /**
     * Recursively copies one SAF tree level into [targetDir].
     * Failures are collected into [failures] (one entry per failed
     * file/directory) and the copy continues with the rest.
     */
    private fun copyTree(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocumentId: String,
        targetDir: File,
        failures: MutableList<String>,
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val cursor = resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null,
            null,
            null,
        ) ?: run {
            failures += "could not list $parentDocumentId"
            return
        }
        cursor.use {
            val idIndex = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIndex = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (it.moveToNext()) {
                val documentId = it.getString(idIndex)
                val displayName = it.getString(nameIndex) ?: continue
                val mimeType = it.getString(mimeIndex)
                if (!PathValidator.isSafeChildName(displayName)) {
                    failures += displayName
                    continue
                }
                val target = File(targetDir, displayName)
                try {
                    if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (!target.mkdirs() && !target.isDirectory) {
                            failures += displayName
                        } else {
                            copyTree(resolver, treeUri, documentId, target, failures)
                        }
                    } else {
                        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
                        resolver.openInputStream(documentUri)?.use { input ->
                            FileOutputStream(target).use { output -> input.copyTo(output) }
                        } ?: run { failures += displayName }
                    }
                } catch (e: Exception) {
                    failures += "$displayName: ${e.message ?: "unknown error"}"
                }
            }
        }
    }
}

/**
 * The move itself, as a Context-free function so it is unit-testable
 * with real temp directories (v0.10.0). [ProjectManagerImpl] is only
 * a thin wrapper around it.
 *
 * Order matters: (1) find the projects under the source root;
 * (2) fail fast on any name collision at the target, before
 * anything is copied; (3) per project, copy + verify by file
 * count, repoint its open tabs, repoint its Room row, then
 * remove the old directory. A failed copy deletes the partial
 * target and fails the whole move — but projects already moved
 * stay moved (their rows already point at the new location),
 * so re-running the move finishes the rest instead of looping.
 */
internal suspend fun moveProjects(
    sourceRoot: File,
    targetRoot: File,
    projectDao: ProjectDao,
    editorTabDao: EditorTabDao,
): Result<ProjectMoveResult> = withContext(Dispatchers.IO) {
    val source = try {
        sourceRoot.canonicalFile
    } catch (_: Exception) {
        sourceRoot
    }
    val target = try {
        targetRoot.canonicalFile
    } catch (_: Exception) {
        targetRoot
    }
    if (source == target) {
        return@withContext Result.Success(ProjectMoveResult(0, emptyList()))
    }
    val projects = try {
        projectDao.observeAll().first()
    } catch (e: Exception) {
        return@withContext Result.Failure(
            AppError.Unknown("Could not list projects: ${e.message ?: "unknown error"}"),
        )
    }
    fun isUnder(root: File, dir: File): Boolean =
        dir.path == root.path || dir.path.startsWith(root.path + File.separator)
    val toMove = projects.mapNotNull { project ->
        val dir = try {
            File(project.rootPath).canonicalFile
        } catch (_: Exception) {
            File(project.rootPath)
        }
        if (isUnder(source, dir)) project to dir else null
    }
    for ((_, dir) in toMove) {
        if (File(target, dir.name).exists()) {
            return@withContext Result.Failure(
                AppError.Unknown(
                    "A project named \"${dir.name}\" already exists at the new location — " +
                        "rename or delete it there first.",
                ),
            )
        }
    }
    val notes = mutableListOf<String>()
    var moved = 0
    for ((project, dir) in toMove) {
        val dest = File(target, dir.name)
        if (!dir.exists()) {
            // Row without a directory: repoint it, nothing to copy.
            projectDao.upsert(project.copy(rootPath = dest.absolutePath))
            moved++
            continue
        }
        if (!target.mkdirs() && !target.isDirectory) {
            return@withContext Result.Failure(
                AppError.Unknown("Could not create the new projects folder."),
            )
        }
        val copied = try {
            dir.copyRecursively(dest, overwrite = false)
        } catch (_: Exception) {
            false
        }
        val sourceCount = dir.walkTopDown().count { it.isFile }
        val destCount = if (dest.exists()) dest.walkTopDown().count { it.isFile } else -1
        if (!copied || destCount != sourceCount) {
            dest.deleteRecursively()
            return@withContext Result.Failure(
                AppError.Unknown("Could not copy project \"${project.name}\" — nothing was moved."),
            )
        }
        // Open tabs point at the old absolute paths — repoint them.
        // A tab failure must not lose the project move: tabs are
        // recoverable from the file list, so it becomes a note.
        try {
            val tabs = editorTabDao.observeForProject(project.id).first()
            for (tab in tabs) {
                val tabFile = File(tab.filePath)
                if (isUnder(dir, tabFile)) {
                    editorTabDao.upsert(
                        tab.copy(filePath = dest.absolutePath + tabFile.path.removePrefix(dir.path)),
                    )
                }
            }
        } catch (_: Exception) {
            notes += "Could not move the open tabs of \"${project.name}\" — reopen its files from the workspace."
        }
        projectDao.upsert(project.copy(rootPath = dest.absolutePath))
        moved++
        if (!dir.deleteRecursively()) {
            notes += "Copied \"${project.name}\", but the old copy could not be removed — delete ${dir.absolutePath} by hand."
        }
    }
    Result.Success(ProjectMoveResult(moved, notes))
}
