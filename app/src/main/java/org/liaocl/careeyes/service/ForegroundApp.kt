package org.liaocl.careeyes.service

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context

/** What the usage-events query knows about the app on screen, for diagnostics. */
internal data class ForegroundInfo(
    val packageName: String?,
    val lastResumedAgeMs: Long,
    val resumedEventCount: Int,
    val recentPackages: List<String>,
    val queryOk: Boolean,
)

/**
 * Best-effort "which app is on screen right now" lookup. Requires the Usage access special
 * permission; without it the query returns nothing and callers must not fall back to pausing
 * unrelated media.
 */
internal object ForegroundApp {
    private const val LOOKBACK_MS = 12L * 60L * 60L * 1000L
    private const val RECENT_LIMIT = 3

    fun packageName(context: Context, now: Long = System.currentTimeMillis()): String? =
        info(context, now).packageName

    fun info(context: Context, now: Long = System.currentTimeMillis()): ForegroundInfo {
        val manager = context.getSystemService(UsageStatsManager::class.java)
        if (manager == null) return ForegroundInfo(null, 0L, 0, emptyList(), queryOk = false)
        val events = runCatching { manager.queryEvents(now - LOOKBACK_MS, now) }.getOrNull()
            ?: return ForegroundInfo(null, 0L, 0, emptyList(), queryOk = false)
        val event = UsageEvents.Event()
        var last: String? = null
        var lastAt = 0L
        var count = 0
        val recent = ArrayDeque<String>()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                last = event.packageName
                lastAt = event.timeStamp
                count += 1
                recent.addLast(event.packageName ?: "")
                while (recent.size > RECENT_LIMIT) recent.removeFirst()
            }
        }
        return ForegroundInfo(
            packageName = last,
            lastResumedAgeMs = if (last == null) 0L else (now - lastAt).coerceAtLeast(0L),
            resumedEventCount = count,
            recentPackages = recent.toList().asReversed(),
            queryOk = true,
        )
    }
}
