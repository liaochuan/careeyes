package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Test
import org.liaocl.careeyes.data.ReminderStyle
import org.liaocl.careeyes.engine.BreakUi
import org.liaocl.careeyes.engine.breakUiFor

class ReminderPolicyTest {
    @Test fun `manual rest always opens the full screen`() {
        ReminderStyle.entries.forEach { style ->
            assertEquals(BreakUi.FULL_SCREEN, breakUiFor(style, manual = true, overlayGranted = false))
            assertEquals(BreakUi.FULL_SCREEN, breakUiFor(style, manual = true, overlayGranted = true))
        }
    }

    @Test fun `full screen style keeps the break page`() {
        assertEquals(
            BreakUi.FULL_SCREEN,
            breakUiFor(ReminderStyle.FULL_SCREEN, manual = false, overlayGranted = false),
        )
    }

    @Test fun `light bar falls back to a notification without overlay permission`() {
        assertEquals(
            BreakUi.LIGHT_BAR,
            breakUiFor(ReminderStyle.LIGHT_BAR, manual = false, overlayGranted = true),
        )
        assertEquals(
            BreakUi.NOTIFICATION,
            breakUiFor(ReminderStyle.LIGHT_BAR, manual = false, overlayGranted = false),
        )
    }

    @Test fun `notification style never uses the bar`() {
        assertEquals(
            BreakUi.NOTIFICATION,
            breakUiFor(ReminderStyle.NOTIFICATION_ONLY, manual = false, overlayGranted = true),
        )
    }

    @Test fun `unknown stored style falls back to full screen`() {
        assertEquals(ReminderStyle.FULL_SCREEN, ReminderStyle.fromName("bogus"))
        assertEquals(ReminderStyle.FULL_SCREEN, ReminderStyle.fromName(null))
        assertEquals(ReminderStyle.LIGHT_BAR, ReminderStyle.fromName("LIGHT_BAR"))
    }
}
