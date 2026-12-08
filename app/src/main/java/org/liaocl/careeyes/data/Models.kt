package org.liaocl.careeyes.data

import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
data class Preset(
    val id: String,
    val name: String,
    val workMinutes: Int,
    val breakSeconds: Int,
)

val DEFAULT_PRESETS: List<Preset> = listOf(
    Preset(id = "20-20-20", name = "20-20-20", workMinutes = 20, breakSeconds = 20),
    Preset(id = "45-5", name = "45-5", workMinutes = 45, breakSeconds = 300),
    Preset(id = "60-5", name = "60-5", workMinutes = 60, breakSeconds = 300),
)

const val MIN_WORK_MINUTES = 1
const val MAX_WORK_MINUTES = 180
const val MIN_BREAK_SECONDS = 5
const val MAX_BREAK_SECONDS = 1800
const val MAX_PRESET_NAME_LENGTH = 24

const val MIN_TIMED_PAUSE_MINUTES = 1
const val MAX_TIMED_PAUSE_MINUTES = 24 * 60
const val DEFAULT_TIMED_PAUSE_MINUTES = 30

/** Last minute of day a schedule boundary can point at. */
const val MAX_MINUTE_OF_DAY = 1439

/** Parses the settings input for the timed pause length; null means the value is not usable. */
fun parseTimedPauseMinutes(raw: String): Int? =
    raw.trim().toIntOrNull()?.takeIf { it in MIN_TIMED_PAUSE_MINUTES..MAX_TIMED_PAUSE_MINUTES }

enum class PresetValidationError {
    NAME_BLANK,
    NAME_TOO_LONG,
    WORK_OUT_OF_RANGE,
    BREAK_OUT_OF_RANGE,
}

fun Preset.validationError(): PresetValidationError? = when {
    name.isBlank() -> PresetValidationError.NAME_BLANK
    name.trim().length > MAX_PRESET_NAME_LENGTH -> PresetValidationError.NAME_TOO_LONG
    workMinutes !in MIN_WORK_MINUTES..MAX_WORK_MINUTES -> PresetValidationError.WORK_OUT_OF_RANGE
    breakSeconds !in MIN_BREAK_SECONDS..MAX_BREAK_SECONDS -> PresetValidationError.BREAK_OUT_OF_RANGE
    else -> null
}

/** How strongly a scheduled break interrupts the user; stored by name in the settings. */
enum class ReminderStyle {
    FULL_SCREEN,
    LIGHT_BAR,
    NOTIFICATION_ONLY;

    companion object {
        /** Unknown or missing stored names fall back to the full screen break page. */
        fun fromName(raw: String?): ReminderStyle =
            entries.firstOrNull { it.name == raw } ?: FULL_SCREEN
    }
}

@Serializable
data class AppSettings(
    val running: Boolean = true,
    val selectedPresetId: String = DEFAULT_PRESETS.first().id,
    val presets: List<Preset> = DEFAULT_PRESETS,
    val showProgressNotification: Boolean = false,
    val showNotificationActions: Boolean = false,
    val hideFromRecents: Boolean = false,
    val pauseVideoDuringBreak: Boolean = false,
    val pauseAppPackages: Set<String> = DEFAULT_PAUSE_APP_PACKAGES,
    val mediaPauseDebugLog: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val themeId: String = "jade",
    val customSeedArgb: Long? = null,
    val darkMode: String = "system",
    /** Low-refresh, monochrome UI for e-ink screens; off keeps the existing phone behaviour. */
    val einkMode: Boolean = false,
    val pausedRemainingMs: Long = 0L,
    val pausedMode: String = "FOCUS",
    /** Wall-clock time when a timed pause resumes; 0 means the pause lasts until resumed by hand. */
    val pausedUntilEpochMs: Long = 0L,
    val timedPauseMinutes: Int = DEFAULT_TIMED_PAUSE_MINUTES,
    /** One short vibration when the break countdown finishes. */
    val vibrateWhenBreakEnds: Boolean = true,
    /** How strongly a scheduled break interrupts the user; see [ReminderStyle]. */
    val reminderStyle: String = "FULL_SCREEN",
    /** Keep nudging with a light reminder on every focus cycle while the timer is paused. */
    val pauseReminders: Boolean = true,
    /** One silent notification at 21:00 with today's focus time and rest quality. */
    val dailySummaryEnabled: Boolean = true,
    /** One silent notification on Monday at 09:00 with the last seven days. */
    val weeklySummaryEnabled: Boolean = true,
    /** Use a different preset inside the night window; applied when a new focus cycle starts. */
    val scheduleEnabled: Boolean = false,
    /** Minute of day when the night window opens. */
    val nightStartMinute: Int = 22 * 60,
    /** Minute of day when the night window closes. */
    val nightEndMinute: Int = 7 * 60,
    /** Preset used outside the night window; blank means "whatever is selected". */
    val dayPresetId: String = "",
    /** Preset used inside the night window; blank means "whatever is selected". */
    val nightPresetId: String = "",
    /** Read the light sensor once when a break page opens and hint about dark surroundings. */
    val ambientTips: Boolean = true,
    val onboardingCompleted: Boolean = false,
    val dismissedPermissionKeys: Set<String> = emptySet(),
) {
    fun normalized(): AppSettings {
        val safePresets = presets.filter { it.validationError() == null }
            .ifEmpty { DEFAULT_PRESETS }
        val selected = safePresets.firstOrNull { it.id == selectedPresetId } ?: safePresets.first()
        return copy(
            presets = safePresets,
            selectedPresetId = selected.id,
            pausedUntilEpochMs = pausedUntilEpochMs.coerceAtLeast(0L),
            timedPauseMinutes = timedPauseMinutes
                .coerceIn(MIN_TIMED_PAUSE_MINUTES, MAX_TIMED_PAUSE_MINUTES),
            reminderStyle = ReminderStyle.fromName(reminderStyle).name,
            nightStartMinute = nightStartMinute.coerceIn(0, MAX_MINUTE_OF_DAY),
            nightEndMinute = nightEndMinute.coerceIn(0, MAX_MINUTE_OF_DAY),
            dayPresetId = dayPresetId.takeIf { id -> safePresets.any { it.id == id } }.orEmpty(),
            nightPresetId = nightPresetId.takeIf { id -> safePresets.any { it.id == id } }.orEmpty(),
        )
    }

    fun currentPreset(): Preset =
        presets.firstOrNull { it.id == selectedPresetId } ?: presets.firstOrNull() ?: DEFAULT_PRESETS.first()
}

