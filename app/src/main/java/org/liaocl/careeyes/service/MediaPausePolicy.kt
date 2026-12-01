package org.liaocl.careeyes.service

import android.media.session.PlaybackState

/**
 * Decides whether a media session may be paused when a break starts.
 *
 * Only the app that is currently on screen is paused, and only when the user allowed that app
 * on the "apps to pause" page, so music playing in the background keeps going.
 */
fun shouldPauseSession(
    sessionPackage: String,
    foregroundPackage: String?,
    pausePackages: Set<String>,
): Boolean = foregroundPackage != null &&
    sessionPackage == foregroundPackage &&
    foregroundPackage in pausePackages

/**
 * Decides whether the reported playback state still allows a pause request.
 *
 * Some video apps keep their session in [PlaybackState.STATE_STOPPED] or
 * [PlaybackState.STATE_NONE] while a video is actually playing, so those states cannot be
 * used to skip the request; only states that prove playback is already stopped are skipped.
 */
fun shouldPauseState(state: Int?): Boolean =
    state != PlaybackState.STATE_PAUSED && state != PlaybackState.STATE_ERROR

/**
 * Decides whether a pause request should be repeated.
 *
 * Only sessions that report active playback can be verified this way: apps that keep their
 * session in STOPPED/NONE while a video plays give no feedback, so one request is all we send.
 */
fun shouldRetryPause(state: Int?): Boolean =
    state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING

/**
 * Decides whether a session that accepted pause is remembered for resume.
 *
 * Only sessions that were actually playing are remembered, so a video that had already ended
 * is not restarted when the break finishes. Apps whose session never reports PLAYING/BUFFERING
 * may be paused but cannot be resumed automatically.
 */
fun shouldRecordPausedState(state: Int?): Boolean =
    state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING

/**
 * Decides whether a remembered session may be resumed when the break ends.
 *
 * A session that still plays (or is broken) is left alone. Any other state is worth a play
 * request: apps such as Bilibili drop their session to UNKNOWN while paused, and skipping the
 * request there left the video paused after the break.
 */
fun shouldResumeState(state: Int?): Boolean = when (state) {
    PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_ERROR -> false
    else -> true
}

/**
 * Whether the pre-break pause pass should keep waiting for the touched sessions to stop.
 *
 * Only sessions that explicitly report playback can prove the pause has not taken effect yet;
 * apps that keep their session in STOPPED/NONE give no feedback, so waiting longer would only
 * delay the break screen.
 */
fun shouldWaitForPause(states: List<Int?>): Boolean = states.any { shouldRetryPause(it) }

/** How long one more pre-break wait step may sleep; 0 means the budget is already used up. */
fun pausePollSleepMs(remainingMs: Long, intervalMs: Long): Long =
    if (intervalMs <= 0L) 0L else remainingMs.coerceIn(0L, intervalMs)
