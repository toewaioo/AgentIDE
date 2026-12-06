package com.agentide.runtime.manager

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * guestEntryExists (v0.19.0): a guest symlink with an absolute
 * target (Alpine's /bin/sh -> /bin/busybox) dangles on the host,
 * so plain `File.isFile()` says false even though the rootfs is
 * fine — that false negative is what made a successful Alpine
 * install report "Runtime files are missing" after a restart.
 */
class GuestEntryExistsTest {

    @Test
    fun `regular file exists`() {
        val dir = Files.createTempDirectory("guest-entry").toFile()
        try {
            val file = dir.resolve("bash").apply { writeText("x") }
            assertTrue(guestEntryExists(file))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `symlink to an absolute target missing on this host still exists`() {
        val dir = Files.createTempDirectory("guest-entry").toFile()
        try {
            val link = dir.resolve("sh").toPath()
            // The target must not exist on ANY host. The original
            // target was /bin/busybox (Alpine's /bin/sh -> /bin/busybox),
            // but GitHub's Ubuntu runners DO have /bin/busybox, so
            // isFile was true there and this test failed on CI
            // (2026-12-06) while passing locally. A path under a
            // directory that cannot exist keeps the premise true
            // everywhere; the dangling-link behaviour is identical.
            Files.createSymbolicLink(link, Path.of("/agentide-test-no-such-dir/busybox"))
            // The exact trap: isFile follows the link and finds
            // nothing on the host.
            assertFalse(link.toFile().isFile)
            assertTrue(guestEntryExists(link.toFile()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `symlink to a relative target that exists still exists`() {
        val dir = Files.createTempDirectory("guest-entry").toFile()
        try {
            dir.resolve("busybox").writeText("x")
            val link = dir.resolve("sh").toPath()
            Files.createSymbolicLink(link, Path.of("busybox"))
            assertTrue(guestEntryExists(link.toFile()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `missing path does not exist`() {
        val dir = Files.createTempDirectory("guest-entry").toFile()
        try {
            assertFalse(guestEntryExists(dir.resolve("nope")))
        } finally {
            dir.deleteRecursively()
        }
    }
}
