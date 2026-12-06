# AgentIDE — Build

## 1. Toolchain (required)

| Tool | Version |
|---|---|
| JDK | 17 (AGP 9.5.0 requirement; do not use 8 or 21+) |
| Android Gradle Plugin | 9.5.0 |
| Gradle | 9.6.0 (via wrapper) |
| Kotlin | 2.4.21 |
| Android SDK | cmdline-tools; compileSdk/targetSdk **36**, minSdk 24 (see §7) |
| NDK | 28.2.13676358 (side-by-side) |
| Node.js | 20+ (editor frontend build; tested here with Node 24.22.1) |
| npm | 10+ |

Set `ANDROID_HOME` (or `ANDROID_SDK_ROOT`) to the SDK location and
accept the SDK licences before the first build.

## 2. Build the editor frontend (no longer required — dead code since v0.4.0)

The Monaco/xterm.js bundle is generated into the app's assets, but
nothing loads it any more (native editor v0.3.5, native terminal
v0.4.0). The frontend was deleted in v0.13.0 (bundle +
node_modules removed; a copy is kept outside the repo in
~/workspace/backups/agentide-monaco-xterm-assets/), so there is
no frontend step any more.

```bash
# (deleted v0.13.0 — kept here as the record of how the old
# bundle was built, in case the WebView editor is ever revived)
cd editor-frontend
npm install
npm run build        # also: npm run typecheck (tsc --noEmit)
```

Output: `app/src/main/assets/editor/` (~15 MB). The directory is
generated and gitignored — run this step on every fresh clone.
Verified in Phase 1: `npm install` (23 packages), `tsc --noEmit`
clean, `vite build` succeeds (Monaco 0.58.0, @xterm/xterm 6.0.0).

## 3. Build the Android app

```bash
./gradlew assembleDebug
./gradlew test
./gradlew lint
```

> **Status (2026-11-29): BUILD GREEN.** All 14 phases are
> implemented (see CHANGELOG.md 0.2.1/0.3.0); Phases 4, 6, 10, 12
> and 13 were implemented directly by the parent agent after the
> coordinator run. `./gradlew test lint assembleDebug` **BUILD
> SUCCESSFUL** (v0.5.0; **58 unit tests, 0 failures, 0 lint
> errors** — incl. 6 new TerminalEmulator tests), APK
> `app-debug.apk` **27 MB** (26,998,211 bytes) — includes `libagentide_pty.so`
> (16 KB-aligned), the proot toolchain (`libproot.so`,
> `libproot-loader.so`, `libtalloc.so`, `libandroid-shmem.so`, all
> verified present under `lib/arm64-v8a/`); `libtermux.so` is
> GONE — the Termux terminal libraries were removed in v0.5.0
> (own PTY + ported VT emulator + Compose Canvas view). The
> editor-frontend assets were deleted in v0.13.0 (Monaco/xterm
> bundle + node_modules removed; backup outside the repo) —
> there is no frontend step any more.
>
> **VM-restart gotcha (v0.4.0):** after a VM restart the Hatch CA
> rotates; a *module* compile can still pass while the *full*
> build fails resolving a newly-added transitive dep (Termux's
> `appcompat:1.3.1` POM → PKIX `signature check failed`), because
> a library's `implementation` transitive deps are only resolved
> on the app runtime classpath. Fix: `~/sdk/refresh-vm-secrets.sh`
> then rebuild (no `modules-2` wipe needed if the failure was a
> fresh fetch, not stale cache).
>
> **BOM correction:** Compose BOM 2025.10.01 pins Compose **1.9.4**,
> not 1.10.3 as first recorded (verified from the BOM POM and the
> resolved dependency tree). Material3 1.4.0 stands.
>
> **CMake:** SDK cmake 3.22.1 lives at `~/sdk/android/cmake/3.22.1`
> (downloaded 2026-11-29 from dl.google.com); the `:terminal:pty`
> native build needs it.

## 7. This VM's environment quirks (verified 2026-11-29)

These are facts about the authoring VM, not about the project. A normal
developer machine will not hit them; do not "fix" the project for them.

- **SDK 36, not 37.** Google's `repository2-1.xml` lists platforms up to
  `android-36`; `platform-37_r01.zip` returns 404. So `compileSdk` /
  `targetSdk` are pinned to **36** (Play-compliant until Aug 2027).
  Re-check for a platform-37 package before moving to 37.
- **IPv4 loopback is broken; IPv6 loopback works.** Verified with a Java
  socket test: a 200 KB write over `127.0.0.1` fails with Broken pipe /
  Connection reset (and a 1-byte write came back mangled), while the
  identical test over `::1` transfers exactly 200,000 bytes. Gradle's
  daemon protocol runs over loopback TCP, so every build failed with
  `Could not dispatch a message to the daemon` until the JVMs were
  forced onto IPv6 with
  `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true"`.
  (Putting the flag in `org.gradle.jvmargs` did NOT reach the daemon
  command line; `JAVA_TOOL_OPTIONS` is honoured by every JVM launch,
  client and daemon alike, so use that.) Also lower the heap for this
  VM: `org.gradle.jvmargs=-Xmx1536m` (the 4 GB default starves a 6 GB VM).
