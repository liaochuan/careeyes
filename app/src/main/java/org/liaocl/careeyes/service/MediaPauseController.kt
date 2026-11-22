package org.liaocl.careeyes.service

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import org.liaocl.careeyes.BuildConfig
import org.liaocl.careeyes.util.MediaPauseJournal
import org.liaocl.careeyes.util.PermissionUtils

object MediaPauseController {
    private const val TAG = "CareEyes"

    /** Extra pause requests after the first one, while the session still reports playback. */
    private const val PAUSE_ATTEMPTS = 3
    private const val PAUSE_RETRY_DELAY_MS = 400L

    /** One extra session lookup for apps whose session shows up a moment after the break starts. */
    private const val SESSION_RETRY_DELAY_MS = 250L

    /** One extra lookup at break end for sessions that were re-created while paused. */
    private const val RESUME_RETRY_DELAY_MS = 500L

    /** Wait for the break screen to take the foreground before re-asserting the pause. */
    private val PAUSE_SETTLE_DELAYS_MS = longArrayOf(1200L, 3500L)

    private const val TITLE_LIMIT = 40

    private fun stateName(state: Int?): String = when (state) {
        PlaybackState.STATE_NONE -> "NONE"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_FAST_FORWARDING -> "FAST_FORWARDING"
        PlaybackState.STATE_REWINDING -> "REWINDING"
        PlaybackState.STATE_BUFFERING -> "BUFFERING"
        PlaybackState.STATE_ERROR -> "ERROR"
        PlaybackState.STATE_CONNECTING -> "CONNECTING"
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> "SKIPPING_TO_PREVIOUS"
        PlaybackState.STATE_SKIPPING_TO_NEXT -> "SKIPPING_TO_NEXT"
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> "SKIPPING_TO_QUEUE_ITEM"
        else -> "UNKNOWN"
    }

    /** `pkg state=PLAYING(3) actions=0x… title=…`, computed lazily by the callers. */
    private fun describe(controller: MediaController): String {
        val playbackState = runCatching { controller.playbackState }.getOrNull()
        val state = playbackState?.state
        val title = runCatching { controller.metadata?.description?.title?.toString() }
            .getOrNull()
            ?.take(TITLE_LIMIT)
            ?.replace('\n', ' ')
        return buildString {
            append(controller.packageName)
            append(" state=").append(stateName(state))
            if (state != null) append('(').append(state).append(')')
            if (playbackState != null) append(" actions=0x").append(playbackState.actions.toString(16))
            if (!title.isNullOrBlank()) append(" title=").append(title)
        }
    }

    private fun describeSessions(sessions: List<MediaController>): String =
        sessions.joinToString(prefix = "[", postfix = "]") { describe(it) }

    private fun musicActive(context: Context): Boolean =
        runCatching { context.getSystemService(AudioManager::class.java)?.isMusicActive == true }
            .getOrDefault(false)

