package org.liaocl.careeyes.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import org.liaocl.careeyes.data.AppSettings
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

private val SUMMARY_DAILY_TIME: LocalTime = LocalTime.of(21, 0)
private val SUMMARY_WEEKLY_TIME: LocalTime = LocalTime.of(9, 0)
private val SUMMARY_WEEKLY_DAY: DayOfWeek = DayOfWeek.MONDAY

/**
 * Wall-clock instant of the next daily recap. A time that already passed today rolls over to
 * tomorrow, so arming the alarm is always idempotent.
 */
internal fun nextDailySummaryAt(nowEpochMs: Long, zone: ZoneId): Long {
    val now = Instant.ofEpochMilli(nowEpochMs).atZone(zone)
    var next = now.toLocalDate().atTime(SUMMARY_DAILY_TIME).atZone(zone)
    if (!next.isAfter(now)) next = next.plusDays(1)
    return next.toInstant().toEpochMilli()
}

/** Wall-clock instant of the next Monday recap; the current Monday counts only before 09:00. */
internal fun nextWeeklySummaryAt(nowEpochMs: Long, zone: ZoneId): Long {
    val now = Instant.ofEpochMilli(nowEpochMs).atZone(zone)
    var next = now.toLocalDate()
        .with(TemporalAdjusters.nextOrSame(SUMMARY_WEEKLY_DAY))
        .atTime(SUMMARY_WEEKLY_TIME)
        .atZone(zone)
    if (!next.isAfter(now)) next = next.plusWeeks(1)
    return next.toInstant().toEpochMilli()
}

/**
 * One daily and one weekly recap alarm. Both are deliberately inexact, so they need no alarm
 * permission and [AlarmManager.setAndAllowWhileIdle] still delivers them through Doze; a recap a
 * few minutes late is harmless. The receiver re-arms itself, because each alarm fires once.
 */
object SummaryAlarms {
    const val ACTION_DAILY = "org.liaocl.careeyes.action.SUMMARY_DAILY"
    const val ACTION_WEEKLY = "org.liaocl.careeyes.action.SUMMARY_WEEKLY"

    private const val REQUEST_DAILY = 31
    private const val REQUEST_WEEKLY = 32
    private const val TAG = "CareEyes"

    /** Drops both pending recaps, then arms only the ones the user kept switched on. */
    fun schedule(context: Context, settings: AppSettings) {
        val appContext = context.applicationContext
        cancel(appContext)
        val manager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        if (settings.dailySummaryEnabled) {
            setInexact(
                manager,
                nextDailySummaryAt(now, zone),
                summaryIntent(appContext, REQUEST_DAILY, ACTION_DAILY),
            )
        }
        if (settings.weeklySummaryEnabled) {
            setInexact(
                manager,
                nextWeeklySummaryAt(now, zone),
                summaryIntent(appContext, REQUEST_WEEKLY, ACTION_WEEKLY),
            )
        }
    }

    fun cancel(context: Context) {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(AlarmManager::class.java) ?: return
        manager.cancel(summaryIntent(appContext, REQUEST_DAILY, ACTION_DAILY))
        manager.cancel(summaryIntent(appContext, REQUEST_WEEKLY, ACTION_WEEKLY))
    }

    private fun setInexact(manager: AlarmManager, triggerAtMs: Long, operation: PendingIntent) {
        try {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
        } catch (error: SecurityException) {
            // A vendor ROM may reject the alarm; the next boot or settings change retries.
            Log.w(TAG, "summary: unable to arm alarm", error)
        }
    }

    private fun summaryIntent(context: Context, requestCode: Int, action: String): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, SummaryReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
