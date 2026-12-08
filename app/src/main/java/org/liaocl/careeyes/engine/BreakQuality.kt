package org.liaocl.careeyes.engine

/**
 * Share of a break that must be spent actually resting (break page visible or screen off)
 * for the break to count as an effective rest.
 */
const val VALID_BREAK_RATIO = 0.8

/**
 * A break is effective when the time the user really rested covers at least [VALID_BREAK_RATIO]
 * of the break length. Time on the break page and time with the screen off both count as rest;
 * a break of zero length can never be valid.
 */
fun isBreakValid(visibleMs: Long, screenOffMs: Long, breakDurationMs: Long): Boolean {
    if (breakDurationMs <= 0L) return false
    val rested = visibleMs.coerceAtLeast(0L) + screenOffMs.coerceAtLeast(0L)
    return rested.toDouble() / breakDurationMs.toDouble() >= VALID_BREAK_RATIO
}

/**
 * Share of completed breaks that were effective. Interrupted breaks are a subset of the completed
 * ones, so the base is [completed]; null means there is nothing to compute a rate from.
 */
fun validBreakRate(completed: Int, interrupted: Int): Float? {
    if (completed <= 0) return null
    return ((completed - interrupted).toFloat() / completed.toFloat()).coerceIn(0f, 1f)
}
