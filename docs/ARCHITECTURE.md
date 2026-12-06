# AgentIDE — Architecture

> Status: Phase 1 (foundation). This document describes the target
> architecture and what Phase 1 actually contains. Anything marked
> with a phase number does not exist yet.

## 1. Product

AgentIDE is a production-grade, local-first Android AI coding IDE.
All editing, terminal execution, git and agent work happens on the
device. The only network traffic is (a) downloading the runtime /
OpenCode releases, and (b) AI provider calls made by the locally
running OpenCode server to a provider the user configured. There is
no remote development server and no mandatory cloud dependency.

## 2. Layered module map

```
:app                        Compose UI, navigation, Hilt wiring
  |
  +-- :feature:workspace    Project list, file explorer (Phase 2/4)
  +-- :feature:editor       Native Compose editor (Phase 3 was Monaco — retired v0.3.5)
  +-- :feature:terminal     Own PTY + ported VT emulator + Canvas view (v0.5.0; was Termux TerminalView v0.4.0–v0.4.2, xterm.js before that)
  +-- :feature:agents       OpenCode conversation UI (Phase 9)
  +-- :feature:git          Status / staging / commit / diff (Phase 10)
  +-- :feature:settings     Settings screens (Phase 2/13)
  |
  +-- :editor:bridge        Typed JSON bridge Monaco <-> Kotlin (Phase 1 protocol, Phase 3 UI) — unused since the native editor (v0.3.5)
  +-- :editor:lsp           LSP client (Phase 11)
  +-- :terminal:pty         forkpty JNI + session manager (Phase 1 interface; drives the terminal since v0.5.0)
  +-- :terminal:engine      xterm.js <-> PTY streaming (Phase 6) — never created; terminal is native now
  +-- :agent:opencode       OpenCode HTTP+SSE client (Phase 1 skeleton, Phase 8 complete)
  +-- :agent:protocol       Shared agent event model (Phase 8) — not created yet
  +-- :runtime:manager      Runtime install / health / env (Phase 1 interface, Phase 5 impl; v0.4.0 proot+Ubuntu)
  |
  +-- :core:common          Result<T>/AppError, shared types
  +-- :core:database        Room 3.0.3 entities + DAOs
  +-- :core:filesystem      WorkspaceService, PathValidator
  +-- :core:security        SecureStorage (Keystore, Phase 13 impl)
  +-- :core:network         (Phase 8, if a shared HTTP layer is needed)
  +-- :core:events          (Phase 8, agent event bus if needed)
```

Dependency rules:

- Dependencies flow downward only: `:app` → `:feature:*` → `:editor/*`,
  `:terminal/*`, `:agent/*`, `:runtime/*` → `:core:*`. No cycles.
- Runtime, filesystem, terminal and agent code is always consumed
  through interfaces (dependency inversion) so each subsystem is
  independently testable with a fake in unit tests — fakes are for
  tests only, never shipped as behaviour.
- `:core:*` modules depend on nothing above them.

## 3. Runtime data flow

```
Android UI (Compose)
  |  Native editor (Compose)      Own terminal (Canvas + ported VT emulator)
  v                                 v
FileService / LSP              AgentTerminalSession -> PtySession (forkpty JNI)
  |                                 |
  +-- git CLI, node, python, clang, rust, go — all inside the proot Ubuntu 24.04 guest
  |
  +-- opencode serve --port 4096  (inside proot Ubuntu 24.04)
        |  HTTP /api/ + SSE /api/event, Basic auth
        v
      OpenCodeClient (OkHttp) -> Agent UI
```

Key facts (see `RUNTIME.md` and `OPENCODE_INTEGRATION.md`):

- OpenCode's glibc ARM64 binary cannot run directly on Android's
  bionic libc. Since v0.4.0 it runs inside the proot Ubuntu 24.04
  guest that IS the runtime (the Termux bootstrap layer is
  deleted).
- The terminal shell runs in the same proot guest (own PTY via
  `:terminal:pty` forkpty JNI, ported VT emulator + Compose Canvas
  view, v0.5.0 — Termux libraries retired). The agent
  server runs in proot. Both share the project directory.
