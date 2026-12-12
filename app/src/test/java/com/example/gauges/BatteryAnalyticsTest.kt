package com.example.gauges

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class BatteryAnalyticsTest {

    @Test
    fun selectsChargePeakInActualChargingDirectionBeforeCalibration() {
        // Контроллер с отрицательным знаком тока на зарядке (−3 200 000 мкА),
        // и кратким всплеском разряда (+400 000 мкА) при включённом экране.
        val negPeak = ChargeMath.selectChargePeak(
            peakPosRaw = 400_000, peakPosMv = 3900,
            peakNegRaw = -3_200_000, peakNegMv = 4250,
            sign = -1,
        )
        assertEquals(-3_200_000 to 4250, negPeak)

        val posPeak = ChargeMath.selectChargePeak(
            peakPosRaw = 2400, peakPosMv = 4300,
            peakNegRaw = -350, peakNegMv = 3850,
            sign = 1,
        )
        assertEquals(2400 to 4300, posPeak)
    }

    @Test
    fun infersCurrentUnitFromObservedMagnitude() {
        assertEquals(1000, ChargeMath.inferUnit(calUnit = 0, maxAbsCur = 3_200_000))
        assertEquals(1, ChargeMath.inferUnit(calUnit = 0, maxAbsCur = 2_400))
        assertEquals(1, ChargeMath.inferUnit(calUnit = 1, maxAbsCur = 50_000))
    }

    @Test
    fun estimatesCapacityOnlyWithSufficientDeltaAndSaneBounds() {
        assertNull(ChargeMath.estimateCapacityMah(1000.0, 50, 79))     // < 30%
        assertNull(ChargeMath.estimateCapacityMah(-500.0, 20, 80))     // отрицательный Δcc
        assertNull(ChargeMath.estimateCapacityMah(Double.NaN, 20, 80)) // нет счётчика
        assertNull(ChargeMath.estimateCapacityMah(50.0, 20, 80))       // 83 мАч — ниже порога 300
        assertEquals(4800, ChargeMath.estimateCapacityMah(2400.0, 20, 70))
    }

    @Test
    fun computesChargeSpeedOnlyForMeaningfulCharges() {
        assertNull(ChargeMath.chargeSpeedPctPerHour(50, 55, 2.0))   // < 3 мин
        assertNull(ChargeMath.chargeSpeedPctPerHour(80, 80, 20.0))  // без прироста
        assertEquals(60.0, ChargeMath.chargeSpeedPctPerHour(20, 50, 30.0)!!, 0.01)
    }

    @Test
    fun rejectsThresholdHoldSessionsForCalibrationLikeZf8_2026_12_12() {
        // ZF8 13:28–15:10: Δ40 мАч, порог 91 из 102 мин → ложный ×2.09 на 0.44
        val decision = ChargeMath.evaluateCalibration(
            integRawHour = 2.09 * 40 * 1000, // мкА·ч, даёт k≈2.09 при unit=1000
            dccMah = 40.0,
            integShare = 0.95,
            holdRatio = 91.0 / 102.0,
            deltaPct = 1,
            durationMin = 102.0,
        )
        assertTrue(decision is CalibrationDecision.Reject)
        assertTrue((decision as CalibrationDecision.Reject).reason.contains("удержание порога"))
    }

    @Test
    fun acceptsHealthyChargeSessionForCalibration() {
        // Активная проводная зарядка без порога: ∫ ≈ 1.0 * unit * dcc
        val decision = ChargeMath.evaluateCalibration(
            integRawHour = 1.05 * 1000 * 900, // мкА·ч при dcc=900 → k≈1.05
            dccMah = 900.0,
            integShare = 0.92,
            holdRatio = 0.05,
            deltaPct = 35,
            durationMin = 45.0,
        )
        assertTrue(decision is CalibrationDecision.Accept)
        val ok = decision as CalibrationDecision.Accept
        assertEquals(1000, ok.unit)
        assertEquals(1, ok.sign)
        assertEquals(1.05, ok.k, 0.02)
    }

    @Test
    fun rejectsWrongSignMagnitudeAndSparseCurrentForCalibration() {
        assertTrue(
            ChargeMath.evaluateCalibration(1000.0, 20.0, 0.9, 0.0, 10, 20.0)
                is CalibrationDecision.Reject,
        )
        assertTrue(
            ChargeMath.evaluateCalibration(1000.0, 100.0, 0.5, 0.0, 10, 20.0)
                is CalibrationDecision.Reject,
        )
        assertTrue(
            ChargeMath.evaluateCalibration(0.0, 100.0, 0.9, 0.0, 10, 20.0)
                is CalibrationDecision.Reject,
        )
        // Выброс коэффициента
        assertTrue(
            ChargeMath.evaluateCalibration(1e9, 50.0, 0.9, 0.0, 20, 40.0)
                is CalibrationDecision.Reject,
        )
    }

    @Test
    fun detectsMilliampVsMicroampUnitsFromRatio() {
        val ma = ChargeMath.evaluateCalibration(
            integRawHour = 0.88 * 500, // мА·ч
            dccMah = 500.0,
            integShare = 0.9,
            holdRatio = 0.0,
            deltaPct = 20,
            durationMin = 40.0,
        ) as CalibrationDecision.Accept
        assertEquals(1, ma.unit)
        assertEquals(0.88, ma.k, 0.02)

        val ua = ChargeMath.evaluateCalibration(
            integRawHour = 0.95 * 1000 * 500,
            dccMah = 500.0,
            integShare = 0.9,
            holdRatio = 0.0,
            deltaPct = 20,
            durationMin = 40.0,
        ) as CalibrationDecision.Accept
        assertEquals(1000, ua.unit)
        assertEquals(0.95, ua.k, 0.02)
    }

    @Test
    fun deduplicatesEventSamplesWithoutDroppingRealTransitions() {
        val base = BatterySample(
            ts = 1_000_000L, el = 10_000L, up = 5_000L, ev = "bat",
            pct = 75, tempDc = 300, mv = 4000, plug = 0, st = 3,
            cur = -300, cc = 3_500_000, cyc = -1, scr = 0, dnd = 1,
        )
        assertTrue(BatteryAnalytics.shouldRecordSample(null, base))
        // Незначимое колебание температуры на 0.2°C через 2 минуты — пропускаем
        assertFalse(BatteryAnalytics.shouldRecordSample(base, base.copy(ts = base.ts + 120_000L, tempDc = 302)))
        // Сдвиг температуры на 0.5°C — записываем
        assertTrue(BatteryAnalytics.shouldRecordSample(base, base.copy(ts = base.ts + 60_000L, tempDc = 305)))
        // Смена процента — записываем
        assertTrue(BatteryAnalytics.shouldRecordSample(base, base.copy(ts = base.ts + 30_000L, pct = 74)))
        // Смена экрана — записываем
        assertTrue(BatteryAnalytics.shouldRecordSample(base, base.copy(ts = base.ts + 10_000L, ev = "scr_on", scr = 1)))
    }

    @Test
    fun detectsNightDrainAndDeepSleepAccurately() {
        val tz = TimeZone.getTimeZone("UTC")
        val cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 11, 23, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t0 = cal.timeInMillis
        val h = 3_600_000L
        // 8 часов ночью (23:00 -> 07:00), разряд 84% -> 80% (0.5 %/ч), 90% deep sleep
        val samples = listOf(
            BatterySample(t0, 0L, 0L, "scr_off", 84, 260, 4100, 0, 3, null, 4_200_000, -1, 0, 2),
            BatterySample(t0 + 4 * h, 4 * h, (0.4 * h).toLong(), "bat", 82, 235, 4080, 0, 3, null, 4_100_000, -1, 0, 2),
            BatterySample(t0 + 8 * h, 8 * h, (0.8 * h).toLong(), "scr_on", 80, 230, 4060, 0, 3, null, 4_000_000, -1, 0, 1),
        )
        val windows = BatteryAnalytics.detectNightDrain(samples, tz)
        assertEquals(1, windows.size)
        val w = windows.single()
        assertEquals(480, w.durationMin)
        assertEquals(4, w.pctDrop)
        assertEquals(0.5, w.drainPctPerHour, 0.01)
        assertEquals(200, w.mahDrop)
        assertEquals(0.9, w.deepSleepRatio!!, 0.01)
        assertEquals(23.0, w.tmin!!, 0.01)
        assertEquals(26.0, w.tmax!!, 0.01)
        assertEquals("Отлично", w.rating)
    }

    @Test
    fun rejectsShortOrPluggedIntervalsAsNightDrain() {
        val tz = TimeZone.getTimeZone("UTC")
        val cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 11, 23, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t0 = cal.timeInMillis
        val h = 3_600_000L
        val shortWindow = listOf(
            BatterySample(t0, 0L, 0L, "scr_off", 80, 250, 4050, 0, 3, null, null, -1, 0, 2),
            BatterySample(t0 + 2 * h, 2 * h, 60_000L, "scr_on", 79, 240, 4040, 0, 3, null, null, -1, 0, 1),
        )
        assertTrue(BatteryAnalytics.detectNightDrain(shortWindow, tz).isEmpty())

        val pluggedNight = listOf(
            BatterySample(t0, 0L, 0L, "bat", 50, 280, 4000, 1, 2, null, null, -1, 0, 2),
            BatterySample(t0 + 7 * h, 7 * h, 60_000L, "bat", 100, 250, 4350, 1, 5, null, null, -1, 0, 2),
        )
        assertTrue(BatteryAnalytics.detectNightDrain(pluggedNight, tz).isEmpty())
    }

    @Test
    fun healthAssessmentRefusesToGuessCapacityWithFewerThanThreeCharges() {
        val twoCharges = listOf(
            charge(start = 1_000L, pct0 = 20, pct1 = 80, mah = 2700, capEst = 4500),
            charge(start = 2_000L, pct0 = 25, pct1 = 85, mah = 2760, capEst = 4600),
        )
        val health = BatteryAnalytics.assessHealth(
            allCharges = twoCharges,
            windowCharges = twoCharges,
            measuredHardwareCycles = null,
            designCapacityMah = 5000,
        )
        assertEquals(Confidence.INSUFFICIENT, health.confidence)
        assertNull(health.estimatedCapacityMah)
        assertNull(health.sohPct)
        assertNull(health.measuredHardwareCycles)
        assertEquals(1.2, health.equivalentCyclesInWindow, 0.01)
    }

    @Test
    fun healthAssessmentComputesMedianSohAndTrendWithEnoughData() {
        val charges = listOf(
            charge(start = 1_000L, pct0 = 20, pct1 = 80, mah = 2820, capEst = 4700, cyc = 120),
            charge(start = 2_000L, pct0 = 15, pct1 = 85, mah = 3290, capEst = 4700, cyc = 121),
            charge(start = 3_000L, pct0 = 20, pct1 = 80, mah = 2790, capEst = 4650, cyc = 122),
            charge(start = 4_000L, pct0 = 20, pct1 = 80, mah = 2760, capEst = 4600, cyc = 123),
            charge(start = 5_000L, pct0 = 20, pct1 = 80, mah = 2748, capEst = 4580, cyc = 124),
            charge(start = 6_000L, pct0 = 20, pct1 = 80, mah = 2760, capEst = 4600, cyc = 125),
        )
        val health = BatteryAnalytics.assessHealth(
            allCharges = charges,
            windowCharges = charges,
            measuredHardwareCycles = 125,
            designCapacityMah = 5000,
        )
        assertEquals(125, health.measuredHardwareCycles)
        assertEquals(Confidence.HIGH, health.confidence)
        assertEquals(4625, health.estimatedCapacityMah)
        assertNotNull(health.sohPct)
        assertEquals(92.5, health.sohPct!!, 0.2)
        assertTrue(health.trendMahPerCharge!! < 0.0)
    }

    @Test
    fun buildsWeeklyReportWithBucketsDischargeAndThermalMetrics() {
        val tz = TimeZone.getTimeZone("UTC")
        val now = 1_797_000_000_000L
        val h = 3_600_000L
        val samples = listOf(
            BatterySample(now - 6 * h, 0L, 0L, "scr_on", 80, 390, 4050, 0, 3, null, null, -1, 1, 1),
            BatterySample(now - 5 * h, h, h, "scr_off", 70, 360, 3950, 0, 3, null, null, -1, 0, 1),
            BatterySample(now - 3 * h, 3 * h, h + 12 * 60_000L, "bat", 68, 280, 3920, 0, 3, null, null, -1, 0, 1),
        )
        val charges = listOf(
            charge(start = now - 20 * h, pct0 = 20, pct1 = 80, mah = 2800, capEst = 4667, avgW = 18.5, peakW = 24.0, peakA = 5.4, care = 92),
        )
        val report = BatteryAnalytics.buildReport(
            period = ReportPeriod.WEEK,
            nowMs = now,
            allSamples = samples,
            allCharges = charges,
            measuredHardwareCycles = null,
            designCapacityMah = null,
            timeZone = tz,
        )
        assertEquals(7, report.buckets.size)
        assertEquals(1, report.chargeCount)
        assertEquals(2800, report.totalChargedMah)
        assertEquals(0.6, report.equivalentCycles, 0.01)
        assertEquals(18.5, report.avgPowerW!!, 0.01)
        assertEquals(24.0, report.peakPowerW!!, 0.01)
        assertEquals(10.0, report.screenOnDrainPctPerHour!!, 0.01)
        assertEquals(1.0, report.screenOffDrainPctPerHour!!, 0.01)
        assertEquals(0.9, report.deepSleepRatio!!, 0.01)
        assertEquals(92.0, report.avgCareScore!!, 0.01)
    }

    private fun charge(
        start: Long,
        pct0: Int,
        pct1: Int,
        mah: Int?,
        capEst: Int?,
        avgW: Double = 15.0,
        peakW: Double = 20.0,
        peakA: Double = 4.5,
        care: Int = 95,
        cyc: Int = -1,
    ) = ChargeRecord(
        start = start,
        end = start + 60 * 60_000L,
        durationMin = 60,
        pct0 = pct0,
        pct1 = pct1,
        pctMax = pct1,
        mah = mah,
        type = "провод (сеть)",
        avgW = avgW,
        peakW = peakW,
        peakA = peakA,
        speedPctPerHour = (pct1 - pct0).toDouble(),
        tmin = 28.0,
        tmax = 34.0,
        hold = "",
        care = care,
        calText = "мкА ×1.25",
        calKnown = true,
        capEst = capEst,
        cyc = cyc,
        ver = "0.44",
    )
}
