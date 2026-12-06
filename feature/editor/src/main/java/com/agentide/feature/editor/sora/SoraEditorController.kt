package com.agentide.feature.editor.sora

import android.content.Context
import com.agentide.editor.bridge.EditorDiagnostic
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.event.TextSizeChangeEvent
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the Sora [CodeEditor] and bridges it to the ViewModel
 * (v0.23.0). The editor owns the document text; the ViewModel
 * owns the file, the language server and the find state. The
 * controller is the seam between them:
 *
 * - Editor → ViewModel: every content change (text + cursor)
 *   and every selection change is reported through the
 *   callbacks, so the ViewModel can mark the tab dirty,
 *   autosave, send the text to the language server and
 *   persist the cursor.
 * - ViewModel → editor: [SoraCommand]s (load, format, rename,
 *   find, go-to-definition, completion) are collected from the
 *   [commands] flow and applied to the editor. Changes the
 *   controller applies itself are not reported back — the
 *   ViewModel already knows about them (it issued the command),
 *   so reporting them would re-run the edit pipeline.
 *
 * Created by the screen (`remember`) and bound to the
 * [CodeEditor] the `AndroidView` factory builds. The screen's
 * `update` block calls [update] with the current language,
 * theme, font size and diagnostics; only what changed is
 * applied.
 */
