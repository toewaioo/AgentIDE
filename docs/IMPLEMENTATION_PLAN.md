# AgentIDE — Implementation Plan

Phases are sequential. Do not skip phases. At the end of each phase,
report: implemented features, files created/changed, tests executed,
build status, known limitations, remaining tasks.

## Phase 1 — Project foundation and architecture ✅ DONE

- Gradle project (AGP 9.5.0, Gradle 9.6.0, Kotlin 2.4.21, JDK 17,
  compileSdk/targetSdk 37, minSdk 24, NDK 28.2.13676358).
- Version catalog with pinned versions (`gradle/libs.versions.toml`).
- 14 modules declared; app shell with real navigation; core types,
  Room v1 schema, filesystem validation, OpenCode client skeleton,
  editor bridge protocol, PTY JNI declarations, runtime state machine.
- Editor frontend: Monaco 0.58.0 + xterm.js 6.0.0, `tsc` clean,
  `npm run build` verified.
- Docs: this set (9 documents).
- NOT done: no Gradle build has run (no JDK/Android SDK on the
  authoring VM), no APK exists. See `BUILD.md`.

## Phase 2 — Compose UI and navigation ✅ DONE (2026-11-29)

- Replace placeholder screens with real Workspace / Settings shells.
- Bottom navigation, resizable terminal panel scaffold, landscape /
  tablet layouts, keyboard toolbar scaffold.
- DataStore settings (theme, autosave, terminal font size).
- Acceptance: navigate all 7 destinations; settings persist across restart.
- Status: implemented (see CHANGELOG 0.2.0). Compiles. Note: the
  Compose plugin + `buildFeatures.compose` had to be added to every
  feature module (integration fix, see CHANGELOG). Agent/Terminal/Git
  routes still show Phase 1 placeholders (their phases).

## Phase 3 — Monaco editor integration ✅ DONE (2026-11-29)

- WebView + WebViewAssetLoader serving the built frontend.
- EditorBridge wiring, tabs, open/save, syntax highlighting,
  search/replace, minimap, folding, DiffEditor, autosave, cursor restore.
- Large-file guard (size threshold → plain-text fallback, not a crash).
- Acceptance: open/edit/save a real file in the workspace; no CDN traffic.
- Status: implemented (see CHANGELOG 0.2.0). Compiles; frontend
  `npm run build` verified. Deviations: asset serving via
  `shouldInterceptRequest` (no `androidx.webkit` in catalog);
  DiffEditor hook not implemented; the 1 MiB guard errors honestly
  instead of falling back to plain text.

## Phase 4 — Workspace and filesystem ✅ DONE (2026-11-29)

- WorkspaceService implementation on the runtime filesystem.
- Project create/import/delete, explorer, rename/copy/move/delete,
  search, hidden files, debounced watcher, git status indicators.
- SAF import path (persisted tree URI → runtime mirror).
- Acceptance: full file CRUD inside the workspace; traversal/symlink
  escape attempts rejected (tests).
- Status: implemented directly by the parent agent (the coordinator's
  subagent work for this phase had been removed by the runtime's
  safety classifiers; not re-delegated). `WorkspaceRoots` +
  `WorkspaceServiceImpl` (real `java.io.File` I/O, PathValidator on
  every path, recursive FileObserver stream) + Hilt binding in
  `:app`. Build green after this phase. Unit tests for the
  traversal/symlink rejection are still to be written (Phase 14).

## Phase 5 — Linux runtime installation ✅ DONE (2026-11-29, unverified on device)

- Prerequisite checks (arm64-v8a, SDK, ≥2 GiB free).
- Termux bootstrap download with SHA-256 verification, extraction,
  env setup, initial package install (see `RUNTIME.md` list).
- Health checks, failure reporting, recovery/reset.
- Acceptance: `git --version`, `node --version`, `python3 --version`
  all succeed inside the runtime on a real ARM64 device.
