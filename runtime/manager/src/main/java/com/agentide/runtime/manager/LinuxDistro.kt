package com.agentide.runtime.manager

/**
 * The Linux distribution the runtime installs (v0.16.0).
 *
 * Ko asked (2026-12-01) to choose Ubuntu or Alpine BEFORE the
 * download, instead of replacing Ubuntu outright — so the choice
 * is a setting, and the install pipeline is parameterised by it.
 * Ubuntu is the tested default; Alpine is the much smaller
 * download (~4 MB vs ~30 MB) but newer and less tested here.
 *
 * Every fact below was verified live on 2026-12-01:
 * - Alpine 3.24.4 is the latest stable minirootfs (v3.25 was only
 *   at RC1); its SHA-256 is the published `.sha256` file's entry,
 *   and the size is the server's Content-Length.
 * - Package names are from the v3.24 main + community APKINDEX
 *   (aarch64): `fd` (not `fd-find`), `openssh` (no separate
 *   `openssh-client` subpackage), `py3-pip`, and versioned PHP
 *   (`php84` — the package provides only `/usr/bin/php84`, so the
 *   install symlinks it to `/usr/bin/php` afterwards).
 * - Alpine's Node is 24.x and Python 3.14 — both far above the
 *   floors OpenCode and the LSP servers need.
 * - musl (not glibc) is the known risk: prebuilt glibc binaries
 *   (some LSP servers, rust-analyzer, jdtls) may not run on
 *   Alpine. The base set (git, python, node, php, bash) is
 *   Alpine-native and musl-clean.
 *
 * The id is what [AppSettings.linuxDistro] stores (a plain
 * string, because :core:common cannot depend on this module).
 */
enum class LinuxDistro(
    /** Stored id, e.g. "ubuntu" / "alpine". */
    val id: String,
    /** Shown in the picker, e.g. "Ubuntu 24.04" / "Alpine 3.24". */
    val displayName: String,
    /** Rootfs release, e.g. "24.04.5" / "3.24.4". */
    val rootfsVersion: String,
    /** Pinned tarball URL (verified, see RuntimeConstants). */
    val rootfsUrl: String,
    /** Published SHA-256 of the tarball; the install re-verifies it. */
    val rootfsSha256: String,
    /** Tarball size in bytes (server Content-Length). */
    val rootfsSizeBytes: Long,
    /** Shown in the runtime status, e.g. "ubuntu-24.04". */
    val prootDistro: String,
    /** Package groups, installed one group at a time. */
    val packageGroups: List<List<String>>,
    /** Guest shell path used for the installed-check. */
    val shellPath: String,
    /** Guest dynamic loader path, for the smoke-failure diagnosis. */
    val loaderPath: String,
    /** Short download size for the picker, e.g. "~30 MB". */
    val downloadLabel: String,
    /** One-line pitch for the picker. */
    val tagline: String,
) {
    UBUNTU(
        id = "ubuntu",
        displayName = "Ubuntu 24.04",
        rootfsVersion = RuntimeConstants.ROOTFS_VERSION,
        rootfsUrl = RuntimeConstants.ROOTFS_URL,
        rootfsSha256 = RuntimeConstants.ROOTFS_SHA256,
        rootfsSizeBytes = RuntimeConstants.ROOTFS_SIZE_BYTES,
        prootDistro = RuntimeConstants.DEFAULT_PROOT_DISTRO,
        packageGroups = RuntimeConstants.INITIAL_PACKAGE_GROUPS,
        shellPath = "usr/bin/bash",
        loaderPath = "lib/ld-linux-aarch64.so.1",
        downloadLabel = "~30 MB",
        tagline = "Recommended — the tested default.",
    ),
    ALPINE(
        id = "alpine",
        displayName = "Alpine 3.24",
        rootfsVersion = RuntimeConstants.ALPINE_ROOTFS_VERSION,
        rootfsUrl = RuntimeConstants.ALPINE_ROOTFS_URL,
        rootfsSha256 = RuntimeConstants.ALPINE_ROOTFS_SHA256,
        rootfsSizeBytes = RuntimeConstants.ALPINE_ROOTFS_SIZE_BYTES,
        prootDistro = RuntimeConstants.ALPINE_PROOT_DISTRO,
        packageGroups = RuntimeConstants.ALPINE_INITIAL_PACKAGE_GROUPS,
        shellPath = "bin/sh",
        loaderPath = "lib/ld-musl-aarch64.so.1",
        downloadLabel = "~4 MB",
        tagline = "Much smaller download — newer here, uses musl instead of glibc.",
    ),
    ;

    companion object {
        /** Unknown or missing ids fall back to Ubuntu, the default. */
        fun fromId(id: String?): LinuxDistro =
            entries.firstOrNull { it.id == id } ?: UBUNTU

        /** The distro an installed runtime reports, or Ubuntu when unknown. */
        fun fromProotDistro(prootDistro: String?): LinuxDistro =
            entries.firstOrNull { it.prootDistro == prootDistro } ?: UBUNTU
    }
}
