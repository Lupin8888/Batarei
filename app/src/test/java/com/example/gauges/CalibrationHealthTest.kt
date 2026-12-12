package com.example.gauges

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationHealthTest {

    @Test
    fun holdGateRejectsZf8StyleSession() {
        val ok = CalibrationHealth.verifyHoldGate(
            holdRatio = 91.0 / 102.0,
            integRawHour = 2.09 * 40 * 1000,
            dccMah = 40.0,
            integShare = 0.95,
            deltaPct = 1,
            durationMin = 102.0,
        )
        assertTrue(ok) // gate must Reject → verifyHoldGate returns true when reject expected
        val decision = ChargeMath.evaluateCalibration(
            integRawHour = 2.09 * 40 * 1000,
            dccMah = 40.0,
            integShare = 0.95,
            holdRatio = 91.0 / 102.0,
            deltaPct = 1,
            durationMin = 102.0,
        )
        assertTrue(decision is CalibrationDecision.Reject)
    }

    @Test
    fun holdGateAllowsCleanCharge() {
        assertTrue(
            CalibrationHealth.verifyHoldGate(
                holdRatio = 0.05,
                integRawHour = 1.05 * 1000 * 900,
                dccMah = 900.0,
                integShare = 0.92,
                deltaPct = 35,
                durationMin = 45.0,
            ),
        )
        val decision = ChargeMath.evaluateCalibration(
            integRawHour = 1.05 * 1000 * 900,
            dccMah = 900.0,
            integShare = 0.92,
            holdRatio = 0.05,
            deltaPct = 35,
            durationMin = 45.0,
        )
        assertTrue(decision is CalibrationDecision.Accept)
    }

    @Test
    fun sessionInsufficientUntilTargetsMet() {
        val p = CalibrationHealth.sessionProgress(
            active = true,
            startedAt = 0L,
            pct0 = 20,
            pctNow = 35,
            cc0 = 1_000_000,
            ccNow = 1_100_000, // +100 мАч
            holdMs = 0L,
            integMs = 50L * 60_000L,
            now = 60L * 60_000L,
        )
        assertFalse(p.sufficient)
        assertTrue(p.blockers.any { it.contains("30%") || it.contains("Прирост") })
    }

    @Test
    fun sessionSufficientWhenTargetsMetWithoutHold() {
        val p = CalibrationHealth.sessionProgress(
            active = true,
            startedAt = 0L,
            pct0 = 20,
            pctNow = 55,
            cc0 = 1_000_000,
            ccNow = 1_500_000, // +500 мАч
            holdMs = 2L * 60_000L,
            integMs = 50L * 60_000L,
            now = 55L * 60_000L,
        )
        assertTrue(p.sufficient)
        assertTrue(p.blockers.isEmpty())
    }

    @Test
    fun analyzeFlagsWildPowerAndMissingSoh() {
        val charges = listOf(
            ChargeRecord(
                start = 0, end = 3_600_000, durationMin = 60,
                pct0 = 40, pct1 = 50, pctMax = 50, mah = 200, type = "USB",
                avgW = 500.0, peakW = 800.0, peakA = 2.0, speedPctPerHour = 10.0,
                tmin = 30.0, tmax = 35.0, hold = "", care = 80, calText = "не откалиброван",
                calKnown = false, capEst = null, cyc = -1, ver = "0.46",
            ),
        )
        val report = CalibrationHealth.analyze(
            samples = emptyList(),
            charges = charges,
            cal = Charges.Cal(0, 1, emptyList(), 0, ""),
            androidFingerprint = "fp",
            designCapacityMah = null,
            model = "SM-F946B",
        )
        assertTrue(report.findings.any { it.id == "pwr" && it.severity == CalibrationHealth.Severity.BAD })
        assertFalse(report.sohReady)
        assertTrue(report.measurementPlan.isNotEmpty())
        assertTrue(report.findings.any { it.id == "model" })
    }

    @Test
    fun measurementPlanEmptyWhenHealthy() {
        val plan = CalibrationHealth.measurementPlan(
            cal = Charges.Cal(1000, -1, listOf(1.0, 1.02, 0.98, 1.01), 0, "fp"),
            sohReady = true,
            hasCurrent = true,
            hasCc = true,
            holdHeavy = false,
            designCapacityMah = 4800,
        )
        assertEquals(1, plan.size)
        assertTrue(plan.first().contains("не требуется"))
    }

    @Test
    fun stuckZeroCurrentOnChargerDetected() {
        val base = 1_000_000L
        val samples = (0 until 8).map { i ->
            BatterySample(
                ts = base + i * 120_000L, el = 0, up = 0, ev = "tick",
                pct = 50, tempDc = 300, mv = 4000, plug = 1, st = 2,
                cur = 0, cc = 1_000_000, cyc = null, scr = 0, dnd = 0,
            )
        }
        val report = CalibrationHealth.analyze(
            samples, emptyList(),
            Charges.Cal(0, 1, emptyList(), 0, ""),
            "fp", null, "Pixel 8",
        )
        assertTrue(report.findings.any { it.id == "stuck-cur" && it.severity == CalibrationHealth.Severity.BAD })
    }
}
