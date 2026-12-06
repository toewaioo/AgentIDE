package com.agentide.feature.workspace

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.agentide.core.database.ProjectEntity
import com.agentide.core.filesystem.FileEntry
import com.agentide.feature.editor.DiffStatBadge
import com.agentide.feature.editor.FileIconKind
import com.agentide.feature.editor.aggregateDiffStats
import com.agentide.feature.editor.fileIconColorFor
import com.agentide.feature.editor.fileIconKindFor
import com.agentide.feature.git.DiffStat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Workspace screen (redesigned v0.6.0 for simplicity).
 *
 * One job on this screen: browse the current project's files.
 * Project switching lives in a bottom sheet (tap the project
 * name at the top), so the project list no longer pushes the
 * file list down the page. Rows show only an icon and a name —
 * no sizes, no timestamps, no per-row buttons; rename/delete
 * are behind a long-press menu. New file/folder are behind one
 * "+" menu. The list refreshes itself from the filesystem
 * (realtime, v0.6.0): terminal, git and agent changes appear
 * without a manual refresh.
 *
 * Nothing here is fake: an empty project shows "No files yet",
 * a failed service call shows its real error with a retry
 * button, and every operation reports success or failure in
 * the Snackbar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(viewModel: WorkspaceViewModel, onOpenProject: () -> Unit) {
    val projects by viewModel.projects.collectAsState()
    val currentProject by viewModel.currentProject.collectAsState()
    val entries by viewModel.entries.collectAsState()
    val fileStats by viewModel.fileStats.collectAsState()
    val explorerError by viewModel.explorerError.collectAsState()
    val explorerLoading by viewModel.explorerLoading.collectAsState()
    val currentDir by viewModel.currentDir.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val searchResults by viewModel.searchResults.collectAsState()
    val exporting by viewModel.exporting.collectAsState()
    val context = LocalContext.current

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }
    // Export results arrive as one-shot events: the share sheet
    // opens with the ZIP or the single file.
    LaunchedEffect(Unit) {
        viewModel.shareRequests.collect { request ->
            shareFile(context, request.file, request.displayName, request.mimeType)
        }
    }

    var showProjectSheet by remember { mutableStateOf(false) }
    var projectToDelete by remember { mutableStateOf<ProjectEntity?>(null) }
    var showCreateProject by remember { mutableStateOf(false) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var showCreateFile by remember { mutableStateOf(false) }
    var showCreateDir by remember { mutableStateOf(false) }
    var entryToRename by remember { mutableStateOf<FileEntry?>(null) }
    var entryToDelete by remember { mutableStateOf<FileEntry?>(null) }
    var newMenuExpanded by remember { mutableStateOf(false) }

    // Import files from storage into the current directory
    // (v0.20.0): the system picker, any file type, several at
    // once. The ViewModel copies them in and reloads the list.
    val importFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents(),
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importFiles(uris)
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            // Keep read access to the tree for the import copy.
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            pendingImportUri = uri
        }
    }

    val searching = searchResults != null
    val shownEntries = searchResults ?: entries
    val sheetState = rememberModalBottomSheetState()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
        ) {
            // Current project — tap to switch (bottom sheet).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { showProjectSheet = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        currentProject?.name ?: "Choose a project",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Switch project")
                }
            }

            if (currentProject == null) {
                Text(
                    "No project selected — tap above to create or open one.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { viewModel.onSearchQueryChange(it) },
                    label = { Text("Search files") },
                    singleLine = true,
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            TextButton(onClick = { viewModel.clearSearch() }) { Text("Clear") }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
                if (!searching) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        if (currentDir.isNotEmpty()) {
                            IconButton(onClick = { viewModel.navigateUp() }) {
                                Icon(Icons.Filled.ArrowUpward, contentDescription = "Up one level")
                            }
                        }
                        Text(
                            text = if (currentDir.isEmpty()) "/" else "/$currentDir",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Box {
                            IconButton(onClick = { newMenuExpanded = true }) {
                                Icon(Icons.Filled.Add, contentDescription = "New file or folder")
                            }
                            DropdownMenu(
                                expanded = newMenuExpanded,
                                onDismissRequest = { newMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("New file") },
                                    onClick = {
                                        newMenuExpanded = false
                                        showCreateFile = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("New folder") },
                                    onClick = {
                                        newMenuExpanded = false
                                        showCreateDir = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Import file") },
                                    onClick = {
                                        newMenuExpanded = false
                                        importFilesLauncher.launch("*/*")
                                    },
                                )
                            }
                        }
                    }
                }
                if (explorerLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (explorerError != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Could not list files: $explorerError",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(onClick = { viewModel.refreshExplorer() }) {
                            Text("Retry")
                        }
                    }
                }
                if (explorerError == null && shownEntries.isEmpty() && !explorerLoading) {
                    Text(
                        if (searching) "No files match \"$searchQuery\"."
                        else "No files yet — tap + to create one.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(shownEntries, key = { it.relativePath }) { entry ->
                        // Git badges (v0.20.0): files read their own
                        // stats, folders aggregate their children —
                        // the same numbers the editor drawer shows.
                        val stats = if (entry.isDirectory) {
                            aggregateDiffStats(fileStats, entry.relativePath)
                        } else {
                            fileStats[entry.relativePath] ?: DiffStat(0, 0)
                        }
                        EntryRow(
                            entry = entry,
                            stats = stats,
                            onOpen = { viewModel.openEntry(entry, onOpenProject) },
                            onRename = { entryToRename = entry },
                            onDelete = { entryToDelete = entry },
                            onExport = { viewModel.exportFile(entry) },
                        )
                    }
                }
            }
        }
    }

    if (showProjectSheet) {
        ModalBottomSheet(
            onDismissRequest = { showProjectSheet = false },
            sheetState = sheetState,
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    "Projects",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                if (projects.isEmpty()) {
                    Text(
                        "No projects yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                LazyColumn {
                    items(projects, key = { it.id }) { project ->
                        ProjectRow(
                            project = project,
                            selected = project.id == currentProject?.id,
                            onOpen = {
                                viewModel.openProject(project)
                                showProjectSheet = false
                            },
                            onExport = {
                                showProjectSheet = false
                                viewModel.exportProject(project)
                            },
                            onDelete = { projectToDelete = project },
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 12.dp),
                ) {
                    Button(onClick = {
                        showProjectSheet = false
                        showCreateProject = true
                    }) { Text("New project") }
                    OutlinedButton(onClick = {
                        showProjectSheet = false
                        importLauncher.launch(null)
                    }) { Text("Import folder") }
                }
            }
        }
    }

    if (exporting) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Exporting…") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Zipping the project — gitignored files, node_modules and build output are left out.")
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {},
        )
    }
    if (showCreateProject) {
        NameDialog(
            title = "New project",
            label = "Project name",
            confirmLabel = "Create",
            onDismiss = { showCreateProject = false },
            onConfirm = { name ->
                showCreateProject = false
                viewModel.createProject(name)
            },
        )
    }
    pendingImportUri?.let { uri ->
        NameDialog(
            title = "Import folder as project",
            label = "Project name",
            confirmLabel = "Import",
            onDismiss = { pendingImportUri = null },
            onConfirm = { name ->
                pendingImportUri = null
                viewModel.importFromSaf(uri, name)
            },
        )
    }
    projectToDelete?.let { project ->
        AlertDialog(
            onDismissRequest = { projectToDelete = null },
            title = { Text("Delete project?") },
            text = {
                Text(
                    "Delete \"${project.name}\" and all of its files? " +
                        "This cannot be undone.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    projectToDelete = null
                    viewModel.deleteProject(project)
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { projectToDelete = null }) { Text("Cancel") }
            },
        )
    }
    if (showCreateFile) {
        NameDialog(
            title = "New file",
            label = "File name",
            confirmLabel = "Create",
            onDismiss = { showCreateFile = false },
            onConfirm = { name ->
                showCreateFile = false
                viewModel.createFile(name)
            },
        )
    }
    if (showCreateDir) {
        NameDialog(
            title = "New directory",
            label = "Directory name",
            confirmLabel = "Create",
            onDismiss = { showCreateDir = false },
            onConfirm = { name ->
                showCreateDir = false
                viewModel.createDirectory(name)
            },
        )
    }
    entryToRename?.let { entry ->
        NameDialog(
            title = "Rename",
            label = "New name",
            initial = entry.name,
            confirmLabel = "Rename",
            onDismiss = { entryToRename = null },
            onConfirm = { name ->
                entryToRename = null
                viewModel.renameEntry(entry, name)
            },
        )
    }
    entryToDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { entryToDelete = null },
            title = { Text("Delete ${if (entry.isDirectory) "directory" else "file"}?") },
            text = {
                Text(
                    "Delete \"${entry.name}\"" +
                        (if (entry.isDirectory) " and everything inside it" else "") +
                        "? This cannot be undone.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    entryToDelete = null
                    viewModel.deleteEntry(entry)
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { entryToDelete = null }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectRow(
    project: ProjectEntity,
    selected: Boolean,
    onOpen: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onOpen,
                    onLongClick = { menuExpanded = true },
                )
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Folder,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                project.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "Current project",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            DropdownMenuItem(
                text = { Text("Export as ZIP") },
                onClick = {
                    menuExpanded = false
                    onExport()
                },
            )
            DropdownMenuItem(
                text = { Text("Delete") },
                onClick = {
                    menuExpanded = false
                    onDelete()
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(
    entry: FileEntry,
    stats: DiffStat,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onOpen,
                    onLongClick = { menuExpanded = true },
                )
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // VS Code style (v0.20.0): per-language icon colour;
            // folders keep the theme primary.
            val kind = fileIconKindFor(entry.name, entry.isDirectory, false)
            Icon(
                when (kind) {
                    FileIconKind.FOLDER -> Icons.Filled.Folder
                    FileIconKind.FOLDER_OPEN -> Icons.Filled.FolderOpen
                    FileIconKind.CODE -> Icons.Filled.Code
                    FileIconKind.TEXT -> Icons.Filled.Description
                    FileIconKind.IMAGE -> Icons.Filled.Image
                    FileIconKind.FILE -> Icons.Filled.InsertDriveFile
                },
                contentDescription = null,
                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary
                else fileIconColorFor(entry.name),
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            ) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    secondaryLineFor(entry),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DiffStatBadge(stats)
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            if (!entry.isDirectory) {
                DropdownMenuItem(
                    text = { Text("Export file") },
                    onClick = {
                        menuExpanded = false
                        onExport()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Rename") },
                onClick = {
                    menuExpanded = false
                    onRename()
                },
            )
            DropdownMenuItem(
                text = { Text("Delete") },
                onClick = {
                    menuExpanded = false
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun NameDialog(
    title: String,
    label: String,
    initial: String = "",
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; error = null },
                    label = { Text(label) },
                    singleLine = true,
                    isError = error != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Text(error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (name.isBlank() || name.contains('/') || name.contains('\u0000')) {
                    error = "Name must not be blank and must not contain '/' or NUL characters."
                } else {
                    onConfirm(name.trim())
                }
            }) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * Second line under a workspace row's name (v0.20.0, VS Code
 * style): files show "size • modified", folders show the
 * modified date only.
 */
private fun secondaryLineFor(entry: FileEntry): String =
    if (entry.isDirectory) formatModifiedTime(entry.lastModifiedMs)
    else "${formatFileSize(entry.sizeBytes)} • ${formatModifiedTime(entry.lastModifiedMs)}"

/**
 * Human file size (v0.20.0): "512 B", "12.3 KB", "1.2 MB".
 * Pure, so it is unit-testable.
 */
internal fun formatFileSize(bytes: Long): String {
    if (bytes < 0) return "0 B"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "${trimOneDecimal(kb)} KB"
    val mb = kb / 1024.0
    if (mb < 1024) return "${trimOneDecimal(mb)} MB"
    return "${trimOneDecimal(mb / 1024.0)} GB"
}

private fun trimOneDecimal(value: Double): String {
    val rounded = Math.round(value * 10) / 10.0
    return if (rounded == Math.floor(rounded)) "${rounded.toInt()}" else "$rounded"
}

/**
 * Human modified time (v0.20.0): today shows the time only
 * ("14:20"), this year shows "Dec 1", older shows
 * "Dec 1, 2025". Month names are US English so the output is
 * the same on every device. [nowMs] is injectable so tests can
 * pin the boundaries; it defaults to the wall clock.
 */
internal fun formatModifiedTime(ms: Long, nowMs: Long = System.currentTimeMillis()): String {
    val cal = Calendar.getInstance().apply { timeInMillis = ms }
    val now = Calendar.getInstance().apply { timeInMillis = nowMs }
    val sameDay = cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
        cal.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
    val pattern = when {
        sameDay -> "HH:mm"
        cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) -> "MMM d"
        else -> "MMM d, yyyy"
    }
    return SimpleDateFormat(pattern, Locale.US).format(cal.time)
}

/**
 * Hands a file to the Android share sheet (v0.11.0). The URI
 * comes from the app's FileProvider, so the receiving app gets
 * read access to that one file only.
 */
private fun shareFile(context: Context, file: File, displayName: String, mimeType: String) {
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file,
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, displayName)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Share $displayName"))
}
