package com.agentide.feature.editor

import org.junit.Test

class StartupWarmUpTest {

    @Test
    fun `warm up completes and can run twice`() {
        StartupWarmUp.warmUp()
        StartupWarmUp.warmUp()
    }
}