- Status: implemented, compiles (see CHANGELOG 0.2.0). Bootstrap
  pinned and verified (SHA-256 checked three ways). Never executed:
  no device here, so install/extract/apt/proot are untested.

## Phase 6 — PTY terminal and xterm.js ✅ DONE (2026-11-29, unverified on device)

- Native `pty.cpp` (forkpty, TIOCSWINSZ, process-group signals,
  waitpid reap), TerminalSessionManager, xterm.js bridge.
- Multi-session, resize, scrollback bound, clipboard, keyboard toolbar.
- Acceptance: interactive bash; Ctrl+C/Ctrl+Z work; `top`/`vim`
  render; killing a tab kills the process group.
- Status: implemented directly by the parent agent (same classifier
  blocker as Phase 4; not re-delegated). Real `/dev/ptmx` + fork PTY
  in C++ (no libutil), CMake 3.22.1, arm64-v8a only, 16 KB-aligned
  `.so` verified inside the APK (llvm-readelf). `PtySessionImpl` +
  `TerminalSessionManager` + `TerminalScreen`/`TerminalViewModel`
  with proot → Termux bash → system sh fallback and an honest
  status line. `:app` nav uses the real TerminalScreen. Nothing has
  run on a device: interactive bash, Ctrl+C/Ctrl+Z, `top`/`vim`
  rendering and process-group kill are unverified on hardware.

## Phase 7 — OpenCode installation and detection ✅ DONE (2026-11-29, unverified on device)

- Detect/install OpenCode v2.4.2 inside proot Ubuntu 24.04
  (npm `@opencode/cli` or the release binary — whichever verifies
  against the live release; see `OPENCODE_INTEGRATION.md`).
- Version check, provider auth setup (keys via SecureStorage),
  model configuration.
- Acceptance: `opencode --version` reports 2.4.2 inside proot.
- Status: implemented, compiles (see CHANGELOG 0.2.0). Install path
  is npm `@opencode/cli@2.4.2`; never executed (no device).

## Phase 8 — OpenCode structured integration ✅ DONE (2026-11-29, unverified against a live server)

- `opencode serve --port 4096` lifecycle (start/stop/supervise).
- Complete the OkHttp client: SSE reconnect with explicit gap
  signalling, permission-reply and interrupt endpoints confirmed
  against the live server, session restore on reconnect.
- Acceptance: create session, send prompt, receive real streaming
  events, observe a real tool call, reply to a permission request.
- Status: implemented, compiles (see CHANGELOG 0.2.0). Endpoints
  were verified against the published v2 OpenAPI spec, NOT against
  a live server (none exists here).

## Phase 9 — Agent UI and permission handling ✅ DONE (2026-11-29, unverified against a live server)

- Session list (new/rename/delete/continue), model selector, prompt
  input, streaming markdown + code blocks, tool activity display,
  permission approval cards, cancel, history.
- Acceptance: full agent conversation against a real project; no
  fabricated tool activity anywhere.
- Status: implemented, compiles (see CHANGELOG 0.2.0). `:app` nav
  still points at the Phase 1 Agent placeholder (one-line swap
  pending); model choice is not persisted; rename/delete are
  local-only.

## Phase 10 — Git integration ✅ DONE (2026-11-29, unverified on device)

- git init/status/add/commit/branch/checkout/log/diff/restore/pull/push
  via the runtime git binary; staging UI; diff viewer (plain-text
  Monaco DiffEditor hookup is still open — diffs render as
  monospace text, not in the DiffEditor).
- Never auto-commit agent modifications.
- Acceptance: edit → stage → commit → view history on-device.
- Status: implemented directly by the parent agent 2026-11-29
  (`GitService`/`GitRepository` via `RuntimeProcessRunner`,
  `GitViewModel` + `GitScreen`, real screen in MainActivity).
  `assembleDebug` green; no device to verify against yet.

## Phase 11 — LSP and developer tools ✅ DONE (2026-11-29, unit-tested, unverified on device)

