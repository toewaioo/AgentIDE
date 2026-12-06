# SoraX migration design — AgentIDE v0.23.0

Ko: the chunked editor (v0.22.0) did not work on his phone.
"အဆင်မပြေဘူး sorax နဲ့ပြောင်းသုံးကြည့်ပါ" — switch to SoraX
(2026-12-02). The toolbar terminal icon (v0.22.1, FAB removed)
rides along in this version.

## What SoraX is

- A fork of Rosemoe's sora-editor, maintained by Xed-Editor
  (https://github.com/RohitKushvaha01/soraX.git). Xed-Editor
  uses it as a git submodule and builds it as an included build.
- License: **LGPL 2.1**. Compatible with AgentIDE's
  GPL-2.0-or-later (LGPL 2.1 §3 permits relicensing under
  GPLv2+; the combined work stays GPL-2.0-or-later). **No
  license change.**
- Vendored version: **0.24.7** (the copy's `Versions.version`).
  Xed pins 0.24.6; the vendored copy is one patch ahead.
- Sora is a custom Android View (not Compose): it draws only
  visible lines with its own text model (`Content`), its own
  line-number gutter, and its own auto-completion window. That
  is the virtualization Ko's phone needs — no Compose
  whole-document layout at all.

## Architecture decision (locked): Option A

Plain `CodeEditor` + `TextMateLanguage`, **keeping AgentIDE's
own LSP client** (`LspClient`/`LspManager`, stdio servers
inside proot). NOT soraX `editor-lsp`/`LspEditor`:

- AgentIDE's servers run inside proot as long-running stdio
  processes (`LspProcess`, guest-path URIs). editor-lsp would
  need a custom `StreamConnectionProvider` bridging proot stdio
  plus a full replacement of the LSP client, its lifecycle,
  and its tests. Too big for this version; the editor surface
  is the perf fix Ko needs.
- Diagnostics and completion are bridged into Sora via a
  `Language` decorator (see below), mirroring how soraX's own
  `LspLanguage.requireAutoComplete` works (background thread,
  blocking server request with a timeout, publish, updateList).

## Implementation (v0.23.0, as built)

- **Files** (`feature/editor/.../sora/`):
  `SoraLanguage` (scope + language-id maps, grammar registry
  init), `SoraTheme` (darcula/quietlight + Material chrome
  patches), `AgentIdeLanguage` (TextMate + LSP bridge),
  `SoraEditorController` (owns the CodeEditor, bridges VM ↔
  editor), `SoraCommand` (one-shot VM → editor commands).
- **VM ↔ editor contract:** the editor owns the text; the VM
  owns the file/LSP/find. Editor → VM via
  `onSoraTextChanged(text, line, column, offset)` /
  `onSoraSelectionChanged(...)` (dirty, autosave, LSP change,
  cursor persist). VM → editor via `editorCommands`
  (`SharedFlow<SoraCommand>`, no replay): `SetText`,
  `SetSelection`, `SetSelectionRange`, `ReplaceRange`,
  `RequireCompletion`, `Focus`. The controller suppresses
  reporting for changes it applies itself (the VM already
  knows). The VM's `text: StateFlow<String>` + `cursor:
  StateFlow<CursorPosition>` are the source of truth for
  save/find/status bar; the screen never pushes text into the
  editor except through commands. The controller reads the
  current text/cursor at attach (covers load-before-attach).
- **Removed:** the whole chunk layer (`EditorChunk`,
  chunk StateFlow/sync/rebalance, `applyChunkEdit`,
  `ChunkRow`, `ChunkGutter`, `selectionForChunk`,
  `EditorChunkingTest`), the v0.21.0 completion strip
  (`completionItems` + `scheduleCompletion` + `applyCompletion`
  + `dismissCompletion` — Sora's window replaces it), the
  regex `SyntaxHighlighter` (+ its test, `languageForFile`
  moved to `SoraLanguage.languageIdForFileName`),
  `PinchZoomTracker` (+ test — Sora's built-in pinch zoom,
  synced back to settings via `TextSizeChangeEvent`),
  `gutterWidthDp`, `longestLineCandidates`, the screen's
  custom `pinchZoom` detector, and the diagnostic underline
  spans in `LspDiagnosticsUi` (Sora draws squiggles itself;
  only `diagnosticColor` remains, for the Problems sheet).
  `StartupWarmUp` now loads the Sora grammar registry (needs
  a Context from the Application) instead of warming the
  regex highlighter.
- **Typing transforms deleted:** Sora does Tab→spaces
  (`useTab(false)` + tab size 4) and auto-indent
  (`getIndentAdvance` + newline handlers) itself.
- **Sora API corrections (found by compiling):**
  `CompletionItem` is abstract — use `SimpleCompletionItem
  (prefixLength, commitText)` (label defaults to the commit
  text); `SymbolPairMatch` is in
  `io.github.rosemoe.sora.widget`, not `lang.brackets`;
  `getNewlineHandlers()` / `getQuickQuoteHandler()` return
  nullable; `ContentLine.length` is a property (not a
  method); `Content.length` likewise. `TextSizeChangeEvent`
  (Kotlin, in `event/`) carries `newTextSize` in px.

## Vendoring (lean copy)

AgentIDE is not git, so no submodule. The vendored copy lives
at `~/workspace/agentide/soraX/`:

- Copied: `editor/`, `language-textmate/`,
  `oniguruma-native/`, `build-logic/`, `gradle/`,
  `build.gradle.kts`, `settings.gradle.kts` (trimmed to the
  three modules), `gradle.properties`, `LICENSE`.
- NOT copied: `app/` (30 MB demo), `editor-lsp/`,
  `language-java/`, `language-monarch/`,
  `language-treesitter/`, `editor-bom/`, docs/images.
- `oniguruma-native/src/main/cpp/oniguruma` is a **git
  submodule** (https://github.com/project-sora/oniguruma.git)
  — a plain clone leaves it empty, and the native build
  fails with "does not contain a CMakeLists.txt". The
  vendored copy has it cloned at the pinned commit
  `8ed56bb829f7940cc83b7cbd5ab749cd05165c25` (12 MB).
  The earlier `:feature:editor:compileDebugKotlin` checks
  passed without it because Kotlin compilation never runs
  the CMake configure — only `assembleDebug` (the full gate)
  exercises the native build.
- `settings.gradle.kts` (root): `includeBuild("soraX")` with
  `dependencySubstitution` mapping `soraX:editor`,
  `soraX:language-textmate`, `soraX:oniguruma-native`
  (version 0.24.7) to the vendored projects — exactly as Xed
  does. `:feature:editor` depends on all three (textmate is
  `compileOnly` on editor + oniguruma-native, so the app must
  depend on them directly).
- `soraX/local.properties` is copied from the root
  `local.properties` (sdk.dir) when missing, as Xed does.

### Local patches to the vendored copy (recorded here, not upstream)

- `build-logic/convention/.../Versions.kt`: compileSdk 37 →
  **36**, buildTools "37.0.0" → **"36.0.0"**, targetSdk 37 →
  **36**. Only SDK 36 is installed; soraX uses no API-37
  symbols (if compilation ever fails on one, install platform
  37 instead of patching further).
- `gradle/libs.versions.toml`: agp "9.3.1" → **"9.5.0"**.
  Gradle forbids two AGP versions in one (composite) build
  ("Using multiple versions of the Android Gradle plugin
  (9.3.1, 9.5.0) in the same build is not allowed"); 9.5.0 is
  AgentIDE's AGP. soraX's Kotlin is already 2.4.21, matching
  AgentIDE.
- `oniguruma-native/build.gradle.kts`: ndkVersion
  "29.0.14206865" → **"28.2.13676358"**, cmake version "4.1.2"
  → **"3.22.1"** (the installed NDK/CMake; ninja is bundled
  with the SDK cmake 3.22.1).
- If the `publish` plugin (vanniktech) breaks the composite
  build, remove `alias(libs.plugins.publish)` from the three
  modules' build files (it only configures publishing).
- soraX uses AGP 9.3.1 + Gradle 9.8.1 upstream; the composite
  build runs under AgentIDE's Gradle 9.6.0 (AGP 9.3.1 needs
  Gradle ≥ 9.3) and JDK 17. Kotlin language version 2.4
  matches AgentIDE's 2.4.21.

## TextMate highlighting

- Grammars are assets, as in Xed: `AssetsFileResolver` +
  `GrammarRegistry.loadGrammars("textmate/languages.json")`
  (see Xed's `LanguageManager`). Copied from Xed's
  `core/main/src/main/assets/textmate/` (3.7 MB total) only the
  languages AgentIDE supports, plus `languages.json`
  (**trimmed to the 24 kept languages**), `darcula.json`,
  `quietlight.json`, `keywords.json` — into
  `:feature:editor/src/main/assets/textmate/` (2.9 MB, 20
  dirs): kotlin, python, typescript, javascript, json, html,
  css, scss, less, php, java, cpp (covers source.c too), go,
  rust, markdown, xml, toml, ini, properties, shellscript.
- Scope map (extension → TextMate scope): kt → source.kotlin,
  py → source.python, ts → source.ts, tsx → source.tsx,
  js → source.js, jsx → source.js.jsx, json → source.json,
  html → text.html.basic, php → text.html.php (or source.php),
  css → source.css, scss → source.css.scss, less →
  source.css.less, java → source.java, c → source.c, h →
  source.c, cpp → source.cpp, go → source.go, rs →
  source.rust, md → text.html.markdown, xml → text.xml, toml
  → source.toml, ini → source.ini, properties →
  source.properties, sh → source.shell. Unknown →
  `EmptyLanguage` (plain text, no highlight).
- **v0.23.1 crash fix — `languages.json` shape:** the file
  MUST be an object `{"languages": [...]}`. The v0.23.0 trim
  shipped it as a bare array, and `LanguageDefinitionReader`
  parses it as `LanguageDefinitionList`
  (`@SerializedName("languages")`) — the editor crashed on
  open (Gson: Expected BEGIN_OBJECT but was BEGIN_ARRAY).
  Loading reads ALL grammar files eagerly (~3 MB), so it
  must run on IO, never the UI thread. Hard rule: a grammar
  problem must never crash the editor — init failures are
  caught/logged/recorded, `createLanguage` falls back to
  plain text, and if the warm-up has not finished when the
  editor opens, init runs on IO and the real language is
  swapped in when it lands. Guarded by
  `SoraLanguagesJsonTest`, which runs the real reader over
  the real assets.
- **v0.23.2 theme NPE — super-constructor trap:** Sora's
  `EditorColorScheme` constructor calls the overridable
  `applyDefault()`, and `TextMateColorScheme` calls it again
  from `setTheme()` — both before the subclass's fields are
  assigned. Never read constructor properties from an
  `applyDefault()` override: keep the args in a nullable
  field, skip patching while it is null, apply them in
  `init`, re-apply on later theme changes. (Sora's own
  subclass guards the same way on `rawTheme == null`.)
  Loading reads ALL grammar files eagerly (~3 MB), so it
  must run on IO, never the UI thread. Hard rule: a grammar
  problem must never crash the editor — init failures are
  caught/logged/recorded, `createLanguage` falls back to
  plain text, and if the warm-up has not finished when the
  editor opens, init runs on IO and the real language is
  swapped in when it lands. Guarded by
  `SoraLanguagesJsonTest`, which runs the real reader over
  the real assets.
- `TextMateLanguage.create(scope, collectIdentifiers=true)`
  gives identifier completion for free.
- Theme (mirrors Xed's `editor/ThemeManager` +
  `XedColorScheme`, simplified): read the base theme JSON
  from assets (`textmate/darcula.json` dark,
  `textmate/quietlight.json` light), build a `ThemeModel`
  via `IThemeSource.fromInputStream`, create a
  `TextMateColorScheme(themeRegistry, themeModel)` (init loads
  it into the registry), then patch the editor colors
  (`EditorColorScheme.setColor`: whole background, selection,
  gutter, current line, error, completion window) to match
  AgentIDE's Material scheme — Xed's `applyPatchesTo` is the
  reference for which color slots to set. `editor.colorScheme
  = scheme` on Main. (Xed also merges its own theme's token
  colors into the base theme JSON; AgentIDE skips that and
  uses the base theme as-is.)

## Editor integration

- **SoraView**: an `AndroidView` in `EditorScreen` hosting a
  `CodeEditor`, replacing the LazyColumn chunk editor
  (`ChunkRow`/`ChunkGutter`/`selectionForChunk` go away).
  `onRelease = { it.release() }` as Xed does.
- **SoraEditorController** (new, in `:feature:editor`): owns
  the `CodeEditor` instance and bridges VM ↔ editor:
  - `setText(content)` on file load (with the restored cursor
    via `setSelection(line, column)`); `editor.text` for save.
  - `ContentChangeEvent` → mark dirty, autosave (same debounce
    as today), LSP `didChange` (same 800 ms debounce).
  - Cursor/selection: `editor.cursor` / `setSelection` /
    `setSelectionRegion` for find, go-to-line, go-to-definition.
  - Find/replace: the VM's find state stays; matches are shown
    by moving the editor selection (Sora's `EditorSearcher`
    component is an alternative — only if the VM-driven way
    proves awkward).
  - Pinch zoom: `editor.setTextSizePx` (replaces
    `applyPinchScale`'s fontSizeSp).
  - Tab width 4, monospace typeface, word wrap off (as today).
- **AgentIdeLanguage** (new): a `Language` decorator around
  `TextMateLanguage`:
  - Delegates everything (highlighting, indent, symbol pairs,
    newline handlers, formatter) to the TextMate language.
  - `getAnalyzeManager()` returns a delegating
    `AnalyzeManager` that captures the `StyleReceiver` and,
    whenever the VM's diagnostics flow changes, builds a
    `DiagnosticsContainer` of `DiagnosticRegion`s
    (start/end offsets from the VM's `EditorDiagnostic`,
    severity error → `SEVERITY_ERROR`, warning →
    `SEVERITY_WARNING`) and calls
    `receiver.setDiagnostics(manager, container)`. The gutter
    diagnostic markers and underlines come free from Sora.
  - `requireAutoComplete(...)` first asks AgentIDE's
    `LspClient` (blocking, with the same timeout the old
    completion used), converts the items to Sora
    `CompletionItem`s, publishes them and calls
    `publisher.updateList()`; on no server / no results it
    falls back to the TextMate identifiers (delegate call).
    Mirrors `LspLanguage.requireAutoComplete`.
  - Hover / rename / go-to-definition: the VM's existing
    `LspClient` calls stay; results are applied through the
    controller (`setSelection` for definition; text edits via
    the editor `Content` for rename; the hover dialog stays a
    Compose dialog fed by the VM).
- **Removed**: the whole chunk layer — `EditorChunk`,
  `chunk` StateFlow and sync/rebalance/resplit/reslice,
  `applyChunkEdit`, `moveCursorTo*Chunk*`, `deleteCharBefore/
  AfterChunk`, `ChunkRow`, `ChunkGutter`, `selectionForChunk`,
  `chunkIndexForOffset`, `EditorChunkingTest` (15 tests), the
  screen-level highlight debounce, and
  `docs/VIRTUALIZED-EDITOR-DESIGN.md` (superseded by this
  doc; keep the file as history with a pointer, or delete —
  decide at cleanup).
- **Kept**: workspace/drawer, terminal panel, git, tabs,
  find/replace bar, ⋮ menu (Save/Find/Replace/Format/zoom),
  Problems sheet, status bar, autosave, image tab, the
  toolbar terminal icon (v0.22.1). The v0.21.0 completion
  strip (LazyRow of SuggestionChips) goes away — completion
  now shows in Sora's built-in auto-completion window; the ⋮
  "Complete" item triggers it via the auto-completion
  component (`EditorAutoCompletion.requireCompletion()` — verify
  the exact API during implementation).
- The VM keeps file/tab/dirty/save/autosave/LSP/find state and
  drives the controller; the `editorText: StateFlow<
  TextFieldValue>` goes away (the Sora `Content` is the text).
  Existing VM tests that drive `editorText`/`onTextChange`
  need adapting to the controller seam (the VM's pure logic —
  typing transforms, find, LSP flows — is kept testable by
  keeping it in the VM, with the editor behind an interface).

## Version

v0.23.0 / versionCode 46.

## Risks

- Composite-build plugin/config issues (AGP 9.3.1, publish
  plugin, `TYPESAFE_PROJECT_ACCESSORS`).
- Native build (NDK/CMake patches above).
- TextMate grammar loading from assets (registry init must
  happen before the first `TextMateLanguage.create`).
- The completion bridge's blocking LSP call (timeout +
  cancellation must not freeze the editor thread).
- The VM rewrite is large — the editor is the heart of the
  app. Test the full gate, then device-test on Ko's phone
  before calling it done (a green build is not proof).
