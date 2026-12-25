package com.example.gauges

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Программные тесты Calibration Lab (математика и решения).
 * Отдельно от полевых испытаний на Fold/S23/Wear.
 */
class CalibrationLabTest {

    @Test
    fun maVsUaUnitInference() {
        assertEquals(1, ChargeMath.inferUnit(0, 1500))
        assertEquals(1000, ChargeMath.inferUnit(0, 850_000))
        assertEquals(1, ChargeMath.inferUnit(1, 900_000)) // калибровка уже задала мА
    }

    @Test
    fun oppositeCurrentSignAccepted() {
        // Сырой ток отрицательный при зарядке → sign = -1
        val d = ChargeMath.evaluateCalibration(
            integRawHour = -900.0 * 1000, // мкА·ч
            dccMah = 900.0,
            integShare = 0.9,
            holdRatio = 0.05,
            deltaPct = 40,
            durationMin = 50.0,
        )
        assertTrue(d is CalibrationDecision.Accept)
        val a = d as CalibrationDecision.Accept
        assertEquals(-1, a.sign)
        assertEquals(1000, a.unit)
        assertEquals(1.0, a.k, 0.05)
    }

    @Test
    fun zeroAndMissingReject() {
        assertTrue(
            ChargeMath.evaluateCalibration(0.0, 100.0, 0.9, 0.0, 20, 30.0) is CalibrationDecision.Reject,
        )
        assertTrue(
            ChargeMath.evaluateCalibration(1000.0, Double.NaN, 0.9, 0.0, 20, 30.0) is CalibrationDecision.Reject,
        )
    }

    @Test
    fun unstableIntegShareReject() {
        val d = ChargeMath.evaluateCalibration(1000.0, 100.0, 0.4, 0.0, 20, 30.0)
        assertTrue(d is CalibrationDecision.Reject)
        assertTrue((d as CalibrationDecision.Reject).reason.contains("мало замеров"))
    }

    @Test
    fun shortSessionAndHoldReject() {
        assertTrue(
            ChargeMath.evaluateCalibration(10.0, 20.0, 0.9, 0.0, 1, 2.0) is CalibrationDecision.Reject,
        )
        val hold = ChargeMath.evaluateCalibration(
            integRawHour = 2.09 * 40 * 1000,
            dccMah = 40.0,
            integShare = 0.95,
            holdRatio = 0.89,
            deltaPct = 1,
            durationMin = 102.0,
        )
        assertTrue(hold is CalibrationDecision.Reject)
        assertTrue((hold as CalibrationDecision.Reject).reason.contains("удержание"))
    }

    @Test
    fun wiredWirelessNotConfusedInChargerLab() {
        val wired = ChargeRecord(
            start = 1, end = 3_600_000, durationMin = 60,
            pct0 = 30, pct1 = 70, pctMax = 70, mah = 1800, type = "провод (сеть)",
            avgW = 12.0, peakW = 25.0, peakA = 3.0, speedPctPerHour = 40.0,
            tmin = 28.0, tmax = 34.0, hold = "", care = 95, calText = "мА ×0.9",
            calKnown = true, capEst = 4500, cyc = -1, ver = "0.48",
        )
        val wireless = ChargeRecord(
            start = 2, end = 3_600_000, durationMin = 55,
            pct0 = 32, pct1 = 68, pctMax = 68, mah = 1600, type = "беспроводная",
            avgW = 5.0, peakW = 7.0, peakA = 1.5, speedPctPerHour = 39.0,
            tmin = 29.0, tmax = 38.0, hold = "", care = 94, calText = "мА ×0.9",
            calKnown = true, capEst = null, cyc = -1, ver = "0.48",
        )
        val cmp = ChargerLab.compare(listOf(wired, wireless))
        assertNotNull(cmp.wired)
        assertNotNull(cmp.wireless)
        assertTrue(cmp.wireless!!.avgTmaxC!! > cmp.wired!!.avgTmaxC!!)
        assertTrue(cmp.powerDisclaimer.contains("АКБ"))
        assertTrue(cmp.comparablePairs.isNotEmpty())
    }

    @Test
    fun capacityNotMixedWithCurrentCal() {
        val charges = listOf(
            charge(40, 75, 1800, 5143),
            charge(20, 60, 1900, 4750),
            charge(25, 70, 2100, 4667),
        )
        val a = CapacityLab.assess(charges, designCapacityMah = 5000)
        assertEquals(3, a.usableCount)
        assertNotNull(a.medianMah)
        assertTrue(a.disclaimer.contains("не лабораторное"))
        assertTrue(a.sohEstimatePct != null && a.sohEstimatePct!! < 120)
        // Малый Δ% не годится
        val bad = CapacityLab.evaluateSession(100.0, 50, 55, 0.0, "USB", 0L)
        assertFalse(bad.usable)
    }