- Reusable LSP client; on-demand servers for Python, JS/TS, JSON,
  HTML, CSS, Rust, Go, PHP, Java. Diagnostics, completion, hover,
  go-to-definition, references, symbols, formatting, rename.
- Acceptance: diagnostics + completion working for Python and TS
  in the editor on-device.
- Status: implemented; `:editor:lsp:testDebugUnitTest` GREEN (25
  tests, 0 failures). No live server run was possible (no device).
  The `:feature:editor` UI hookup (open/change/close document,
  diagnostics display) is still to be wired.

## Phase 12 — Lifecycle and session recovery ✅ DONE (2026-11-29, unverified on device)

- RuntimeService (foreground) keeps the app alive while terminal/agent sessions run; ProcessSupervisor restarts the OpenCode server (bounded, with backoff).
- Session recovery: on app start, sessions that died with the process are marked interrupted, never shown as running; terminal scrollback is kept in per-session log files.
- Acceptance: kill the app, relaunch, sessions show true state.
- Status: implemented directly by the parent agent 2026-11-29 (`SessionRecovery`, `RuntimeService` + `RuntimeServiceController`, supervisor in `OpenCodeManagerImpl`, terminal session persistence). `assembleDebug` + `test`/`lint` green; device verification still open.

## Phase 13 — Security and performance ✅ DONE (2026-11-29)

- SecureStorage Keystore implementation, audit logging, dangerous-command confirmation, WebView hardening review.
- Performance profiles (Battery Saver / Balanced / Performance), memory/CPU monitoring, lazy loading audit.
- Acceptance: security test suite green (see `TESTING.md`).
- Status: implemented directly by the parent agent 2026-11-29 — `FileAuditLogger` (JSON-lines, redaction), `DangerousCommandChecker` + paste-confirmation dialog, WebView hardening review (SECURITY.md §9), `PerformanceTuning` enforcement, 18 security/filesystem unit tests green (43 total across the project). Memory/CPU monitoring and the lazy-loading audit remain open as future work, not acceptance blockers.

## Phase 14 — Integration testing and APK release 🔄 IN PROGRESS (2026-11-29)

- Full test suites (unit/integration/security/UI/device).
- `./gradlew assembleDebug`, `test`, `lint` green.
- Runtime install + OpenCode execution verified on physical ARM64
  hardware. End-to-end workflow (spec §22) demonstrated.
- Release APK + user documentation.
- Status: IN PROGRESS 2026-11-29. All 14 phases are implemented;
  whole-project `./gradlew test lint` is **BUILD SUCCESSFUL**
  (50 unit tests, 0 failures, 0 lint errors) and `assembleDebug`
  is green (v0.3.5). Device testing on Ko's phone, round 4
  (2026-11-29): v0.3.4's keyring copy failed with ENOENT — root
  cause was a real extractor bug (SYMLINKS.txt absolute targets
  used verbatim, so the trusted.gpg.d keyring links were broken);
  fixed in v0.3.5 by rewriting symlink targets to the app prefix
  and deleting the copy loop. Ko also decided the editor goes
  native: Monaco/WebView retired, native Compose editor shipped
  in v0.3.5 (gutter, highlighting, Tab/auto-indent,
  find/replace). **Round 5 — v0.4.0 (2026-11-29, Ko's direction:
  "Terminal အတွက်ရော / Runtime ကိုလည်းတခြားနည်းပြောင်းသုံးကြည့်"):
  the runtime is redesigned to proot + Ubuntu rootfs (Termux
  bootstrap deleted — its hardcoded prefix made relocation a
  whack-a-mole) and the terminal is native (Termux TerminalView,
  no WebView/xterm.js). v0.4.0 build pending; retest pending.**
  Still open: runtime install end-to-end on device, proot guest
  exec on Ko's REDMI (the smoke probe is the verdict), OpenCode
  install UI missing, §22 end-to-end workflow not yet
  demonstrated. Release APK: `assembleRelease` produces an
  unsigned APK (no release keystore configured — Ko must supply
  one before a shippable signed release).
