package com.agentide.runtime.manager

/**
 * Runtime constants — v0.4.0 (proot + Ubuntu rootfs).
 *
 * The runtime is a real Ubuntu 24.04 (ubuntu-base) root filesystem
 * executed under proot. proot itself, its loader and its libraries
 * ship inside the APK as native libraries (see
 * scripts/fetch-proot-binaries.sh) because Android 10+ only allows
 * execve() of files in nativeLibraryDir — never of files in the
 * app's writable data directory. Inside the proot guest every path
 * is standard (/usr/bin/apt, /etc/apt, …), so there is nothing to
 * relocate: the whole class of bugs the Termux-bootstrap relocation
 * hit (RUNPATH, apt Dir, symlink targets, shebangs) cannot occur.
 * See docs/RUNTIME.md for the full reasoning, including the
 * Android 15+ seccomp risk (only device testing settles it).
 */
object RuntimeConstants {

    /** The only supported ABI for the initial release. */
    const val SUPPORTED_ABI = "arm64-v8a"

    /** Minimum Android version for the runtime (matches minSdk). */
    const val MIN_ANDROID_SDK = 24

    /**
     * Free space required before starting a rootfs download.
     * Rootfs tarball 29 MB + ~96 MB extracted + apt packages
     * (~300 MB) + npm/OpenCode cache — 2 GiB leaves ample headroom.
     */
    const val MIN_FREE_BYTES: Long = 2L * 1024 * 1024 * 1024 // 2 GiB

    /**
     * Pinned Ubuntu base rootfs (aarch64) — VERIFIED 2026-11-29.
     *
     * Source: cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/.
     * `ubuntu-base-24.04.5-base-arm64.tar.gz`, 29,936,675 bytes.
     * The SHA-256 below is the published SHA256SUMS entry for this
     * exact file, and was re-verified by downloading the file and
     * hashing it locally (sha256sum matched exactly).
     * [RuntimeManagerImpl] re-verifies the hash on every download
     * before extraction; a mismatch deletes the file and fails the
     * install. Never change this hash without re-verifying the same
     * way — see docs/RUNTIME.md.
     */
    const val ROOTFS_VERSION = "24.04.5"
    const val ROOTFS_URL =
        "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
    const val ROOTFS_SHA256 =
        "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"
    const val ROOTFS_SIZE_BYTES: Long = 29_936_675L

    /**
     * Pinned Alpine minirootfs (aarch64) — VERIFIED 2026-12-01.
     *
     * Source: dl-cdn.alpinelinux.org/alpine/v3.24/releases/aarch64/.
     * `alpine-minirootfs-3.24.4-aarch64.tar.gz`, 4,029,843 bytes
     * (server Content-Length). The SHA-256 below is the published
     * `.sha256` file's entry for this exact file. 3.24.4 is the
     * latest stable minirootfs (v3.25 was only at RC1 that day).
     * Same rule as Ubuntu: never change this hash without
     * re-verifying the same way — see docs/RUNTIME.md.
     */
    const val ALPINE_ROOTFS_VERSION = "3.24.4"
    const val ALPINE_ROOTFS_URL =
        "https://dl-cdn.alpinelinux.org/alpine/v3.24/releases/aarch64/alpine-minirootfs-3.24.4-aarch64.tar.gz"
    const val ALPINE_ROOTFS_SHA256 =
        "4b14c18f7e90a063b61462ea1462a5732c154bf6adad594974fe6487cd98a8de"
    const val ALPINE_ROOTFS_SIZE_BYTES: Long = 4_029_843L
    const val ALPINE_PROOT_DISTRO = "alpine-3.24"

    /**
     * proot toolchain shipped in the APK (scripts/fetch-proot-binaries.sh).
     * Versions pinned + SHA-256 verified there. v0.12.2: the `pr`
     * project's patched proot fork 5.4.0-pr (statically linked —
     * libtalloc / libandroid-shmem are no longer loaded, only kept
     * in jniLibs); before that, Termux proot 5.1.107.102 from
     * packages.termux.dev, which broke on Android 16.
     */
    const val PROOT_VERSION = "5.4.0-pr"
    const val LIBTALLOC_VERSION = "2.5.0"
    const val LIBANDROID_SHMEM_VERSION = "0.7"

