package com.example.gauges

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineAlertsTest {

    private fun night(ts: Long, rate: Double) = BaselineAlerts.Observation(ts = ts, nightDrainPctPerHour = rate)
    private fun cap(ts: Long, mah: Int) = BaselineAlerts.Observation(ts = ts, capEstMah = mah)

    @Test
    fun medianAndMadAreRobust() {
        val values = listOf(1.0, 1.1, 1.0, 0.9, 1.05, 10.0) // выброс 10
        val med = BaselineAlerts.median(values)!!
        assertEquals(1.025, med, 0.05)
        val m = BaselineAlerts.mad(values, med)!!
        assertTrue(m < 1.0)
    }

    @Test
    fun longTermBaselineIgnoresDegradedTailForCapacity() {
        val healthy = (1..8).map { cap(it * 86_400_000L, 4800 + it) }
        val degraded = (9..12).map { cap(it * 86_400_000L, 3500) }
        val base = BaselineAlerts.buildLongTerm(healthy + degraded)
        assertTrue(base.capN >= BaselineAlerts.MIN_CAP_SAMPLES_LONG)
        assertNotNull(base.capMedian)
        // Эталон из верхней доли — не должен сползти к 3500
        assertTrue(base.capMedian!! > 4000)
    }

    @Test
    fun singleBadNightDoesNotAlertWithoutStreak() {
        val history = (1..10).map { night(it * 86_400_000L, 0.8) }
        val latest = night(11 * 86_400_000L, 3.5)
        val eval = BaselineAlerts.evaluate(history, latest, recentWorseCount = emptyMap())
        assertTrue(eval.alerts.none { it.kind == BaselineAlerts.Kind.NIGHT_DRAIN })
    }

    @Test
    fun sustainedNightDrainAlertsWithStreak() {
        // Небольшой разброс эталона → ненулевой MAD; latest заметно хуже.
        val history = listOf(0.70, 0.75, 0.80, 0.78, 0.82, 0.74, 0.81, 0.79, 0.76, 0.80)
            .mapIndexed { i, r -> night((i + 1) * 86_400_000L, r) }
        val latest = night(11 * 86_400_000L, 2.4)
        val eval = BaselineAlerts.evaluate(
            history, latest,
            recentWorseCount = mapOf(BaselineAlerts.Kind.NIGHT_DRAIN to BaselineAlerts.MIN_WORSEN_STREAK - 1),
        )
        assertTrue(
            "alerts=${eval.alerts.map { it.kind to it.level }} skip=${eval.skippedReason}",
            eval.alerts.any { it.kind == BaselineAlerts.Kind.NIGHT_DRAIN && it.level >= BaselineAlerts.Level.WATCH },
        )
        val a = eval.alerts.first { it.kind == BaselineAlerts.Kind.NIGHT_DRAIN }
        assertTrue(a.comparedTo.contains("медиана"))
        assertTrue(a.actions.isNotEmpty())
        assertTrue(a.deviation.contains("robust z"))
    }

    @Test
    fun criticalChargeTempIgnoresBaseline() {
        val history = (1..3).map { BaselineAlerts.Observation(ts = it * 1000L) }
        val latest = BaselineAlerts.Observation(ts = 4000L, chargeTempMaxC = 46.0)
        val eval = BaselineAlerts.evaluate(history, latest)
        assertTrue(eval.alerts.any { it.kind == BaselineAlerts.Kind.TEMP_CHARGE && it.level == BaselineAlerts.Level.CRITICAL })
    }

    @Test
    fun conditionShiftSuppressesDegradationVerdict() {
        val history = (1..10).map { night(it * 86_400_000L, 0.8) }
        val latest = night(11 * 86_400_000L, 3.5).copy(androidChanged = true)
        val eval = BaselineAlerts.evaluate(
            history, latest,
            recentWorseCount = mapOf(BaselineAlerts.Kind.NIGHT_DRAIN to 5),
        )
        assertEquals("condition_shift", eval.skippedReason)
        assertTrue(eval.alerts.any { it.kind == BaselineAlerts.Kind.CONDITION_SHIFT })
        assertFalse(eval.alerts.any { it.kind == BaselineAlerts.Kind.NIGHT_DRAIN })
    }

    @Test
    fun cooldownDedupsSameFingerprint() {
        val history = listOf(0.70, 0.75, 0.80, 0.78, 0.82, 0.74, 0.81, 0.79, 0.76, 0.80)
            .mapIndexed { i, r -> night((i + 1) * 86_400_000L, r) }
        val latest = night(11 * 86_400_000L, 2.4)
        val first = BaselineAlerts.evaluate(
            history, latest,
            recentWorseCount = mapOf(BaselineAlerts.Kind.NIGHT_DRAIN to 3),
        )
        val nightAlerts = first.alerts.filter { it.kind == BaselineAlerts.Kind.NIGHT_DRAIN }
        assertTrue(nightAlerts.isNotEmpty())
        val fp = nightAlerts.first().fingerprint
        val second = BaselineAlerts.evaluate(
            history, latest,
            recentWorseCount = mapOf(BaselineAlerts.Kind.NIGHT_DRAIN to 3),
            lastAlertAt = mapOf(fp to latest.ts),
            now = latest.ts + 60_000L,
        )
        assertTrue(second.alerts.none { it.kind == BaselineAlerts.Kind.NIGHT_DRAIN })
    }

    @Test
    fun ewmaMovesTowardNewValue() {
        val a = BaselineAlerts.ewma(null, 1.0)
        assertEquals(1.0, a, 0.0)
        val b = BaselineAlerts.ewma(1.0, 2.0, alpha = 0.2)
        assertEquals(1.2, b, 1e-9)
    }

    @Test
    fun insufficientBaselineNoted() {
        val history = listOf(night(1_000L, 0.8), night(2_000L, 0.9))
        val latest = night(3_000L, 1.0)
        val eval = BaselineAlerts.evaluate(history, latest)
        assertEquals("insufficient_baseline", eval.skippedReason)
    }

    @Test
    fun observationsMergeChargesAndNights() {
        val nights = listOf(
            NightDrainWindow(
                startTs = 0, endTs = 8 * 3_600_000L, durationMin = 480,
                pct0 = 80, pct1 = 74, pctDrop = 6, drainPctPerHour = 0.75,
                mahDrop = null, deepSleepRatio = 0.9, screenOnRatio = 0.01, dndRatio = 0.8,
                tmin = 28.0, tmax = 30.0, rating = "Норма",
            ),
        )
        val charges = listOf(
            ChargeRecord(
                start = 10 * 3_600_000L, end = 11 * 3_600_000L, durationMin = 60,
                pct0 = 20, pct1 = 80, pctMax = 80, mah = 2000, type = "USB",
                avgW = 10.0, peakW = 15.0, peakA = 2.0, speedPctPerHour = 60.0,
                tmin = 30.0, tmax = 36.0, hold = "", care = 90, calText = "×1",
                calKnown = true, capEst = 4800, cyc = 100, ver = "0.46",
            ),
        )
        val obs = AnalyticsSync.buildObservations(charges, nights)
        assertTrue(obs.size >= 1)
        assertNotNull(obs.first().nightDrainPctPerHour ?: obs.last().capEstMah)
    }
}
