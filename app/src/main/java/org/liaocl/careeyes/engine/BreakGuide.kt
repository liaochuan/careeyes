package org.liaocl.careeyes.engine

/** How long a single break guidance line stays on screen. */
const val BREAK_GUIDE_PHASE_MS = 5_000L

/** How many guidance lines the break page cycles through. */
const val BREAK_GUIDE_PHASE_COUNT = 4

/**
 * Which guidance line the break page should show, given how much of the break has elapsed.
 *
 * Each line lasts [BREAK_GUIDE_PHASE_MS] and the set of lines repeats after
 * `BREAK_GUIDE_PHASE_MS * BREAK_GUIDE_PHASE_COUNT`, so a break longer than that simply loops.
 * A negative [elapsedMs] (the clock has not caught up yet) stays on the first line.
 */
fun breakGuidePhase(elapsedMs: Long): Int =
    ((elapsedMs.coerceAtLeast(0L) / BREAK_GUIDE_PHASE_MS) % BREAK_GUIDE_PHASE_COUNT).toInt()
