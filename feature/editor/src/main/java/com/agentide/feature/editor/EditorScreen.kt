package com.agentide.feature.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import com.agentide.core.common.settings.AppTheme
import com.agentide.core.database.EditorTabEntity
import com.agentide.editor.bridge.EditorDiagnostic
import com.agentide.feature.editor.sora.SoraEditorController
import com.agentide.feature.editor.sora.SoraLanguage
import com.agentide.feature.editor.sora.SoraPatchArgs
import com.agentide.feature.terminal.TerminalPanel
import com.agentide.feature.git.DiffStat
import io.github.rosemoe.sora.widget.CodeEditor
import kotlinx.coroutines.launch

/**
 * Native code editor screen (v0.23.0).
 *
 * Ko asked for a native custom code editor after four rounds of the
 * Monaco/WebView editor rendering a black void on his phone (the
 * WebView's `height: 100%` chain resolved to 0 px, so Monaco had no
 * surface). The editor is now Sora (vendored SoraX) in an
 * [AndroidView]: a real code editor that only draws visible lines,
 * with TextMate highlighting, a completion window and diagnostic
 * squiggles — no WebView anywhere. The terminal is native too,
 * since v0.5.0. The v0.22.0 virtualized chunk editor (one
 * BasicTextField per ~100-line chunk) is deleted: Sora replaces
 * it, and Ko rejected the chunk editor on his phone.
 *
 * IDE layout (v0.8.0): a file-tree drawer on the left
 * ([FileTreeViewModel]) and the project's terminal as a panel on
 * the right ([TerminalPanel] — its OWN multi-tab terminal,
 * independent of the Terminal tab since v0.8.2, with + for a new
 * shell). On a phone both are overlays: the drawer opens from
 * the ☰ menu at the top left (v0.8.8), the terminal from the
 * toolbar icon (v0.22.1 — moved there from the floating button,
 * Ko: the FAB covered the text). Save, Find, Replace, Format
 * and zoom live in the ⋮ overflow menu.
 *
 * Tabs come from Room ([EditorTabDao]); opening a file from the
 * Workspace arrives via [EditorNavigation]. The 10 MiB large-file
 * guard lives in [EditorViewModel]; image files open in a viewer
 * instead of the text field (v0.8.8).
 */

