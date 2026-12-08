package org.liaocl.careeyes.service

import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.liaocl.careeyes.R
import org.liaocl.careeyes.appContainer
import org.liaocl.careeyes.data.AppSettings
import org.liaocl.careeyes.data.Preset
import org.liaocl.careeyes.data.ReminderStyle
import org.liaocl.careeyes.data.SettingsRepository
import org.liaocl.careeyes.data.StatsRepository
import org.liaocl.careeyes.engine.BreakUi
import org.liaocl.careeyes.engine.EyeCareEngine
import org.liaocl.careeyes.engine.FrozenTimer
import org.liaocl.careeyes.engine.PausedMode
import org.liaocl.careeyes.engine.ScreenReturn
import org.liaocl.careeyes.engine.TimerMode
import org.liaocl.careeyes.engine.breakUiFor
import org.liaocl.careeyes.engine.isBreakValid
import org.liaocl.careeyes.engine.isNightWindow
import org.liaocl.careeyes.engine.nextPauseReminderAt
import org.liaocl.careeyes.engine.nextScheduleBoundaryMinute
import org.liaocl.careeyes.engine.scheduledPresetId
import org.liaocl.careeyes.engine.screenReturn
import org.liaocl.careeyes.engine.shouldDeliverPauseReminder
import org.liaocl.careeyes.engine.timedPauseExpired
import org.liaocl.careeyes.util.BreakVibration
import org.liaocl.careeyes.util.MediaPauseJournal
import org.liaocl.careeyes.util.PermissionUtils
import java.time.LocalTime
import kotlin.math.roundToInt