/**
 * The service is also needed after a reboot when a timed pause is still pending, so it can
 * resume on time; an indefinite pause stays silent until the user starts the app.
 */
fun shouldRestoreAfterBoot(settings: AppSettings): Boolean =
    settings.autoStartOnBoot && (settings.running || settings.pausedUntilEpochMs > 0L)

@Serializable
data class DailyStats(
    val date: String,
    val focusSeconds: Long = 0L,
    val breaksCompleted: Int = 0,
    val breaksSkipped: Int = 0,
    /**
     * Legacy: screen-off periods were once counted here. Kept so previously stored stats still
     * decode, but the value is never displayed, incremented, or counted as rest.
     */
    val naturalBreaks: Int = 0,
    /**
     * Completed breaks the user did not really rest through (break page barely seen, screen not
     * off). Always a subset of [breaksCompleted]; skipped breaks never land here.
     */
    val breaksInterrupted: Int = 0,
    /**
     * Completed breaks that opened the full screen page. Light reminders never open the page, so
     * they stay out of the effective-rate denominator and are not counted here.
     */
    val breaksFullScreen: Int = 0,
) {
    /** Only explicit breaks count as rest; a screen-off reset is not a rest. */
    val restCount: Int get() = breaksCompleted
}

@Serializable
data class StatsData(
    val days: List<DailyStats> = emptyList(),
) {
    fun day(date: LocalDate = LocalDate.now()): DailyStats =
        days.firstOrNull { it.date == date.toString() } ?: DailyStats(date.toString())

    fun updatedDay(date: String, transform: (DailyStats) -> DailyStats): StatsData {
        val current = days.firstOrNull { it.date == date } ?: DailyStats(date)
        val next = transform(current)
        val merged = (days.filterNot { it.date == date } + next).sortedBy { it.date }
        return copy(days = merged.takeLast(MAX_STATS_DAYS))
    }

    fun recordFocus(seconds: Long, date: LocalDate = LocalDate.now()): StatsData {
        if (seconds <= 0L) return this
        return updatedDay(date.toString()) { it.copy(focusSeconds = it.focusSeconds + seconds) }
    }

    /**
     * Records the outcome of one break. A completed break also counts towards
     * [DailyStats.breaksFullScreen] when it was shown as the full screen page, and towards
     * [DailyStats.breaksInterrupted] when the caller judged it ineffective; a skipped break only
     * touches the skip counter.
     */
    fun recordBreak(
        completed: Boolean,
        fullScreen: Boolean = false,
        interrupted: Boolean = false,
        date: LocalDate = LocalDate.now(),
    ): StatsData = updatedDay(date.toString()) { day ->
        var next = if (completed) {
            day.copy(breaksCompleted = day.breaksCompleted + 1)
        } else {
            day.copy(breaksSkipped = day.breaksSkipped + 1)
        }
        if (fullScreen) next = next.copy(breaksFullScreen = next.breaksFullScreen + 1)
        if (interrupted) next = next.copy(breaksInterrupted = next.breaksInterrupted + 1)
        next
    }

    fun weekly(today: LocalDate = LocalDate.now()): List<DailyStats> {
        val byDate = days.associateBy { it.date }
        return (6 downTo 0).map { offset ->
            val date = today.minusDays(offset.toLong())
            byDate[date.toString()] ?: DailyStats(date.toString())
        }
    }

    fun streakDays(today: LocalDate = LocalDate.now()): Int {
        val restDates = days.filter { it.restCount > 0 }.map { it.date }.toHashSet()
        var cursor = if (restDates.contains(today.toString())) today else today.minusDays(1)
        var streak = 0
        while (restDates.contains(cursor.toString())) {
            streak += 1
            cursor = cursor.minusDays(1)
        }
        return streak
    }

    fun totalFocusSeconds(): Long = days.sumOf { it.focusSeconds }

    fun totalCompletedBreaks(): Int = days.sumOf { it.breaksCompleted }

    fun totalFullScreenBreaks(): Int = days.sumOf { it.breaksFullScreen }

    fun totalInterruptedBreaks(): Int = days.sumOf { it.breaksInterrupted }

    fun totalRestCount(): Int = days.sumOf { it.restCount }
}

const val MAX_STATS_DAYS = 365
