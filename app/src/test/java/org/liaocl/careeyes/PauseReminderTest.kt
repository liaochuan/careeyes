package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.liaocl.careeyes.engine.nextPauseReminderAt
import org.liaocl.careeyes.engine.shouldDeliverPauseReminder

class PauseReminderTest {
    private val cycle = 20 * 60_000L

    @Test fun `first reminder lands one cycle after pause`() {
        assertEquals(cycle, nextPauseReminderAt(0L, cycle, 0L))
        assertEquals(cycle, nextPauseReminderAt(0L, cycle, 1_000L))
        assertEquals(cycle, nextPauseReminderAt(0L, cycle, cycle - 1L))
    }

    @Test fun `exact boundary moves to the next cycle`() {
        assertEquals(2 * cycle, nextPauseReminderAt(0L, cycle, cycle))
    }

    @Test fun `later reminders stay on the same cadence`() {
        assertEquals(6 * cycle, nextPauseReminderAt(0L, cycle, 5 * cycle + 1L))
    }

    @Test fun `invalid cycle never fires`() {
        assertEquals(Long.MAX_VALUE, nextPauseReminderAt(0L, 0L, 1_000L))
    }

    @Test fun `reminders are suppressed while the screen is off or locked`() {
        assertTrue(shouldDeliverPauseReminder(interactive = true, locked = false))
        assertFalse(shouldDeliverPauseReminder(interactive = false, locked = false))
        assertFalse(shouldDeliverPauseReminder(interactive = true, locked = true))
    }
}
