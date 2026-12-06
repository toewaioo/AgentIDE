# AgentIDE — OpenCode Integration

> Pinned version: **OpenCode v2.4.2** (released 2026-11-26).
> Upstream repo: https://github.com/anomalyco/opencode
> Docs: https://opencode.ai/docs/
> Install: curl the GitHub release tarball (`opencode-linux-arm64.tar.gz`, ~123 MB) — npm (`@opencode/cli`) was dropped in v0.8.3 after it kept failing on Ko's phone.
>
> Everything below is grounded in that release. Endpoints, flags and
> behaviours not confirmed against v2.4.2 are marked as such and are
> NOT implemented on a guess.

## 1. Architecture

```
:feature:agents (Compose UI)
        |
:agent:opencode — OpenCodeClient (OkHttp + kotlinx.serialization)
        |  HTTP Basic auth (user `opencode`, OPENCODE_PASSWORD)
        v
opencode serve --port 4096     (local, inside proot Ubuntu 24.04)
        |
        +-- AI provider calls (cloud, user-configured)
        +-- project directory (the selected workspace)
```

- There is **no Kotlin SDK** for OpenCode. The Android client is raw
  HTTP + SSE.
- OpenCode runs **locally** in the runtime (proot Ubuntu — its
  binary is glibc-linked and cannot run directly on Android bionic).
- AI inference may use cloud providers configured inside OpenCode;
  the OpenCode process itself is local.

## 2. Server

- Start: `opencode serve --port 4096` with cwd = the project root.
- Auth: HTTP Basic, username `opencode`, password from
  `OPENCODE_PASSWORD` (stored in SecureStorage, injected into the
  server process environment at launch, never written to a file).
- Bind: loopback only (`127.0.0.1`). The server is never exposed on
  the network.
- Lifecycle: started/stopped/supervised by OpenCodeManager
  (Phase 7/8) via RuntimeManager; failures are detected and reported
  (process exit, port already in use, auth failure).

## 3. HTTP API (verified surface, v2.4.2)

Base: `http://127.0.0.1:4096`, all paths under `/api/`.

| Method | Path | Use |
|---|---|---|
| GET | `/api/info` | Server info + health check |
| GET | `/api/session` | List sessions |
| POST | `/api/session` | Create a session |
| POST | `/api/session/{id}/prompt` | Send a prompt to a session |
| GET | `/api/event` | SSE event stream (see §4) |

Permission replies use one of three values only: `once`, `always`,
`reject`. The exact permission-reply and interrupt endpoint shapes
must be confirmed against the live v2.4.2 server in Phase 8 — the
Phase 1 client (`OkHttpOpenCodeClient`) deliberately returns an
explicit not-wired failure for those two calls instead of guessing
a URL. Do not invent endpoints.

## 4. Events (SSE, not WebSocket)

- `GET /api/event` is a Server-Sent Events stream.
- There is **no replay**: events emitted while the client is
  disconnected are lost. On reconnect the client re-lists the
  session and re-fetches state, and tells the user a gap may exist.
- The client parses `data:` frames, tolerates `:` heartbeat
  comments, and treats a closed stream as a failure (never as
  "no more events").
- Only events actually received are displayed. Tool activity
  (reading files, editing, running commands/tests, git ops) is
  shown from real events — never fabricated.

## 5. Sessions

- Create/list/continue via the API above; session metadata is
  persisted in Room (`AgentSessionEntity`, `AgentEventEntity`).
- The agent workspace is always the currently selected project
  directory.
- Model/provider selection is passed per prompt (`providerID` /
  `modelID`) and stored in `AgentConfigurationEntity`.
- Cancellation: interrupt the in-flight generation (Phase 8 wiring);
  the UI must always offer cancel while a generation is running.

## 6. What is NOT in the initial release

Claude Code, Codex CLI and Gemini CLI integrations are explicitly
out of scope (spec §2.5). No code for them is written.

## 7. Installation (Phase 7)

- Detect an existing install (`opencode --version` inside proot).
- Install v2.4.2 with curl (v0.8.3): `curl -fsSL --retry 3 -C -`
  the GitHub release tarball to /tmp, `tar -tzf` integrity check,
  extract to /usr/local/bin, `chmod +x`, delete the tarball —
  then verify the version is exactly 2.4.2 before marking
  installed. The download resumes after a dropped connection.
  (npm `@opencode/cli` was the v0.7.0 method; it kept failing on
  Ko's phone, so it was removed.)
- Provider authentication is configured through OpenCode's own
  config; API keys are entered by the user and stored in
  SecureStorage, never in source or logs.
