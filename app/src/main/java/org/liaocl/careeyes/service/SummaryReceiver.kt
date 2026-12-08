package org.liaocl.careeyes.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.liaocl.careeyes.appContainer
import org.liaocl.careeyes.data.AppSettings
import org.liaocl.careeyes.util.PermissionUtils

/**
 * Delivers the daily and weekly recap. The alarm fires once, so this receiver always re-arms it,
 * and it never posts when the matching switch is off or notifications are not allowed.
 */
class SummaryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != SummaryAlarms.ACTION_DAILY && action != SummaryAlarms.ACTION_WEEKLY) return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                deliver(context.applicationContext, action)
            } catch (error: Exception) {
                Log.w("CareEyes", "summary: unable to deliver $action", error)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun deliver(context: Context, action: String) {
        val container = context.appContainer
        var settings: AppSettings? = null
        try {
            val loaded = container.settingsRepository.load()
            settings = loaded
            val enabled = if (action == SummaryAlarms.ACTION_DAILY) {
                loaded.dailySummaryEnabled
            } else {
                loaded.weeklySummaryEnabled
            }
            if (enabled && PermissionUtils.hasNotificationPermission(context)) {
                val stats = container.statsRepository.load()
                // The service normally creates the channels, but the recap can arrive without it.
                NotificationHelper.ensureChannels(context)
                val notification = if (action == SummaryAlarms.ACTION_DAILY) {
                    NotificationHelper.buildDailySummary(context, stats)
                } else {
                    NotificationHelper.buildWeeklySummary(context, stats)
                }
                try {
                    NotificationManagerCompat.from(context)
                        .notify(NotificationHelper.ID_SUMMARY, notification)
                } catch (_: SecurityException) {
                    // Permission may be revoked between the check and the call.
                }
            }
        } finally {
            // Re-arm even when the settings read or the post failed: the one-shot alarm would
            // otherwise stay gone. If the read failed, the defaults keep both alarms armed and
            // the matching switch is checked again at delivery time.
            SummaryAlarms.schedule(context, settings ?: AppSettings())
        }
    }
}
