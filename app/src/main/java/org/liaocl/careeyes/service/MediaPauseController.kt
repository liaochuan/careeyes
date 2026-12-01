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

/** Sessions the pre-break pass touched, split by whether they can be resumed afterwards. */
internal data class PauseOutcome(
    val pausedPackages: Set<String> = emptySet(),
    val resumablePackages: Set<String> = emptySet(),
)

object MediaPauseController {
    private const val TAG = "CareEyes"

    /** One extra session lookup for apps whose session shows up a moment after the break starts. */
    private const val SESSION_RETRY_DELAY_MS = 250L

    /** One extra lookup at break end for sessions that were re-created while paused. */
    private const val RESUME_RETRY_DELAY_MS = 500L

    /** Wait for the break screen to take the foreground before re-asserting the pause. */
    private val PAUSE_SETTLE_DELAYS_MS = longArrayOf(1200L, 3500L)

    /**
     * The whole pre-break wait is capped so a session that never stops cannot delay the break
     * screen; the settle pass below covers apps that restart playback once it is visible.
     */
    private const val PRE_BREAK_PAUSE_BUDGET_MS = 1_500L
    private const val PRE_BREAK_POLL_INTERVAL_MS = 250L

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

    private fun sessionState(controller: MediaController): Int? =
        runCatching { controller.playbackState?.state }.getOrNull()

    private fun logger(context: Context, debugLog: Boolean, prefix: String): (String) -> Unit =
        { message ->
            if (debugLog) {
                Log.i(TAG, "$prefix: $message")
                MediaPauseJournal.append(context, "$prefix: $message")
            }
        }

    /**
     * Pauses the media session of the app that was on screen when the break started, but only
     * for the packages the user allowed on the "apps to pause" page.
     *
     * [foregroundPackage] is the caller's snapshot taken before the break screen can take the
     * foreground; querying it here would see CareEyes itself and never touch the video app.
     * [isBreakActive] lets the wait stop as soon as the break is skipped.
     *
     * A pause request returning normally only means the command was delivered, so the wait
     * below keeps asking while a session still reports playback, up to
     * [PRE_BREAK_PAUSE_BUDGET_MS]. The break screen is only shown after this returns. Returns
     * the packages whose sessions accepted pause while actually playing, so they can be resumed
     * when the break ends, plus every package that accepted a pause for the settle pass.
     *
     * Requires notification access to list sessions; without it nothing is paused. [debugLog]
     * turns on diagnostics; when it is off this method writes no log output.
     */
    internal fun pauseBeforeBreak(
        context: Context,
        pausePackages: Set<String>,
        foregroundPackage: String?,
        debugLog: Boolean,
        isBreakActive: () -> Boolean = { true },
    ): PauseOutcome {
        val log = logger(context, debugLog, "mediaPause")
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
            return PauseOutcome()
        }
        if (!listenerEnabled) {
            log("notification access missing")
            return PauseOutcome()
        }
        if (foregroundPackage == null) {
            log("foreground unknown")
            return PauseOutcome()
        }
        val manager = context.getSystemService(MediaSessionManager::class.java)
        if (manager == null) {
            log("no session manager")
            return PauseOutcome()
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

        var sessions = activeSessions() ?: return PauseOutcome()
        if (debugLog) log("sessions=${sessions.size} lookupMs=$lookupMs ${describeSessions(sessions)}")
        var targets = sessions.filter {
            shouldPauseSession(it.packageName, foregroundPackage, pausePackages)
        }
        if (targets.isEmpty()) {
            log("no session for $foregroundPackage, sessions=${describeSessions(sessions)}")
            SystemClock.sleep(SESSION_RETRY_DELAY_MS)
            sessions = activeSessions() ?: return PauseOutcome()
            if (debugLog) log("retry sessions=${sessions.size} lookupMs=$lookupMs ${describeSessions(sessions)}")
            targets = sessions.filter {
                shouldPauseSession(it.packageName, foregroundPackage, pausePackages)
            }
            if (targets.isNotEmpty()) log("session appeared for $foregroundPackage")
        }

        val paused = mutableSetOf<String>()
        val resumable = mutableSetOf<String>()
        val candidates = targets.filter { shouldPauseState(sessionState(it)) }
        if (candidates.isEmpty()) {
            log("nothing to pause for $foregroundPackage")
            return PauseOutcome()
        }
        candidates.forEach { controller: MediaController ->
            val initial = sessionState(controller)
            val accepted = runCatching { controller.transportControls.pause() }.isSuccess
            log(
                "pause ${controller.packageName} attempt=1 state=${stateName(initial)}($initial) " +
                    "ok=$accepted",
            )
            if (accepted) {
                paused += controller.packageName
                if (shouldRecordPausedState(initial)) resumable += controller.packageName
            }
        }

        // Give the command a moment to land, then keep asking while a session still reports
        // playback. The budget bounds how long the break screen is held back.
        val deadline = SystemClock.elapsedRealtime() + PRE_BREAK_PAUSE_BUDGET_MS
        SystemClock.sleep(PRE_BREAK_POLL_INTERVAL_MS)
        var round = 1
        while (true) {
            if (!isBreakActive()) {
                log("preBreak wait aborted: break ended")
                break
            }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) {
                log("preBreak wait timed out")
                break
            }
            val states = candidates.map { sessionState(it) }
            if (!shouldWaitForPause(states)) break
            SystemClock.sleep(pausePollSleepMs(remaining, PRE_BREAK_POLL_INTERVAL_MS))
            round += 1
            candidates.forEach { controller: MediaController ->
                val state = sessionState(controller)
                if (shouldRetryPause(state)) {
                    val accepted = runCatching { controller.transportControls.pause() }.isSuccess
                    log(
                        "pause ${controller.packageName} attempt=$round " +
                            "state=${stateName(state)}($state) ok=$accepted",
                    )
                    if (accepted) {
                        paused += controller.packageName
                        if (shouldRecordPausedState(state)) resumable += controller.packageName
                    }
                }
            }
        }
        log(
            "preBreak foreground=$foregroundPackage sessions=${sessions.size} " +
                "paused=${paused.joinToString(",")} resumable=${resumable.joinToString(",")}",
        )
        return PauseOutcome(paused, resumable)
    }

    /**
     * Re-asserts the pause for [packages] once the break screen is visible. Video apps such as
     * Douyin (and sometimes Bilibili) start playing again in a floating window as soon as that
     * screen takes the foreground, so the command is repeated while the break is still running.
     */
    internal fun reassertPaused(
        context: Context,
        packages: Set<String>,
        debugLog: Boolean,
        isBreakActive: () -> Boolean,
    ) {
        if (packages.isEmpty()) return
        val log = logger(context, debugLog, "mediaPause")
        val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        if (!listenerEnabled) {
            log("settle skipped: notification access missing")
            return
        }
        val manager = context.getSystemService(MediaSessionManager::class.java)
        if (manager == null) {
            log("settle skipped: no session manager")
            return
        }
        val listener = ComponentName(context, MediaPauseService::class.java)
        fun activeSessions(): List<MediaController>? = try {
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
                if (controller.packageName !in packages) return@forEach
                touched = true
                val before = sessionState(controller)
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
                MediaPauseJournal.append(context, "mediaResume: $message")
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
                val state = sessionState(controller)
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
