package com.agentide.runtime.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LinuxDistro (v0.16.0): the pinned distro facts the install
 * pipeline depends on — URLs, hashes, sizes, package names.
 * A typo here breaks the install on the phone, so the facts
 * are asserted, not just documented.
 */
class LinuxDistroTest {

    @Test
    fun `ubuntu facts are the pinned values`() {
        val d = LinuxDistro.UBUNTU
        assertEquals("ubuntu", d.id)
        assertEquals("24.04.5", d.rootfsVersion)
        assertEquals(
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
            d.rootfsUrl,
        )
        assertEquals("a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2", d.rootfsSha256)
        assertEquals(29_936_675L, d.rootfsSizeBytes)
        assertEquals("ubuntu-24.04", d.prootDistro)
        assertEquals("usr/bin/bash", d.shellPath)
        assertTrue(d.packageGroups.isNotEmpty())
        assertTrue(d.packageGroups.flatten().contains("git"))
        assertTrue(d.packageGroups.flatten().contains("nodejs"))
    }

    @Test
    fun `alpine facts are the verified values`() {
        val d = LinuxDistro.ALPINE
        assertEquals("alpine", d.id)
        assertEquals("3.24.4", d.rootfsVersion)
        assertEquals(
            "https://dl-cdn.alpinelinux.org/alpine/v3.24/releases/aarch64/alpine-minirootfs-3.24.4-aarch64.tar.gz",
            d.rootfsUrl,
        )
        assertEquals("4b14c18f7e90a063b61462ea1462a5732c154bf6adad594974fe6487cd98a8de", d.rootfsSha256)
        assertEquals(4_029_843L, d.rootfsSizeBytes)
        assertEquals("alpine-3.24", d.prootDistro)
        // Alpine's minirootfs ships only busybox sh; bash is
        // installed as the first package group.
        assertEquals("bin/sh", d.shellPath)
        assertEquals("lib/ld-musl-aarch64.so.1", d.loaderPath)
        assertTrue(d.packageGroups.isNotEmpty())
        val flat = d.packageGroups.flatten()
        // First group must be bash (+ CA certs): the terminal
        // runs /bin/bash -l and apk update is HTTPS.
        assertEquals(listOf("bash", "ca-certificates"), d.packageGroups.first())
        assertTrue(flat.contains("git"))
        assertTrue(flat.contains("nodejs"))
        assertTrue(flat.contains("python3"))
        // Alpine names, not Ubuntu's: fd (not fd-find), openssh
        // (no openssh-client), py3-pip, versioned php84.
        assertTrue(flat.contains("fd"))
        assertTrue(flat.contains("openssh"))
        assertTrue(flat.contains("py3-pip"))
        assertTrue(flat.contains("php84"))
    }

    @Test
    fun `hashes are 64 hex chars and urls end in tar gz`() {
        for (d in LinuxDistro.entries) {
            assertTrue(d.rootfsSha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(d.rootfsUrl.endsWith(".tar.gz"))
            assertTrue(d.rootfsSizeBytes > 0)
            assertTrue(d.packageGroups.all { it.isNotEmpty() })
        }
    }

    @Test
    fun `fromId falls back to ubuntu`() {
        assertEquals(LinuxDistro.UBUNTU, LinuxDistro.fromId(null))
        assertEquals(LinuxDistro.UBUNTU, LinuxDistro.fromId("bogus"))
        assertEquals(LinuxDistro.ALPINE, LinuxDistro.fromId("alpine"))
        assertEquals(LinuxDistro.UBUNTU, LinuxDistro.fromId("ubuntu"))
    }

    @Test
    fun `fromProotDistro round trips both distros`() {
        assertEquals(LinuxDistro.UBUNTU, LinuxDistro.fromProotDistro("ubuntu-24.04"))
        assertEquals(LinuxDistro.ALPINE, LinuxDistro.fromProotDistro("alpine-3.24"))
        assertEquals(LinuxDistro.UBUNTU, LinuxDistro.fromProotDistro(null))
        assertEquals(LinuxDistro.UBUNTU, LinuxDistro.fromProotDistro("debian-12"))
    }
}
