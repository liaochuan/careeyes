package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Test
import org.liaocl.careeyes.service.progressUpdateIntervalMs

class ProgressPolicyTest {
    @Test
    fun phonesKeepThirtySeconds() {
        assertEquals(30_000L, progressUpdateIntervalMs(false))
    }

    @Test
    fun einkUsesTwoMinutes() {
        assertEquals(120_000L, progressUpdateIntervalMs(true))
    }
}
