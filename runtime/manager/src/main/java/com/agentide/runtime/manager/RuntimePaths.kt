package com.agentide.runtime.manager

import android.content.Context
import com.agentide.core.common.storage.ProjectStorage
import java.io.File

/**
 * Runtime filesystem layout + proot invocation (v0.4.0, single
 * source of truth, shared by [RuntimeManagerImpl],
 * [RuntimeProcessRunnerImpl], the terminal and the LSP factory).
 *
 * ```text
 * <filesDir>/
 *   runtime/                 RuntimeManager runtime root
 *     ubuntu-base-24.04.5-base-arm64.tar.gz   downloaded Ubuntu rootfs (kept)
 *     alpine-minirootfs-3.24.4-aarch64.tar.gz downloaded Alpine rootfs (kept, v0.16.0)
 *     rootfs/                extracted guest root (ONE distro at a
 *                            time — switching distros re-extracts)
 *       work/                bind target for the projects root
 *     tmp/                   PROOT_TMP_DIR (proot's own temp files)
 *     logs/                  long-running process output
 *   projects/                REAL directory (no symlink since v0.4.0)
 *                            — or /storage/emulated/0/AgentIDE when
 *                            phone storage is on (ProjectStorage)
 * ```
 *
 * proot itself lives in the APK's native library directory:
 * `libproot.so`, `libproot-loader.so`, `libtalloc.so`,
 * `libandroid-shmem.so` (scripts/fetch-proot-binaries.sh). Android
 * extracts them to nativeLibraryDir with exec permission — the only
 * place execve() is allowed at targetSdk 36. The guest rootfs is
 * data, never executed directly: proot's loader (PROOT_LOADER)
 * performs the guest execs.
 *
 * Public (not internal): the LSP factory in :editor:lsp builds its
 * proot argv from here too, so the invocation stays identical
 * everywhere instead of drifting per caller.
 */
object RuntimePaths {

    fun runtimeRoot(context: Context): File = File(context.filesDir, "runtime")

    /** The extracted guest root: `<runtime>/rootfs`. */
    fun rootfsDir(context: Context): File = File(runtimeRoot(context), "rootfs")

    /** Downloaded rootfs tarball (kept for reinstall), per distro. */
    fun rootfsTarball(context: Context, distro: LinuxDistro = LinuxDistro.UBUNTU): File =
        File(runtimeRoot(context), distro.rootfsUrl.substringAfterLast('/'))

    /** proot's own temp dir on the host. */
    fun prootTmpDir(context: Context): File = File(runtimeRoot(context), "tmp")

    /**
     * Marker file written inside the rootfs after a successful
     * extract + guest preparation (v0.5.8, Ko: "တစ်ခါဒေါင်းပြီးရင်
     * ပြန်မဒေါင်းချင်ဘူး"). A retry skips the re-extract when the
     * marker is valid — re-extracting wiped
     * `/var/cache/apt/archives`, so every retry re-downloaded all
     * the .deb packages too.
     */
    const val EXTRACT_MARKER_NAME = ".agentide-extracted"

    fun extractMarkerFile(context: Context): File =
        File(rootfsDir(context), EXTRACT_MARKER_NAME)

    /** True when [content] is a marker written for [distro]'s rootfs version. */
    fun isExtractMarkerValid(content: String?, distro: LinuxDistro = LinuxDistro.UBUNTU): Boolean =
        content?.trim() == distro.rootfsVersion

    fun logsDir(context: Context): File = File(runtimeRoot(context), "logs")

    /**
     * The last install's stage breakdown (v0.17.0), written by
     * [RuntimeManagerImpl] on success and on failure. Settings
     * shows its content, so one screenshot names the slow stage.
     */
    fun installTimingsFile(context: Context): File =
        File(logsDir(context), "last-install-timings.txt")

    /** App-side projects root — see [ProjectStorage.projectsDir] (v0.10.0: internal or phone storage). */
    fun projectsDir(context: Context): File = ProjectStorage.projectsDir(context)

    /** APK native library directory (exec is allowed here). */
    fun nativeLibDir(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir)

