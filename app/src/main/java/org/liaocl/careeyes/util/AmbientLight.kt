package org.liaocl.careeyes.util

/**
 * How bright the surroundings are when a break page opens.
 *
 * [UNKNOWN] means the sensor is missing, unreadable, or gave no value; the break page then keeps
 * its normal subtitle and shows no hint.
 */
enum class AmbientLevel { UNKNOWN, DARK, DIM, OK }

/**
 * Buckets a single light sensor reading.
 *
 * Below 20 lux is dark enough to suggest turning on a light, 20..99 lux is dim, 100 lux and above
 * is fine. A null or NaN reading (no sensor, timeout) is [AmbientLevel.UNKNOWN].
 */
fun ambientLevel(lux: Float?): AmbientLevel = when {
    lux == null || lux.isNaN() -> AmbientLevel.UNKNOWN
    lux < 20f -> AmbientLevel.DARK
    lux < 100f -> AmbientLevel.DIM
    else -> AmbientLevel.OK
}