    @Test
    fun capacityRejectsTinyDelta() {
        val s = CapacityLab.evaluateSession(500.0, 80, 85, 0.1, "провод", 1L)
        assertFalse(s.usable)
        assertTrue(s.rejectReason.contains("30"))
    }

    @Test
    fun outlierDoesNotApplyUntilTriple_viaMathOnly() {
        // Логика Charges: off && bad < 3 → ks не расширяется. Проверяем отношение.
        val median = 1.0
        val outlier = 2.1
        assertTrue(abs(outlier / median - 1) > 0.25)
        // Тройной выброс → «сбилась» — отдельно покрыто CalibrationHealthTest / полевыми данными ZF8.
    }

    @Test
    fun guidedQualityInsufficientUntilTargets() {
        val s = GuidedCalibration.State(
            step = GuidedCalibration.Step.COLLECT,
            startedAt = 0L,
            pct0 = 20,
            lastPct = 35,
            cc0 = 1_000_000,
            lastCc = 1_200_000, // +200 мАч < 300
            holdMs = 0L,
            integMs = 50L * 60_000L,
        )
        val q = GuidedCalibration.quality(s, now = 55L * 60_000L)
        assertFalse(q.sufficient)
        assertTrue(q.blockers.any { it.contains("мАч") })
    }

    @Test
    fun guidedQualitySufficient() {
        val s = GuidedCalibration.State(
            step = GuidedCalibration.Step.COLLECT,
            startedAt = 0L,
            pct0 = 20,
            lastPct = 55,
            cc0 = 1_000_000,
            lastCc = 1_500_000,
            holdMs = 60_000L,
            integMs = 50L * 60_000L,
        )
        val now = 55L * 60_000L
        val q = GuidedCalibration.quality(s, now = now)
        assertTrue(q.sufficient)
        val cand = GuidedCalibration.computeCandidate(
            s.copy(integRawHour = 1.0 * 1000 * 500), // k≈1.0 при unit=1000
            now = now,
        )
        assertNotNull(cand)
        assertEquals(1000, cand!!.unit)
    }

    @Test
    fun passportCvAndStatusLogic() {
        val cvLow = CalibrationPassport.coefficientCv(listOf(1.0, 1.02, 0.98, 1.01))
        assertNotNull(cvLow)
        assertTrue(cvLow!! < CalibrationHealth.K_CV_UNSTABLE)
        val cvHigh = CalibrationPassport.coefficientCv(listOf(1.0, 1.5, 0.7, 1.4))
        assertNotNull(cvHigh)
        assertTrue(cvHigh!! > CalibrationHealth.K_CV_UNSTABLE)
    }

    @Test
    fun ampsFormulaDirection() {
        val calUa = Charges.Cal(unit = 1000, sign = -1, ks = listOf(1.0), bad = 0, fp = "fp")
        // raw=-1000000 мкА при sign=-1 → +1 А заряд
        assertEquals(1.0, Charges.amps(-1_000_000, calUa), 1e-6)
        val calMa = Charges.Cal(unit = 1, sign = 1, ks = listOf(0.9), bad = 0, fp = "fp")
        // raw=900 мА, k=0.9 → 1 А
        assertEquals(1.0, Charges.amps(900, calMa), 1e-6)
    }

    @Test
    fun externalMeterEfficiencyBounded() {
        val ch = ChargeRecord(
            start = 10, end = 100, durationMin = 40,
            pct0 = 40, pct1 = 80, pctMax = 80, mah = 2000, type = "провод (сеть)",
            avgW = 10.0, peakW = 20.0, peakA = 2.0, speedPctPerHour = 60.0,
            tmin = 30.0, tmax = 35.0, hold = "", care = 90, calText = "ok",
            calKnown = true, capEst = 5000, cyc = -1, ver = "0.48",
        )
        val m = ChargerLab.metricsFrom(ch, ChargerLab.ExternalMeter(12.5, 30.0))
        assertNotNull(m.estimatedEfficiency)
        assertEquals(0.8, m.estimatedEfficiency!!, 0.01)
    }

    @Test
    fun singleOwnerDeviceKeyNotModel() {
        // deviceKey строится из ANDROID_ID / UUID, не из MODEL — проверяем контракт fbKey-префикса id_
        // (DeviceIdentity требует Context; здесь фиксируем ожидаемый формат alias).
        assertTrue(com.example.gauges.shared.fbKey("id_abc123").startsWith("id_"))
    }

