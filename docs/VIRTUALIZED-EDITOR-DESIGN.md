# Virtualized editor (v0.22.0) — design

## Problem
`BasicTextField` lays out the whole document on every keystroke.
In a file with many lines, typing, scrolling, opening and the
keyboard are all slow. The cost is the layout, not the per-keystroke
O(n) scans (lineCount, prefix/suffix, lineColFor are ~3–5 ms total).

## Design — one field per chunk, in a LazyColumn
The document is split into **chunks of ~100 lines**. Each chunk is
its own `BasicTextField`, rendered as one item of a `LazyColumn`
(keyed by a stable chunk id). Only visible chunks are composed and
laid out, so a keystroke re-lays out at most one chunk (~100 lines).

The ViewModel owns the chunking; the screen only renders it. All
existing ViewModel behaviour (typing transforms, LSP, completion,
rename, find/replace, save, autosave, external changes) keeps
working on the **global text** exactly as before — chunking is a
view of that text, not a second model.

## Chunk model
- `EditorChunk(id, startLine, text)`. `lineCount = text.count('\n') + 1`
  (empty text is one empty line).
- The global text is `chunks.joinToString("\n")`. The `"\n"` between
  two chunks is a **separator owned by neither chunk** — a chunk's
  text never contains its boundary newline. That is what makes the
  boundaries safe: an edit inside a chunk can never split a line
  across chunks, and a chunk's line numbers are always exact.
- Constants: target 100 lines per chunk on a fresh split,
  split above 150, merge below 50 (when the merged chunk stays
  ≤ 150 lines). Only the edited chunk is ever split or merged.

## Sync rules (ViewModel)
- `resplitAll(text)`: lines → groups of ≤ 100, fresh ids. Used for
  file load, external disk adopt, and every text change that does
  NOT come from a chunk edit **and** changes the line count
  (format, replace-all, a boundary delete). A change that keeps
  the line count (completion, rename, Tab/outdent, a replace that
  adds no lines) instead re-slices each chunk's text by its line
  range, so chunk ids — and the focused field — survive. Those
  are discrete actions either way; a one-time full re-layout on
  the line-changing ones is acceptable.
- `syncAfterChunkEdit(editedId, newGlobalText)`: the edited chunk's
  new text is its segment of the new global text (its start offset
  is unchanged — only earlier chunks determine it, and they did not
  change). Later chunks keep their text; only their `startLine`
  shifts by the line delta. Then the edited chunk is split or
  merged if it crossed the limits. A normal keystroke therefore
  touches exactly one chunk's field; a newline additionally shifts
  later gutters (cheap number Texts, not field layouts).
- A text change with an unchanged text (selection-only) skips sync
  entirely — find, jump-to-line and go-to-definition move only the
  selection, so they never re-split.

## Cursor and selection
- Global selection (in `editorText`) is the source of truth. The
  screen maps it into each chunk: the chunk containing the cursor
  gets the local selection; a selection spanning chunks shows its
  portion in each overlapped chunk; other chunks get `TextRange(0)`
  (invisible — they are unfocused).
- A global offset that lands exactly on a separator `"\n"` belongs
  to the chunk before it, at the end of its last line.
- Focus follows the cursor: when the cursor moves to a chunk that
  is not focused (find jump, go-to-line, go-to-definition), the
  screen scrolls the LazyColumn to that chunk and focuses its
  field. Typing never moves focus.

## Boundary keys (hardware keyboards; soft keyboards rarely send
## these, but the no-op would be a visible bug)
A chunk field cannot delete a character that is not in its text:
- Backspace at the start of a chunk's first line deletes the
  separator before it — intercepted in `onPreviewKeyEvent` and
  done by the ViewModel (`deleteCharBeforeChunk`: merges the two
  chunks, cursor at the merge point).
- Delete at the end of a chunk's last line deletes the separator
  after it (`deleteCharAfterChunk`, same merge the other way).
- Arrow Left at a chunk's start / Arrow Right at its end move the
  cursor (and focus) to the neighbouring chunk.

## Highlighting and diagnostics, per chunk
Each chunk item owns its highlight (computed on
`Dispatchers.Default`, as before, but per chunk — a chunk is small,
so no debounce is needed). Diagnostics are filtered to the chunk's
line range and translated to chunk-local lines before
`diagnosticSpans`. The gutter is per chunk, showing global line
numbers, coloured from the chunk's slice of `diagnosticLines`.

## Honest limits (told to Ko)
- Selection cannot span chunks by dragging: each field selects
  within itself. Find still selects across a boundary (it sets the
  global selection), and copy/paste inside a chunk is unchanged.
- A chunk edit that crosses the split/merge limits re-lays out only
  the chunks it touches. A discrete external change that keeps the
  line count (completion, rename, Tab) re-slices in place; one that
  changes it (format, replace-all, boundary delete) re-splits the
  whole file once.
- The gutter and status bar still show global line numbers; the
  status bar, completion strip, find bar, ⋮ menu and terminal are
  unchanged.
