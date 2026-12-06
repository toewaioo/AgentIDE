#!/usr/bin/env bash
# Fetches the proot toolchain for the AgentIDE runtime and installs
# it as APK native libraries in app/src/main/jniLibs/arm64-v8a/.
#
# Why these binaries exist (see docs/RUNTIME.md):
#   Android 10+ (targetSdk >= 29) refuses execve() of files in the
#   app's writable data directory, but files in nativeLibraryDir
#   (labelled apk_data_file) CAN be executed. So proot and its
#   loader ship inside the APK as lib*.so files, and the Ubuntu
#   rootfs (downloaded at install time) runs under proot.
#
# Source (v0.12.2 — Ko approved the switch, 2026-12-01):
#   The `pr` project's patched proot fork (oonid/pr on GitHub),
#   version 5.4.0-pr, pinned to commit
#   4ee28730225dddce0d942f84fbc2ad9431a68241 and SHA-256 verified
#   below — never change a hash without re-verifying it the same
#   way. The fork is derived from Termux's proot with extra
#   seccomp handlers for Android's zygote filter (chdir, fchdir,
#   getcwd, faccessat/faccessat2, renameat2, fchmodat, clone3,
#   setuid/setgid family, rseq, ... — see their
#   docs/proot-improvement.md). It is statically linked, so it
#   needs no libtalloc / libandroid-shmem.
#
#   WHY the switch: stock Termux proot 5.1.107.102 ran the guest
#   fine on Android 15 but the guest died silently (smoke probe
#   exit 182, no output) on Ko's Android 16 phone (SDK 36), while
#   `proot --version` still exited 0 — the zygote seccomp filter
#   changed between releases. The pr fork is verified by its
#   authors on Android 16 (SDK 36). The old Termux pair is kept
#   in ~/workspace/backups/agentide-proot-termux-5.1.107.102/
#   (NOT in the repo) in case a revert is ever needed.
#
#   License: src/proot/ is GPL-2.0-or-later — the same license
#   AgentIDE already uses — so no license change was needed.
#
#   libtalloc.so / libandroid-shmem.so still sit in jniLibs from
#   the Termux era; the static pr proot does not load them. They
#   are kept (47 KB) so a revert stays a file swap; removing them
#   is a separate cleanup.
#
# Idempotent: re-running re-downloads, re-verifies and re-installs.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$REPO_ROOT/app/src/main/jniLibs/arm64-v8a"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

PR_COMMIT="4ee28730225dddce0d942f84fbc2ad9431a68241"
BASE_URL="https://raw.githubusercontent.com/oonid/pr/$PR_COMMIT/android/proot-engine/src/main/jniLibs/arm64-v8a"
PROOT_SHA256="1e97a7fa6d9a52c808c34ed4a54982a634d2c6ec42e6c87ec28e19e44ed3b2fe"
LOADER_SHA256="e427c4fac91d18a197e6624e5907b408b1868f86de9022f06e8f39448b991fe1"

download_and_verify() {
    local rel="$1" sha="$2" dest="$3"
    echo "== downloading $rel"
    curl -fsSL -o "$dest" "$BASE_URL/$rel"
    local actual
    actual="$(sha256sum "$dest" | cut -d' ' -f1)"
    if [ "$actual" != "$sha" ]; then
        echo "SHA-256 MISMATCH for $rel: expected $sha, got $actual" >&2
        exit 1
    fi
    echo "   sha256 OK"
}

download_and_verify "libproot.so" "$PROOT_SHA256" "$WORK/libproot.so"
download_and_verify "libproot-loader.so" "$LOADER_SHA256" "$WORK/libproot-loader.so"

mkdir -p "$OUT"
cp "$WORK/libproot.so" "$OUT/libproot.so"
cp "$WORK/libproot-loader.so" "$OUT/libproot-loader.so"
chmod 755 "$OUT/libproot.so" "$OUT/libproot-loader.so"

echo "== verifying"
file "$OUT/libproot.so" "$OUT/libproot-loader.so"
if command -v llvm-readelf >/dev/null 2>&1; then
    READELF=llvm-readelf
else
    READELF="$HOME/sdk/android/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
fi
"$READELF" --dynamic "$OUT/libproot.so" | grep -E "NEEDED" || echo "   no DT_NEEDED (statically linked, as expected)"
echo "== done"
