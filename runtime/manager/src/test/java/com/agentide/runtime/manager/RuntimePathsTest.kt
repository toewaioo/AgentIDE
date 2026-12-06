package com.agentide.runtime.manager

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimePathsTest {

    @Test
    fun `marker is valid only for the current rootfs version`() {
        assertTrue(RuntimePaths.isExtractMarkerValid(RuntimeConstants.ROOTFS_VERSION))
        assertTrue(RuntimePaths.isExtractMarkerValid(RuntimeConstants.ROOTFS_VERSION + "\n"))
        assertFalse(RuntimePaths.isExtractMarkerValid("24.04.1"))
        assertFalse(RuntimePaths.isExtractMarkerValid(""))
        assertFalse(RuntimePaths.isExtractMarkerValid(null))
    }

    @Test
    fun `marker is per distro so switching distros re extracts`() {
        // The marker content is the distro's rootfs version, so
        // an Ubuntu marker does not validate an Alpine install
        // (and vice versa) — switching distros re-extracts.
        assertFalse(
            RuntimePaths.isExtractMarkerValid(
                RuntimeConstants.ROOTFS_VERSION,
                LinuxDistro.ALPINE,
            ),
        )
        assertTrue(
            RuntimePaths.isExtractMarkerValid(
                RuntimeConstants.ALPINE_ROOTFS_VERSION,
                LinuxDistro.ALPINE,
            ),
        )
        assertFalse(
            RuntimePaths.isExtractMarkerValid(
                RuntimeConstants.ALPINE_ROOTFS_VERSION,
                LinuxDistro.UBUNTU,
            ),
        )
    }

    @Test
    fun `tarball file name comes from the distro url`() {
        // The two tarballs have different names, so both can be
        // cached in Download/AgentIDE/ side by side.
        val ubuntuName = LinuxDistro.UBUNTU.rootfsUrl.substringAfterLast('/')
        val alpineName = LinuxDistro.ALPINE.rootfsUrl.substringAfterLast('/')
        assertTrue(ubuntuName.endsWith(".tar.gz"))
        assertTrue(alpineName.endsWith(".tar.gz"))
        assertTrue(ubuntuName != alpineName)
    }

    @Test
    fun `link2symlink is a reserved proot key`() {
        // prootEnvironment() needs a Context, so the env var
        // itself is verified by the device test; here we pin
        // that no caller can override it.
        assertTrue(RuntimePaths.RESERVED_ENV_KEYS.contains("PROOT_LINK2SYMLINK"))
    }
}
