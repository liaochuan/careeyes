package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.liaocl.careeyes.engine.isNightWindow
import org.liaocl.careeyes.engine.nextScheduleBoundaryMinute
import org.liaocl.careeyes.engine.scheduledPresetId

class PresetScheduleTest {
    private val start = 22 * 60
    private val end = 7 * 60

    @Test fun `night window crossing midnight`() {
        assertTrue(isNightWindow(23 * 60, start, end))
        assertTrue(isNightWindow(3 * 60, start, end))
        assertFalse(isNightWindow(7 * 60, start, end))
        assertFalse(isNightWindow(12 * 60, start, end))
    }

    @Test fun `day window when start is before end`() {
        assertTrue(isNightWindow(14 * 60, 13 * 60, 15 * 60))
        assertFalse(isNightWindow(16 * 60, 13 * 60, 15 * 60))
    }

    @Test fun `preset follows the window`() {
        assertEquals("night", scheduledPresetId(23 * 60, start, end, "day", "night"))
        assertEquals("day", scheduledPresetId(10 * 60, start, end, "day", "night"))
    }

    @Test fun `boundary is the next window edge`() {
        assertEquals(start, nextScheduleBoundaryMinute(21 * 60, start, end))
        assertEquals(end, nextScheduleBoundaryMinute(23 * 60, start, end))
        assertEquals(start, nextScheduleBoundaryMinute(8 * 60, start, end))
    }

    @Test fun `blank night id falls back to the day preset`() {
        assertEquals("day", scheduledPresetId(23 * 60, start, end, "day", ""))
    }

    @Test fun `boundary at the window start wraps to the window end`() {
        assertEquals(420, nextScheduleBoundaryMinute(1320, 1320, 420))
    }
}