class EyeCareService : Service() {
    companion object {
        const val ACTION_ENSURE = "org.liaocl.careeyes.action.ENSURE"
        const val ACTION_START = "org.liaocl.careeyes.action.START"
        const val ACTION_PAUSE = "org.liaocl.careeyes.action.PAUSE"
        const val ACTION_RESUME = "org.liaocl.careeyes.action.RESUME"
        const val ACTION_RESET = "org.liaocl.careeyes.action.RESET"
        const val ACTION_START_BREAK = "org.liaocl.careeyes.action.START_BREAK"
        const val ACTION_SKIP_BREAK = "org.liaocl.careeyes.action.SKIP_BREAK"
        const val ACTION_SET_PRESET = "org.liaocl.careeyes.action.SET_PRESET"
        const val ACTION_RELOAD = "org.liaocl.careeyes.action.RELOAD"
        const val EXTRA_PRESET_ID = "org.liaocl.careeyes.extra.PRESET_ID"
        const val EXTRA_PAUSE_MINUTES = "org.liaocl.careeyes.extra.PAUSE_MINUTES"
        const val EXTRA_SKIP_BREAK = "org.liaocl.careeyes.extra.SKIP_BREAK"

        private const val PAUSE_STOP_DELAY_MS = 15 * 60 * 1000L
        private const val MINUTE_MS = 60_000L
        private const val FOCUS_FLUSH_INTERVAL_MS = 5 * 60 * 1000L
        private val MEDIA_RESUME_DELAYS_MS = longArrayOf(0L, 400L, 1_200L, 2_500L)
        private const val TAG = "CareEyes"

        fun start(
            context: Context,
            action: String = ACTION_ENSURE,
            presetId: String? = null,
            pauseMinutes: Int? = null,
            skipBreak: Boolean = false,
        ) {
            val intent = Intent(context, EyeCareService::class.java).setAction(action)
            if (presetId != null) intent.putExtra(EXTRA_PRESET_ID, presetId)
            if (pauseMinutes != null) intent.putExtra(EXTRA_PAUSE_MINUTES, pauseMinutes)
            if (skipBreak) intent.putExtra(EXTRA_SKIP_BREAK, true)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.w("CareEyes", "Unable to start service for $action", it) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val initMutex = Mutex()
    private val actionMutex = Mutex()

    private lateinit var engine: EyeCareEngine
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var statsRepository: StatsRepository

    private var settings = AppSettings()
    private var initialized = false
    private var isForeground = false

    private var deadlineJob: Job? = null
    private var progressJob: Job? = null
    private var pauseStopJob: Job? = null
    private var pauseEndJob: Job? = null
    private var mediaPauseJob: Job? = null
    private var pauseReminderJob: Job? = null
    private var scheduleBoundaryJob: Job? = null
    private var focusFlushJob: Job? = null

    /** When the current pause began; the light reminder cadence is anchored on it. */
    private var pauseStartedAt: Long = 0L

    /**
     * Packages this break paused, kept in memory only. Restoring it from storage allowed a later
     * resume pass to play a video the user had paused themselves, so it never outlives the break
     * (or the process) that created it.
     */
    private var pausedMediaPackages: Set<String> = emptySet()

    /** Bumped for every break so a stale resume pass cannot act on a newer break. */
    private var breakGeneration: Int = 0
    private var breakFallbackJob: Job? = null

    /**
     * Generation whose break screen must wait for the pre-break pause, or -1 when no launch is
     * waiting. The generation keeps an older pause job from clearing a newer break's gate.
     */
    private var breakLaunchPendingGeneration: Int = -1

    private var focusSegmentStart: Long? = null
    private var frozenForScreenOff: FrozenTimer? = null
    private var screenOffAt: Long = 0L
    private var screenOffAccumMs: Long = 0L
    private var pendingBreak = false

    /**
     * Whether the running break was started by the user. Restoring a break after the screen came
     * back must not upgrade a light reminder to the full screen page, so the entry point is
     * remembered for the whole break.
     */
    private var breakWasManual: Boolean = false

    /**
     * Whether the running break actually showed the full screen page. Light reminders never open
     * it (a manual rest always does), and only full screen breaks can be an effective-rest rate.
     */
    private var breakWasFullScreen: Boolean = false

    /**
     * Whether the last focus cycle started inside the night window; null when the schedule is off.
     * A manual preset pick stays until the window changes, not just until the next cycle.
     */
    private var lastScheduleWindow: Boolean? = null

    /**
     * Screen-off time banked during the current break and the start of an off stretch that is
     * still running (0 = none). Only meaningful between startBreak() and recordCompletedBreak().
     */
    private var breakScreenOffMs: Long = 0L
    private var breakScreenOffAt: Long = 0L

    private val keyguardManager by lazy { getSystemService(KeyguardManager::class.java) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }

    /** Created on first use so a full screen user never touches the overlay window at all. */
    private var reminderBar: ReminderBar? = null

    private fun bar(): ReminderBar = reminderBar ?: ReminderBar(this).also { reminderBar = it }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
                Intent.ACTION_SCREEN_ON -> {
                    accumulateScreenOffTime()
                    if (keyguardManager?.isKeyguardLocked == false) restoreAfterScreenOn()
                    resumeExpiredTimedPause()
                }
                Intent.ACTION_USER_PRESENT -> {
                    accumulateScreenOffTime()
                    if (keyguardManager?.isKeyguardLocked == false) restoreAfterScreenOn()
                    resumeExpiredTimedPause()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val container = appContainer
        engine = container.engine
        settingsRepository = container.settingsRepository
        statsRepository = container.statsRepository

        NotificationHelper.ensureChannels(this)
        startForeground(
            NotificationHelper.ID_MAIN,
            NotificationHelper.buildMain(
                this,
                engine.snapshot(),
                settings.showNotificationActions,
                eink = settings.einkMode,
            ),
        )
        isForeground = true
        registerScreenReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_ENSURE
        val presetId = intent?.getStringExtra(EXTRA_PRESET_ID)
        val pauseMinutes = intent?.getIntExtra(EXTRA_PAUSE_MINUTES, 0)?.takeIf { it > 0 }
        val skipBreak = intent?.getBooleanExtra(EXTRA_SKIP_BREAK, false) == true
        scope.launch {
            actionMutex.withLock {
                ensureInitialized()
                when (action) {
                    ACTION_RELOAD -> reloadSettings()
                    else -> handleAction(action, presetId, pauseMinutes, skipBreak)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        deadlineJob?.cancel()
        progressJob?.cancel()
        pauseStopJob?.cancel()
        pauseEndJob?.cancel()
        pauseReminderJob?.cancel()
        scheduleBoundaryJob?.cancel()
        focusFlushJob?.cancel()
        breakFallbackJob?.cancel()
        reminderBar?.hide()
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { NotificationManagerCompat.from(this).cancel(NotificationHelper.ID_PROGRESS) }
        scope.cancel()
        isForeground = false
        super.onDestroy()
    }

    private suspend fun ensureInitialized() {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            settings = settingsRepository.load()
            val pauseExpired = timedPauseExpired(
                settings.pausedUntilEpochMs,
                System.currentTimeMillis(),
            )
            val startsFreshCycle = settings.running || pauseExpired
            // Only a cold start that begins a fresh focus cycle is a schedule boundary. A stored
            // pause keeps the preset it was paused with: prepare() clamps the saved remaining time
            // to the new preset, so switching here would shorten the pause, and a manual choice
            // made after the last boundary must survive a service restart.
            if (startsFreshCycle) {
                scheduledPreset(settings)?.let { preset ->
                    if (preset.id != settings.selectedPresetId) {
                        settings = settings.copy(selectedPresetId = preset.id)
                        scope.launch {
                            settingsRepository.update { it.copy(selectedPresetId = preset.id) }
                        }
                    }
                }
            }
            // The cold start just applied the schedule, so the window it applied stays "current"
            // and a preset picked by hand is not overridden again until the window changes.
            lastScheduleWindow = if (settings.scheduleEnabled) {
                isNightWindow(
                    currentMinuteOfDay(),
                    settings.nightStartMinute,
                    settings.nightEndMinute,
                )
            } else {
                null
            }
            engine.prepare(
                preset = settings.currentPreset(),
                running = startsFreshCycle,
                savedRemainingMs = settings.pausedRemainingMs,
                savedPausedMode = parsePausedMode(settings.pausedMode),
            )
            if (pauseExpired) {
                // The timed pause ended while the process was gone: start a fresh focus cycle.
                persistRunning()
            }
            if (engine.state.value.mode == TimerMode.FOCUS &&
                (powerManager?.isInteractive == false || keyguardManager?.isKeyguardLocked == true)
            ) {
                frozenForScreenOff = engine.pause()
                focusSegmentStart = null
                if (powerManager?.isInteractive == false) screenOffAt = now()
            } else {
                focusSegmentStart = if (engine.state.value.mode == TimerMode.FOCUS) now() else null
            }
            initialized = true
            updateNotification()
            scheduleDeadline()
            updateProgressJob()
            if (engine.state.value.mode == TimerMode.PAUSED && frozenForScreenOff == null) {
                schedulePauseEnd(settings.pausedUntilEpochMs)
                schedulePauseStop()
                pauseStartedAt = now()
                restartPauseReminders()
            }
            scheduleScheduleBoundary()
            updateFocusFlushJob()
            // A fresh install never hits reloadSettings, so arm the recaps on the first cold start.
            SummaryAlarms.schedule(this, settings)
        }
    }

    private suspend fun handleAction(
        action: String,
        presetId: String?,
        pauseMinutes: Int?,
        skipBreak: Boolean,
    ) {
        when (action) {
            ACTION_ENSURE -> {
                when (engine.state.value.mode) {
                    TimerMode.IDLE -> if (settings.running) startFreshFocus()
                    TimerMode.PAUSED -> {
                        val timedOut = timedPauseExpired(
                            settings.pausedUntilEpochMs,
                            System.currentTimeMillis(),
                        )
                        if ((settings.running || timedOut) &&
                            screenOffAt == 0L &&
                            powerManager?.isInteractive != false &&
                            keyguardManager?.isKeyguardLocked != true
                        ) {
                            resumeTimer()
                        }
                    }

                    TimerMode.BREAK -> launchBreakActivity()
                    else -> updateNotification()
                }
            }

            ACTION_START -> startFreshFocus()
            ACTION_PAUSE -> pauseTimer(pauseMinutes, skipBreak)
            ACTION_RESUME -> resumeTimer()
            ACTION_RESET -> {
                if (engine.state.value.mode == TimerMode.BREAK) {
                    finishBreak(completed = false)
                } else {
                    startFreshFocus()
                }
            }

            // "Rest now" from the home page and the notification action are always a deliberate
            // request, so they open the full screen break page whatever the stored style is.
            ACTION_START_BREAK -> startBreak(manual = true)
            ACTION_SKIP_BREAK -> finishBreak(completed = false)
            ACTION_SET_PRESET -> if (presetId != null) applyPresetById(presetId)
            ACTION_RELOAD -> Unit
        }
    }

    private fun startFreshFocus() {
        cancelPauseReminders()
        cancelBreakNotification()
        val state = engine.state.value
        if (state.mode == TimerMode.BREAK) {
            finishBreak(completed = false)
            return
        }
        flushFocus()
        startFocusCycle()
        focusSegmentStart = now()
        pendingBreak = false
        persistRunning()
        dismissBreakActivity()
        resumePausedMedia("focusRestart")
        afterStateChange()
    }

    /**
     * Drops a reminder left over from the pause; the main and progress notifications are the
     * service's own state and stay untouched.
     */
    private fun cancelBreakNotification() {
        if (!PermissionUtils.hasNotificationPermission(this)) return
        NotificationManagerCompat.from(this).cancel(NotificationHelper.ID_BREAK)
    }

    private fun currentMinuteOfDay(): Int = LocalTime.now().let { it.hour * 60 + it.minute }

    /**
     * The preset the day/night schedule asks for right now, or null when the schedule is off or
     * points at a preset that no longer exists. A blank day or night id keeps the current selection.
     */
    private fun scheduledPreset(settings: AppSettings): Preset? {
        if (!settings.scheduleEnabled) return null
        val day = settings.dayPresetId.ifBlank { settings.selectedPresetId }
        val night = settings.nightPresetId.ifBlank { settings.selectedPresetId }
        val id = scheduledPresetId(
            currentMinuteOfDay(),
            settings.nightStartMinute,
            settings.nightEndMinute,
            day,
            night,
        )
        return settings.presets.firstOrNull { it.id == id }
    }

    /**
     * Starts a new focus cycle, which is the only moment the schedule is allowed to change the
     * preset: resuming a pause, restoring after the screen came back and the running focus cycle
     * itself keep whatever preset they already had.
     *
     * The scheduled preset is applied only when the day/night window changed since the last cycle;
     * otherwise a preset picked by hand would be undone at the next break.
     */
    private fun startFocusCycle() {
        if (!settings.scheduleEnabled) {
            lastScheduleWindow = null
            engine.startFocus()
            return
        }
        val night = isNightWindow(
            currentMinuteOfDay(),
            settings.nightStartMinute,
            settings.nightEndMinute,
        )
        val windowChanged = lastScheduleWindow == null || lastScheduleWindow != night
        lastScheduleWindow = night
        val preset = if (windowChanged) scheduledPreset(settings) else null
        if (preset != null && preset.id != engine.state.value.presetId) {
            settings = settings.copy(selectedPresetId = preset.id)
            scope.launch { settingsRepository.update { it.copy(selectedPresetId = preset.id) } }
            engine.applyPreset(preset, startImmediately = true)
        } else {
            engine.startFocus()
        }
    }

    /**
     * Arms a single delay to the next window edge. The boundary only refreshes the notification;
     * the preset itself changes when the next focus cycle starts, so no cycle is ever interrupted.
     */
    private fun scheduleScheduleBoundary() {
        scheduleBoundaryJob?.cancel()
        scheduleBoundaryJob = null
        if (!settings.scheduleEnabled) return
        val nowMinute = currentMinuteOfDay()
        val nextMinute = nextScheduleBoundaryMinute(
            nowMinute,
            settings.nightStartMinute,
            settings.nightEndMinute,
        )
        val waitMinutes = ((nextMinute - nowMinute + 1440) % 1440).coerceAtLeast(1)
        scheduleBoundaryJob = scope.launch {
            delay(waitMinutes * MINUTE_MS)
            updateNotification()
            scheduleScheduleBoundary()
        }
    }

    private fun pauseTimer(minutes: Int? = null, skipBreak: Boolean = false) {
        val mode = engine.state.value.mode
        if (mode == TimerMode.PAUSED || mode == TimerMode.IDLE) return
        if (mode == TimerMode.BREAK && skipBreak) {
            // Pausing from the break screen gives up this break; resume starts a full focus cycle.
            scope.launch { statsRepository.recordBreak(completed = false) }
            engine.startFocus()
        }
        flushFocus()
        val frozen = engine.pause() ?: return
        focusSegmentStart = null
        pendingBreak = false
        val pausedUntil = minutes?.let { System.currentTimeMillis() + it * MINUTE_MS } ?: 0L
        persistPaused(frozen, pausedUntil)
        pauseStartedAt = now()
        restartPauseReminders()
        cancelDeadline()
        dismissBreakActivity()
        updateNotification()
        updateProgressJob()
        schedulePauseEnd(pausedUntil)
        schedulePauseStop()
        if (skipBreak) resumePausedMedia("skipBreak")
    }

    private fun resumeTimer() {
        cancelPauseReminders()
        cancelBreakNotification()
        val state = engine.state.value
        if (state.mode != TimerMode.PAUSED) {
            if (state.mode == TimerMode.IDLE) startFreshFocus()
            return
        }
        pauseStopJob?.cancel()
        pauseEndJob?.cancel()
        if (state.remainingMs <= 0L) {
            if (state.pausedMode == PausedMode.FOCUS) {
                startBreak(manual = false)
            } else {
                finishBreak(completed = true)
            }
            return
        }
        engine.resume()
        val resumed = engine.state.value
        focusSegmentStart = if (resumed.mode == TimerMode.FOCUS) now() else null
        persistRunning()
        if (resumed.mode == TimerMode.FOCUS) resumePausedMedia("timerResume")
        afterStateChange()
        if (resumed.mode == TimerMode.BREAK) showBreakReminder(manual = breakWasManual)
    }

    private fun startBreak(manual: Boolean) {
        cancelPauseReminders()
        breakWasManual = manual
        // A manual rest always gets the page; a scheduled one follows the stored style.
        breakWasFullScreen =
            manual || ReminderStyle.fromName(settings.reminderStyle) == ReminderStyle.FULL_SCREEN
        val state = engine.state.value
        if (state.mode == TimerMode.BREAK) {
            launchBreakActivity()
            return
        }
        if (state.mode == TimerMode.IDLE) {
            engine.startFocus()
            focusSegmentStart = now()
        }
        flushFocus()
        focusSegmentStart = null
        pendingBreak = false
        engine.startBreak()
        // A new break owns the pause bookkeeping from here on; leftovers from an earlier break
        // must never drive a play request later.
        breakGeneration += 1
        pausedMediaPackages = emptySet()
        // Rest accounting starts from zero for this break.
        AppVisibility.resetBreakVisibleMs()
        breakScreenOffMs = 0L
        breakScreenOffAt = 0L
        persistRunning()
        afterStateChange()
        val style = ReminderStyle.fromName(settings.reminderStyle)
        if (!manual && style != ReminderStyle.FULL_SCREEN) {
            // A light reminder never takes the screen, so there is nothing to hide behind the
            // break page: skipping the media round trip keeps the reminder prompt.
            mediaLog("breakStart pause skipped: light style=$style")
            showBreakReminder(manual)
            return
        }
        if (!settings.pauseVideoDuringBreak) {
            mediaLog("breakStart pause disabled")
            showBreakReminder(manual)
            return
        }
        val pausePackages = settings.pauseAppPackages
        val debugLog = settings.mediaPauseDebugLog
        mediaLog(
            "breakStart durationMs=${engine.state.value.breakDurationMs} " +
                "whitelist=${pausePackages.size} debug=$debugLog",
        )
        val generation = breakGeneration
        breakLaunchPendingGeneration = generation
        mediaPauseJob = scope.launch {
            // Snapshot the foreground app before the break screen takes it over; otherwise the
            // pause decision sees CareEyes itself and never touches the video app.
            val foregroundInfo = withContext(Dispatchers.IO) {
                runCatching { ForegroundApp.info(applicationContext) }.getOrNull()
            }
            val foreground = foregroundInfo?.packageName
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    MediaPauseController.pauseBeforeBreak(
                        applicationContext,
                        pausePackages,
                        foreground,
                        debugLog,
                        isBreakActive = { engine.state.value.mode == TimerMode.BREAK },
                    )
                }.getOrDefault(PauseOutcome())
            }
            mediaLog(
                "breakStart foreground=$foreground " +
                    "ageMs=${foregroundInfo?.lastResumedAgeMs} " +
                    "resumedEvents=${foregroundInfo?.resumedEventCount} " +
                    "recent=${foregroundInfo?.recentPackages} " +
                    "queryOk=${foregroundInfo?.queryOk} " +
                    "paused=${outcome.pausedPackages.joinToString(",")} " +
                    "resumable=${outcome.resumablePackages.joinToString(",")}",
            )
            if (outcome.resumablePackages.isNotEmpty()) {
                pausedMediaPackages = pausedMediaPackages + outcome.resumablePackages
            }
            // Show the break screen only after the video had its chance to stop; video apps such
            // as Bilibili otherwise keep playing in a floating window behind the break screen.
            if (breakLaunchPendingGeneration == generation) {
                breakLaunchPendingGeneration = -1
            }
            showBreakReminder(manual)
            withContext(Dispatchers.IO) {
                runCatching {
                    MediaPauseController.reassertPaused(
                        applicationContext,
                        outcome.pausedPackages,
                        debugLog,
                        isBreakActive = { engine.state.value.mode == TimerMode.BREAK },
                    )
                }
            }
        }
    }

    private fun finishBreak(completed: Boolean) {
        cancelPauseReminders()
        val state = engine.state.value
        val wasInBreak = state.mode == TimerMode.BREAK ||
            (state.mode == TimerMode.PAUSED && state.pausedMode == PausedMode.BREAK)
        if (!wasInBreak) return

        if (completed) {
            recordCompletedBreak()
        } else {
            scope.launch { statsRepository.recordBreak(completed = false) }
            clearBreakRestAccounting()
        }

        pendingBreak = false
        startFocusCycle()
        focusSegmentStart = now()
        persistRunning()
        dismissBreakActivity()
        resumePausedMedia("breakFinished")
        afterStateChange()
    }

    private suspend fun applyPresetById(presetId: String) {
        val latest = settingsRepository.load()
        settings = latest
        val preset = latest.presets.firstOrNull { it.id == presetId } ?: return
        if (engine.state.value.presetId == preset.id && engine.state.value.mode != TimerMode.IDLE) {
            updateNotification()
            return
        }
        flushFocus()
        pendingBreak = false
        engine.applyPreset(preset, startImmediately = true)
        focusSegmentStart = now()
        persistRunning()
        dismissBreakActivity()
        resumePausedMedia("presetChanged")
        afterStateChange()
    }

    private suspend fun reloadSettings() {
        val next = settingsRepository.load()
        val oldPreset = settings.currentPreset()
        val newPreset = next.currentPreset()
        settings = next
        if (oldPreset != newPreset) {
            flushFocus()
            pendingBreak = false
            if (next.running && screenOffAt == 0L && powerManager?.isInteractive != false) {
                engine.applyPreset(newPreset, startImmediately = true)
                focusSegmentStart = now()
            } else {
                engine.applyPreset(newPreset, startImmediately = false)
                focusSegmentStart = null
            }
            dismissBreakActivity()
            resumePausedMedia("settingsReload")
        }
        updateNotification()
        scheduleDeadline()
        updateProgressJob()
        if (engine.state.value.mode == TimerMode.PAUSED && frozenForScreenOff == null) {
            pauseStartedAt = now()
            restartPauseReminders()
            // Always re-evaluate the 15-minute stop: it is idempotent, and leaving an old job
            // armed would kill the service before the first reminder of a pause that just got
            // its reminders switched on.
            schedulePauseStop()
        }
        scheduleScheduleBoundary()
        SummaryAlarms.schedule(this, next)
        updateFocusFlushJob()
    }

    private fun afterStateChange() {
        updateNotification()
        scheduleDeadline()
        updateProgressJob()
        scheduleScheduleBoundary()
        updateFocusFlushJob()
    }

    private fun scheduleDeadline() {
        deadlineJob?.cancel()
        val state = engine.state.value
        if (state.mode != TimerMode.FOCUS && state.mode != TimerMode.BREAK) return
        if (screenOffAt != 0L) return
        val capturedDeadline = state.deadlineElapsedMs
        val waitMs = state.remainingAt(now())
        if (waitMs <= 0L) {
            scope.launch { handleDeadline(capturedDeadline) }
            return
        }
        deadlineJob = scope.launch {
            delay(waitMs + 50L)
            handleDeadline(capturedDeadline)
        }
    }

    private fun handleDeadline(capturedDeadline: Long) {
        val state = engine.state.value
        if (state.deadlineElapsedMs != capturedDeadline) return
        if (screenOffAt != 0L) return
        when (state.mode) {
            TimerMode.FOCUS -> onFocusFinished()
            TimerMode.BREAK -> onBreakFinished()
            else -> Unit
        }
    }

    private fun onFocusFinished() {
        if (powerManager?.isInteractive == false) {
            freezeForScreenOff()
            return
        }
        if (keyguardManager?.isKeyguardLocked == true) {
            flushFocus()
            focusSegmentStart = null
            frozenForScreenOff = engine.pause()
            pendingBreak = true
            cancelDeadline()
            updateNotification()
            updateProgressJob()
            return
        }
        startBreak(manual = false)
    }

    private fun onBreakFinished() {
        // Judged before startFocusCycle() switches the engine out of the break.
        recordCompletedBreak()
        pendingBreak = false
        startFocusCycle()
        focusSegmentStart = now()
        persistRunning()
        dismissBreakActivity()
        resumePausedMedia("breakEnded")
        afterStateChange()
        BreakVibration.vibrateOnce(this, settings.vibrateWhenBreakEnds)
    }

    private fun onScreenOff() {
        if (screenOffAt != 0L) return
        val state = engine.state.value
        if (state.mode == TimerMode.FOCUS || state.mode == TimerMode.BREAK) {
            flushFocus()
            val frozen = engine.pause() ?: return
            focusSegmentStart = null
            frozenForScreenOff = frozen
            // state was captured before the pause, so it still names the mode the timer was in.
            if (state.mode == TimerMode.BREAK) breakScreenOffAt = now()
            cancelDeadline()
            dismissBreakActivity()
            updateNotification()
            updateProgressJob()
        } else {
            val frozen = frozenForScreenOff ?: return
            // A second screen-off inside the same break (screen back on but still locked, then off
            // again) lands here: the engine is already PAUSED, so the branch above cannot see BREAK.
            // It is still rest and must keep counting, or a long break reads as interrupted.
            // breakScreenOffAt is only ever set while screenOffAt is 0, so this cannot restart a
            // stretch that accumulateScreenOffTime() has not banked yet.
            if (frozen.pausedMode == PausedMode.BREAK && breakScreenOffAt == 0L) {
                breakScreenOffAt = now()
            }
        }
        // Time spent on the lock screen while the display is on must not count as rest.
        screenOffAt = now()
    }

    private fun accumulateScreenOffTime() {
        if (breakScreenOffAt != 0L) {
            breakScreenOffMs += (now() - breakScreenOffAt).coerceAtLeast(0L)
            breakScreenOffAt = 0L
        }
        if (screenOffAt == 0L) return
        screenOffAccumMs += (now() - screenOffAt).coerceAtLeast(0L)
        screenOffAt = 0L
    }

    /**
     * Records the break that is ending as a completed one. Must run while the engine still holds
     * the break, because the judgement reads its length and the rest time banked for it. Full
     * screen, completed and interrupted all land in a single write; a light reminder never shows
     * the page, so it stays out of the effective-rate denominator.
     */
    private fun recordCompletedBreak() {
        val state = engine.state.value
        val screenOff = breakScreenOffMs +
            if (breakScreenOffAt != 0L) now() - breakScreenOffAt else 0L
        val fullScreen = breakWasFullScreen
        val interrupted = fullScreen &&
            !isBreakValid(AppVisibility.breakVisibleMs(), screenOff, state.breakDurationMs)
        scope.launch {
            statsRepository.recordBreak(
                completed = true,
                fullScreen = fullScreen,
                interrupted = interrupted,
            )
        }
        clearBreakRestAccounting()
    }

    private fun clearBreakRestAccounting() {
        AppVisibility.resetBreakVisibleMs()
        breakScreenOffMs = 0L
        breakScreenOffAt = 0L
    }

    private fun restoreAfterScreenOn() {
        val frozen = frozenForScreenOff
        if (frozen == null) {
            screenOffAccumMs = 0L
            if (pendingBreak) {
                pendingBreak = false
                startBreak(manual = false)
            }
            return
        }
        val offDuration = screenOffAccumMs
        screenOffAccumMs = 0L
        val breakDuration = engine.state.value.breakDurationMs.coerceAtLeast(1L)
        when (screenReturn(offDuration, breakDuration, frozen)) {
            ScreenReturn.ResetFocus -> {
                frozenForScreenOff = null
                pendingBreak = false
                engine.startFocus()
                focusSegmentStart = now()
                persistRunning()
                dismissBreakActivity()
                dropPausedMediaAfterPauseSettles()
                afterStateChange()
            }

            is ScreenReturn.Restore -> {
                frozenForScreenOff = null
                if (pendingBreak) {
                    pendingBreak = false
                    startBreak(manual = false)
                    return
                }
                if (frozen.pausedMode == PausedMode.BREAK && frozen.remainingMs <= 0L) {
                    finishBreak(completed = true)
                    return
                }
                engine.restore(frozen)
                focusSegmentStart = if (frozen.pausedMode == PausedMode.FOCUS) now() else null
                persistRunning()
                afterStateChange()
                if (frozen.pausedMode == PausedMode.BREAK) showBreakReminder(manual = breakWasManual)
            }
        }
    }

    private fun freezeForScreenOff() {
        onScreenOff()
    }

    /**
     * delay() only advances while the CPU is awake, so a timed pause can expire during deep sleep
     * without its job firing. Screen-on and unlock are the reliable moments to catch up.
     */
    private fun resumeExpiredTimedPause() {
        if (engine.state.value.mode != TimerMode.PAUSED) return
        if (powerManager?.isInteractive == false) return
        if (keyguardManager?.isKeyguardLocked == true) return
        if (!timedPauseExpired(settings.pausedUntilEpochMs, System.currentTimeMillis())) return
        resumeTimer()
    }

    private fun updateNotification() {
        val state = engine.snapshot()
        val notification = NotificationHelper.buildMain(
            this,
            state,
            settings.showNotificationActions,
            settings.pausedUntilEpochMs,
            eink = settings.einkMode,
        )
        if (isForeground) {
            notifySafely(NotificationHelper.ID_MAIN, notification)
        } else {
            startForeground(NotificationHelper.ID_MAIN, notification)
            isForeground = true
        }
    }

    private fun updateProgressJob() {
        progressJob?.cancel()
        progressJob = null
        val state = engine.snapshot()
        if (!settings.showProgressNotification || state.mode == TimerMode.IDLE || state.mode == TimerMode.PAUSED) {
            NotificationManagerCompat.from(this).cancel(NotificationHelper.ID_PROGRESS)
            return
        }
        progressJob = scope.launch {
            var lastPercent = -1
            while (isActive) {
                val current = engine.snapshot()
                if (current.mode != TimerMode.FOCUS && current.mode != TimerMode.BREAK) break
                val percent = (current.progressAt(now()) * 100).roundToInt().coerceIn(0, 100)
                if (percent != lastPercent) {
                    notifySafely(
                        NotificationHelper.ID_PROGRESS,
                        NotificationHelper.buildProgress(this@EyeCareService, current, percent),
                    )
                    lastPercent = percent
                }
                delay(progressUpdateIntervalMs(settings.einkMode))
            }
        }
    }

    private fun schedulePauseStop() {
        pauseStopJob?.cancel()
        // Light reminders need the service alive: stopping it would drop the scheduled delay.
        if (settings.pauseReminders) return
        // A timed pause must keep the service alive so it can resume on time.
        if (settings.pausedUntilEpochMs > 0L) return
        pauseStopJob = scope.launch {
            delay(PAUSE_STOP_DELAY_MS)
            if (engine.state.value.mode == TimerMode.PAUSED && initialized) {
                NotificationManagerCompat.from(this@EyeCareService).cancel(NotificationHelper.ID_PROGRESS)
                ServiceCompat.stopForeground(this@EyeCareService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                isForeground = false
                stopSelf()
            }
        }
    }

    private fun schedulePauseEnd(pausedUntilEpochMs: Long) {
        pauseEndJob?.cancel()
        pauseEndJob = null
        if (pausedUntilEpochMs <= 0L) return
        pauseEndJob = scope.launch {
            // delay() counts awake time only: deep sleep postpones expiry. The loop handles early
            // wake and wall-clock jumps; ENSURE, screen-on and unlock compensate after sleep.
            var waitMs = pausedUntilEpochMs - System.currentTimeMillis()
            while (waitMs > 0L && isActive) {
                delay(waitMs)
                waitMs = pausedUntilEpochMs - System.currentTimeMillis()
            }
            if (engine.state.value.mode == TimerMode.PAUSED) {
                resumeTimer()
                // The timed pause can end while the screen is off; keep the timer frozen as usual.
                if (engine.state.value.mode == TimerMode.FOCUS &&
                    (powerManager?.isInteractive == false || keyguardManager?.isKeyguardLocked == true)
                ) {
                    onScreenOff()
                }
            }
        }
    }

    /**
     * Schedules the next light reminder of the current pause. Only one delay is pending at a time:
     * the job waits for the next cadence point and re-arms itself, so nothing loops per second.
     */
    private fun restartPauseReminders() {
        cancelPauseReminders()
        if (!settings.pauseReminders) return
        val cycleMs = settings.currentPreset().workMinutes * MINUTE_MS
        if (cycleMs <= 0L) return
        val started = pauseStartedAt
        pauseReminderJob = scope.launch {
            while (isActive && engine.state.value.mode == TimerMode.PAUSED) {
                val wait = nextPauseReminderAt(started, cycleMs, now()) - now()
                delay(wait.coerceAtLeast(1L))
                if (engine.state.value.mode != TimerMode.PAUSED) break
                val interactive = powerManager?.isInteractive != false
                val locked = keyguardManager?.isKeyguardLocked == true
                if (shouldDeliverPauseReminder(interactive, locked)) showPauseReminder()
            }
        }
    }

    private fun cancelPauseReminders() {
        pauseReminderJob?.cancel()
        pauseReminderJob = null
    }

    /**
     * Nudges the user while the timer is paused: the bar never starts a break on its own, and
     * "Keep paused" simply lets the next cycle remind again.
     */
    private fun showPauseReminder() {
        val minutes = ((now() - pauseStartedAt) / MINUTE_MS).toInt()
        val shown = Settings.canDrawOverlays(this) && bar().show(
            title = getString(R.string.reminder_bar_paused_title, minutes),
            primary = getString(R.string.notif_action_start_rest),
            secondary = getString(R.string.reminder_bar_keep_paused),
            onPrimary = { EyeCareService.start(this, ACTION_START_BREAK) },
            onSecondary = { },
            onContentClick = { EyeCareService.start(this, ACTION_START_BREAK) },
            animate = !settings.einkMode,
        )
        if (!shown) {
            // Without a usable bar the reminder would vanish silently. The generic light break
            // notification is not usable here: it offers "skip" and opens the break page, neither
            // of which is valid while the timer is paused.
            notifySafely(
                NotificationHelper.ID_BREAK,
                NotificationHelper.buildPauseReminder(this, minutes),
            )
        }
    }

    private fun persistRunning() {
        settings = settings.copy(running = true, pausedUntilEpochMs = 0L)
        scope.launch {
            settingsRepository.update { it.copy(running = true, pausedUntilEpochMs = 0L) }
        }
    }

    private fun persistPaused(frozen: FrozenTimer, pausedUntilEpochMs: Long) {
        settings = settings.copy(
            running = false,
            pausedRemainingMs = frozen.remainingMs,
            pausedMode = frozen.pausedMode.name,
            pausedUntilEpochMs = pausedUntilEpochMs,
        )
        scope.launch {
            settingsRepository.update {
                it.copy(
                    running = false,
                    pausedRemainingMs = frozen.remainingMs,
                    pausedMode = frozen.pausedMode.name,
                    pausedUntilEpochMs = pausedUntilEpochMs,
                )
            }
        }
    }

    private fun flushFocus() {
        val start = focusSegmentStart ?: return
        focusSegmentStart = null
        val seconds = ((now() - start).coerceAtLeast(0L)) / 1000L
        if (seconds <= 0L) return
        scope.launch { statsRepository.addFocusSeconds(seconds) }
    }

    /**
     * Persists the running focus segment every few minutes so a process kill loses at most one
     * interval. Only one delay is pending at a time; every lifecycle point that changes the mode
     * re-arms it through [afterStateChange], and a frozen or non-focus timer keeps it cancelled.
     */
    private fun updateFocusFlushJob() {
        focusFlushJob?.cancel()
        focusFlushJob = null
        if (engine.state.value.mode != TimerMode.FOCUS || screenOffAt != 0L) return
        focusFlushJob = scope.launch {
            while (isActive) {
                delay(FOCUS_FLUSH_INTERVAL_MS)
                if (engine.state.value.mode != TimerMode.FOCUS) break
                flushFocus()
                focusSegmentStart = now()
            }
        }
    }

    /** Diagnostics for the media pause feature; only written while the user turned it on. */
    private fun mediaLog(message: String) {
        if (!settings.mediaPauseDebugLog) return
        Log.i(TAG, "media: $message")
        MediaPauseJournal.append(this, "media: $message")
    }

    /**
     * Resumes what CareEyes paused when the break started. The video app only regains focus
     * after the break screen finishes, and some apps ignore a play request while backgrounded,
     * so the request waits until that app is back in the foreground, with a bounded retry window.
     */
    private fun resumePausedMedia(reason: String) {
        val pauseJob = mediaPauseJob
        val generation = breakGeneration
        if (pauseJob == null && pausedMediaPackages.isEmpty()) {
            mediaLog("resume($reason) skipped: nothing paused")
            return
        }
        val debugLog = settings.mediaPauseDebugLog
        scope.launch {
            // A break that ends immediately may still have its pause request in flight; wait for
            // it so the packages it paused are the ones resumed.
            pauseJob?.join()
            // A new break may have started while waiting; leave its fresh pause alone. Skipping a
            // break leaves the timer PAUSED, so that state must still resume playback.
            val mode = engine.state.value.mode
            if (mode == TimerMode.BREAK || mode == TimerMode.IDLE || generation != breakGeneration) {
                mediaLog("resume($reason) skipped: mode=$mode generation=$generation/$breakGeneration")
                return@launch
            }
            val packages = pausedMediaPackages
            if (packages.isEmpty()) {
                mediaLog("resume($reason) skipped: no packages")
                return@launch
            }
            mediaLog("resume($reason) started packages=${packages.joinToString(",")}")
            pausedMediaPackages = emptySet()
            for (waitMs in MEDIA_RESUME_DELAYS_MS) {
                if (waitMs > 0L) delay(waitMs)
                val currentMode = engine.state.value.mode
                if (currentMode == TimerMode.BREAK || currentMode == TimerMode.IDLE ||
                    generation != breakGeneration
                ) {
                    mediaLog("resume($reason) aborted: mode=$currentMode generation=$generation/$breakGeneration")
                    return@launch
                }
                val foreground = withContext(Dispatchers.IO) {
                    runCatching { ForegroundApp.packageName(applicationContext) }.getOrNull()
                }
                if (foreground == null || foreground !in packages) {
                    mediaLog("resume($reason) waiting: foreground=$foreground after ${waitMs}ms")
                    continue
                }
                val resumed = withContext(Dispatchers.IO) {
                    runCatching {
                        MediaPauseController.resumePlaying(applicationContext, packages, debugLog)
                    }.getOrDefault(emptySet())
                }
                mediaLog("resume($reason) done: foreground=$foreground resumed=${resumed.joinToString(",")}")
                return@launch
            }
            mediaLog("resume($reason) gave up: foreground never matched ${packages.joinToString(",")}")
        }
    }

    /** Stops tracking paused media once the pause request already in flight has settled. */
    private fun dropPausedMediaAfterPauseSettles() {
        val pauseJob = mediaPauseJob
        if (pauseJob == null) {
            pausedMediaPackages = emptySet()
            return
        }
        scope.launch {
            pauseJob.join()
            pausedMediaPackages = emptySet()
        }
    }

    private fun cancelDeadline() {
        deadlineJob?.cancel()
        deadlineJob = null
    }

    private fun isBreakLaunchPending(): Boolean =
        breakLaunchPendingGeneration == breakGeneration

    /**
     * Shows the break on the surface the reminder style asks for. A manual rest always gets the
     * full screen page; only a scheduled break can be downgraded to the bar or a notification.
     * A bar that cannot be shown falls back to the notification, so the reminder is never lost.
     */
    private fun showBreakReminder(manual: Boolean) {
        val style = ReminderStyle.fromName(settings.reminderStyle)
        when (breakUiFor(style, manual, Settings.canDrawOverlays(this))) {
            BreakUi.FULL_SCREEN -> launchBreakActivity()
            BreakUi.LIGHT_BAR -> {
                val shown = bar().show(
                    title = getString(R.string.reminder_bar_break_title),
                    primary = getString(R.string.notif_action_start_rest),
                    secondary = getString(R.string.reminder_bar_later),
                    onPrimary = ::openBreakActivity,
                    onSecondary = { },
                    onContentClick = ::openBreakActivity,
                    animate = !settings.einkMode,
                )
                if (!shown) postBreakLightNotification()
            }

            BreakUi.NOTIFICATION -> postBreakLightNotification()
        }
    }

    private fun launchBreakActivity() {
        if (!canLaunchBreak(engine.state.value.mode, isBreakLaunchPending())) return
        // Android 8.x still allows a foreground service to start an activity. On phones this
        // path stays behind the overlay check; e-ink users opt in through the switch.
        val canAttempt = canAttemptBreakLaunch(
            eink = settings.einkMode,
            sdkInt = Build.VERSION.SDK_INT,
            appVisible = AppVisibility.isVisible,
            overlayGranted = Settings.canDrawOverlays(this),
        )
        if (!canAttempt) {
            Log.i(TAG, "break: no overlay permission and app not visible, posting notification")
            postBreakFallbackNotification()
            return
        }
        if (!startBreakActivity()) {
            Log.w(TAG, "break: startActivity failed, posting notification")
            postBreakFallbackNotification()
            return
        }
        // Android can silently deny a background activity start (startActivity still returns
        // normally), so verify that the break screen itself came to the foreground. Keep a single
        // pending check so repeated ENSURE actions cannot pile up coroutines.
        breakFallbackJob?.cancel()
        breakFallbackJob = scope.launch {
            delay(breakFallbackDelayMs(settings.einkMode))
            if (engine.state.value.mode == TimerMode.BREAK && !AppVisibility.isBreakVisible) {
                Log.w(TAG, "break: screen never became visible, posting notification")
                postBreakFallbackNotification()
            }
        }
    }

    private fun startBreakActivity(): Boolean {
        val intent = Intent(this, BreakActivity::class.java)
            .putExtra(BreakActivity.EXTRA_EINK_MODE, settings.einkMode)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION,
            )
        return runCatching { startActivity(intent) }.isSuccess
    }

    /** The bar was tapped, so the user asked for the break page itself. */
    private fun openBreakActivity() {
        // The bar can outlive the break it announced, and a stale tap must not open the page.
        if (engine.state.value.mode != TimerMode.BREAK) return
        if (!startBreakActivity()) {
            Log.w(TAG, "break: bar action startActivity failed, posting notification")
            postBreakFallbackNotification()
        }
    }

    private fun postBreakFallbackNotification() {
        notifySafely(
            NotificationHelper.ID_BREAK,
            NotificationHelper.buildBreakFallback(this, engine.snapshot(), settings.einkMode),
        )
    }

    private fun postBreakLightNotification() {
        if (!PermissionUtils.hasNotificationPermission(this)) {
            // Without the permission the reminder would vanish without any trace.
            Log.w(TAG, "break: light reminder skipped, notification permission missing")
        }
        notifySafely(
            NotificationHelper.ID_BREAK,
            NotificationHelper.buildBreakLight(this, engine.snapshot(), settings.einkMode),
        )
    }

    private fun notifySafely(id: Int, notification: android.app.Notification) {
        if (!PermissionUtils.hasNotificationPermission(this)) return
        try {
            NotificationManagerCompat.from(this).notify(id, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked between the check and the call.
        }
    }

    private fun dismissBreakActivity() {
        breakLaunchPendingGeneration = -1
        reminderBar?.hide()
        runCatching {
            sendBroadcast(
                Intent(BreakActivity.ACTION_DISMISS)
                    .setPackage(packageName),
            )
        }
        if (PermissionUtils.hasNotificationPermission(this)) {
            NotificationManagerCompat.from(this).cancel(NotificationHelper.ID_BREAK)
        }
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun now(): Long = SystemClock.elapsedRealtime()

    private fun parsePausedMode(raw: String): PausedMode =
        runCatching { PausedMode.valueOf(raw) }.getOrDefault(PausedMode.FOCUS)
}