class SoraEditorController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val commands: Flow<SoraCommand>,
    private val onTextChanged: (text: String, line: Int, column: Int, offset: Int) -> Unit,
    private val onSelectionChanged: (line: Int, column: Int, offset: Int) -> Unit,
    private val onTextSizeChanged: (sizePx: Float) -> Unit,
    private val completionProvider: suspend (line: Int, column: Int, prefix: String) -> List<String>?,
) {

    private var editor: CodeEditor? = null
    private var commandsJob: Job? = null

    /** True while the controller applies a command — its events are not reported. */
    private var suppressReports = false

    private var currentLanguage: AgentIdeLanguage? = null
    private var currentScope: String? = null
    private var currentPatches: SoraPatchArgs? = null
    private var currentFontSizePx: Float = -1f
    private var currentTabSize: Int = -1
    private var currentDiagnostics: List<EditorDiagnostic>? = null

    /** Background grammar-init job, if one is running. */
    private var initJob: Job? = null

    /**
     * Binds the controller to a [CodeEditor] (called once from
     * the `AndroidView` factory). Sets the initial text + cursor
     * and subscribes to editor events. [pinchMinPx] /
     * [pinchMaxPx] are the pinch-zoom limits in px (6sp..100sp
     * at the device density, from the screen).
     */
    fun attach(
        editor: CodeEditor,
        initialText: String,
        initialLine: Int,
        initialColumn: Int,
        pinchMinPx: Float,
        pinchMaxPx: Float,
    ) {
        this.editor = editor
        configureEditor(editor, pinchMinPx, pinchMaxPx)
        suppressReports = true
        try {
            editor.setText(initialText)
            editor.setSelection(
                (initialLine - 1).coerceAtLeast(0),
                (initialColumn - 1).coerceAtLeast(0),
            )
        } finally {
            suppressReports = false
        }
        editor.subscribeAlways(ContentChangeEvent::class.java) {
            if (suppressReports) return@subscribeAlways
            val cursor = editor.cursor
            onTextChanged(
                editor.text.toString(),
                cursor.leftLine + 1,
                cursor.leftColumn + 1,
                cursor.left,
            )
        }
        editor.subscribeAlways(SelectionChangeEvent::class.java) {
            if (suppressReports) return@subscribeAlways
            val cursor = editor.cursor
            onSelectionChanged(
                cursor.leftLine + 1,
                cursor.leftColumn + 1,
                cursor.left,
            )
        }
        editor.subscribeAlways(TextSizeChangeEvent::class.java) { event ->
            onTextSizeChanged(event.newTextSize)
        }
        commandsJob = scope.launch {
            commands.collect { command -> applyCommand(editor, command) }
        }
    }

    /**
     * Applies the current language, theme, font size, tab size
     * and diagnostics — only the parts that changed since the
     * last call. Called from the screen's `AndroidView` update
     * block on every recomposition, so it must be cheap and
     * idempotent.
     */
    fun update(
        scope: String?,
        patches: SoraPatchArgs,
        fontSizePx: Float,
        tabSize: Int,
        diagnostics: List<EditorDiagnostic>,
    ) {
        val editor = this.editor ?: return
        if (scope != currentScope) {
            currentScope = scope
            val language = createLanguage(scope)
            currentLanguage = language as? AgentIdeLanguage
            editor.setEditorLanguage(language)
            currentDiagnostics = null // Re-push after the language change.
        }
        if (patches != currentPatches) {
            currentPatches = patches
            editor.setColorScheme(SoraTheme.createColorScheme(context, patches))
        }
        if (fontSizePx != currentFontSizePx) {
            currentFontSizePx = fontSizePx
            editor.setTextSizePx(fontSizePx)
        }
        if (tabSize != currentTabSize) {
            currentTabSize = tabSize
            editor.setTabWidth(tabSize)
            editor.props.deleteMultiSpaces = tabSize
            currentLanguage?.textMateLanguage?.setTabSize(tabSize)
        }
        if (diagnostics != currentDiagnostics) {
            currentDiagnostics = diagnostics
            currentLanguage?.pushDiagnostics(diagnostics, editor.text)
        }
    }

    /** Releases the editor (called from `AndroidView` onRelease). */
    fun release() {
        commandsJob?.cancel()
        commandsJob = null
        editor?.release()
        editor = null
        currentLanguage = null
    }

    private fun configureEditor(editor: CodeEditor, pinchMinPx: Float, pinchMaxPx: Float) {
        editor.setLineNumberEnabled(true)
        editor.setPinLineNumber(true)
        editor.setWordwrap(false)
        // Pinch zoom (Sora built-in). The size change is reported
        // back through TextSizeChangeEvent, so the Settings slider
        // stays in sync.
        editor.setScaleTextSizes(pinchMinPx, pinchMaxPx)
        editor.searcher.isEnsureOccurrenceVisible = true
        editor.getComponent(EditorAutoCompletion::class.java)
            .setEnabledAnimation(true)
    }

    /**
     * Creates the language for a scope. Never throws and
     * never blocks the UI thread on grammar loading (v0.23.1):
     * if the registry is not ready yet, init starts on IO and
     * the editor opens as plain text until it lands, then
     * [applyLanguageAfterInit] swaps the real language in. If
     * init failed, the editor stays plain text.
     */
    private fun createLanguage(scopeName: String?): Language {
        if (!SoraLanguage.isInitialized && !SoraLanguage.hasFailed) {
            if (initJob?.isActive != true) {
                initJob = scope.launch {
                    withContext(Dispatchers.IO) {
                        SoraLanguage.ensureInitialized(context.assets)
                    }
                    applyLanguageAfterInit(scopeName)
                }
            }
        }
        return wrapLanguage(SoraLanguage.createLanguage(scopeName))
    }

    private fun wrapLanguage(base: Language): Language =
        if (base is TextMateLanguage) {
            AgentIdeLanguage(base) { line, column ->
                val prefix = identifierPrefixAt(line, column)
                completionProvider(line, column, prefix)
            }
        } else {
            base
        }

    /**
     * Swaps the real TextMate language in once background
     * init lands. Only for the scope still on screen — the
     * user may have switched files while init was running.
     * Diagnostics were a no-op on the plain-text language,
     * so they are re-pushed here.
     */
    private fun applyLanguageAfterInit(scopeName: String?) {
        val editor = this.editor ?: return
        if (currentScope != scopeName || !SoraLanguage.isInitialized) return
        val language = wrapLanguage(SoraLanguage.createLanguage(scopeName))
        currentLanguage = language as? AgentIdeLanguage
        editor.setEditorLanguage(language)
        currentDiagnostics?.let { currentLanguage?.pushDiagnostics(it, editor.text) }
    }

    /** Identifier prefix at the cursor, for LSP completion filtering. */
    private fun identifierPrefixAt(line: Int, column: Int): String {
        val editor = this.editor ?: return ""
        return runCatching {
            val lineText = editor.text.getLine(line).toString()
            var i = column.coerceIn(0, lineText.length)
            while (i > 0) {
                val c = lineText[i - 1]
                if (c.isLetterOrDigit() || c == '_' || c == '$') i-- else break
            }
            lineText.substring(i, column.coerceIn(0, lineText.length))
        }.getOrDefault("")
    }

    private fun applyCommand(editor: CodeEditor, command: SoraCommand) {
        when (command) {
            is SoraCommand.SetText -> {
                suppressReports = true
                try {
                    if (editor.text.toString() != command.text) {
                        editor.setText(command.text)
                    }
                    editor.setSelection(
                        (command.line - 1).coerceAtLeast(0),
                        (command.column - 1).coerceAtLeast(0),
                    )
                } finally {
                    suppressReports = false
                }
            }
            is SoraCommand.SetSelection -> {
                editor.setSelection(
                    (command.line - 1).coerceAtLeast(0),
                    (command.column - 1).coerceAtLeast(0),
                    true,
                )
            }
            is SoraCommand.SetSelectionRange -> {
                editor.setSelectionRegion(
                    (command.startLine - 1).coerceAtLeast(0),
                    (command.startColumn - 1).coerceAtLeast(0),
                    (command.endLine - 1).coerceAtLeast(0),
                    (command.endColumn - 1).coerceAtLeast(0),
                    true,
                )
            }
            is SoraCommand.ReplaceRange -> {
                suppressReports = true
                try {
                    val text = editor.text
                    val start = command.startOffset.coerceIn(0, text.length)
                    val end = command.endOffset.coerceIn(start, text.length)
                    text.replace(start, end, command.newText)
                    val (line, column) = lineColFor(
                        command.cursorOffset.coerceIn(0, text.length),
                        text.toString(),
                    )
                    editor.setSelection(line, column)
                } finally {
                    suppressReports = false
                }
            }
            SoraCommand.RequireCompletion -> {
                editor.getComponent(EditorAutoCompletion::class.java)
                    .requireCompletion()
            }
            SoraCommand.Focus -> {
                editor.requestFocus()
            }
        }
    }

    /** 0-based (line, column) for an offset in [text]. */
    private fun lineColFor(offset: Int, text: String): Pair<Int, Int> {
        val safeOffset = offset.coerceIn(0, text.length)
        var line = 0
        var lineStart = 0
        var i = 0
        while (i < safeOffset) {
            if (text[i] == '\n') {
                line++
                lineStart = i + 1
            }
            i++
        }
        return line to (safeOffset - lineStart)
    }
}
