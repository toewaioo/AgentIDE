# AgentIDE — Runtime

## 1. What the runtime is (v0.4.0)

A real Linux root filesystem executed under proot, in
app-private storage. It provides the shell, the toolchain and the
host for the OpenCode server — all on-device, no remote server.
Since v0.16.0 there are two distros to choose from (the wizard
asks BEFORE the download): **Ubuntu 24.04** (the tested default)
or **Alpine 3.24** (a ~4 MB download instead of ~30 MB, but
newer here — musl instead of glibc, see §5).

```
app-private storage
  └─ runtime/
      ├─ ubuntu-base-24.04.5-base-arm64.tar.gz   downloaded Ubuntu rootfs (kept)
      ├─ alpine-minirootfs-3.24.4-aarch64.tar.gz downloaded Alpine rootfs (kept, v0.16.0)
      ├─ rootfs/              extracted guest root (ONE distro at a time)
      │    └─ work/           bind target for <filesDir>/projects
      ├─ tmp/                 PROOT_TMP_DIR
      └─ logs/                long-running process output
  └─ projects/                REAL directory (bind-mounted at /work)
APK native libraries (nativeLibraryDir — exec allowed):
  libproot.so, libproot-loader.so, libtalloc.so, libandroid-shmem.so
```

The Termux bootstrap is gone (v0.4.0 deleted it — see §8 for why).
There is one layer now: the guest. Everything — the
interactive shell, git, node, python, the OpenCode server, LSP
servers — runs inside it.

## 2. Why proot + Ubuntu (and not the Termux bootstrap)

Android uses bionic libc. Ordinary glibc Linux binaries (such as
the official OpenCode ARM64 release) do **not** execute directly
on Android — the dynamic loader and libc symbols are incompatible.
The Termux bootstrap ships bionic binaries, so the shell ran there
natively — but the bootstrap was built for ONE prefix
(`/data/data/com.termux/files/usr`), baked into every binary as a
RUNPATH, an apt Dir, symlink targets and shebangs. Relocating it
to this app's data directory was a whack-a-mole: each fix exposed
the next hardcoded path (linker64 → LD_LIBRARY_PATH → apt.conf →
symlink rewrite, v0.3.2–v0.3.5), and the mole would never run out.

A proot guest has nothing to relocate: inside the guest every
path is standard (`/usr/bin/apt`, `/etc/apt`, …), apt works
natively, and OpenCode (glibc) runs natively. The only price is
the proot mechanism itself (§4) — one moving part instead of a
thousand hardcoded paths. Both the shell and the agent see the
same project files through the `/work` bind.

## 3. Install procedure (v0.4.0)

1. Verify CPU architecture is `arm64-v8a`.
2. Verify Android SDK ≥ 24.
3. Verify ≥ 2 GiB free storage.
4. Migrate `<filesDir>/projects` to a real directory if v0.3.x
   left it as a symlink into the old runtime home (the files are
   moved, never deleted).
