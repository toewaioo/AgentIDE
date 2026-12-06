package com.agentide.runtime.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeConstantsTest {

    @Test
    fun `groups flatten to the flat package list with no loss or duplication`() {
        val flattened = RuntimeConstants.INITIAL_PACKAGE_GROUPS.flatten()
        assertEquals(RuntimeConstants.INITIAL_PACKAGES, flattened)
        assertEquals(flattened.size, flattened.toSet().size)
    }

    @Test
    fun `every group is non-empty and apt-utils installs first on its own`() {
        assertTrue(RuntimeConstants.INITIAL_PACKAGE_GROUPS.isNotEmpty())
        for (group in RuntimeConstants.INITIAL_PACKAGE_GROUPS) {
            assertTrue(group.isNotEmpty())
        }
        assertEquals(listOf("apt-utils"), RuntimeConstants.INITIAL_PACKAGE_GROUPS.first())
    }
}