/** Live-update poll cadence (v0.8.3): tree + open file re-checked this often. */
private const val POLL_INTERVAL_MS = 2_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    viewModel: EditorViewModel,
    onNavigateToWorkspace: () -> Unit,
    fileTreeViewModel: FileTreeViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsState()
    val project by viewModel.currentProject.collectAsState()
    val tabs by viewModel.tabs.collectAsState()
    val activeTab by viewModel.activeTab.collectAsState()
    val error by viewModel.error.collectAsState()
    val externalChange by viewModel.externalChange.collectAsState()
    val editorText by viewModel.text.collectAsState()
    val cursor by viewModel.cursor.collectAsState()
    val editorLanguage by viewModel.editorLanguage.collectAsState()
    val editorLoading by viewModel.editorLoading.collectAsState()
    val formatMessage by viewModel.formatMessage.collectAsState()
    val isFormatting by viewModel.isFormatting.collectAsState()
    val imageBytes by viewModel.imageBytes.collectAsState()
    val diagnostics by viewModel.diagnostics.collectAsState()
    val lspStatus by viewModel.lspStatus.collectAsState()
    val hoverText by viewModel.hoverText.collectAsState()
    val renameWord by viewModel.renameWord.collectAsState()
    val notice by viewModel.notice.collectAsState()

    // Image tabs (v0.8.8): the file renders in a viewer, not the
    // text field. Derived from the extension — no Room change.
    val currentTab = activeTab
    val isImage = currentTab != null && isViewableImage(currentTab.filePath)
    val imageScrollState = rememberScrollState()

    // Sora editor (v0.23.0): the CodeEditor is a View hosted in
    // an AndroidView; this controller bridges it to the ViewModel
    // (text/cursor reports one way, commands the other). It is
    // remembered across recompositions — the editor survives tab
    // switches and theme changes; only its language/theme/font
    // are re-applied through the update block.
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val controller = remember {
        SoraEditorController(
            context = context,
            scope = scope,
            commands = viewModel.editorCommands,
            onTextChanged = { text, line, column, offset ->
                viewModel.onSoraTextChanged(text, line, column, offset)
            },
            onSelectionChanged = { line, column, offset ->
                viewModel.onSoraSelectionChanged(line, column, offset)
            },
            onTextSizeChanged = { sizePx ->
                // Sora's built-in pinch zoom reports its new size
                // in px; the Settings slider (sp) stays in sync.
                with(density) { viewModel.setEditorFontSizeSp(sizePx.toSp().value) }
            },
            completionProvider = { line, column, prefix ->
                viewModel.lspCompletion(line, column, prefix)
            },
        )
    }

    // Decoded image for the active image tab (v0.8.8): decoded off
    // the main thread, downsampled (see decodeSampled). Hoisted so
    // the status bar can show the dimensions.
    var bitmap by remember(currentTab?.id) { mutableStateOf<Bitmap?>(null) }
    var decodeAttempted by remember(currentTab?.id) { mutableStateOf(false) }
    LaunchedEffect(imageBytes) {
        decodeAttempted = false
        bitmap = withContext(Dispatchers.IO) { decodeSampled(imageBytes) }
        decodeAttempted = true
    }

    val darkTheme = when (settings.theme) {
        AppTheme.SYSTEM -> isSystemInDarkTheme()
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
    }
    val colorScheme = MaterialTheme.colorScheme
    // Sora theme patches (v0.23.0): the token colours come from
    // the bundled darcula/quietlight TextMate theme; only the
    // editor chrome is patched to AgentIDE's Material scheme.
    val soraPatches = remember(darkTheme, colorScheme) {
        val surface = if (darkTheme) Color(0xFF0D1117) else Color.White
        SoraPatchArgs(
            isDark = darkTheme,
            editorSurface = surface.toArgb(),
            surfaceContainer = colorScheme.surfaceContainer.toArgb(),
            highSurfaceContainer = colorScheme.surfaceContainerHigh.toArgb(),
            onSurface = colorScheme.onSurface.toArgb(),
            selectionBg = colorScheme.primary.copy(alpha = 0.25f).toArgb(),
            handleColor = colorScheme.primary.toArgb(),
            gutterColor = surface.toArgb(),
            currentLine = colorScheme.primary.copy(alpha = 0.08f).toArgb(),
            dividerColor = colorScheme.outlineVariant.toArgb(),
            errorColor = colorScheme.error.toArgb(),
        )
    }

    val fontSizeSp = settings.editorFontSize.sp
    val lineHeight = (settings.editorFontSize * 1.5f).sp

    var showFind by remember { mutableStateOf(false) }
    var showReplace by remember { mutableStateOf(false) }
    var showProblems by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var infoMessage by remember { mutableStateOf<String?>(null) }

    val language = editorLanguage ?: "plaintext"
    val text = editorText
    val lineCount = remember(text) { text.count { it == '\n' } + 1 }
    val matchCount = remember(text, findQuery) {
        if (findQuery.isEmpty()) 0
        else text.split(findQuery, ignoreCase = true).size - 1
    }
    val cursorLine = cursor.line
    val cursorColumn = cursor.column

    // Worst severity counts for the status bar and the Problems
    // menu item (v0.14.0).
    val errorCount = diagnostics.count { it.severity == "error" }
    val warningCount = diagnostics.count { it.severity == "warning" }

    val currentProject = project
    if (currentProject == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Editor", style = MaterialTheme.typography.headlineMedium)
            Text(
                "No project selected — create or open one in Workspace.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onNavigateToWorkspace) { Text("Open workspace") }
        }
        return
    }

    // IDE layout (v0.8.0): file-tree drawer on the left, project
    // terminal panel on the right. On a phone both are overlays
    // (the screen is too narrow for three permanent panes); the
    // drawer opens from the ☰ menu, the terminal from the FAB.
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var terminalOpen by remember { mutableStateOf(false) }
    var overflowExpanded by remember { mutableStateOf(false) }

    // Live-update poll (v0.8.3): every 2 s, re-list the visible
    // tree directories and re-stat the open file. The FileObserver
    // stream is the fast path, but it did not surface agent edits
    // on Ko's phone — this poll is the safety net that makes the
    // tree and the editor text follow the agent anyway. The polls
    // are idempotent (no-op when nothing changed) and stop when
    // this screen leaves composition.
    LaunchedEffect(Unit) {
        while (true) {
            delay(POLL_INTERVAL_MS)
            fileTreeViewModel.pollNow()
            viewModel.pollNow()
        }
    }

    // The tree's git stats are only computed while the drawer is
    // open (v0.8.9): they are invisible otherwise, and the proot
    // git spawns are the heaviest recurring work in the editor.
    // targetValue fires the moment the drawer starts opening, so
    // the badges are ready by the time it settles.
    LaunchedEffect(drawerState.targetValue) {
        fileTreeViewModel.setDrawerOpen(drawerState.targetValue == DrawerValue.Open)
    }

    // gesturesEnabled = false (v0.23.3): the drawer's edge
    // swipe competed with the Sora editor's scrolling — the
    // drawer held the start of every drag to decide whether
    // it was a drawer swipe, so scrolling felt laggy and a
    // slightly diagonal scroll opened the drawer instead
    // ("ရောနေသလိုပဲ", Ko 2026-12-02). The editor owns all
    // touch gestures now; the drawer opens only from the ☰
    // button, and closes from its ✕ icon, a scrim tap or
    // back (v0.23.4).
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = false,
        drawerContent = {
            FileTreeDrawer(
                projectName = currentProject.name,
                viewModel = fileTreeViewModel,
                showRows = drawerState.currentValue != DrawerValue.Closed ||
                    drawerState.targetValue != DrawerValue.Closed,
                onOpenFile = { path ->
                    fileTreeViewModel.openFile(path)
                    scope.launch { drawerState.close() }
                },
                onClose = { scope.launch { drawerState.close() } },
            )
        },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
    // imePadding is REQUIRED here (v0.21.2 restores it): the app
    // is edge-to-edge (MainActivity.enableEdgeToEdge), so
    // adjustResize does not shrink the layout — without
    // imePadding the keyboard covers the text. Removing it in
    // v0.21.1 put the text under the keyboard.
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        // Top bar (v0.8.8 — replaces the old Files/Terminal/Save/
        // Find toolbar row): ☰ opens the file-tree drawer, the
        // title is the open file, the terminal icon opens the
        // terminal panel (v0.22.1 — moved here from the floating
        // button, Ko: the FAB covered the text), ⋮ holds Save /
        // Find / Replace / Format / zoom.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                Icon(Icons.Filled.Menu, contentDescription = "Files")
            }
            Text(
                currentTab?.filePath?.substringAfterLast('/') ?: currentProject.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!terminalOpen) {
                IconButton(onClick = { terminalOpen = true }) {
                    Icon(Icons.Filled.Terminal, contentDescription = "Terminal")
                }
            }
            // The ⋮ button and its menu share one Box (v0.18.0):
            // a DropdownMenu positions itself against its parent
            // layout, so as a direct child of the full-width Row
            // it opened at the top-LEFT of the screen instead of
            // under the ⋮ button (Ko's screenshot). Inside this
            // Box it anchors to the button, top-right, as expected.
            Box {
                IconButton(onClick = { overflowExpanded = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More")
                }
                DropdownMenu(
                    expanded = overflowExpanded,
                    onDismissRequest = { overflowExpanded = false },
                ) {
                DropdownMenuItem(
                    text = { Text("Save") },
                    onClick = { viewModel.saveFile(); overflowExpanded = false },
                    enabled = currentTab != null && !isImage,
                )
                DropdownMenuItem(
                    text = { Text("Find") },
                    onClick = {
                        showFind = !showFind
                        if (!showFind) showReplace = false
                        overflowExpanded = false
                    },
                    enabled = !isImage,
                )
                DropdownMenuItem(
                    text = { Text("Replace") },
                    onClick = {
                        showFind = true
                        showReplace = !showReplace
                        overflowExpanded = false
                    },
                    enabled = !isImage,
                )
                DropdownMenuItem(
                    text = { Text(if (isFormatting) "Formatting…" else "Format") },
                    onClick = { viewModel.formatCurrentFile(); overflowExpanded = false },
                    enabled = currentTab != null && !isFormatting && !isImage,
                )
                DropdownMenuItem(
                    text = { Text("Problems (${diagnostics.size})") },
                    onClick = { showProblems = true; overflowExpanded = false },
                    enabled = !isImage,
                )
                DropdownMenuItem(
                    text = { Text("Go to definition") },
                    onClick = { viewModel.goToDefinition(); overflowExpanded = false },
                    enabled = currentTab != null && !isImage,
                )
                DropdownMenuItem(
                    text = { Text("Complete") },
                    onClick = { viewModel.requestCompletion(); overflowExpanded = false },
                    enabled = currentTab != null && !isImage,
                )
                DropdownMenuItem(
                    text = { Text("Symbol info") },
                    onClick = { viewModel.requestHover(); overflowExpanded = false },
                    enabled = currentTab != null && !isImage,
                )
                DropdownMenuItem(
                    text = { Text("Rename symbol") },
                    onClick = { viewModel.requestRename(); overflowExpanded = false },
                    enabled = currentTab != null && !isImage,
                )
                DropdownMenuItem(
                    text = { Text("Zoom in (A+)") },
                    onClick = { viewModel.zoomIn(); overflowExpanded = false },
                )
                DropdownMenuItem(
                    text = { Text("Zoom out (A-)") },
                    onClick = { viewModel.zoomOut(); overflowExpanded = false },
                )
                }
            }
        }

        // Tab row (Room tabs: file name, dirty dot, close button).
        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(tabs, key = { it.id }) { tab ->
                TabChip(
                    tab = tab,
                    selected = tab.id == activeTab?.id,
                    onSelect = { viewModel.activateTab(tab) },
                    onClose = { viewModel.closeTab(tab) },
                )
            }
        }

        if (showFind) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = findQuery,
                    onValueChange = { findQuery = it },
                    label = { Text("Find") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (findQuery.isEmpty()) "" else "$matchCount found",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { viewModel.findPrevious(findQuery) }) { Text("↑") }
                OutlinedButton(onClick = { viewModel.findNext(findQuery) }) { Text("↓") }
                TextButton(onClick = { showFind = false; showReplace = false }) { Text("✕") }
            }
        }
        if (showReplace) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = replaceQuery,
                    onValueChange = { replaceQuery = it },
                    label = { Text("Replace with") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { viewModel.replaceCurrent(findQuery, replaceQuery) }) {
                    Text("Replace")
                }
                OutlinedButton(onClick = {
                    val count = viewModel.replaceAll(findQuery, replaceQuery)
                    infoMessage = "Replaced $count occurrence${if (count == 1) "" else "s"}."
                }) { Text("All") }
            }
        }

        if (error != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    error!!,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { viewModel.clearError() }) { Text("Dismiss") }
            }
        }
        // Realtime external change (v0.6.0): the open file changed
        // on disk (terminal / agent). Clean editors reload silently
        // in the ViewModel; this banner is only for the cases that
        // need the user's call.
        if (externalChange != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (externalChange!!.kind == ExternalFileChange.Kind.DELETED)
                        "This file was deleted on disk."
                    else
                        "This file changed on disk.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                if (externalChange!!.kind == ExternalFileChange.Kind.DELETED) {
                    TextButton(onClick = { viewModel.recreateDeletedFile() }) { Text("Save to recreate") }
                    TextButton(onClick = { viewModel.dismissExternalChange() }) { Text("Dismiss") }
                } else {
                    TextButton(onClick = { viewModel.reloadExternalChange() }) { Text("Reload") }
                    TextButton(onClick = { viewModel.keepMyEdits() }) { Text("Keep mine") }
                }
            }
        }
        if (infoMessage != null) {
            Text(
                infoMessage!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        if (formatMessage != null) {
            Text(
                formatMessage!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        if (notice != null) {
            Text(
                notice!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }

        if (tabs.isEmpty()) {
            Text(
                "No file open — open a file from Workspace to start editing.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        // Hover dialog (v0.21.0): the server's info for the symbol
        // at the cursor. Plain text — servers return Markdown, and
        // rendering it is a later step if Ko wants it.
        if (hoverText != null) {
            AlertDialog(
                onDismissRequest = { viewModel.clearHover() },
                confirmButton = {
                    TextButton(onClick = { viewModel.clearHover() }) { Text("Close") }
                },
                title = { Text("Symbol info") },
                text = {
                    Text(
                        hoverText!!,
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    )
                },
            )
        }

        // Rename dialog (v0.21.0): prefilled with the word at the
        // cursor; the ViewModel asks the server where that symbol
        // is used and edits every occurrence.
        if (renameWord != null) {
            var newName by remember(renameWord) { mutableStateOf(renameWord!!) }
            AlertDialog(
                onDismissRequest = { viewModel.cancelRename() },
                confirmButton = {
                    TextButton(onClick = { viewModel.renameSymbol(newName.trim()) }) {
                        Text("Rename")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.cancelRename() }) { Text("Cancel") }
                },
                title = { Text("Rename symbol") },
                text = {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
            )
        }

        // Sora editor: the CodeEditor (a View) is hosted in an
        // AndroidView below. Its text lives in the editor; the
        // ViewModel mirrors it in [EditorViewModel.text] for
        // save, find and the status bar.
        if (editorLoading && text.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else if (activeTab != null) {
            if (isImage) {
                // Image viewer (v0.8.8): the picture, scaled to
                // the width, scrollable both ways. Bitmaps are
                // decoded downsampled (see decodeSampled), so a
                // phone photo does not eat tens of MB of RAM.
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth().background(Color.Black)
                        .verticalScroll(imageScrollState)
                        .horizontalScroll(rememberScrollState()),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    when {
                        bitmap != null -> Image(
                            bitmap!!.asImageBitmap(),
                            contentDescription = currentTab?.filePath,
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        decodeAttempted -> Text(
                            "Could not decode this image.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            modifier = Modifier.padding(16.dp),
                        )
                        else -> CircularProgressIndicator(modifier = Modifier.padding(16.dp))
                    }
                }
            } else {
            // Sora editor (v0.23.0): the vendored SoraX CodeEditor
            // in an AndroidView — it only draws visible lines, so
            // a keystroke no longer lays out the whole document
            // (the v0.22.0 chunk editor's job, now deleted). The
            // controller owns the editor; the ViewModel owns the
            // file. Pinch zoom is Sora's built-in (6sp..100sp);
            // Tab/auto-indent/completion/diagnostics are Sora's
            // too, fed by the ViewModel's language server.
            AndroidView(
                factory = { ctx ->
                    val editor = CodeEditor(ctx)
                    controller.attach(
                        editor,
                        initialText = viewModel.text.value,
                        initialLine = viewModel.cursor.value.line,
                        initialColumn = viewModel.cursor.value.column,
                        pinchMinPx = with(density) { 6.sp.toPx() },
                        pinchMaxPx = with(density) { 100.sp.toPx() },
                    )
                    editor
                },
                update = {
                    controller.update(
                        scope = SoraLanguage.scopeForFileName(
                            currentTab?.filePath ?: "",
                        ),
                        patches = soraPatches,
                        fontSizePx = with(density) { fontSizeSp.toPx() },
                        tabSize = EditorViewModel.TAB_WIDTH_SPACES,
                        diagnostics = diagnostics,
                    )
                },
                onRelease = { controller.release() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            }
        }

        // Status bar: cursor position, language, line count — or
        // dimensions + size for an image tab (v0.8.8).
        if (activeTab != null) {
            Text(
                if (isImage) {
                    val kb = (imageBytes?.size ?: 0) / 1024
                    val dims = bitmap?.let { "${it.width} × ${it.height}" } ?: "…"
                    "$dims  •  $kb KB"
                } else {
                    val problems = buildString {
                        if (errorCount > 0) append("  •  $errorCount errors")
                        if (warningCount > 0) append("  •  $warningCount warnings")
                    }
                    "Ln $cursorLine, Col $cursorColumn  •  $language  •  $lineCount lines$problems"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
            } // Column: editor content.
            // Right terminal panel (v0.8.0, sizing fixed v0.8.1,
            // multi-tab + independent of the Terminal tab v0.8.2):
            // dimming scrim + panel sliding in from the right,
            // showing the panel's own terminals — each tab is its
            // own shell, so the panel can run something while the
            // Terminal tab runs something else.
            AnimatedVisibility(
                visible = terminalOpen,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.32f))
                        .clickable { terminalOpen = false },
                )
            }
            AnimatedVisibility(
                visible = terminalOpen,
                enter = slideInHorizontally(initialOffsetX = { it }),
                exit = slideOutHorizontally(targetOffsetX = { it }),
                modifier = Modifier.align(Alignment.CenterEnd)
                    .fillMaxHeight().fillMaxWidth(0.92f),
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 8.dp,
                ) {
                    TerminalPanel(onClose = { terminalOpen = false })
                }
            }
        } // Box: editor + terminal overlay.
    } // ModalNavigationDrawer.

    // Problems sheet (v0.14.0): diagnostics for the open file.
    // Tapping a row jumps the cursor to that diagnostic's line.
    if (showProblems) {
        ModalBottomSheet(onDismissRequest = { showProblems = false }) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Problems", style = MaterialTheme.typography.titleMedium)
                Text(
                    lspStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                )
                if (diagnostics.isEmpty()) {
                    Text(
                        "No problems in this file.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                } else {
                    LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                        items(
                            diagnostics,
                            key = { "${it.line}:${it.column}:${it.message}" },
                        ) { diagnostic ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    viewModel.jumpToLine(diagnostic.line + 1, diagnostic.column + 1)
                                    showProblems = false
                                }.padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier.size(8.dp)
                                        .background(
                                            diagnosticColor(diagnostic.severity),
                                            RoundedCornerShape(4.dp),
                                        )
                                        .align(Alignment.CenterVertically),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        diagnostic.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        "Line ${diagnostic.line + 1}, Col ${diagnostic.column + 1}" +
                                            (diagnostic.source?.let { "  •  $it" } ?: ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Decodes image bytes with downsampling (v0.8.8): a phone photo
 * decodes to tens of MB of RAM at full size, so the longest side
 * is capped at 2048 px. Returns null when the bytes are not a
 * decodable image (corrupt file, unsupported format).
 */
private fun decodeSampled(bytes: ByteArray?, maxDimension: Int = 2048): Bitmap? {
    if (bytes == null) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension) {
        sample *= 2
    }
    return BitmapFactory.decodeByteArray(
        bytes, 0, bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )
}

@Composable
private fun TabChip(
    tab: EditorTabEntity,
    selected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 2.dp),
    ) {
        TextButton(onClick = onSelect) {
            Text(
                tab.filePath.substringAfterLast('/') + if (tab.isDirty) " •" else "",
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
            )
        }
        TextButton(onClick = onClose) {
            Text("×", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Left sidebar: project file tree (v0.8.0, restyled v0.8.2).
 *
 * A folder row expands/collapses on tap; a file row opens it in
 * the editor (and the drawer closes — the caller handles that).
 * Rows carry a type icon (open/closed folder, code, document,
 * image), the selected file gets a rounded highlighted row, and
 * the header shows the project name with the top-level item
 * count. The tree refreshes live from the filesystem, so files
 * created by the terminal or the agent show up without
 * reopening anything.
 */
@Composable
private fun FileTreeDrawer(
    projectName: String,
    viewModel: FileTreeViewModel,
    /** False while the drawer is fully closed (v0.8.9): the rows
     *  are not composed off-screen on every tree/stats change. */
    showRows: Boolean,
    onOpenFile: (String) -> Unit,
    /** Close icon in the header (v0.23.4, Ko). */
    onClose: () -> Unit,
) {
    val nodes by viewModel.nodes.collectAsState()
    val selectedPath by viewModel.selectedPath.collectAsState()
    val treeError by viewModel.error.collectAsState()
    val fileStats by viewModel.fileStats.collectAsState()
    val branch by viewModel.branch.collectAsState()
    val rows = remember(nodes) { flattenTree(nodes) }

    ModalDrawerSheet(modifier = Modifier.fillMaxWidth(0.85f)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Header (v0.23.4): project name + ✕ to close the
            // drawer — the edge swipe is off (v0.23.3), so the
            // drawer needs an explicit close affordance.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    projectName,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, contentDescription = "Close files")
                }
            }
            // VS Code style (v0.20.0): branch + count, no
            // instructional text — the chevrons say it.
            Text(
                (if (branch != null) "$branch • " else "") + "${nodes.size} items",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            treeError?.let { message ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { viewModel.clearError() }) { Text("Dismiss") }
                }
            }
            if (rows.isEmpty()) {
                Text(
                    "No files yet — create one from the Workspace page.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            if (showRows) {
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                items(rows, key = { it.first.entry.relativePath }) { (node, depth) ->
                    val isSelected = node.entry.relativePath == selectedPath
                    val kind = fileIconKindFor(node.entry.name, node.entry.isDirectory, node.expanded)
                    val primary = MaterialTheme.colorScheme.primary
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.surfaceContainerHigh
                                else Color.Transparent,
                            )
                            // Selected-row bar (v0.20.0): a 3 dp
                            // primary strip at the left edge, drawn
                            // behind so it always matches the row
                            // height.
                            .drawBehind {
                                if (isSelected) {
                                    drawRoundRect(
                                        color = primary,
                                        topLeft = Offset(0f, 4.dp.toPx()),
                                        size = Size(3.dp.toPx(), size.height - 8.dp.toPx()),
                                        cornerRadius = CornerRadius(1.5.dp.toPx()),
                                    )
                                }
                            }
                            .clickable {
                                if (node.entry.isDirectory) {
                                    viewModel.toggleDir(node.entry.relativePath)
                                } else {
                                    onOpenFile(node.entry.relativePath)
                                }
                            }
                            .padding(
                                start = (depth * 20 + 4).dp,
                                top = 6.dp,
                                bottom = 6.dp,
                                end = 8.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Folder chevron (v0.20.0); files get a
                        // same-size spacer so icons stay aligned.
                        if (node.entry.isDirectory) {
                            Icon(
                                imageVector = if (node.expanded) Icons.Filled.KeyboardArrowDown
                                else Icons.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Spacer(modifier = Modifier.size(16.dp))
                        }
                        Icon(
                            imageVector = when (kind) {
                                FileIconKind.FOLDER -> Icons.Filled.Folder
                                FileIconKind.FOLDER_OPEN -> Icons.Filled.FolderOpen
                                FileIconKind.CODE -> Icons.Filled.Code
                                FileIconKind.TEXT -> Icons.Filled.Description
                                FileIconKind.IMAGE -> Icons.Filled.Image
                                FileIconKind.FILE -> Icons.Filled.InsertDriveFile
                            },
                            contentDescription = null,
                            // VS Code style (v0.20.0): per-language
                            // colour; folders keep the theme primary.
                            tint = if (node.entry.isDirectory) primary
                            else fileIconColorFor(node.entry.name),
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = if (node.entry.isDirectory) "${node.entry.name}/" else node.entry.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                            color = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        // Uncommitted line stats (v0.8.8): "+N −M"
                        // per file, folders aggregate their
                        // children. Only shown when something
                        // changed — clean files stay bare.
                        val stats = if (node.entry.isDirectory) {
                            aggregateDiffStats(fileStats, node.entry.relativePath)
                        } else {
                            fileStats[node.entry.relativePath] ?: DiffStat(0, 0)
                        }
                        DiffStatBadge(stats)
                    }
                }
            }
            }
        }
    }
}

/** Flattens the tree into (node, depth) rows, honouring expansion. */
private fun flattenTree(nodes: List<TreeNode>, depth: Int = 0): List<Pair<TreeNode, Int>> {
    val out = mutableListOf<Pair<TreeNode, Int>>()
    for (node in nodes) {
        out += node to depth
        if (node.expanded) out += flattenTree(node.children, depth + 1)
    }
    return out
}