5. Download the rootfs tarball for the chosen distro —
   Ubuntu from cdimage.ubuntu.com, Alpine from
   dl-cdn.alpinelinux.org — HTTPS only, pinned URL + SHA-256
   (`LinuxDistro`, verified 2026-12-01) — or reuse a verified
   copy already on disk (v0.5.8: no download, no "Downloading"
   state when reusing; after an uninstall the copy in public
   `Download/AgentIDE/` is restored instead of re-downloading;
   both distros' tarballs are cached side by side, v0.16.0).
6. Verify SHA-256 against the published checksum **before**
   extraction. A mismatch aborts the install.
7. Extract into `runtime/rootfs/` with the hand-written tar
   reader (`TarGzipExtractor` — ustar, no new dependency) — or
   skip it when the rootfs is already extracted for this distro
   and version (v0.5.8: marker file `.agentide-extracted`,
   whose content is the distro's rootfs version, so switching
   distros re-extracts). Skipping the re-extract also preserves
   the package cache, so a retry does not re-download the
   packages.
8. Prepare the guest: create `/work` (the bind target — proot
   requires the mount point to exist), write `etc/resolv.conf`
   (the tarball ships an empty one, so DNS would fail without
   this), create the proot temp dir — and write the extract
   marker last (v0.5.8), so only a fully prepared guest counts
   as extracted.
9. Smoke-probe: run `echo proot-ok` inside the guest. This is
   where an Android 15+ seccomp failure shows up (proot killed
   with SIGSYS) — the install fails here with that exact message
   instead of leaving apt-get to fail cryptically.
10. Install the initial packages (see §5) with the distro's
    package manager — `apt-get update` + `apt-get install -y`
    on Ubuntu, `apk update` + `apk add` on Alpine (v0.16.0) —
    in groups since v0.5.7 (`INITIAL_PACKAGE_GROUPS` /
    `ALPINE_INITIAL_PACKAGE_GROUPS`, shell first), each group
    its own install. Ubuntu runs with `--no-install-recommends`
    and a best-effort `dpkg --configure -a` before the groups,
    with one retry of a failed group after another
    `dpkg --configure -a`; Alpine retries a failed group once
    after a best-effort `apk fix` (there is no dpkg to repair).
    Both stream live progress to the UI (v0.5.4:
    `execStreaming` + `AptProgressTracker` / `ApkProgressTracker`
    — total/done packages, current line, log tail, elapsed +
    ETA). A failure carries the tail of the streamed log
    (v0.5.7: `installFailureMessage` — the old stderr-only
    message hid the failing package), and the full output is
    persisted to `<runtime>/logs/apt-bootstrap-<epoch>.log` or
    `apk-bootstrap-<epoch>.log`. Alpine then symlinks
    `/usr/bin/php84` to `/usr/bin/php` (the package provides
    only the versioned name) and cleans the apk cache; Ubuntu
    cleans the apt cache.
11. Verify each required executable exists and runs
    (`git --version`, `node --version`, …). Any failure → state
    FAILED with a clear message; never silently ignore it.
12. Persist state in Room (`RuntimeInstallationEntity`).

**Install timings (v0.17.0).** Every stage is timed
(download, verify, extract, probe, packages, clean, health)
and logged; the breakdown is written to
`<runtime>/logs/last-install-timings.txt` on success and on
failure, and Settings shows it under the runtime card. When
an install feels slow, that file (or one screenshot of
Settings) names the slow stage instead of guessing.

State machine: `NOT_INSTALLED → DOWNLOADING → EXTRACTING →
INITIALIZING → READY`, any step → `FAILED` (retryable), `READY →
UPDATING → READY`. See `:runtime:manager RuntimeManager`.
Manual installs (v0.5.4): Settings → "Install more packages"
runs an update + install with the installed distro's package
manager and the same live progress; a failure returns to READY
with the error shown and never touches the runtime. Package
names are validated (Debian rules, see `PackageNames.kt`).

## 4. How proot runs at targetSdk 36

Android 10+ (targetSdk ≥ 29) refuses `execve()` of files in an
app's writable data directory (SELinux `execute_no_trans` is
missing from `untrusted_app`). Files in nativeLibraryDir
(`apk_data_file`) CAN be executed — that is the whole trick:

- proot, its loader and its libraries ship inside the APK as
  native libraries (`app/src/main/jniLibs/arm64-v8a/`), fetched
  reproducibly by `scripts/fetch-proot-binaries.sh` from the
  `pr` project's patched proot fork (oonid/pr, version
  5.4.0-pr, pinned commit + SHA-256 verified in the script).
  The fork is statically linked, so it needs no libtalloc /
  libandroid-shmem — those two files remain in jniLibs from
  the Termux era, unused. (Before v0.12.2 the binaries came
  from the Termux package repository, proot 5.1.107.102 /
  libtalloc 2.5.0 / libandroid-shmem 0.7; the old pair is
  backed up outside the repo.) Android extracts them to
  nativeLibraryDir with exec permission.
- proot reads the `PROOT_LOADER` env var and uses that binary as
  the execution proxy instead of extracting its bundled loader to
  a temp file (which would be blocked). The loader is a static
  18 KB executable (`libproot-loader.so`).
- proot's DT_NEEDED is patched in the fetch script from
  `libtalloc.so.2` to `libtalloc.so`: AGP only packages `lib*.so`
  files from jniLibs, so a file named `libtalloc.so.2` would be
  dropped from the APK. The patch shortens the string in place
  in .dynstr (same length, NUL-padded) and is verified with
  llvm-readelf after patching.