    /** proot binary as shipped in the APK. */
    fun prootBinary(context: Context): File = File(nativeLibDir(context), "libproot.so")

    /** proot's static loader as shipped in the APK. */
    fun prootLoader(context: Context): File =
        File(nativeLibDir(context), "libproot-loader.so")

    /**
     * Environment for a proot process (docs/RUNTIME.md §6).
     *
     * This is a CLEAN environment: callers must clear the inherited
     * JVM environment first (ProcessBuilder.environment().clear())
     * and use only this map plus their own documented additions.
     * Android JVM variables (LD_PRELOAD, CLASSPATH, DEX2OAT_*, …)
     * leak into proot's fork+exec and break it — the openclaw-termux
     * project hit exactly this. PROOT_LOADER points at the static
     * loader in nativeLibraryDir; PROOT_NO_SECCOMP=1 disables
     * proot's own seccomp filter, which conflicts with Android's;
     * LD_LIBRARY_PATH lets the linker find libtalloc +
     * libandroid-shmem next to libproot.so. PROOT_UNSETENV
     * (v0.4.2, from the Complete Linux Installer reference) makes
     * proot unset LD_LIBRARY_PATH/TMPDIR/TMP *inside the guest*:
     * without it the guest's own programs inherit the host's
     * LD_LIBRARY_PATH pointing at the APK's native lib dir, where
     * a guest binary could pick up a wrong .so.
     */
    fun prootEnvironment(context: Context): Map<String, String> = mapOf(
        "PROOT_LOADER" to prootLoader(context).absolutePath,
        "PROOT_TMP_DIR" to prootTmpDir(context).absolutePath,
        "PROOT_NO_SECCOMP" to "1",
        "PROOT_UNSETENV" to "LD_LIBRARY_PATH:TMPDIR:TMP",
        // Hard links are EMULATED, not real (v0.5.9): Android's
        // SELinux policy for the app domain denies hard-link
        // creation anywhere in app data — a guest `ln` answers
        // "Permission denied" under Enforcing. dpkg creates a
        // backup hard link before every unpack (and links the
        // status backup too), so without this no `apt install`
        // can ever complete — Ko's round-9 failure was exactly
        // that (libapt-pkg unpack: "unable to make backup link
        // … Permission denied", plus status-old). PROOT_LINK2SYMLINK
        // makes proot translate link() into symlink(); the guest
        // still observes equal inodes / link counts, the on-disk
        // entries are symlinks. Same for the `-l` flag in
        // [prootCommand] — the Complete Linux Installer
        // reference sets both, and NusaDesk documents the same
        // workaround (their ADR-0020). True hard-link semantics
        // (inode comparison, st_nlink > 1) do NOT hold — package
        // install/upgrade works, code depending on real hard
        // links does not.
        "PROOT_LINK2SYMLINK" to "1",
        // v0.12.3: disable the `pr` fork's F2FS workaround
        // (path/f2fs-bug.c). On Ko's phone the fork refused the
        // rootfs at `-r` ("can't sanitize binding …: No such
        // file or directory") although the directory plainly
        // exists; the workaround replaces lstat() with a
        // readdir-based existence check and can report a real
        // file missing. Plain lstat is what stock Termux proot
        // used (and what got past `-r` on this phone), so turn
        // the workaround off — the fork documents this exact
        // switch (PROOT_F2FS_WORKAROUND=0).
        "PROOT_F2FS_WORKAROUND" to "0",
        "LD_LIBRARY_PATH" to nativeLibDir(context).absolutePath,
        "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "HOME" to "/root",
        "TERM" to "xterm-256color",
        "LANG" to "C.UTF-8",
        "TMPDIR" to "/tmp",
    )

    /** Keys a caller must never override in a proot process env. */
    val RESERVED_ENV_KEYS: Set<String> = setOf(
        "PROOT_LOADER",
        "PROOT_TMP_DIR",
        "PROOT_NO_SECCOMP",
        "PROOT_UNSETENV",
        "PROOT_LINK2SYMLINK",
        "PROOT_F2FS_WORKAROUND",
        "LD_LIBRARY_PATH",
        "PATH",
        "HOME",
        "TMPDIR",
    )

