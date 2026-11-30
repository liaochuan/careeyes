package org.liaocl.careeyes.ui

import org.liaocl.careeyes.engine.TimerMode
import kotlin.math.ceil

/**
 * How long the e-ink UI may wait between redraws. Zero means the current state does not
 * change on its own, so the screen must only be drawn once.
 */
internal fun einkRefreshIntervalMs(mode: TimerMode, remainingMs: Long): Long = when (mode) {
    TimerMode.FOCUS -> if (remainingMs > 60_000L) 60_000L else 10_000L
    TimerMode.BREAK -> if (remainingMs > 60_000L) 15_000L else 5_000L
    TimerMode.PAUSED, TimerMode.IDLE -> 0L
}

/** Whole minutes shown on the e-ink home screen; 19:01 still reads as "20 minutes left". */
internal fun einkRemainingMinutes(remainingMs: Long): Int =
    ceil(remainingMs / 60_000.0).toInt().coerceAtLeast(1)
