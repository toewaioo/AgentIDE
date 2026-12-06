# AgentIDE — Testing

No test suite exists yet (Phase 1). This document defines the
suites that each phase must add, and the rule that governs all of
them: **a test that cannot run on real behaviour is not written
against fake behaviour** — fakes exist only as test doubles behind
interfaces, and a test must fail if the real implementation is absent.

## 1. Unit tests (`src/test`, JUnit + kotlinx-coroutines-test)

Per phase, at minimum:

| Area | Phase | Cases |
|---|---|---|
| PathValidator | 4 | traversal (`..`), absolute escape, symlink escape, safe names, TOCTOU re-check |
| EditorBridge protocol | 3 | malformed JSON, unknown type, missing id, valid file.read/write round-trip |
| RuntimeManager state machine | 5 | legal transitions, FAILED is terminal until retry, progress values |
| OpenCodeClient | 8 | auth header, SSE frame parsing, stream-drop failure, unknown-field tolerance |
| PtySession manager | 6 | resize, signal delivery, process-group kill, exit detection |
| Git wrapper | 10 | status parsing, staging, commit message validation |
| SecureStorage | 13 | round-trip, missing key, no plaintext on disk |

## 2. Integration tests (`src/androidTest` + device)

- Runtime bootstrap on a real ARM64 device (Phase 5).
- PTY shell: run `echo`, `ls`, interactive `vim` smoke test (Phase 6).
- OpenCode startup, session create, prompt, real streaming event
  received, agent modifies a file (Phase 8).
- Git: init → edit → stage → commit → log (Phase 10).
- Session recovery: kill app, relaunch, sessions show true state (Phase 12).

## 3. Security tests

- Path traversal / symlink escape (unit, Phase 4).
- Invalid IPC: bridge messages with unknown types, oversized
  payloads, non-JSON input (Phase 3).
- Dangerous commands: confirmation gate blocks unconfirmed `rm -rf`
  class commands (Phase 13).
- Credential leakage: grep test over logs and Room dumps for key
  patterns; assert no secret reaches the WebView bridge (Phase 13).
- WebView navigation: any non-asset URL is blocked (Phase 3).

## 4. UI tests (Compose + Espresso)

- Navigation across all 7 destinations (Phase 2).
- Editor open/edit/save flow (Phase 3).
- Terminal session create/switch/kill (Phase 6).
- Agent panel: send prompt → streaming output renders → permission
  card appears and can be approved/rejected (Phase 9).
- Settings persist across restart (Phase 2).

## 5. Real-device tests

- ARM64 compatibility (primary ABI; no x86_64 target).
- Low-memory behaviour (bounded scrollback, lazy WebView/LSP).
- Android lifecycle (background/foreground, rotation).
- External keyboard: Ctrl/Cmd shortcuts, arrows, Esc, Tab.
- Long-running processes (test run surviving screen-off with the
  foreground service, Phase 12).
- Android 15+ proot check (see `RUNTIME.md` §4) — the single
  highest-risk device test in the project.

## 6. Commands (once the toolchain exists)

```bash
./gradlew test            # unit tests
./gradlew connectedAndroidTest   # device tests
./gradlew lint            # Android Lint
```

Status: **not run** — no JDK/Android SDK on the authoring VM.
See `BUILD.md`.
