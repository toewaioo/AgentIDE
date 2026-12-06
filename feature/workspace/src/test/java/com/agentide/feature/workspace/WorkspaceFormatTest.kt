package com.agentide.feature.workspace

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceFormatTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `file sizes format`() {
        assertEquals("0 B", formatFileSize(0))
        assertEquals("512 B", formatFileSize(512))
        assertEquals("1 KB", formatFileSize(1024))
        assertEquals("12.3 KB", formatFileSize(12_600))
        assertEquals("1.2 MB", formatFileSize(1_258_291))
        assertEquals("2 GB", formatFileSize(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun `modified time formats by recency`() {
        val now = at(2026, Calendar.DECEMBER, 1, 14, 30)
        assertEquals("10:00", formatModifiedTime(at(2026, Calendar.DECEMBER, 1, 10, 0), now))
        assertEquals("Nov 20", formatModifiedTime(at(2026, Calendar.NOVEMBER, 20, 9, 0), now))
        assertEquals("Nov 20, 2025", formatModifiedTime(at(2025, Calendar.NOVEMBER, 20, 9, 0), now))
    }
}
