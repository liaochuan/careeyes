package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Test
import org.liaocl.careeyes.engine.breakGuidePhase

class BreakGuideTest {
    @Test fun `phases advance every five seconds`() {
        assertEquals(0, breakGuidePhase(0L))
        assertEquals(0, breakGuidePhase(4_999L))
        assertEquals(1, breakGuidePhase(5_000L))
        assertEquals(2, breakGuidePhase(10_000L))
        assertEquals(3, breakGuidePhase(15_000L))
    }

    @Test fun `phases cycle after twenty seconds`() {
        assertEquals(0, breakGuidePhase(20_000L))
        assertEquals(1, breakGuidePhase(25_000L))
    }

    @Test fun `negative elapsed stays on the first phase`() {
        assertEquals(0, breakGuidePhase(-1_000L))
    }
}