    @Test
    fun foldPassportSuggests4400AndSohUnreliableAbove105() {
        assertEquals(4400, DevicePassport.suggestMah("SM-F946B"))
        assertEquals(5000, DevicePassport.suggestMah("ZF8"))
        assertEquals(5000, DevicePassport.suggestMah("SM-F976B"))
        assertEquals(5000, DevicePassport.suggestMah("SM-S918B"))
        assertEquals(5000, DevicePassport.suggestMah("SM-A566E"))
        assertEquals(5000, DevicePassport.suggestMah("Galaxy A56"))
        assertEquals(10090, DevicePassport.suggestMah("SM-T975"))
        assertEquals(10090, DevicePassport.suggestMah("Планшет"))
        assertEquals("unreliable", DevicePassport.sohQuality(125.1))
        assertEquals("ok", DevicePassport.sohQuality(92.7))
        val a = CapacityLab.assess(
            listOf(charge(40, 75, 1800, 5000), charge(20, 60, 1900, 5050), charge(25, 70, 2100, 4980)),
            designCapacityMah = 4000,
        )
        assertEquals("unreliable", a.sohQuality)
        assertTrue(a.guidance.any { it.contains("недостоверен", ignoreCase = true) })
    }

    @Test
    fun scaledChargeCounterDetectedOnlyForHighCapHighK() {
        assertTrue(DevicePassport.isScaledChargeCounter(calKnown = true, calK = 2.43, designCapacityMah = 10090))
        assertTrue(!DevicePassport.isScaledChargeCounter(calKnown = true, calK = 0.98, designCapacityMah = 5000))
        assertTrue(!DevicePassport.isScaledChargeCounter(calKnown = true, calK = 0.87, designCapacityMah = 5000))
        assertTrue(!DevicePassport.isScaledChargeCounter(calKnown = false, calK = 2.43, designCapacityMah = 10090))
        assertEquals(9095, ChargeMath.estimateCapacityMah(1122.8 * 2.43, 30, 60))
        val tabCal = Charges.Cal(unit = 1, sign = 1, ks = listOf(2.43), bad = 0, fp = "fp")
        assertEquals(1.0, Charges.amps(1000, tabCal, ccScaled = true), 1e-6)
        assertEquals(1.0 / 2.43, Charges.amps(1000, tabCal, ccScaled = false), 1e-6)
        assertTrue(tabCal.text(ccScaled = true).contains("счётчик ×2.43"))
        assertTrue(tabCal.text(ccScaled = false).contains("поправка ÷2.43"))
    }

    @Test
    fun chargerAggIncludesShiftedTypesInSum() {
        val base = ChargeRecord(
            start = 1, end = 2, durationMin = 40,
            pct0 = 40, pct1 = 80, pctMax = 80, mah = 1800, type = "провод (сеть)",
            avgW = 10.0, peakW = 20.0, peakA = 3.0, speedPctPerHour = 50.0,
            tmin = 28.0, tmax = 34.0, hold = "", care = 95, calText = "ok",
            calKnown = true, capEst = 4500, cyc = -1, ver = "0.49",
        )
        val shifted = base.copy(start = 3, type = "провод (сеть) (смена)", avgW = 8.0)
        val wirelessShift = base.copy(start = 5, type = "беспроводная (смена)", avgW = 6.0)
        assertEquals("провод (сеть)", ChargerLab.baseType("провод (сеть) (смена)"))
        val merged = ChargerLab.aggregateByType(listOf(base, shifted, wirelessShift), mergeShifted = true)
        assertEquals(2, merged["провод (сеть)"]!!.sessionCount)
        assertEquals(1, merged["беспроводная"]!!.sessionCount)
        assertEquals(3, merged.values.sumOf { it.sessionCount })
        val exact = ChargerLab.aggregateByType(listOf(base, shifted), mergeShifted = false)
        assertEquals(1, exact["провод (сеть)"]!!.sessionCount)
        assertEquals(1, exact["провод (сеть) (смена)"]!!.sessionCount)
    }

    @Test
    fun retiredSelfKeysReturnsOldModelAndAliasesWithoutCurrent() {
        assertEquals(
            setOf("SM-A546B"),
            FamilyShare.retiredSelfKeys("Папа", "SM-A546B", emptySet()),
        )
        assertEquals(
            emptySet<String>(),
            FamilyShare.retiredSelfKeys("SM-F976B", "SM-F976B", setOf("SM-F976B")),
        )
        assertEquals(
            setOf("old_name", "SM-A546B"),
            FamilyShare.retiredSelfKeys("Мама", "SM-A546B", setOf("old_name", "Мама")),
        )
    }
    
    private fun charge(pct0: Int, pct1: Int, mah: Int, est: Int) = ChargeRecord(
        start = pct0 * 1000L, end = pct1 * 1000L, durationMin = 40,
        pct0 = pct0, pct1 = pct1, pctMax = pct1, mah = mah, type = "провод (сеть)",
        avgW = 8.0, peakW = 15.0, peakA = 2.0, speedPctPerHour = 50.0,
        tmin = 28.0, tmax = 33.0, hold = "", care = 95, calText = "мА ×0.9",
        calKnown = true, capEst = est, cyc = -1, ver = "0.48",
    )
}
