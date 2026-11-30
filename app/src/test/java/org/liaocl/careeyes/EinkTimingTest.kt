package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Test
import org.liaocl.careeyes.engine.TimerMode
import org.liaocl.careeyes.ui.einkRefreshIntervalMs
import org.liaocl.careeyes.ui.einkRemainingMinutes

class EinkTimingTest {
    @Test
    fun focusAboveOneMinuteRefreshesEveryMinute() {
        assertEquals(60_000L, einkRefreshIntervalMs(TimerMode.FOCUS, 20 * 60_000L))
        assertEquals(60_000L, einkRefreshIntervalMs(TimerMode.FOCUS, 60_001L))
    }

    @Test
    fun focusLastMinuteRefreshesEveryTenSeconds() {
        assertEquals(10_000L, einkRefreshIntervalMs(TimerMode.FOCUS, 60_000L))
        assertEquals(10_000L, einkRefreshIntervalMs(TimerMode.FOCUS, 1L))
    }

    @Test
    fun shortBreakRefreshesEveryFiveSeconds() {
        assertEquals(5_000L, einkRefreshIntervalMs(TimerMode.BREAK, 20_000L))
        assertEquals(5_000L, einkRefreshIntervalMs(TimerMode.BREAK, 60_000L))
    }

    @Test
    fun longBreakRefreshesEveryFifteenSeconds() {
        assertEquals(15_000L, einkRefreshIntervalMs(TimerMode.BREAK, 60_001L))
        assertEquals(15_000L, einkRefreshIntervalMs(TimerMode.BREAK, 300_000L))
    }

    @Test
    fun idleAndPausedDoNotTick() {
        assertEquals(0L, einkRefreshIntervalMs(TimerMode.IDLE, 0L))
        assertEquals(0L, einkRefreshIntervalMs(TimerMode.PAUSED, 120_000L))
    }

    @Test
    fun remainingMinutesRoundUpAndNeverDropBelowOne() {
        assertEquals(20, einkRemainingMinutes(20 * 60_000L))
        assertEquals(20, einkRemainingMinutes(19 * 60_000L + 1L))
        assertEquals(1, einkRemainingMinutes(1L))
        assertEquals(1, einkRemainingMinutes(0L))
    }
}