    /**
     * Pauses the media session of the app currently on screen, but only for the packages the
     * user allowed on the "apps to pause" page.
     *
     * Only the foreground app is touched so background music is not interrupted. Requires
     * notification access to list sessions and usage access to know the foreground app;
     * without either, nothing is paused. [debugLog] turns on diagnostics for the pause
     * decisions; when it is off this method writes no log output.
     *
     * A pause request returning normally only means the command was delivered, so sessions that
     * still report playback are asked again a moment later; some apps restart playback once the
     * break screen takes the foreground. Returns the packages whose sessions accepted pause
     * while actually playing, so they can be resumed when the break ends.
     */
    fun pausePlaying(
        context: Context,
        pausePackages: Set<String>,
        debugLog: Boolean,
        isBreakActive: () -> Boolean = { true },
    ): Set<String> {
        val log: (String) -> Unit = { message ->
            if (debugLog) {
                Log.i(TAG, "mediaPause: $message")
                MediaPauseJournal.append(context, message)
            }
        }
        val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        if (debugLog) {
            log(
                "env app=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) " +
                    "sdk=${Build.VERSION.SDK_INT} device=${Build.MANUFACTURER}/${Build.MODEL} " +
                    "listener=$listenerEnabled usageAccess=${PermissionUtils.hasUsageAccess(context)} " +
                    "musicActive=${musicActive(context)} " +
                    "appVisible=${AppVisibility.isVisible} breakVisible=${AppVisibility.isBreakVisible} " +
                    "whitelist=${pausePackages.joinToString(",")}",
            )
        }
        if (pausePackages.isEmpty()) {
            log("no apps enabled")
            return emptySet()
        }
        if (!listenerEnabled) {
            log("notification access missing")
            return emptySet()
        }
        val foreground = ForegroundApp.info(context)
        log(
            "foreground=${foreground.packageName} ageMs=${foreground.lastResumedAgeMs} " +
                "resumedEvents=${foreground.resumedEventCount} recent=${foreground.recentPackages} " +
                "queryOk=${foreground.queryOk}",
        )
        val foregroundPackage = foreground.packageName
        if (foregroundPackage == null) {
            log("foreground unknown")
            return emptySet()
        }
        val manager = context.getSystemService(MediaSessionManager::class.java)
        if (manager == null) {
            log("no session manager")
            return emptySet()
        }
        val listener = ComponentName(context, MediaPauseService::class.java)
        var lookupMs = 0L
        fun activeSessions(): List<MediaController>? {
            val startedAt = SystemClock.elapsedRealtime()
            val result = try {
                manager.getActiveSessions(listener)
            } catch (error: Exception) {
                if (debugLog) {
                    Log.w(TAG, "mediaPause: unable to list media sessions", error)
                    MediaPauseJournal.append(
                        context,
                        "unable to list media sessions: ${error.javaClass.simpleName}: ${error.message}",
                    )
                }
                null
            }
            lookupMs = SystemClock.elapsedRealtime() - startedAt
            return result
        }

        var sessions = activeSessions() ?: return emptySet()
        if (debugLog) log("sessions=${sessions.size} lookupMs=$lookupMs ${describeSessions(sessions)}")
        var targets = sessions.filter {
            shouldPauseSession(it.packageName, foregroundPackage, pausePackages)
        }
        if (targets.isEmpty()) {
            log("no session for $foregroundPackage, sessions=${describeSessions(sessions)}")
            SystemClock.sleep(SESSION_RETRY_DELAY_MS)
            sessions = activeSessions() ?: return emptySet()
            if (debugLog) log("retry sessions=${sessions.size} lookupMs=$lookupMs ${describeSessions(sessions)}")
            targets = sessions.filter {
                shouldPauseSession(it.packageName, foregroundPackage, pausePackages)
            }
            if (targets.isNotEmpty()) log("session appeared for $foregroundPackage")
        }

        val resumable = mutableSetOf<String>()
        val pausedPackages = mutableSetOf<String>()
        var pausedCount = 0
        targets.forEach { controller: MediaController ->
            val initial = runCatching { controller.playbackState?.state }.getOrNull()
            if (!shouldPauseState(initial)) {
                log("skip ${describe(controller)}")
                return@forEach
            }
            var state = initial
            var accepted = false
            val startedAt = SystemClock.elapsedRealtime()
            for (attempt in 1..PAUSE_ATTEMPTS) {
                accepted = runCatching { controller.transportControls.pause() }.isSuccess || accepted
                log(
                    "pause ${controller.packageName} attempt=$attempt state=${stateName(state)}($state) " +
                        "ok=$accepted elapsedMs=${SystemClock.elapsedRealtime() - startedAt}",
                )
                if (!shouldRetryPause(state) || attempt == PAUSE_ATTEMPTS) break
                SystemClock.sleep(PAUSE_RETRY_DELAY_MS)
                state = runCatching { controller.playbackState?.state }.getOrNull()
            }
            if (shouldRetryPause(state)) {
                log("pause ${controller.packageName} still playing: state=${stateName(state)}($state)")
            }
            if (debugLog) {
                log(
                    "verify ${controller.packageName} state=${stateName(state)}($state) " +
                        "musicActive=${musicActive(context)}",
                )
            }
            if (accepted) {
                pausedCount += 1
                pausedPackages += controller.packageName
                if (shouldRecordPausedState(initial)) resumable += controller.packageName
            }
        }
        log(
            "foreground=$foregroundPackage sessions=${sessions.size} " +
                "paused=$pausedCount resumable=${resumable.joinToString(",")}",
        )
        if (debugLog) log("result sessions=${describeSessions(sessions)}")

        // Video apps such as Douyin (and sometimes Bilibili) start playing again as soon as the
        // break screen takes the foreground, so pause again when that screen is already up.
        if (pausedPackages.isNotEmpty()) {
            var sleptMs = 0L
            for (targetMs in PAUSE_SETTLE_DELAYS_MS) {
                SystemClock.sleep(targetMs - sleptMs)
                sleptMs = targetMs
                if (!isBreakActive()) {
                    log("settle(${targetMs}ms) aborted: break ended")
                    break
                }
                val settled = activeSessions()
                if (settled == null) {
                    log("settle(${targetMs}ms) aborted: session lookup failed")
                    break
                }
                if (debugLog) log("settle(${targetMs}ms) sessions=${settled.size} ${describeSessions(settled)}")
                var touched = false
                settled.forEach { controller: MediaController ->
                    if (controller.packageName !in pausedPackages) return@forEach
                    touched = true
                    val before = runCatching { controller.playbackState?.state }.getOrNull()
                    val accepted = runCatching { controller.transportControls.pause() }.isSuccess
                    log(
                        "settle(${targetMs}ms) ${controller.packageName} " +
                            "before=${stateName(before)}($before) ok=$accepted",
                    )
                }
                if (debugLog) log("settle(${targetMs}ms) musicActive=${musicActive(context)}")
                if (!touched) break
            }
        }
        return resumable
    }

