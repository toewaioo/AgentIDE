package com.agentide.runtime.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for [AptProgressTracker] (v0.5.4 live install progress). */
class AptProgressTrackerTest {

    private fun installSample(): AptProgressTracker {
        val tracker = AptProgressTracker()
        listOf(
            "Reading package lists... Done",
            "0 upgraded, 3 newly installed, 0 to remove and 0 not upgraded.",
            "Need to get 1,234 kB of archives.",
            "Get:1 http://archive.ubuntu.com/ubuntu noble/main amd64 git 1:2.43.0-1ubuntu7 [1,234 kB]",
            "Fetched 1,234 kB in 1s (1,234 kB/s)",
            "Selecting previously unselected package git.",
            "Unpacking git (1:2.43.0-1ubuntu7) ...",
            "Setting up git (1:2.43.0-1ubuntu7) ...",
            "Setting up git (1:2.43.0-1ubuntu7) ...", // duplicate: counted once
            "Unpacking python3 (3.12.3-0ubuntu2) ...",
            "Setting up python3 (3.12.3-0ubuntu2) ...",
            "Processing triggers for man-db (2.12.0-4build2) ...",
        ).forEach { tracker.onLine(it) }
        return tracker
    }

    @Test
    fun `parses total from newly installed line`() {
        val snap = installSample().snapshot()
        assertEquals(3, snap.totalPackages)
    }

    @Test
    fun `counts Setting up lines once per package`() {
        val snap = installSample().snapshot()
        assertEquals(2, snap.donePackages)
    }

    @Test
    fun `progress is done over total`() {
        val snap = installSample().snapshot()
        assertEquals(2f / 3f, snap.progress!!, 0.001f)
    }

    @Test
    fun `phase follows the latest activity`() {
        val snap = installSample().snapshot()
        assertEquals(AptProgressTracker.Phase.SETTING_UP, snap.phase)
    }

    @Test
    fun `fetched line is captured`() {
        val snap = installSample().snapshot()
        assertTrue(snap.downloadedText!!.startsWith("Fetched 1,234 kB"))
    }

    @Test
    fun `progress is null until the total is known`() {
        val tracker = AptProgressTracker()
        tracker.onLine("Reading package lists... Done")
        tracker.onLine("Get:1 http://archive.ubuntu.com/ubuntu noble/main amd64 git 1:2.43.0 [1,234 kB]")
        val snap = tracker.snapshot()
        assertEquals(0, snap.totalPackages)
        assertNull(snap.progress)
        assertEquals(AptProgressTracker.Phase.DOWNLOADING, snap.phase)
    }

    @Test
    fun `carriage-return redraws keep only the last segment`() {
        val tracker = AptProgressTracker()
        tracker.onLine("Get:1 http://x [100 kB]\rGet:1 http://x [200 kB]\rFetched 200 kB in 1s")
        val snap = tracker.snapshot()
        assertTrue(snap.downloadedText!!.startsWith("Fetched 200 kB"))
        assertEquals(1, snap.logLines.size)
    }

    @Test
    fun `log tail is capped at 40 lines`() {
        val tracker = AptProgressTracker()
        repeat(50) { tracker.onLine("Unpacking pkg$it (1.0) ...") }
        assertEquals(40, tracker.snapshot().logLines.size)
        assertTrue(tracker.snapshot().logLines.last().contains("pkg49"))
    }

    @Test
    fun `markDone completes the progress`() {
        val tracker = installSample()
        tracker.markDone()
        val snap = tracker.snapshot()
        assertEquals(3, snap.donePackages)
        assertEquals(1f, snap.progress!!, 0.001f)
        assertEquals(AptProgressTracker.Phase.DONE, snap.phase)
    }
}
