# AgentIDE

> A local-first AI coding IDE for Android — a real code editor, a real Linux terminal, and a local AI agent, on your phone. No remote development server required.

[![License: GPL v2](https://img.shields.io/badge/License-GPL%20v2-blue.svg)](LICENSE)
[![Platform: Android](https://img.shields.io/badge/Platform-Android-3DDC84.svg)](https://developer.android.com)
[![Min SDK: 24](https://img.shields.io/badge/Min%20SDK-24-3DDC84.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF.svg)](https://kotlinlang.org)
[![Version: 0.23.4](https://img.shields.io/badge/Version-0.23.4-informational.svg)](docs/CHANGELOG.md)

Write, edit, run and manage software projects directly on an Android
device: a professional code editor, an interactive Linux terminal, a
local Linux runtime, the OpenCode AI agent, Git, and LSP support — all
on-device, all offline-capable once installed.

## Features

### Editor

- **SoraX code editor** with TextMate syntax highlighting for 24
  languages (Kotlin, Python, TypeScript/JavaScript, JSON, HTML, CSS,
  Java, C/C++, Go, Rust, PHP, Markdown, XML, TOML, INI, shell, …)
- **LSP integration** — diagnostics (squiggles), autocompletion,
  hover and rename, backed by AgentIDE's own LSP client over the
  local runtime. Python, TypeScript/JavaScript, JSON, HTML, CSS and
  PHP work today; there is currently no Kotlin language server.
- Find & replace, per-language formatting, editor zoom, horizontal
  scroll, VS Code-style workspace with coloured file icons, file
  import from device storage, and live tree updates (edits made in
  the terminal or by the agent appear without reopening anything).

### Terminal

- A **real PTY terminal** (`/bin/bash -l`) running inside the local
  Linux runtime — not a simulated shell.
- Multiple sessions, a sessions drawer, a key bar (Ctrl, arrows,
  Tab, …), paste support with a dangerous-paste confirmation, and
  session recovery across restarts.

### Local Linux runtime

- Ubuntu or Alpine rootfs installed on-device via **proot**
  (no root required), with a first-run setup wizard, per-step install
  timing and resume from the completed stage.
- The runtime download is cached on-device (~30 MB rootfs), so a
  reinstall never re-downloads it.
- Git, Python, Node.js and PHP are available in the runtime;
  additional packages can be installed manually later.

### OpenCode AI agent

- **OpenCode v2.4.2** runs locally inside the runtime and is driven
  from the terminal (`opencode` CLI, installed manually with curl).
- The agent edits real project files; changes show up live in the
  editor and the file tree.
- OpenCode needs an AI provider API key (Anthropic/OpenAI) to answer
  — the server and sessions work without one, but prompts do not.

### Git

- Status, stage, commit, branch, log, diff, pull and push — backed
  by the runtime's git CLI, with per-file change badges in the file
  tree.

### Lifecycle & safety

- Foreground-service lifecycle with session recovery and OpenCode
  supervision, so the terminal and the agent survive the app going
  to the background.
- Audit logging of sensitive actions, dangerous-paste confirmation,
  and secret redaction in logs. API keys live in the Android
  Keystore, never in the database or logs.

## Status

**v0.23.4** — in active development, tested on a physical device
(REDMI Note 15 Pro, Android 16, ARM64).

- All 14 phases of the implementation plan are implemented:
  editor, workspace, runtime installer, terminal, OpenCode
  integration, Git, LSP, lifecycle and security.
- 257 unit tests, 0 failures; `lint` clean; debug APK builds and
  installs over the previous build.
- Current limitations, stated plainly: debug builds only (a signed
  release needs a release keystore); OpenCode needs a provider API
  key; no Kotlin language server yet; ARM64 devices only.

See [`docs/CHANGELOG.md`](docs/CHANGELOG.md) for the per-version
history and [`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md)
for the 14-phase plan.

## Requirements

| | |
|---|---|
| Device | ARM64 Android phone or tablet |
| Android | 7.0+ (minSdk 24); developed and tested on Android 16 |
| Storage | ~30 MB for the runtime rootfs, ~123 MB download / ~257 MB installed for OpenCode |
| Network | Only for the one-time runtime and OpenCode downloads |

## Build from source

Prerequisites: **JDK 17**, Android SDK (platform 36, build-tools
36.0.0), **NDK 28.2.13676358**, **CMake 3.22.1**, **Gradle 9.6.0**.
Set `ANDROID_HOME` to your SDK location.

```bash
git clone https://github.com/<owner>/AgentIDE.git
cd AgentIDE
./gradlew assembleDebug   # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew test lint        # unit tests + lint
```

Install the APK on your ARM64 device, open the app, and follow the
first-run wizard: it downloads and installs the Linux runtime
(Ubuntu or Alpine, your choice), then you can create a project.
OpenCode is installed manually from the terminal with curl — see
[`docs/OPENCODE_INTEGRATION.md`](docs/OPENCODE_INTEGRATION.md).

> The SoraX editor engine is vendored under `soraX/` and built from
> source as an included Gradle build. Its `oniguruma-native`
> submodule is already populated in this tree — a plain clone of the
> upstream SoraX repository would leave it empty.

## Usage

The end-to-end workflow the project is built around:

1. Launch → initialise the runtime (first run only).
2. Create or open a project from the Workspace page.
3. Open a file — edit it in the SoraX editor, with LSP diagnostics
   and completion where a language server exists.
4. Run it in the terminal; use the key bar for control keys.
5. Ask OpenCode (in the terminal) to modify files; watch the editor
   and the file tree update live, review the diff, run tests.
6. Commit through Git.

## Architecture

```
Android UI (Jetpack Compose + Material 3)
  |-- Editor (SoraX + TextMate, AgentIDE LSP bridge)
  |     -- :feature:editor, :editor:bridge, :editor:lsp
  |-- Terminal (real PTY)
  |     -- :feature:terminal, :terminal:pty
  |-- Workspace / filesystem
  |     -- :feature:workspace, :core:filesystem
  |-- OpenCode agent (HTTP + SSE)
  |     -- :feature:agents, :agent:opencode
  |-- Git (runtime git CLI)
  |     -- :feature:git
  |-- LSP client
  |     -- :editor:lsp
  |-- Runtime (proot Ubuntu/Alpine)
        -- :runtime:manager
```

Full architecture: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).
Key facts: OpenCode runs locally inside proot Ubuntu (its glibc
binary cannot run directly on Android bionic) —
[`docs/RUNTIME.md`](docs/RUNTIME.md) and
[`docs/OPENCODE_INTEGRATION.md`](docs/OPENCODE_INTEGRATION.md).

## Tech stack

| Layer | Choice |
|---|---|
| Language / UI | Kotlin 2.4.21, Jetpack Compose (BOM 2025.10.01), Material 3 |
| Build | AGP 9.5.0, Gradle 9.6.0, JDK 17, KSP 2.3.14 |
| DI / storage | Hilt 2.60.1, Room 3.0.3, DataStore 1.3.0 |
| Editor | SoraX 0.24.7 (vendored, LGPL-2.1) + TextMate grammars |
| Terminal | Custom PTY (GPL-2.0-or-later) over proot |
| Runtime | proot (`pr` fork) + Ubuntu/Alpine rootfs |
| AI agent | OpenCode v2.4.2 (local, manual install) |
| Targets | compileSdk/targetSdk 36, minSdk 24, arm64-v8a |

## Documentation

| Doc | Contents |
|---|---|
| `docs/ARCHITECTURE.md` | Module map, data flow, phase checklist |
| `docs/IMPLEMENTATION_PLAN.md` | Phases 1–14, acceptance criteria |
| `docs/TECHNICAL_DECISIONS.md` | Decisions + plainly stated risks |
| `docs/RUNTIME.md` | proot runtime, install procedure |
| `docs/OPENCODE_INTEGRATION.md` | OpenCode v2.4.2 HTTP/SSE API surface |
| `docs/SORAX-MIGRATION-DESIGN.md` | Why SoraX replaced the native editor |
| `docs/LSP-COMPLETION-DESIGN.md` | LSP completion design |
| `docs/SECURITY.md` | Boundaries, secrets, filesystem, permissions |
| `docs/TESTING.md` | Unit / integration / security / device suites |
| `docs/BUILD.md` | Toolchain and build steps |
| `docs/CHANGELOG.md` | Per-version changes and verification log |

## Contributing

Issues and pull requests are welcome. Before submitting, run the
full gate and make sure it is green:

```bash
./gradlew test lint assembleDebug
```

Please keep the honest-status convention: a green build is not a
claim that something works on a device — device behaviour is proven
only on hardware, and the CHANGELOG records what was actually
verified.

## License

AgentIDE is licensed under the **GNU General Public License v2.0 or
later** — see [`LICENSE`](LICENSE). (Per-file license headers are
not yet added; the LICENSE file and this statement govern.)

The SoraX editor engine vendored under `soraX/` is licensed under
the **GNU Lesser General Public License v2.1** — see
[`soraX/LICENSE`](soraX/LICENSE).

OpenCode and the Linux rootfs images are downloaded at install time
from upstream and keep their own licenses; they are not redistributed
in this repository or in the APK.

## Acknowledgements

- [Rosemoe's sora-editor](https://github.com/Rosemoe/sora-editor) and
  [RohitKushvaha01's soraX](https://github.com/RohitKushvaha01/soraX)
  — the editor engine.
- [OpenCode](https://opencode.ai) — the local AI agent.
- The proot and Termux projects — the on-device Linux runtime.