- **The debug signing key is PINNED in the repo (v0.5.8, 2026-11-30)
  — never let AGP use its default again.** The processes run as
  root, so Java's `user.home` is `/root` and AGP's default debug
  keystore lives at `/root/.android/debug.keystore`. A VM
  replacement wipes `/root`: the keystore was regenerated during
  the v0.5.7 build (2026-11-29 17:56 UTC), so v0.5.7+ are signed
  with a DIFFERENT key than v0.5.6 and earlier, and Android
  refuses to update over an app signed with another key
  ("package conflicts with an existing package" — Ko hit exactly
  that installing v0.5.8; the old key is unrecoverable, so he had
  to uninstall once). `app/build.gradle.kts` now pins
  `signingConfigs.debug` to `debug.keystore` in the repo dir
  (home persists across VM replacements; gitignored, never
  commit it). If that file is ever lost, debug updates break
  again. Verify after any signing change:
  `apksigner verify --print-certs app/build/outputs/apk/debug/app-debug.apk`
  must show SHA-256 `4222b5c43cfe936b56dfaf4699faa2fd5dad2b199c61d659a1533d96be31d20f`.
- **Gradle user home is `/root/.gradle`, not `~/.gradle`.** The processes
  run as root, so Java's `user.home` is `/root`. Proxy settings
  (`systemProp.http/https.proxy*`) must live in
  `/root/.gradle/gradle.properties` to be read; `~/.gradle/` is ignored.
- **The egress proxy password AND the Hatch MITM CA rotate on every
  VM restart.** After the 2026-11-29 ~05:01 restart, Gradle's Google
  Maven downloads failed with `CertPathValidatorException: signature
  check failed` — the JDK truststore still held the pre-restart CA
  (serial 191a25…), while the proxy now presented a new CA
  (serial 479199…). Symptom: the download "completes" in ~1.5 s and
  Gradle records the artifact as missing, then fails on Maven Central's
  404. Fix: run `~/sdk/refresh-vm-secrets.sh` before building — it
  regenerates `~/.gradle/gradle.properties` from the current proxy env
  and re-imports the current Hatch CA (last cert in
  `/run/hatch/egress-tls/ca-bundle.pem`) into the JDK cacerts.
  Then delete the stale missing-artifact cache
  (`rm -rf ~/.gradle/caches/modules-2`) and rebuild. Never put the
  proxy password in `JAVA_TOOL_OPTIONS` — the JVM echoes it on startup.
- **The Gradle wrapper cannot download its distribution here**
  (`HttpsURLConnection` proxy tunnelling fails, same as sdkmanager).
  The distribution was seeded manually: unzip
  `gradle-9.6.0-bin.zip` into
  `<gradle-user-home>/wrapper/dists/gradle-9.6.0-bin/42k10rwplmzkhuboz9kdazi7s/`
  as `gradle-9.6.0/` plus the `.zip` and a `.zip.ok` marker; then
  `./gradlew --version` works.
- **sdkmanager cannot use the egress proxy** (its `HttpURLConnection`
  tunnelling fails). SDK packages were downloaded directly with `curl`
  from `dl.google.com` and unzipped into place instead.
- **Live blocker (2026-11-29 ~04:30, RESOLVED ~05:00):** AGP 9.5.0 plugin
  resolution failed until the Hatch egress CA was imported into the
  JDK truststore (`keytool -importcert -cacerts -alias hatch-egress-ca`,
  the cert at index 120 of `/run/hatch/egress-tls/ca-bundle.pem` —
  importing the bundle file directly takes the wrong, first cert).
  After that, AGP and its dependencies resolved and the build progressed
  to compilation. Also note the JDK's `user.home` is `/root`, so Gradle
  reads `/root/.gradle/gradle.properties`, not `~/.gradle/`.

## 4. Install on a device

```bash
./gradlew installDebug
# or: adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Target: physical ARM64 Android device (arm64-v8a). The x86_64
emulator is not a release target.

## 5. AGP 9 rule (do not regress)

Do NOT apply the `org.jetbrains.kotlin.android` plugin — AGP 9 has
built-in Kotlin support. Only `org.jetbrains.kotlin.plugin.compose`
(version = Kotlin version) is applied. See `gradle/libs.versions.toml`.

## 6. Version changes

Never bump a version silently. Check the upstream release notes,
change `gradle/libs.versions.toml`, and record the change in
`CHANGELOG.md` with the reason.
