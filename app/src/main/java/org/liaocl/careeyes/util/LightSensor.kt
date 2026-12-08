package org.liaocl.careeyes.util

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Reads the ambient light sensor exactly once.
 *
 * The listener is registered, the first value (or [timeoutMs], whichever comes first) ends the
 * read, and the listener is unregistered again — never a continuous registration and never a poll
 * loop. Returns null when there is no light sensor, the registration fails, the timeout expires,
 * or the caller is cancelled. Any sensor failure is swallowed; only cancellation propagates.
 */
suspend fun readLuxOnce(context: Context, timeoutMs: Long = 500L): Float? =
    withContext(Dispatchers.Default) {
        runCatching {
            val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
                ?: return@runCatching null
            val sensor = manager.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return@runCatching null
            suspendCancellableCoroutine<Float?> { cont ->
                val reader = OneShotLightReader(manager, sensor, timeoutMs) { lux ->
                    if (cont.isActive) cont.resume(lux)
                }
                // Cancellation (page left, scope gone) must also drop the listener.
                cont.invokeOnCancellation { reader.cancel() }
                reader.start()
            }
        }.getOrElse { error ->
            // Never surface a sensor failure, but keep structured concurrency intact.
            if (error is CancellationException) throw error
            null
        }
    }

/**
 * Registers a light sensor listener that delivers at most one result.
 *
 * [finish] is guarded by an atomic flag so the listener is unregistered exactly once no matter
 * which of value / timeout / cancellation wins the race.
 */
private class OneShotLightReader(
    private val manager: SensorManager,
    private val sensor: Sensor,
    private val timeoutMs: Long,
    private val onResult: (Float?) -> Unit,
) : SensorEventListener {

    private val done = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable { finish(null) }

    fun start() {
        // Cancellation may already have dropped the listener before it was ever registered.
        if (done.get()) return
        val registered = runCatching {
            manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }.getOrDefault(false)
        if (!registered) {
            finish(null)
            return
        }
        // Cancellation may also race the registration: finish() already ran (and its
        // unregister was a no-op, since the listener did not exist yet), so drop the
        // listener here to keep exactly one unregister per register.
        if (done.get()) {
            runCatching { manager.unregisterListener(this) }
            return
        }
        handler.postDelayed(timeoutRunnable, timeoutMs)
    }

    /** Drops the listener without delivering a value; used when the caller is cancelled. */
    fun cancel() = finish(null)

    override fun onSensorChanged(event: SensorEvent) {
        finish(event.values.firstOrNull())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun finish(value: Float?) {
        if (!done.compareAndSet(false, true)) return
        handler.removeCallbacks(timeoutRunnable)
        runCatching { manager.unregisterListener(this) }
        onResult(value)
    }
}