    /**
     * Guest working directory for a host working directory.
     * A path under the projects root maps to `/work/...`
     * (the projects dir is bound there); anything else runs in
     * the guest's `/root`. Null means `/root`.
     */
    fun guestWorkingDir(context: Context, hostWorkingDirectory: String?): String {
        if (hostWorkingDirectory == null) return "/root"
        return guestPathFor(context, hostWorkingDirectory)
    }

    /** Host path → guest path (`<projects>/x` → `/work/x`, else `/root`). */
    fun guestPathFor(context: Context, hostPath: String): String {
        val projects = projectsDir(context).canonicalFile
        val file = try {
            File(hostPath).canonicalFile
        } catch (_: Exception) {
            File(hostPath)
        }
        val projectsPath = projects.absolutePath
        val filePath = file.absolutePath
        return if (filePath == projectsPath) {
            "/work"
        } else if (filePath.startsWith("$projectsPath/")) {
            "/work/" + filePath.removePrefix("$projectsPath/")
        } else {
            "/root"
        }
    }

    /**
     * Full host-side argv to run [command] inside the Ubuntu guest.
     *
     * `proot -0 --kill-on-exit -l -r <rootfs> -w <guestCwd>
     *        -b /dev -b /proc -b /sys -b <projects>:/work <command…>`
     *
     * NOTE (v0.5.2): there is NO `--` separator before the command.
     * proot rejects `--` with "unknown option '--'" (Ko's v0.5.1
     * retest on Termux's proot; the fork keeps the same CLI), and the
     * Complete Linux Installer reference never uses one — the
     * command follows the binds directly. The first command word
     * is always an absolute path in AgentIDE, so no option/command
     * ambiguity can arise.
     *
     * NOTE (v0.5.9): `-l` (link2symlink) — see [prootEnvironment].
     * If this proot ever rejected `-l`, the smoke probe would
     * fail fast with proot's own "unknown option" error, before
     * apt runs — a safe failure mode.
     *
     * `-0` fakes uid 0 (apt/dpkg refuse to run as a non-root uid);
     * the real uid stays the app's, so files the guest creates are
     * owned by the app on the host. `--kill-on-exit` kills the guest
     * processes when proot exits, so a killed terminal or server
     * leaves no orphans. The guest cwd comes from [guestWorkingDir];
     * the host working directory is irrelevant to proot (it chroots
     * into the rootfs) — callers pass the rootfs as the host dir.
     * No check is done here that the rootfs exists: a missing
     * rootfs fails honestly with proot's own error.
     */
    fun prootCommand(
        context: Context,
        command: List<String>,
        workingDirectory: String?,
    ): List<String> {
        // v0.12.3: hand proot CANONICAL paths. The `pr` fork
        // refused `-r <rootfs>` on Ko's phone ("can't sanitize
        // binding …: No such file or directory") although the
        // directory exists and Java can stat files under it —
        // proot canonicalizes the `-r` path with realpath(), and
        // a symlink component in the app-data path is the prime
        // suspect for realpath failing where stat succeeds.
        // canonicalFile resolves every symlink first, so proot
        // never has to; if canonicalization itself throws, fall
        // back to the plain absolute path (previous behaviour).
        val rootfs = try {
            rootfsDir(context).canonicalFile
        } catch (_: Exception) {
            rootfsDir(context)
        }
        val projects = try {
            projectsDir(context).canonicalFile
        } catch (_: Exception) {
            projectsDir(context)
        }
        val argv = mutableListOf<String>()
        argv += prootBinary(context).absolutePath
        argv += "-0"
        argv += "--kill-on-exit"
        argv += "-l"
        argv += "-r"
        argv += rootfs.absolutePath
        argv += "-w"
        argv += guestWorkingDir(context, workingDirectory)
        argv += "-b"
        argv += "/dev"
        argv += "-b"
        argv += "/proc"
        argv += "-b"
        argv += "/sys"
        argv += "-b"
        argv += "${projects.absolutePath}:/work"
        argv += command
        return argv
    }
}
