package org.liaocl.careeyes.engine

private const val MINUTES_PER_DAY = 1440

private fun wrapMinute(minute: Int): Int = ((minute % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY

/**
 * Whether [minuteOfDay] falls inside the night window. A window whose start is after its end
 * crosses midnight; an empty window (start == end) never matches.
 */
fun isNightWindow(minuteOfDay: Int, nightStartMinute: Int, nightEndMinute: Int): Boolean {
    val m = wrapMinute(minuteOfDay)
    val s = wrapMinute(nightStartMinute)
    val e = wrapMinute(nightEndMinute)
    if (s == e) return false
    return if (s < e) m >= s && m < e else m >= s || m < e
}

/** The preset the schedule asks for at [nowMinute]; a blank night id falls back to the day one. */
fun scheduledPresetId(
    nowMinute: Int,
    nightStartMinute: Int,
    nightEndMinute: Int,
    dayPresetId: String,
    nightPresetId: String,
): String = if (isNightWindow(nowMinute, nightStartMinute, nightEndMinute)) {
    nightPresetId.ifBlank { dayPresetId }
} else {
    dayPresetId
}

/**
 * Minute of day of the next window edge after [nowMinute]. The result may be lower than
 * [nowMinute], because it always points inside a single day; callers that turn it into a delay
 * must treat the wrap as "tomorrow".
 */
fun nextScheduleBoundaryMinute(nowMinute: Int, nightStartMinute: Int, nightEndMinute: Int): Int {
    val m = wrapMinute(nowMinute)
    val edges = listOf(wrapMinute(nightStartMinute), wrapMinute(nightEndMinute)).sorted()
    return edges.firstOrNull { it > m } ?: edges.first()
}