- Every invocation is `proot -0 --kill-on-exit -l -r <rootfs>
  -w <guestCwd> -b /dev -b /proc -b /sys -b <projects>:/work
  <command…>` (built once in `RuntimePaths.prootCommand`, used by
  the runner, the terminal and the LSP factory alike). No `--`
  separator — Termux's proot rejects it (v0.5.2). `-0` fakes
  uid 0 for apt/dpkg; the real uid stays the app's, so files the
  guest creates are owned by the app on the host.
  `--kill-on-exit` kills guest processes when proot exits, so a
  killed terminal or server leaves no orphans.
- `-l` / `PROOT_LINK2SYMLINK=1` (v0.5.9): Android's SELinux
  policy denies hard-link creation in the app domain, and dpkg
  creates a backup hard link before every unpack — without
  this, no `apt install` can ever complete (Ko's round-9
  failure: "unable to make backup link … Permission denied").
  link() is translated into symlink(); true hard-link
  semantics do not hold.
- The environment is built CLEAN: the inherited Android JVM
  environment is cleared first, then only the proot variables
  (`PROOT_LOADER`, `PROOT_TMP_DIR`, `PROOT_NO_SECCOMP=1`,
  `PROOT_UNSETENV=LD_LIBRARY_PATH:TMPDIR:TMP`,
  `PROOT_LINK2SYMLINK=1` (v0.5.9 — hard links are emulated,
  see above),
  `LD_LIBRARY_PATH=<nativeLibDir>`, `PATH`, `HOME=/root`,
  `TERM`, `LANG`, `TMPDIR=/tmp`) plus the caller's additions.
  Android JVM variables (`LD_PRELOAD`, `CLASSPATH`, `DEX2OAT_*`)
  leak into proot's fork+exec and break it.
- `PROOT_NO_SECCOMP=1` disables proot's own seccomp filter,
  which conflicts with Android's.
- `PROOT_UNSETENV` (v0.4.2, from the Complete Linux Installer
  reference) makes proot unset LD_LIBRARY_PATH/TMPDIR/TMP inside
  the guest, so guest programs never inherit the host's library
  path pointing at the APK's native lib dir.

**Risk — Android 15+ seccomp (materialised on Android 16, fixed v0.12.2):** proot depends on
ptrace and on syscalls newer Android seccomp policies can reject
with SIGSYS. This mechanism is verified on Android 16 /
targetSdk 35 by the `pr` project (oonid/pr,
docs/targetsdk35-compatibility.md) and used the same way by
Acode and openclaw-termux — but Ko's REDMI is the verdict for
this app. It happened: stock Termux proot 5.1.107.102 ran the
guest on Android 15, but on Ko's Android 16 phone (SDK 36) the
guest died silently at the smoke probe (exit 182, no output)
while `proot --version` still exited 0 — the zygote seccomp
filter changed between releases. v0.12.2 switched to the `pr`
fork's patched proot 5.4.0-pr (extra SIGSYS handlers for the
blocked syscalls; statically linked), which its authors verified
on Android 16 (SDK 36). If proot is broken on the device, the smoke probe in
step 9 fails with the real error and the app says so clearly; it
never pretends the runtime works when it does not.

## 5. Initial development packages

Installed during install with the distro's package manager
inside the guest (see `LinuxDistro.packageGroups`):

**Ubuntu** (`apt-get install -y`, `RuntimeConstants.INITIAL_PACKAGES`):

`git`, `nodejs`, `npm`, `python3`, `python3-pip`, `php`,
`php-mbstring`, `php-xml`, `php-curl`, `php-zip`, `php-sqlite3`,
`openssh-client`, `curl`, `wget`, `ripgrep`, `fd-find`, `unzip`,
`zip`, `tmux`

(v0.5.4: Go/Rust/Clang dropped at Ko's request — not needed
yet. That cut the package footprint from ~1 GB to ~250 MB.)

Ubuntu 24.04's `nodejs` is 18.19, which meets OpenCode's Node
18+ floor. `fd-find` provides the `fd` command.

