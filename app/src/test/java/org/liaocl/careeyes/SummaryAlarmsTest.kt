package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Test
import org.liaocl.careeyes.service.nextDailySummaryAt
import org.liaocl.careeyes.service.nextWeeklySummaryAt
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class SummaryAlarmsTest {
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone)
        .toInstant()
        .toEpochMilli()

    private fun asLocal(epochMs: Long): ZonedDateTime =
        Instant.ofEpochMilli(epochMs).atZone(zone)

    @Test fun `daily summary waits for 21-00 later today`() {
        val next = asLocal(nextDailySummaryAt(at(2026, 12, 8, 20, 59), zone))
        assertEquals(ZonedDateTime.of(2026, 12, 8, 21, 0, 0, 0, zone), next)
    }

    @Test fun `daily summary rolls to tomorrow once 21-00 has passed`() {
        val next = asLocal(nextDailySummaryAt(at(2026, 12, 8, 21, 0), zone))
        assertEquals(ZonedDateTime.of(2026, 12, 9, 21, 0, 0, 0, zone), next)
    }

    @Test fun `daily summary after midnight targets the same day`() {
        val next = asLocal(nextDailySummaryAt(at(2026, 12, 9, 0, 5), zone))
        assertEquals(ZonedDateTime.of(2026, 12, 9, 21, 0, 0, 0, zone), next)
    }

    @Test fun `weekly summary targets the next monday morning`() {
        // 2026-12-08 is a Tuesday.
        val next = asLocal(nextWeeklySummaryAt(at(2026, 12, 8, 12, 0), zone))
        assertEquals(ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, zone), next)
    }

    @Test fun `weekly summary stays on monday before 09-00`() {
        val next = asLocal(nextWeeklySummaryAt(at(2026, 12, 14, 8, 30), zone))
        assertEquals(ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, zone), next)
    }

    @Test fun `weekly summary after monday 09-00 waits a full week`() {
        val next = asLocal(nextWeeklySummaryAt(at(2026, 12, 14, 9, 0), zone))
        assertEquals(ZonedDateTime.of(2026, 12, 21, 9, 0, 0, 0, zone), next)
    }
}
