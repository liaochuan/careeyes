package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.liaocl.careeyes.engine.isBreakValid
import org.liaocl.careeyes.engine.validBreakRate

class BreakQualityTest {
    @Test fun `eighty percent of visible rest is valid`() {
        assertTrue(isBreakValid(visibleMs = 16_000L, screenOffMs = 0L, breakDurationMs = 20_000L))
        assertTrue(isBreakValid(visibleMs = 8_000L, screenOffMs = 8_000L, breakDurationMs = 20_000L))
    }

    @Test fun `less than eighty percent is interrupted`() {
        assertFalse(isBreakValid(visibleMs = 15_900L, screenOffMs = 0L, breakDurationMs = 20_000L))
    }

    @Test fun `zero length break is never valid`() {
        assertFalse(isBreakValid(visibleMs = 0L, screenOffMs = 0L, breakDurationMs = 0L))
    }

    @Test fun `rate ignores interrupted from the completed base`() {
        assertEquals(0.7f, validBreakRate(completed = 10, interrupted = 3)!!, 0.0001f)
        assertNull(validBreakRate(completed = 0, interrupted = 0))
    }
}