**Alpine** (`apk add`, v0.16.0 — same set, Alpine names):

`bash`, `ca-certificates`, `git`, `curl`, `wget`, `unzip`, `zip`,
`tmux`, `openssh`, `ripgrep`, `fd`, `nodejs`, `npm`, `python3`,
`py3-pip`, `php84`, `php84-mbstring`, `php84-xml`, `php84-curl`,
`php84-zip`, `php84-sqlite3`

Alpine differences worth knowing: `bash` is installed first
(the minirootfs ships only busybox `sh`, and the terminal runs
`/bin/bash -l`); `ca-certificates` comes with it (the minirootfs
may not ship CA certs, and `apk update` is HTTPS); `fd` (not
`fd-find`), `openssh` (no separate `openssh-client`), `py3-pip`;
PHP is versioned (`php84` provides only `/usr/bin/php84`, so
the install symlinks it to `/usr/bin/php`). Alpine's Node is
24.x and Python 3.14 — both far above the floors OpenCode and
the LSP servers need. The known risk is musl: prebuilt glibc
binaries (some LSP servers, rust-analyzer, jdtls) may not run
on Alpine — the base set above is Alpine-native and musl-clean.

## 6. Environment variables (runtime processes)

- `PROOT_LOADER=<nativeLibDir>/libproot-loader.so`
- `PROOT_TMP_DIR=<runtime>/tmp`, `PROOT_NO_SECCOMP=1`
- `PROOT_UNSETENV=LD_LIBRARY_PATH:TMPDIR:TMP` (v0.4.2)
- `LD_LIBRARY_PATH=<nativeLibDir>` (libtalloc + libandroid-shmem)
- `PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin`
- `HOME=/root`, `TERM=xterm-256color`, `LANG=C.UTF-8`, `TMPDIR=/tmp`
- `OPENCODE_PASSWORD` is injected only into the OpenCode server
  process environment from SecureStorage; it is never written to
  a file and never exported to shells. (Plain proot inherits the
  host environment into the guest, so the password travels in the
  process env — unlike the old proot-distro `-e` args, it is not
  visible in the process list.)

## 7. Licensing note

The proot toolchain is downloaded at build time from the Termux
package repository (with integrity checks) and redistributed
inside the APK as native libraries — see
`scripts/fetch-proot-binaries.sh`. The rootfs is downloaded
at install time (Ubuntu from cdimage.ubuntu.com, Alpine from
dl-cdn.alpinelinux.org — both with integrity checks) rather
than redistributed. The terminal libraries (Termux
terminal-emulator / terminal-view) are GPLv3 — shipping them
makes AgentIDE GPLv3; see `TECHNICAL_DECISIONS.md`.

## 8. RETIRED — the Termux bootstrap (v0.3.1–v0.3.5, deleted in v0.4.0)

The bootstrap approach is documented here only so nobody
re-invents it. It was deleted because every fix exposed a new
hardcoded path:

- **v0.3.1:** no UI called `RuntimeManager.install()` (dead end);
  editor CORS + Monaco worker 404s.
- **v0.3.2:** Android W^X blocks execve() of app-data files at
  targetSdk ≥ 29 → exec via `/system/bin/linker64` + termux-exec
  LD_PRELOAD (the official Termux Play mechanism).
- **v0.3.3:** bash/ apt-get carry RUNPATH
  `/data/data/com.termux/files/usr/lib` → `LD_LIBRARY_PATH`.
- **v0.3.4:** the bootstrap ships no apt.conf → apt uses its
  compiled-in Dir → write our own apt.conf + `APT_CONFIG` /
  `DPKG_ADMINDIR`; editor container 0 px high.
- **v0.3.5:** SYMLINKS.txt targets are written for the original
  prefix — the extractor used them verbatim, so every
  absolute-target link (1,213 lines) was a broken symlink; the
  keyring copy failed with ENOENT on a "file" that was really a
  broken link → rewrite absolute targets to this app's prefix.

Rejected alternative (still rejected): dropping `targetSdk` to
28 puts the app in the `untrusted_app_27` domain, which permits
direct exec (what Termux F-Droid does) — but it makes the app
Play-ineligible, a dead end for a shippable product.
