# AgentIDE — Technical Decisions

Decisions are recorded with their reasoning and their risks. A
decision is revisited only by editing this file and noting the change
in `CHANGELOG.md`.

## TD-01 — AGP 9.5.0, no `org.jetbrains.kotlin.android` plugin

AGP 9 ships built-in Kotlin support; the standalone
`org.jetbrains.kotlin.android` plugin must NOT be applied. Only
`org.jetbrains.kotlin.plugin.compose` is applied, with version =
Kotlin version (2.4.21). Applying the old plugin breaks the build.
Status: pinned, unverified by a real build (no JDK on authoring VM).

## TD-02 — KSP, never kapt

Room 3.0.3 ships no kapt artifact (KSP-only, Kotlin-only) and Hilt
2.60.1 is used with KSP. All annotation processing goes through KSP.
Open question (flagged, must resolve at first build): the research
brief pins KSP 2.3.14 against Kotlin 2.4.21, but KSP's published
scheme pairs a KSP release with a Kotlin release (KSP 2.3.x ↔
Kotlin 2.3.x). If `com.google.devtools.ksp:2.3.14` fails to resolve,
use the KSP release published for Kotlin 2.4.21 and record it here.

## TD-03 — Room 3.0.3 (`androidx.room3`)

Room 3.x moved to the `androidx.room3` group and is Kotlin-only.
Entities/DAOs are plain Kotlin. Schema v1, `exportSchema = true`,
migrations for every later change; no destructive fallback in release.

## TD-04 — No Kotlin SDK for OpenCode; raw HTTP + SSE

No Kotlin (or official JVM) SDK exists for OpenCode. The Android
client is OkHttp + kotlinx.serialization against the local server's
HTTP API (`/api/`, Basic auth). Events are SSE (`GET /api/event`) —
not WebSocket, no replay. The client must handle stream drops by
re-listing session state and telling the user events may have been
lost. See `OPENCODE_INTEGRATION.md`.

## TD-05 — OpenCode runs in proot Ubuntu, not directly on Android

OpenCode's Linux ARM64 binary is glibc-linked and cannot run on
Android's bionic libc. Since v0.4.0 it runs inside the proot
Ubuntu 24.04 guest that IS the runtime (the Termux bootstrap
layer it used to sit on is deleted — see TD-14). The terminal
shell runs in the same guest. Both share the project directory.
See `RUNTIME.md`.

## TD-06 — Monaco 0.58.0 ESM, bundled, no CDN — RETIRED 2026-11-29 (v0.3.5)

Monaco is bundled by Vite into `app/src/main/assets/editor/` and
served by WebViewAssetLoader. No CDN, no AMD loader. Verified:
`monaco-editor@0.58.0` resolves and builds (Phase 1).
RISK (stated plainly): Monaco is not officially supported on mobile
browsers/WebView. Touch editing, virtual-keyboard behaviour and
performance on phones are unproven until Phase 3 device testing.
Fallback if it fails: plain-text editor for small files — never a
fake Monaco.

**Outcome — the risk materialised.** Four device-test rounds on
Ko's phone never got the Monaco surface to render (0-px container,
then 384x0 with a loaded model). Ko asked for a native custom code
editor, so the editor is now pure Compose: `BasicTextField` +
line-number gutter + regex syntax highlighting
(`SyntaxHighlighter`, 14 languages) + Tab/auto-indent + native
find/replace. The Monaco frontend files stay in assets only
because the terminal screen loads the same page for xterm.js;
the editor no longer uses the WebView at all. TD-06's fallback
became the product.

## TD-07 — xterm.js 6.0.0 scoped packages — RETIRED 2026-11-29 (v0.4.0)

`@xterm/xterm 6.0.0` + `@xterm/addon-fit 0.11.0`,
`@xterm/addon-serialize 0.14.0`, `@xterm/addon-search 0.16.0`
(all verified against the npm registry 2026-11-29). The old
unscoped `xterm` package is not used.

**Outcome — retired with the WebView terminal.** Ko asked for the
terminal to go native too, so the terminal is now Termux's
TerminalView (TD-15). The xterm.js bundle stays in the frontend
assets as dead code until it is removed.

## TD-08 — Real PTY via JNI forkpty, never Runtime.exec()

Interactive shells need a controlling terminal, job control and
correct signals. The native layer uses `forkpty(3)`; Kotlin owns
lifecycle (process-group kill, waitpid reap). `Runtime.exec()` is
not a substitute and is not used for interactive sessions.

**v0.4.0 note:** the terminal no longer uses our JNI PTY —
Termux's TerminalSession owns the PTY via its own JNI
(`createSubprocess`). Our `:terminal:pty` module is kept but
unused by the terminal; the principle (a real PTY, never
Runtime.exec) is unchanged.

## TD-09 — Single-method WebView bridge — RETIRED 2026-11-29 (v0.4.0)

JavaScript reaches Kotlin through exactly one method,
`window.AgentIDE.postMessage(json)`, carrying typed
`{id, type, payload}` messages. No other native API is exposed.
Every message is validated; every path is checked by PathValidator.

**Outcome — retired.** Both WebView screens are gone (native
editor in v0.3.5, native terminal in v0.4.0), so there is no JS
bridge left. `TerminalBridge.kt` is deleted.

## TD-10 — No broad storage permission

The app does not declare `MANAGE_EXTERNAL_STORAGE`. Projects live
in app-private storage or a SAF-selected tree (persisted URI
permission). This is a deliberate security and Play-policy choice.

