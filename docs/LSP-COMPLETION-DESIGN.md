# LSP completion / hover / rename — design note (v0.21.0, 2026-12-01)

Studied while v0.20.0 was building. Ko picked LSP auto-complete as the
next work after v0.20.0 ships.

## What already exists (no protocol work needed)

`editor/lsp` is complete at the protocol layer — `LspClient` and
`LspManager` already expose:

- `completion(uri/path, line, character): Result<List<String>>` —
  labels only (no kind/detail/insertText/range).
- `hover(...): Result<String?>` — hover text or null.
- `definition(...)`, `references(...)`, `formatting(...)`,
  `rename(path, line, character, newName): Result<Map<String, List<LspTextEdit>>>`.

`EditorViewModel` already owns one `LspManager` per project root
(`lspManagerFor`) and collects diagnostics. The editor is a
`BasicTextField` with `TextFieldValue` (`editorText`); the cursor
line/column is computed in `EditorScreen` (~line 231) and the cursor
rect via `textLayoutResult.getCursorRect(offset)` (~line 597).
`offsetFor`/`lineColFor` are 1-based; LSP is 0-based — convert.

## The gap is UI + ViewModel wiring only

### Completion (the main piece)
- Trigger: debounced (~300 ms) request on text change while the
  cursor sits after an identifier char; explicit trigger via the
  editor ⋮ menu too. Only when a server runs for the file's
  language — no server means no popup, no error.
- State in `EditorViewModel`: `completionItems: List<String>` plus
  the prefix range to replace. Stale requests must be superseded
  (request id); a slow server must never insert a stale list.
- Popup: DECIDED during implementation (v0.21.0) — a suggestion
  strip docked above the status bar (`LazyRow` of `SuggestionChip`s
  + × to dismiss), NOT a popup anchored to the cursor. A cursor
  popup would fight the scrolling text and the keyboard on a phone;
  the strip does not. The `getCursorRect` idea was dropped.
- Insert: replace the identifier prefix before the cursor with the
  chosen label via `onTextChange` (typing transforms are no-ops
  for multi-char replacements), and let the existing text-change
  path send `didChange`. A one-shot `suppressNextCompletion` flag
  stops the insert itself re-triggering a request.
- v1 inserts the label as-is. If Ko wants kind icons or detail
  lines later, extend `LspClient.completion` to return items
  (kind/detail) instead of bare labels.

### Hover
- Long-press may already be taken by text selection — check first.
  Safe v1: a "Symbol info" item in the editor ⋮ menu at the cursor
  position → `lspManager.hover` → result in a scrollable dialog.
  Dismiss on tap outside; null result means a quiet "no info" (no
  error toast).

### Rename
- ⋮ menu "Rename symbol" → dialog for the new name →
  `lspManager.rename` → apply the returned edits.
- The result is `Map<uri, List<LspTextEdit>>`: apply to the open
  file through the editor text, and to other files via
  `WorkspaceService` read/modify/write, then refresh/didChange.
- Check whether formatting already has an apply-edits helper
  (`LspClient.formatting` exists) — if yes, reuse it for rename;
  if not, build one helper and use it for rename only (leave
  formatting UI as it is).

## Things to verify while implementing
- Which LSP servers are actually installed per language on Ko's
  phone (pyright? kotlin? — check `LspServerRegistry` + what the
  runtime installs). Completion quality depends on the server, and
  Alpine's musl libc risk for prebuilt glibc servers is still
  untested on device.
- The `⋮` menu items live in `EditorScreen`; the completion popup
  must not fight the terminal panel / keyboard — test on device.
- `LspTextEdit` shape lives in `LspModels.kt` — read it before
  writing the rename applier.
