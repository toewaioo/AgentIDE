package com.agentide.runtime.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** ApkProgressTracker (v0.16.0): apk output → install progress. */
class ApkProgressTrackerTest {

    @Test
    fun `update phase tracks fetch and ok`() {
        val t = ApkProgressTracker()
        t.onLine("fetch https://dl-cdn.alpinelinux.org/alpine/v3.24/main/aarch64/APKINDEX.tar.gz")
        var snap = t.snapshot()
        assertEquals(ApkProgressTracker.Phase.FETCHING_INDEX, snap.phase)
        t.onLine("OK: 123 MiB in 45 packages")
        snap = t.snapshot()
        assertEquals("OK: 123 MiB in 45 packages", snap.currentLine)
        assertNull(snap.progress)
    }

    @Test
    fun `installing lines count done as n minus one`() {
        val t = ApkProgressTracker()
        t.onLine("(1/5) Installing bash (5.2.37-r0)")
        var snap = t.snapshot()
        assertEquals(5, snap.totalPackages)
        assertEquals(0, snap.donePackages)
        assertEquals(ApkProgressTracker.Phase.INSTALLING, snap.phase)
        t.onLine("(3/5) Installing git (2.47.1-r0)")
        snap = t.snapshot()
        assertEquals(2, snap.donePackages)
        assertEquals(0.4f, snap.progress!!, 0.001f)
        t.onLine("(5/5) Installing python3 (3.14.10-r0)")
        snap = t.snapshot()
        assertEquals(4, snap.donePackages)
        // The last package is still installing: not yet all done.
        assertEquals(0.8f, snap.progress!!, 0.001f)
    }

    @Test
    fun `markDone completes the install`() {
        val t = ApkProgressTracker()
        t.onLine("(5/5) Installing python3 (3.14.10-r0)")
        t.markDone()
        val snap = t.snapshot()
        assertEquals(5, snap.donePackages)
        assertEquals(1.0f, snap.progress!!, 0.001f)
        assertEquals(ApkProgressTracker.Phase.DONE, snap.phase)
    }

    @Test
    fun `executing lines are activity not counts`() {
        val t = ApkProgressTracker()
        t.onLine("(2/3) Installing git (2.47.1-r0)")
        t.onLine("Executing busybox-1.36.1-r29.trigger")
        val snap = t.snapshot()
        assertEquals(1, snap.donePackages)
        assertEquals("Executing busybox-1.36.1-r29.trigger", snap.currentLine)
    }

    @Test
    fun `log keeps the last forty lines`() {
        val t = ApkProgressTracker()
        repeat(50) { i -> t.onLine("line $i") }
        assertEquals(40, t.snapshot().logLines.size)
        assertEquals("line 49", t.snapshot().logLines.last())
    }
}
