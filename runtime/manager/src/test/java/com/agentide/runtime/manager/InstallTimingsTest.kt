package com.agentide.runtime.manager

import org.junit.Assert.assertEquals
import org.junit.Test

/** formatStageDuration (v0.17.0): install stage timings. */
class InstallTimingsTest {

    @Test
    fun `seconds under a minute`() {
        assertEquals("0s", formatStageDuration(0))
        assertEquals("1s", formatStageDuration(1_500))
        assertEquals("48s", formatStageDuration(48_000))
        assertEquals("59s", formatStageDuration(59_999))
    }

    @Test
    fun `minutes pad the seconds`() {
        assertEquals("1m 00s", formatStageDuration(60_000))
        assertEquals("12m 03s", formatStageDuration(723_000))
        assertEquals("59m 59s", formatStageDuration(3_599_000))
    }

    @Test
    fun `hours pad minutes and seconds`() {
        assertEquals("1h 00m 00s", formatStageDuration(3_600_000))
        assertEquals("1h 02m 10s", formatStageDuration(3_730_000))
        assertEquals("2h 05m 07s", formatStageDuration(7_507_000))
    }

    @Test
    fun `negative clamps to zero`() {
        assertEquals("0s", formatStageDuration(-5_000))
    }
}
