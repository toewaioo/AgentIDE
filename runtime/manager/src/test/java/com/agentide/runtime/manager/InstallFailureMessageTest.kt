package com.agentide.runtime.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallFailureMessageTest {

    @Test
    fun `message names the command, exit code and group`() {
        val message = installFailureMessage(
            commandLabel = "`apt-get install`",
            exitCode = 100,
            groupLabel = "group 3/5: nodejs npm",
            logTail = listOf("Setting up nodejs (18.19.1) ..."),
            stderr = "",
        )
        assertTrue(message.contains("`apt-get install` failed (exit 100)"))
        assertTrue(message.contains("group 3/5: nodejs npm"))
        assertTrue(message.contains("Setting up nodejs (18.19.1) ..."))
    }

    @Test
    fun `log tail carries the failing package line`() {
        val message = installFailureMessage(
            commandLabel = "`apt-get install`",
            exitCode = 100,
            groupLabel = "group 2/5: git curl",
            logTail = listOf(
                "dpkg: error processing package tzdata (--configure):",
                "Errors were encountered while processing: tzdata",
            ),
            stderr = "E: Sub-process /usr/bin/dpkg returned an error code (2)",
        )
        assertTrue(message.contains("dpkg: error processing package tzdata (--configure):"))
        assertTrue(message.contains("Errors were encountered while processing: tzdata"))
    }

    @Test
    fun `stderr is appended only when it adds something new`() {
        val repeated = installFailureMessage(
            commandLabel = "`apt-get install`",
            exitCode = 100,
            groupLabel = null,
            logTail = listOf("E: Sub-process /usr/bin/dpkg returned an error code (2)"),
            stderr = "E: Sub-process /usr/bin/dpkg returned an error code (2)",
        )
        // The same line must not appear twice.
        assertEquals(
            1,
            "E: Sub-process /usr/bin/dpkg returned an error code \\(2\\)"
                .toRegex().findAll(repeated).count(),
        )
        val distinct = installFailureMessage(
            commandLabel = "`apt-get update`",
            exitCode = 100,
            groupLabel = null,
            logTail = listOf("Reading package lists..."),
            stderr = "E: Failed to fetch http://archive.ubuntu.com/ 404 Not Found",
        )
        assertTrue(distinct.contains("Failed to fetch"))
    }

    @Test
    fun `empty tail still produces a readable message`() {
        val message = installFailureMessage(
            commandLabel = "`apt-get install`",
            exitCode = 100,
            groupLabel = null,
            logTail = emptyList(),
            stderr = "",
        )
        assertEquals("`apt-get install` failed (exit 100):", message)
    }

    @Test
    fun `message is capped in length`() {
        val longTail = List(50) { "x".repeat(200) }
        val message = installFailureMessage(
            commandLabel = "`apt-get install`",
            exitCode = 100,
            groupLabel = null,
            logTail = longTail,
            stderr = "y".repeat(1000),
        )
        assertTrue(message.length <= 2000)
    }
}
