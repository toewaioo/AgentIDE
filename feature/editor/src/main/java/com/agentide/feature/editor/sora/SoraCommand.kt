package com.agentide.feature.editor.sora

/**
 * One-shot commands the ViewModel sends to the Sora editor
 * (v0.23.0). The editor owns the document text; the ViewModel
 * owns the file, the language server and the find state — a
 * command is how the ViewModel moves the editor (load, format,
 * rename, find, go-to-definition) without owning the view.
 * The controller collects [com.agentide.feature.editor
 * .EditorViewModel.editorCommands] and applies each command.
 * All line/column values are **1-based** (the ViewModel's
 * convention); the controller converts to Sora's 0-based.
 */
sealed interface SoraCommand {

    /** Replace the whole document (load, format, rename, external adopt, replace-all). */
    data class SetText(
        val text: String,
        val line: Int,
        val column: Int,
    ) : SoraCommand

    /** Move the cursor (find, go-to-line, go-to-definition, Problems tap). */
    data class SetSelection(
        val line: Int,
        val column: Int,
    ) : SoraCommand

    /** Select a range (find match). */
    data class SetSelectionRange(
        val startLine: Int,
        val startColumn: Int,
        val endLine: Int,
        val endColumn: Int,
    ) : SoraCommand

    /**
     * Replace [startOffset, endOffset) with [newText] and put the
     * cursor at [cursorOffset] (completion insert, replace-current,
     * Tab/outdent). Offsets are global char offsets.
     */
    data class ReplaceRange(
        val startOffset: Int,
        val endOffset: Int,
        val newText: String,
        val cursorOffset: Int,
    ) : SoraCommand

    /** Show the completion window now (⋮ menu "Complete"). */
    data object RequireCompletion : SoraCommand

    /** Give the editor input focus. */
    data object Focus : SoraCommand
}
