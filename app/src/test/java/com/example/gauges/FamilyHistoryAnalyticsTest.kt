package com.example.gauges

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class FamilyHistoryAnalyticsTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun ts(year: Int, month: Int, day: Int, hour: Int, min: Int = 0): Long {
        return Calendar.getInstance(utc).apply {
            set(year, month - 1, day, hour, min, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun sample(t: Long, pct: Int, tempDc: Int? = 285, plug: Int = 0) = BatterySample(
        ts = t, el = 0L, up = 0L, ev = "bat", pct = pct,
        tempDc = tempDc, mv = 4000, plug = plug, st = if (plug > 0) 2 else 3,
        cur = null, cc = null, cyc = null, scr = 0, dnd = 0,
    )

    private fun charge(start: Long, end: Long, pct0: Int, pct1: Int, mah: Int) = ChargeRecord(
        start = start, end = end, durationMin = ((end - start) / 60_000L).toInt(),
        pct0 = pct0, pct1 = pct1, pctMax = pct1, mah = mah, type = "провод (сеть)",
        avgW = 18.5, peakW = 24.0, peakA = 4.2, speedPctPerHour = 45.0,
        tmin = 27.0, tmax = 34.5, hold = "", care = 88, calText = "мА ×0,88",
        calKnown = true, capEst = 4700, cyc = -1, ver = "0.50", dev = "S23U", owner = "Катя",
    )

    @Test
    fun dailySeriesBucketsPreserveMultipleDaysAndFilterByArbitraryRange() {
        val samples = listOf(
            sample(ts(2026, 12, 10, 9, 0), 80, 270),
            sample(ts(2026, 12, 10, 18, 0), 55, 310),
            sample(ts(2026, 12, 14, 10, 0), 90, 290),
            sample(ts(2026, 12, 14, 21, 0), 42, 335),
            sample(ts(2026, 12, 18, 8, 0), 76, 260),
            sample(ts(2026, 12, 18, 20, 0), 35, 305),
        )

        val buckets = AnalyticsSync.buildDailySeriesBuckets(samples, maxPointsPerDay = 24, timeZone = utc)
        // Each day is stored under its own key (no 24h overwrite)
        assertEquals(setOf("2026-12-10", "2026-12-14", "2026-12-18"), buckets.keys)

        // Query arbitrary range Dec 12..Dec 16 -> only Dec 14 points returned
        val from = ts(2026, 12, 12, 0, 0)
        val to = ts(2026, 12, 16, 23, 59)
        val filtered = AnalyticsSync.parseDailySamplesFromBuckets(buckets, from, to)
        assertEquals(2, filtered.size)
        assertEquals(90, filtered[0].pct)
        assertEquals(42, filtered[1].pct)
        assertEquals(29.0, filtered[0].tempC!!, 0.1)
        assertEquals(33.5, filtered[1].tempC!!, 0.1)
    }

    @Test
    fun offlineFamilyHistoryReportUsesSavedDaysNightsAndChargesForCustomRange() {
        val buckets = AnalyticsSync.buildDailySeriesBuckets(
            listOf(
                sample(ts(2026, 12, 11, 8, 0), 84, 280),
                sample(ts(2026, 12, 11, 20, 0), 48, 320),
                sample(ts(2026, 12, 15, 9, 0), 92, 275),
                sample(ts(2026, 12, 15, 22, 0), 50, 315),
                sample(ts(2026, 12, 19, 10, 0), 70, 290),
            ),
            timeZone = utc,
        )
        val nightsRaw = mapOf(
            "n1" to mapOf(
                "start" to ts(2026, 12, 14, 23, 0),
                "end" to ts(2026, 12, 15, 7, 0),
                "min" to 480, "pct0" to 78, "pct1" to 74, "rate" to 0.50,
                "mahDrop" to 190, "deepSleep" to 0.82, "rating" to "норма",
                "tmin" to 23.0, "tmax" to 25.0,
            ),
            "n_outside" to mapOf(
                "start" to ts(2026, 12, 18, 23, 0),
                "end" to ts(2026, 12, 19, 7, 0),
                "min" to 480, "pct0" to 80, "pct1" to 72, "rate" to 1.00,
                "rating" to "повышенный",
            ),
        )
        val charges = listOf(
            charge(ts(2026, 12, 10, 12, 0), ts(2026, 12, 10, 13, 0), 20, 80, 2800),
            charge(ts(2026, 12, 15, 7, 30), ts(2026, 12, 15, 8, 30), 40, 92, 2450),
            charge(ts(2026, 12, 19, 11, 0), ts(2026, 12, 19, 12, 0), 30, 85, 2600),
        )

        val from = ts(2026, 12, 14, 0, 0)
        val to = ts(2026, 12, 16, 23, 59)
        val remoteSamples = AnalyticsSync.parseDailySamplesFromBuckets(buckets, from, to)
        val remoteNights = AnalyticsSync.parseNightsFromMap(nightsRaw, from, to)

        val report = BatteryAnalytics.buildReportForRange(
            fromMs = from,
            toMs = to,
            allSamples = remoteSamples,
            allCharges = charges,
            precomputedNights = remoteNights,
            timeZone = utc,
        )

        assertEquals(1, report.chargeCount)
        assertEquals(2450, report.totalChargedMah)
        assertEquals(2, report.sampleCount)
        assertEquals(1, report.nightWindows.size)
        assertEquals(0.50, report.avgNightDrainPctPerHour!!, 1e-4)
        assertEquals(3, report.buckets.size)
        assertNotNull(report.minTempC)
        assertNotNull(report.maxTempC)
    }

    @Test
    fun familyDeviceDisplayTitleDistinguishesOwnerAndPreservesSheetsSchema() {
        val caps = AnalyticsSync.capabilitiesFor("phone", true, true, false, true, true, false)
        val katyaS23 = AnalyticsSync.RemoteDevice(
            key = "id_katya_s23u", name = "S23U", label = "S23U", owner = "Катя",
            kind = "phone", form = "", model = "SM-S918B", appVer = "0.50", cal = "мА ×0,88",
            caps = caps, lastSyncAt = 1_797_600_000_000L, updatedAt = 1_797_600_000_000L,
            ownerUid = "uidKatya", isFamily = true,
        )
        val ownS23 = katyaS23.copy(key = "id_nick_s23u", owner = "Ник", ownerUid = null, isFamily = false)

        assertEquals("S23U · Катя", katyaS23.displayTitle)
        assertEquals("S23U", ownS23.displayTitle)
        assertFalse(katyaS23.selectionId == ownS23.selectionId)

        // Verify Sheet summary contract remains intact (21 columns)
        val emptyReport = BatteryAnalytics.buildReportForRange(
            fromMs = ts(2026, 12, 14, 0, 0),
            toMs = ts(2026, 12, 15, 0, 0),
            allSamples = emptyList(),
            allCharges = emptyList(),
            timeZone = utc,
        )
        assertEquals(21, Sheet.summaryValues("S23U", "Катя", emptyReport, ts(2026, 12, 15, 0, 0)).size)
        assertTrue(Sheet.literalLabel("=CMD").startsWith("'"))
    }

    @Test
    fun customRangeSummaryIsIsolatedFromStandardSummariesAndLabeledByDates() {
        val from = ts(2026, 12, 10, 0, 0)
        val to = ts(2026, 12, 18, 23, 59)
        val customReport = BatteryAnalytics.buildReportForRange(
            fromMs = from,
            toMs = to,
            period = ReportPeriod.WEEK,
            allSamples = emptyList(),
            allCharges = emptyList(),
            timeZone = utc,
            isCustomRange = true,
        )
        val standardReport = BatteryAnalytics.buildReport(
            period = ReportPeriod.WEEK,
            nowMs = to,
            allSamples = emptyList(),
            allCharges = emptyList(),
            timeZone = utc,
        )

        // Firebase isolation: custom range writes to customSummaries/custom_..., never summaries/week
        assertEquals("customSummaries" to "custom_2026-12-10_2026-12-18", AnalyticsSync.summaryNodePath(customReport, utc))
        assertEquals("summaries" to "week", AnalyticsSync.summaryNodePath(standardReport, utc))

        val customPayload = AnalyticsSync.buildSummaryPayload(customReport, utc)
        assertEquals("CUSTOM", customPayload["period"])
        assertEquals("10.12.26–18.12.26", customPayload["periodLabel"])
        assertEquals(true, customPayload["isCustomRange"])

        val standardPayload = AnalyticsSync.buildSummaryPayload(standardReport, utc)
        assertEquals("WEEK", standardPayload["period"])
        assertEquals("Неделя", standardPayload["periodLabel"])
        assertEquals(false, standardPayload["isCustomRange"])

        // UI / CSV / Sheet labels use actual date range for custom reports
        assertEquals("10.12.26–18.12.26", customReport.periodLabel(utc))
        assertEquals("report_custom_2026-12-10_2026-12-18_ZF8_2026-12-21_14-00.csv",
            Reports.reportCsvFileName("ZF8", customReport, "2026-12-21_14-00", utc))
        assertTrue(Reports.reportCsvHeader("ZF8", customReport, utc).contains("период: 10.12.26–18.12.26"))
        assertEquals("10.12.26–18.12.26", Sheet.summaryValues("ZF8", "Ник", customReport, to, utc)[3])

        // Standard report keeps exact DAY/WEEK/MONTH labels and filenames
        assertEquals("Неделя", standardReport.periodLabel(utc))
        assertEquals("report_week_ZF8_2026-12-21_14-00.csv",
            Reports.reportCsvFileName("ZF8", standardReport, "2026-12-21_14-00", utc))
        assertTrue(Reports.reportCsvHeader("ZF8", standardReport, utc).contains("период: Неделя"))
        assertEquals("Неделя", Sheet.summaryValues("ZF8", "Ник", standardReport, to, utc)[3])
    }
}
