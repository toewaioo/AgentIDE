# AgentIDE — Security

## 1. Threat model (honest version)

AgentIDE runs a real shell and a real AI agent on the user's own
device, under the app's UID, with access to the user's project
files. The security goal is to protect the user's credentials and
files from *other* apps, from malicious content, and from mistakes —
not to pretend the app can sandbox itself from itself.

## 2. Actual security boundaries

- **Android app sandbox**: the app's private storage is protected
  from other apps by the OS. This is the only hard boundary.
- **No self-sandboxing illusion**: a shell process runs under the
  same UID as the app. Kotlin-side permission prompts **cannot**
  sandbox an arbitrary shell process. Any UI text that suggests
  otherwise is a bug. Dangerous commands (e.g. `rm -rf`, writes
  outside the project, network exfiltration) require explicit user
  confirmation in the UI (Phase 9/13), and AI-generated commands
  are treated as untrusted input — they are shown to the user before
  they run wherever the agent protocol supports it.
- **WebView**: local assets only (`WebViewAssetLoader`,
  `https://appassets.androidplatform.net`). Navigation to any other
  origin is blocked. JavaScript reaches Kotlin through exactly one
  method (`window.AgentIDE.postMessage`) carrying typed, validated
  JSON. No generic native access, no `eval` of remote code, no
  credentials passed to JavaScript.

## 3. Secrets

- Provider API keys, `OPENCODE_PASSWORD`, SSH key passphrases and
  git credentials: Android Keystore + EncryptedSharedPreferences
  (`:core:security` SecureStorage; implementation Phase 13).
- Never stored in Room, never written to project files, never in
  logs, never in source code, never passed to the WebView.
- `OPENCODE_PASSWORD` is injected into the OpenCode server process
  environment at launch only.
- Logs are scrubbed: no API keys, tokens, passwords, or
  authorization headers in any log line.

## 4. Filesystem

- Every path is canonicalised and checked against the workspace
  root (`PathValidator`): `..` traversal and symlink escapes are
  rejected. Checks are re-done at use time (TOCTOU).
- Phone storage (v0.10.0, Ko's request): projects can live in
  `/storage/emulated/0/AgentIDE` via MANAGE_EXTERNAL_STORAGE
  (opt-in in Settings → Project storage; the app falls back to
  app-private storage whenever the access is off or revoked).
  The workspace-root check above still applies — it just checks
  against whichever root is active. The runtime rootfs stays in
  app-private storage. Outside projects can also arrive via SAF
  import (persisted tree URI, copied into the projects root).
- Agent file modifications are never auto-committed (git, Phase 10).

## 5. Network

- `usesCleartextTraffic=false`. The OpenCode server binds loopback
  only. AI provider traffic goes to providers the user configured.
- Runtime/OpenCode downloads are HTTPS with SHA-256 verification
  before extraction.

## 6. Process auditing

- RuntimeService / ProcessSupervisor log process starts, exits and
  signals (no secrets, no full command lines containing credentials).
- Session metadata is persisted; interrupted sessions are marked
  interrupted, never shown as running.
- **Audit log (Phase 13, implemented):** `FileAuditLogger` writes
  one JSON object per line to `filesDir/audit/audit.log` (1 MiB
  rotation, newest half kept). Recorded: runtime install
  start/finish, OpenCode server start/stop and supervision
  exhaustion, agent permission replies (decision only — never the
  tool input), git commit/push/pull, dangerous-paste confirmations
  and cancellations. Values that look like secrets are redacted
  (`FileAuditLogger.redact`, unit-tested). The log never contains
  file contents, prompts, or command output.

## 7. Permissions (Android)

Declared: `INTERNET`, `ACCESS_NETWORK_STATE`,
`FOREGROUND_SERVICE` (+ `FOREGROUND_SERVICE_DATA_SYNC`),
`POST_NOTIFICATIONS`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`.
No storage, location, camera or microphone permissions in Phase 1.
Any future permission needs a justification recorded here first.

## 8. Open items (Phase 13 — done 2026-11-29)

- [x] SecureStorage Keystore implementation + tests
- [x] Dangerous-command confirmation UI + policy list
      (`DangerousCommandChecker` + paste-confirmation dialog in the
      terminal; agent tool permissions are never auto-approved)
- [x] WebView hardening review (see §9; navigation allow-list is
      the `shouldInterceptRequest` asset-only serving in both screens)
- [x] Log scrubbing audit (`FileAuditLogger.redact` + redaction
      unit tests; no secrets in the audit log by construction)
- [~] Package signature verification for bootstrap/OpenCode downloads
      — bootstrap is SHA-256 pinned and verified before extraction;
      OpenCode comes from npm (`@opencode/cli@2.4.2`) via the npm
      registry's own integrity checks. No additional signature step.

## 9. WebView hardening (Phase 13 review, 2026-11-29)

Both WebViews (editor, terminal) serve bundled local assets only
via `shouldInterceptRequest`; any other URL is blocked. Settings
reviewed and set explicitly on both screens:

- `javaScriptEnabled = true` (required: Monaco, xterm.js)
- `domStorageEnabled = false`, `databaseEnabled = false`
- `allowFileAccess = false`, `allowContentAccess = false`
- `mixedContentMode = MIXED_CONTENT_NEVER_ALLOW`
- `javaScriptCanOpenWindowsAutomatically = false`
- `allowFileAccessFromFileURLs = false`,
  `allowUniversalAccessFromFileURLs = false`
- `setGeolocationEnabled(false)`, `setSupportMultipleWindows(false)`

Bridges exposed to JS are narrow by design: the editor bridge
exposes exactly one `@JavascriptInterface` method set (typed JSON
messages, see `EditorBridge.kt`); the terminal bridge exposes only
`postMessage` for `terminal.input` / `terminal.resize`. No native
API, no file access, no credential is reachable from JavaScript.
Navigation outside the asset origin is restricted by the
interceptor, not by the page.