## TD-11 — Secrets in Keystore, never in Room/logs/WebView

Provider API keys, the OpenCode server password and git credentials
live in EncryptedSharedPreferences (Keystore). Room holds metadata
only. No secret is logged or passed to JavaScript.

## TD-12 — Performance profiles

Battery Saver (1 agent, reduced background work), Balanced
(default), Performance (configurable agent/LSP concurrency).
Lazy WebView/LSP/server startup; bounded terminal scrollback
(1000 lines); debounced filesystem events.

## TD-13 — arm64-v8a only

The initial release targets ARM64 only. x86_64 emulator images are
not a release target; the runtime bootstrap is aarch64.

## TD-14 — Supporting library versions (to verify at first build)

OkHttp 4.12.0, kotlinx-serialization 1.9.0, kotlinx-coroutines
1.10.2, lifecycle 2.9.4, activity-compose 1.11.0, hilt-navigation-
compose 1.2.0, core-ktx 1.16.0. These are stable releases chosen for
Phase 1; compatibility with AGP 9.5.0 / Kotlin 2.4.21 must be
confirmed when the first real Gradle build runs, and any change
recorded in `CHANGELOG.md`.

## TD-15 — Runtime is proot + Ubuntu, no Termux bootstrap (v0.4.0)

The Termux bootstrap is deleted. The runtime is a real Ubuntu
24.04 rootfs under proot (see RUNTIME.md): the bootstrap's
hardcoded prefix made relocation a whack-a-mole (RUNPATH, apt
Dir, symlink targets, shebangs — one fix per device-test round,
v0.3.2–v0.3.5), while a proot guest has standard paths and
nothing to relocate. proot + loader + libtalloc +
libandroid-shmem ship in the APK as native libraries (the only
place exec is allowed at targetSdk 36), fetched reproducibly by
`scripts/fetch-proot-binaries.sh`. The old linker64 prefixing,
termux-exec preload, apt.conf relocation and SYMLINKS.txt
rewriting are all gone with the bootstrap.

**v0.5.9 — hard links are emulated (`-l` /
`PROOT_LINK2SYMLINK=1`):** Android's SELinux policy denies
hard-link creation in the app domain, and dpkg creates a
backup hard link before every unpack — without this, no `apt
install` could ever complete (Ko's round-9 failure named it:
"unable to make backup link … Permission denied"). The
Complete Linux Installer reference sets both, and NusaDesk
documents the same device-verified workaround (ADR-0020).
True hard-link semantics do not hold; package install/upgrade
works, code depending on real hard links does not.

## TD-16 — Own terminal, ported from Complete Linux Installer; AgentIDE is GPL-2.0-or-later (v0.5.0)

RETIRED the v0.4.0 decision (Termux libraries, GPLv3). Ko chose
the reference repo's terminal path on 2026-11-29 ("အဲတာသုံးးမယ်"):
the terminal is now our own PTY (`:terminal:pty`, forkpty JNI)
+ a ported VT emulator (`TerminalEmulator.kt`) + a ported Compose
Canvas view (`TerminalCanvas.kt`, hidden BasicTextField for
keyboard input), all in `:feature:terminal`. **License
consequence: the ported code is GPL-2.0-or-later, so AgentIDE is
now GPL-2.0-or-later (still copyleft — not proprietary).** The
GPLv3 consequence of the Termux libraries is gone with them.
What was NOT ported: multi-session, Ctrl/Alt modifier keys, the
hotkey grid, TerminalFonts/CyberGlyphs — the view is always
system monospace. The dangerous-paste gate survived the move:
all text input goes through `TerminalViewModel.writeInput`.

## Known risks (plainly stated)

1. **proot on Android 15+**: proot relies on ptrace/seccomp
   behaviour that newer Android versions restrict; `set_robust_list`
   and related calls can fail with SIGSYS inside proot, breaking the
   Ubuntu guest (and therefore OpenCode). Mitigation: detect at
   install time, surface a clear error, keep the Termux-native shell
   working even if proot fails; investigate proot-distro workarounds
   in Phase 5. This is the single biggest technical risk in the project.
   Update 2026-11-29 (device test): a second, harder wall was
   confirmed — at targetSdk 36 the bionic linker cannot load the
   guest's glibc loader, so proot guest exec stays blocked even
   though the Termux layer now works via linker64 + termux-exec
   (docs/RUNTIME.md §8). The known fix is a PROOT_LOADER binary in
   the APK's native library directory.
   **Update 2026-11-29 (v0.4.0): the fix is shipped.** The
   PROOT_LOADER binary is in the APK (`libproot-loader.so`) and
   the Termux layer is deleted — there is no fallback shell any
   more. The risk is now binary: either proot works on Ko's phone
   (the `pr` project's Android 16 / targetSdk 35 device test says
   it should) or the runtime cannot start at all, and the smoke
   probe says so. Ko's REDMI is the verdict.
2. **Monaco on mobile WebView** (TD-06): unproven until Phase 3.
3. **Android process lifecycle**: background processes are not
   guaranteed; sessions must degrade honestly (Phase 12).
4. **KSP version pairing** (TD-02): must resolve at first build.
5. **OpenCode API drift**: v2.4.2 endpoints are pinned from the
   2026-11-26 release; later OpenCode versions may change the API.
   The client tolerates unknown fields and fails loudly on unknown
   endpoints rather than guessing.