    /**
     * proot guest name, shown in [RuntimeStatus.prootDistro] and the
     * terminal status line. It is the Ubuntu guest itself now — the
     * "distro" is no longer a layer on top of a bootstrap.
     */
    const val DEFAULT_PROOT_DISTRO = "ubuntu-24.04"

    /**
     * Initial development packages (Ubuntu names, Phase 5 list
     * translated). Installed with `apt-get install -y` inside the
     * guest during install. Ubuntu 24.04's `nodejs` is 18.19, which
     * meets OpenCode's Node 18+ floor; `fd-find` provides the `fd`
     * command; `rustc` + `cargo` provide Rust; `golang-go` provides Go.
     */
    // v0.5.4 (Ko, 2026-11-29): no Go/Rust/Clang for now — Git,
    // Python, JS/Node, PHP (+ the Laravel extensions) and the
    // small tools are enough. This also cuts the install from
    // ~1 GB of packages to ~250 MB (rustc/cargo, golang-go and
    // clang were ~800 MB of it).
    //
    // The groups are declared BEFORE the flat list: object
    // properties initialise in declaration order, and the flat
    // list is derived from the groups.
    //
    // Grouped install (v0.5.7): round 8 (Ko, 2026-11-30) — one
    // giant `apt-get install` failed with `dpkg returned an
    // error code (2)` and the error named no package. One
    // install per group localises it: the error names the group
    // that failed, and the retry only re-runs that group.
    // `apt-utils` goes first on its own: without it debconf
    // delays package configuration (the warning in Ko's
    // round-8 screenshot) and a package whose postinst needs
    // debconf can fail.
    val INITIAL_PACKAGE_GROUPS: List<List<String>> = listOf(
        listOf("apt-utils"),
        listOf(
            "git",
            "curl",
            "wget",
            "unzip",
            "zip",
            "tmux",
            "openssh-client",
            "ripgrep",
            "fd-find",
        ),
        listOf("nodejs", "npm"),
        listOf("python3", "python3-pip"),
        listOf("php", "php-mbstring", "php-xml", "php-curl", "php-zip", "php-sqlite3"),
    )

    val INITIAL_PACKAGES: List<String> = INITIAL_PACKAGE_GROUPS.flatten()

    /**
     * Alpine package groups (v0.16.0) — the same set as Ubuntu,
     * translated to Alpine's names (verified against the v3.24
     * APKINDEX, aarch64, 2026-12-01):
     * - `bash` first, on its own: the terminal runs `/bin/bash -l`,
     *   and Alpine's minirootfs ships only busybox `sh`. Without
     *   this the terminal (and any bash script) fails on Alpine.
     * - `ca-certificates` with it: the minirootfs may not ship CA
     *   certs, and without them `apk update` (HTTPS) and curl fail.
     * - `fd` (not `fd-find`), `openssh` (no separate
     *   `openssh-client` subpackage), `py3-pip` (not `python3-pip`).
     * - PHP is versioned: `php84` + `php84-*` extensions. The
     *   package provides only `/usr/bin/php84`, so the install
     *   symlinks it to `/usr/bin/php` afterwards (see
     *   RuntimeManagerImpl.phpSymlinkBestEffort).
     * - No `apt-utils` equivalent is needed (no debconf/dpkg).
     */
    val ALPINE_INITIAL_PACKAGE_GROUPS: List<List<String>> = listOf(
        listOf("bash", "ca-certificates"),
        listOf(
            "git",
            "curl",
            "wget",
            "unzip",
            "zip",
            "tmux",
            "openssh",
            "ripgrep",
            "fd",
        ),
        listOf("nodejs", "npm"),
        listOf("python3", "py3-pip"),
        listOf("php84", "php84-mbstring", "php84-xml", "php84-curl", "php84-zip", "php84-sqlite3"),
    )

    /** OpenCode install target inside the proot guest. */
    const val OPENCODE_VERSION = "2.4.2"
}
