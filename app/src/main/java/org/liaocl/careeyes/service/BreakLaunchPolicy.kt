package org.liaocl.careeyes.service

import android.os.Build
import org.liaocl.careeyes.engine.TimerMode

/**
 * Whether the break screen may be started. Android 8.x/9 allow a foreground service to start
 * an activity; Android 10+ needs an overlay or a visible app. Only the e-ink switch opts into
 * the old-Android path, so phones keep the existing overlay check.
 */
internal fun canAttemptBreakLaunch(
    eink: Boolean,
    sdkInt: Int,
    appVisible: Boolean,
    overlayGranted: Boolean,
): Boolean = (eink && sdkInt < Build.VERSION_CODES.Q) || appVisible || overlayGranted

internal const val BREAK_FALLBACK_DELAY_MS = 1_500L
internal const val EINK_BREAK_FALLBACK_DELAY_MS = 4_000L

/**
 * Whether the break screen may be shown now: a break must be running and its pre-break pause
 * must have finished. Every entry point goes through this, so an ACTION_ENSURE from the main
 * activity cannot show the screen before the video stopped.
 */
internal fun canLaunchBreak(mode: TimerMode, pausePending: Boolean): Boolean =
    mode == TimerMode.BREAK && !pausePending

/** A 1GB e-ink device needs longer for the Compose activity to become visible. */
internal fun breakFallbackDelayMs(eink: Boolean): Long =
    if (eink) EINK_BREAK_FALLBACK_DELAY_MS else BREAK_FALLBACK_DELAY_MS
