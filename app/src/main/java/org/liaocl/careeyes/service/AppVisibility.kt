package org.liaocl.careeyes.service

import android.os.SystemClock

/** Tracks whether any CareEyes screen is currently visible. */
object AppVisibility {
    @Volatile
    var isVisible: Boolean = false
        private set

    /** True only while the break screen itself is on screen. */
    @Volatile
    var isBreakVisible: Boolean = false
        private set

    private var visibleCount: Int = 0
    private var breakVisibleCount: Int = 0

    /** Break screen time already banked, plus the start of the stretch still in progress (0 = none). */
    private var breakVisibleMsAccum: Long = 0L
    private var breakVisibleSince: Long = 0L

    @Synchronized
    fun onScreenStarted() {
        visibleCount += 1
        isVisible = visibleCount > 0
    }

    @Synchronized
    fun onScreenStopped() {
        visibleCount = (visibleCount - 1).coerceAtLeast(0)
        isVisible = visibleCount > 0
    }

    @Synchronized
    fun onBreakStarted() {
        breakVisibleCount += 1
        isBreakVisible = breakVisibleCount > 0
        if (breakVisibleCount == 1) breakVisibleSince = SystemClock.elapsedRealtime()
    }

    @Synchronized
    fun onBreakStopped() {
        breakVisibleCount = (breakVisibleCount - 1).coerceAtLeast(0)
        isBreakVisible = breakVisibleCount > 0
        if (breakVisibleCount == 0 && breakVisibleSince != 0L) {
            breakVisibleMsAccum += (SystemClock.elapsedRealtime() - breakVisibleSince).coerceAtLeast(0L)
            breakVisibleSince = 0L
        }
    }

    /** Time the break screen has been on screen since the last [resetBreakVisibleMs]. */
    @Synchronized
    fun breakVisibleMs(): Long {
        val current = if (breakVisibleSince != 0L) {
            (SystemClock.elapsedRealtime() - breakVisibleSince).coerceAtLeast(0L)
        } else {
            0L
        }
        return breakVisibleMsAccum + current
    }

    /**
     * Starts a fresh measurement. A break screen that is on screen right now keeps counting from
     * this moment, so an in-flight stretch is never silently credited to the previous break.
     */
    @Synchronized
    fun resetBreakVisibleMs() {
        breakVisibleMsAccum = 0L
        breakVisibleSince = if (breakVisibleCount > 0) SystemClock.elapsedRealtime() else 0L
    }
}