- The editor and terminal are native Compose; there
  are no WebViews left (Monaco retired v0.3.5, xterm.js retired
  v0.4.0). The editor-frontend assets were deleted in v0.13.0
  (15 MB bundle + 134 MB node_modules; a copy is kept outside
  the repo in ~/workspace/backups/agentide-monaco-xterm-assets/).

## 4. State and persistence

- UI state: `StateFlow` in ViewModels, `rememberNavController` for
  navigation. No `GlobalScope`.
- Persistent state: Room (`AgentIdeDatabase`, v1) — projects, editor
  tabs, terminal sessions, agent sessions/events, runtime install
  state, git repos, workspace settings. Large logs (terminal
  scrollback, full transcripts) live in files, not in Room.
- Settings: DataStore Preferences.
- Secrets: Android Keystore + EncryptedSharedPreferences
  (`:core:security`, implementation Phase 13). Secrets never enter
  Room, logs, or the WebView.

## 5. Concurrency

- Structured concurrency everywhere: `viewModelScope`,
  supervisor-scoped workers. I/O on `Dispatchers.IO`, never the
  main thread.
- Bounded buffers for terminal output; debounced filesystem events;
  lazy WebView/LSP/language-server startup (see `TECHNICAL_DECISIONS.md`).

## 6. Security boundaries (summary)

Full treatment: `SECURITY.md`. The short version:

- The Android app sandbox is the only hard boundary. A shell
  process runs under the same UID as the app, so Kotlin-side
  permission prompts cannot sandbox it — dangerous commands need
  explicit user confirmation in the UI, and the docs say so plainly.
- The WebView exposes exactly one method (`postMessage`) with a
  typed, validated protocol; no generic native access.
- Every filesystem path is canonicalised and checked against the
  workspace root (`PathValidator`); SAF is the only route to
  outside storage.

## 7. Phase 1 — what exists now

- Gradle project (AGP 9.5.0, Gradle 9.6.0, Kotlin 2.4.21, JDK 17)
  with all 14 modules declared and building blocks in place.
- `:app` shell: dark Material 3 theme, 7-destination NavHost,
  honest placeholder screens.
- `:core:common` Result/AppError; `:core:database` Room v1 schema +
  DAOs; `:core:filesystem` PathValidator + WorkspaceService;
  `:core:security` SecureStorage interface.
- `:agent:opencode` DTOs + OkHttp client skeleton (info/list/
  create/prompt + SSE subscribe are real HTTP; permission reply and
  interrupt are explicit not-yet-wired failures until Phase 8).
- `:editor:bridge` typed JSON protocol + bridge (file.read/write real).
- `:terminal:pty` PtySession interface + JNI declarations (native
  implementation Phase 6).
- `:runtime:manager` state machine + interface + constants.
- `editor-frontend/`: Monaco 0.58.0 + xterm.js 6.0.0, Vite build
  verified — `tsc --noEmit` clean, `npm run build` produces
  `app/src/main/assets/editor/` (15 MB). **Dead code since v0.4.0:**
  the editor went native in v0.3.5 and the terminal in v0.4.0, so
  nothing loads these assets any more; the frontend build step is
  no longer required before the APK (kept here until the assets
  are removed).

## 8. Phase checklist

- [x] Phase 1 — Foundation and architecture (this document set + skeletons)
- [ ] Phase 2 — Compose UI and navigation
- [ ] Phase 3 — Monaco editor integration
- [ ] Phase 4 — Workspace and filesystem
- [ ] Phase 5 — Linux runtime installation
- [ ] Phase 6 — PTY terminal and xterm.js
- [ ] Phase 7 — OpenCode installation and detection
- [ ] Phase 8 — OpenCode structured integration
- [ ] Phase 9 — Agent UI and permission handling
- [ ] Phase 10 — Git integration
- [ ] Phase 11 — LSP and developer tools
- [ ] Phase 12 — Lifecycle and session recovery
- [ ] Phase 13 — Security and performance
- [ ] Phase 14 — Integration testing and APK release