    /**
     * Plays the sessions of [packages] that CareEyes paused when the break started. Sessions that
     * already play again are skipped, so apps that resume on their own are not disturbed.
     *
     * Returns the packages whose sessions accepted the play request.
     */
    fun resumePlaying(context: Context, packages: Set<String>, debugLog: Boolean): Set<String> {
        val log: (String) -> Unit = { message ->
            if (debugLog) {
                Log.i(TAG, "mediaResume: $message")
                MediaPauseJournal.append(context, message)
            }
        }
        if (packages.isEmpty()) return emptySet()
        val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        if (debugLog) {
            log(
                "env listener=$listenerEnabled packages=${packages.joinToString(",")} " +
                    "musicActive=${musicActive(context)}",
            )
        }
        if (!listenerEnabled) {
            log("notification access missing")
            return emptySet()
        }
        val manager = context.getSystemService(MediaSessionManager::class.java)
        if (manager == null) {
            log("no session manager")
            return emptySet()
        }
        val listener = ComponentName(context, MediaPauseService::class.java)
        var lookupMs = 0L
        fun activeSessions(): List<MediaController>? {
            val startedAt = SystemClock.elapsedRealtime()
            val result = try {
                manager.getActiveSessions(listener)
            } catch (error: Exception) {
                if (debugLog) {
                    Log.w(TAG, "mediaResume: unable to list media sessions", error)
                    MediaPauseJournal.append(
                        context,
                        "unable to list media sessions: ${error.javaClass.simpleName}: ${error.message}",
                    )
                }
                null
            }
            lookupMs = SystemClock.elapsedRealtime() - startedAt
            return result
        }

        var sessions = activeSessions() ?: return emptySet()
        if (debugLog) log("sessions=${sessions.size} lookupMs=$lookupMs ${describeSessions(sessions)}")
        val resumed = mutableSetOf<String>()
        fun resumeAttempt(candidates: List<MediaController>, pending: Set<String>, retry: Boolean) {
            candidates.forEach { controller: MediaController ->
                if (controller.packageName !in pending) return@forEach
                val state = runCatching { controller.playbackState?.state }.getOrNull()
                val suffix = if (retry) " (retry)" else ""
                if (!shouldResumeState(state)) {
                    log("keep ${describe(controller)}$suffix")
                    return@forEach
                }
                val accepted = runCatching { controller.transportControls.play() }.isSuccess
                log(
                    "resume ${controller.packageName} state=${stateName(state)}($state) " +
                        "ok=$accepted$suffix",
                )
                if (accepted) resumed += controller.packageName
            }
        }
        resumeAttempt(sessions, packages, retry = false)

        // Apps such as Bilibili drop their session state while paused; look again before giving up.
        val pending = packages - resumed
        if (pending.isNotEmpty()) {
            log("retry resume for ${pending.joinToString(",")}: ${describeSessions(sessions)}")
            SystemClock.sleep(RESUME_RETRY_DELAY_MS)
            sessions = activeSessions() ?: return resumed
            if (debugLog) log("retry sessions=${sessions.size} lookupMs=$lookupMs ${describeSessions(sessions)}")
            resumeAttempt(sessions, pending, retry = true)
        }
        log(
            "packages=${packages.joinToString(",")} sessions=${sessions.size} " +
                "resumed=${resumed.joinToString(",")}",
        )
        if (debugLog) log("result sessions=${describeSessions(sessions)}")
        return resumed
    }
}
