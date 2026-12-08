package org.liaocl.careeyes.engine

/**
 * Next moment a light reminder may fire while the timer is paused.
 *
 * Reminders keep the cadence of the current focus cycle: the first one lands one full cycle after
 * the pause started, and the following ones stay on the same grid. The result is always strictly
 * later than [nowMs], so a caller can `delay()` on it without spinning. A non-positive [cycleMs]
 * disables the feature and is reported as [Long.MAX_VALUE].
 */
fun nextPauseReminderAt(pausedAtMs: Long, cycleMs: Long, nowMs: Long): Long {
    if (cycleMs <= 0L) return Long.MAX_VALUE
    val elapsed = (nowMs - pausedAtMs).coerceAtLeast(0L)
    val nextCycle = elapsed / cycleMs + 1L
    return pausedAtMs + nextCycle * cycleMs
}

/**
 * A pause reminder must never wake the user: it is only delivered while the display is on and the
 * keyguard is unlocked. Anything else stays silent until the next cycle.
 */
fun shouldDeliverPauseReminder(interactive: Boolean, locked: Boolean): Boolean =
    interactive && !locked
