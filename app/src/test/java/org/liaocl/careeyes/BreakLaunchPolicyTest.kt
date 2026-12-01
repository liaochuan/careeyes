package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.liaocl.careeyes.engine.TimerMode
import org.liaocl.careeyes.service.breakFallbackDelayMs
import org.liaocl.careeyes.service.canAttemptBreakLaunch
import org.liaocl.careeyes.service.canLaunchBreak

class BreakLaunchPolicyTest {
    @Test
    fun einkOnOldAndroidTriesWithoutOverlay() {
        assertTrue(
            canAttemptBreakLaunch(
                eink = true,
                sdkInt = 27,
                appVisible = false,
                overlayGranted = false,
            ),
        )
    }

    @Test
    fun einkOffKeepsOverlayRequirement() {
        assertFalse(
            canAttemptBreakLaunch(
                eink = false,
                sdkInt = 27,
                appVisible = false,
                overlayGranted = false,
            ),
        )
    }

    @Test
    fun einkOnModernAndroidStillNeedsOverlayOrVisibility() {
        assertFalse(
            canAttemptBreakLaunch(
                eink = true,
                sdkInt = 29,
                appVisible = false,
                overlayGranted = false,
            ),
        )
    }

    @Test
    fun visibilityOrOverlayAlwaysAllows() {
        assertTrue(
            canAttemptBreakLaunch(
                eink = false,
                sdkInt = 29,
                appVisible = true,
                overlayGranted = false,
            ),
        )
        assertTrue(
            canAttemptBreakLaunch(
                eink = false,
                sdkInt = 29,
                appVisible = false,
                overlayGranted = true,
            ),
        )
    }

    @Test
    fun einkWaitsLongerBeforeFallback() {
        assertEquals(4_000L, breakFallbackDelayMs(true))
        assertEquals(1_500L, breakFallbackDelayMs(false))
    }

    @Test
    fun blocksBreakScreenWhilePrePauseIsStillRunning() {
        assertFalse(canLaunchBreak(TimerMode.BREAK, pausePending = true))
    }

    @Test
    fun allowsBreakScreenOncePrePauseFinished() {
        assertTrue(canLaunchBreak(TimerMode.BREAK, pausePending = false))
    }

    @Test
    fun blocksBreakScreenOutsideABreak() {
        assertFalse(canLaunchBreak(TimerMode.FOCUS, pausePending = false))
        assertFalse(canLaunchBreak(TimerMode.PAUSED, pausePending = false))
        assertFalse(canLaunchBreak(TimerMode.IDLE, pausePending = false))
    }
}
