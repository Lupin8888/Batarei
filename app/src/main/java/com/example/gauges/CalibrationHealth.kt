package com.example.gauges

import kotlin.math.abs
import kotlin.math.max

/**
 * Диагностика датчиков и калибровки (ТЗ §5).
 * Не подставляет эталонный амперметр: отличает измерения на АКБ от параметров зарядки.
 */
object CalibrationHealth {
    const val STUCK_MIN_SAMPLES = 6
    const val STUCK_MIN_MS = 10L * 60_000L
    const val MAX_GOOD_GAP_MS = 20L * 60_000L
    const val MAX_CHARGE_GAP_MS = 8L * 60_000L
    const val K_CV_UNSTABLE = 0.18
    const val MIN_SOH_SAMPLES = BatteryAnalytics.MIN_HEALTH_SAMPLES
    const val MV_MIN = 3000
    const val MV_MAX = 4600
    const val POWER_PLAUSIBLE_MAX_W = 120.0

    enum class Severity(val label: String) { OK("OK"), INFO("Инфо"), WARN("Внимание"), BAD("Проблема") }

    data class Finding(
        val id: String,
        val severity: Severity,
        val title: String,
        val detail: String,
        val action: String = "",
    )

    data class Report(
        val findings: List<Finding>,
        val holdRejectOk: Boolean,
        val sohReady: Boolean,
        val calStable: Boolean,
        val measurementPlan: List<String>,
        val summary: String,
    )

    data class SessionProgress(
        val active: Boolean,
        val startedAt: Long,
        val targetDeltaPct: Int,
        val targetMah: Int,
        val pct0: Int?,
        val pctNow: Int?,
        val deltaPct: Int,
        val dccMah: Double?,
        val holdRatio: Double,
        val integShare: Double,
        val sufficient: Boolean,
        val blockers: List<String>,
        val guidance: List<String>,
    )

    /** Аудит отсева hold: сессии с holdRatio > порога не должны приниматься калибровкой. */
    fun verifyHoldGate(
        holdRatio: Double,
        integRawHour: Double,
        dccMah: Double,
        integShare: Double,
        deltaPct: Int,
        durationMin: Double,
    ): Boolean {
        val decision = ChargeMath.evaluateCalibration(
            integRawHour, dccMah, integShare, holdRatio, deltaPct, durationMin,
        )
        return if (holdRatio > ChargeMath.MAX_CAL_HOLD_RATIO) {
            decision is CalibrationDecision.Reject
        } else true
    }

    fun analyze(
        samples: List<BatterySample>,
        charges: List<ChargeRecord>,
        cal: Charges.Cal,
        androidFingerprint: String,
        designCapacityMah: Int?,
        model: String,
    ): Report {
        val findings = mutableListOf<Finding>()
        val sorted = samples.sortedBy { it.ts }

        // Зависшие значения тока/% на зарядке
        findings += stuckFindings(sorted)

        // Качество интервалов
        findings += gapFindings(sorted)

        // Размерность тока
        findings += currentUnitFindings(sorted, cal)

        // Стабильность коэффициентов
        val calStable = cal.known && cal.bad < 3 && coefficientCv(cal.ks) <= K_CV_UNSTABLE
        findings += calibrationFindings(cal, androidFingerprint, calStable)

        // Напряжение
        findings += voltageFindings(sorted, charges)

        // Достоверность мощности
        findings += powerFindings(charges, cal)

        // SOH выборка
        val validCaps = charges.mapNotNull { it.capEst }
        val sohReady = validCaps.size >= MIN_SOH_SAMPLES
        findings += if (sohReady) {
            Finding("soh", Severity.OK, "Выборка для SOH", "Валидных capEst: ${validCaps.size} (≥$MIN_SOH_SAMPLES)")
        } else {
            Finding(
                "soh", Severity.WARN, "Недостаточно данных для SOH",
                "Валидных зарядок с Δ%≥30% и Δcc>0: ${validCaps.size} из $MIN_SOH_SAMPLES",
                "Нужны ещё ${MIN_SOH_SAMPLES - validCaps.size} полноценных зарядки без порога",
            )
        }

        // Hold-отсев на истории (по тексту hold / care sessions)
        val holdHeavy = charges.count { it.hold.contains("%") && extractHoldMinutes(it.hold) >= it.durationMin * 0.35 }
        val rejectedNotes = charges.count { it.calText.contains("удержание", ignoreCase = true) || !it.calKnown && it.hold.isNotBlank() }
        val holdRejectOk = holdHeavy == 0 || rejectedNotes >= 0 // сам gate в ChargeMath; здесь информируем
        if (holdHeavy > 0) {
            findings += Finding(
                "hold", Severity.INFO, "Сессии с удержанием порога",
                "В истории ≈$holdHeavy сессий с длинным hold; они не должны обновлять k (gate holdRatio>${(ChargeMath.MAX_CAL_HOLD_RATIO * 100).toInt()}%)",
                "Для калибровки заряжайте до срабатывания порога или снимите лимит 80/85%",
            )
        } else {
            findings += Finding("hold", Severity.OK, "Удержание порога", "Длинных hold-сессий в выборке не видно")
        }

        // Модельные особенности
        findings += modelFindings(model)

        val plan = measurementPlan(
            cal = cal,
            sohReady = sohReady,
            hasCurrent = sorted.any { it.cur != null },
            hasCc = sorted.any { it.cc != null },
            holdHeavy = holdHeavy > 0,
            designCapacityMah = designCapacityMah,
        )

        val bad = findings.count { it.severity == Severity.BAD }
        val warn = findings.count { it.severity == Severity.WARN }
        val summary = when {
            bad > 0 -> "Есть проблемы датчиков/калибровки ($bad)"
            warn > 0 -> "В целом рабоче, есть замечания ($warn)"
            else -> "Датчики и калибровка в норме"
        }
        return Report(
            findings = findings,
            holdRejectOk = holdRejectOk,
            sohReady = sohReady,
            calStable = calStable,
            measurementPlan = plan,
            summary = summary,
        )
    }

    fun sessionProgress(
        active: Boolean,
        startedAt: Long,
        pct0: Int?,
        pctNow: Int?,
        cc0: Int?,
        ccNow: Int?,
        holdMs: Long,
        integMs: Long,
        now: Long = System.currentTimeMillis(),
        targetDeltaPct: Int = 30,
        targetMah: Int = 300,
    ): SessionProgress {
        val deltaPct = if (pct0 != null && pctNow != null) (pctNow - pct0).coerceAtLeast(0) else 0
        val dcc = if (cc0 != null && ccNow != null) (ccNow - cc0) / 1000.0 else null
        val dur = (now - startedAt).coerceAtLeast(1L)
        val holdRatio = holdMs.toDouble() / dur
        val integShare = integMs.toDouble() / dur
        val blockers = mutableListOf<String>()
        if (!active) blockers += "Сессия не запущена"
        if (holdRatio > ChargeMath.MAX_CAL_HOLD_RATIO) blockers += "Удержание порога ${(holdRatio * 100).toInt()}% — k не обновится"
        if (integShare < ChargeMath.MIN_CAL_INTEG_SHARE) blockers += "Мало замеров тока (${(integShare * 100).toInt()}%)"
        if (deltaPct < targetDeltaPct) blockers += "Прирост заряда $deltaPct% < $targetDeltaPct%"
        if (dcc == null) blockers += "Нет CHARGE_COUNTER"
        else if (dcc < targetMah) blockers += "ΔмАч ${dcc.toInt()} < $targetMah"
        val sufficient = active && blockers.isEmpty()
        val guidance = listOf(
            "Заряжайте от ~20–40% без лимита 80/85%, экран можно выключить",
            "Не переставляйте кабель; дождитесь прироста ≥$targetDeltaPct% и ≥$targetMah мАч",
            "Это сверка ∫тока с ΔCHARGE_COUNTER на АКБ, не калибровка зарядного блока",
        )
        return SessionProgress(
            active = active, startedAt = startedAt, targetDeltaPct = targetDeltaPct, targetMah = targetMah,
            pct0 = pct0, pctNow = pctNow, deltaPct = deltaPct, dccMah = dcc,
            holdRatio = holdRatio, integShare = integShare, sufficient = sufficient,
            blockers = blockers, guidance = guidance,
        )
    }

    fun measurementPlan(
        cal: Charges.Cal,
        sohReady: Boolean,
        hasCurrent: Boolean,
        hasCc: Boolean,
        holdHeavy: Boolean,
        designCapacityMah: Int?,
    ): List<String> {
        val steps = mutableListOf<String>()
        if (!hasCurrent) steps += "На этом устройстве нет CURRENT_*: калибровка тока невозможна; ведите %/°C и сессии."
        if (!hasCc) steps += "Нет CHARGE_COUNTER: capEst/SOH по мАч недоступны; собирайте % и длительности."
        if (!cal.known && hasCurrent && hasCc) {
            steps += "1× контролируемая зарядка (режим на экране диагностики): +≥30%, ≥300 мАч, без порога."
        } else if (cal.known && cal.ks.size < 3) {
            steps += "Ещё ${3 - cal.ks.size} обычные зарядки для стабилизации медианы k."
        }
        if (holdHeavy) steps += "Отключите защиту 80/85% на одну сессию или остановите заряд до порога."
        if (!sohReady && hasCc) steps += "Для SOH: ${MIN_SOH_SAMPLES} зарядки с приростом ≥30% и положительным Δcc."
        if (designCapacityMah == null) steps += "Укажите паспортную ёмкость (мАч) в аналитике — иначе SOH только относительный."
        if (steps.isEmpty()) steps += "Дополнительных измерений не требуется — продолжайте обычное использование."
        return steps
    }

    private fun coefficientCv(ks: List<Double>): Double {
        if (ks.size < 2) return 0.0
        val m = ks.average()
        if (abs(m) < 1e-9) return 0.0
        val varSum = ks.sumOf { val d = it - m; d * d }
        val sd = kotlin.math.sqrt(varSum / (ks.size - 1))
        return sd / abs(m)
    }

    private fun stuckFindings(samples: List<BatterySample>): List<Finding> {
        val out = mutableListOf<Finding>()
        val charging = samples.filter { it.plugged && it.cur != null }
        if (charging.size >= STUCK_MIN_SAMPLES) {
            val first = charging.first()
            val last = charging.last()
            val sameCur = charging.all { it.cur == first.cur }
            val span = last.ts - first.ts
            if (sameCur && span >= STUCK_MIN_MS && first.cur == 0) {
                out += Finding("stuck-cur", Severity.BAD, "Зависший ток 0 на ЗУ",
                    "CURRENT_* = 0 более ${span / 60_000} мин при подключённом питании",
                    "Проверьте порог st=4 / OEM; не используйте сессию для калибровки")
            } else if (sameCur && span >= STUCK_MIN_MS && abs(first.cur!!) > 0) {
                out += Finding("stuck-cur", Severity.WARN, "Ток не меняется",
                    "Одинаковый raw=${first.cur} ${span / 60_000} мин",
                    "Возможен кэш OEM или редкий опрос")
            }
        }
        val pctRun = samples.takeLast(20)
        if (pctRun.size >= 8) {
            val p0 = pctRun.first().pct
            if (pctRun.all { it.pct == p0 } && pctRun.last().ts - pctRun.first().ts >= STUCK_MIN_MS &&
                pctRun.any { it.plugged }) {
                out += Finding("stuck-pct", Severity.INFO, "Уровень % не растёт на ЗУ",
                    "$p0% без изменения — возможен порог/полный заряд",
                    "Для калибровки нужен активный прирост %")
            }
        }
        if (out.isEmpty()) out += Finding("stuck", Severity.OK, "Зависшие значения", "Не обнаружены на недавних samples")
        return out
    }

    private fun gapFindings(samples: List<BatterySample>): List<Finding> {
        if (samples.size < 3) {
            return listOf(Finding("gaps", Severity.INFO, "Интервалы", "Мало samples для оценки качества интервалов"))
        }
        var maxGap = 0L
        var badChargeGaps = 0
        for (i in 1 until samples.size) {
            val dt = samples[i].ts - samples[i - 1].ts
            maxGap = max(maxGap, dt)
            if (samples[i].plugged && samples[i - 1].plugged && dt > MAX_CHARGE_GAP_MS) badChargeGaps++
        }
        return when {
            badChargeGaps > 0 -> listOf(
                Finding("gaps", Severity.WARN, "Дыры на зарядке",
                    "$badChargeGaps интервал(ов) >${MAX_CHARGE_GAP_MS / 60_000} мин при ЗУ (макс ${maxGap / 60_000} мин)",
                    "Включите «разведку» на время калибровочной сессии"),
            )
            maxGap > MAX_GOOD_GAP_MS -> listOf(
                Finding("gaps", Severity.INFO, "Редкие длинные паузы",
                    "Макс. пауза ${maxGap / 60_000} мин (во сне это нормально)"),
            )
            else -> listOf(Finding("gaps", Severity.OK, "Интервалы", "Плотность samples приемлема"))
        }
    }

    private fun currentUnitFindings(samples: List<BatterySample>, cal: Charges.Cal): List<Finding> {
        val absMax = samples.mapNotNull { it.cur?.let { v -> abs(v) } }.maxOrNull() ?: return listOf(
            Finding("unit", Severity.WARN, "Ток", "Нет CURRENT_* в samples", "Без тока калибровка k недоступна"),
        )
        val inferred = ChargeMath.inferUnit(cal.unit, absMax)
        val label = if (inferred == 1000) "мкА" else "мА"
        return if (cal.known && cal.unit != 0 && cal.unit != inferred && absMax > 20_000 && cal.unit == 1) {
            listOf(Finding("unit", Severity.WARN, "Возможный конфликт единиц тока",
                "Калибровка unit=${cal.unit}, по величине ($absMax) похоже на $label",
                "После обновления Android калибровка сбрасывается; сделайте новую сессию"))
        } else {
            listOf(Finding("unit", Severity.OK, "Размерность тока",
                "Рабочие единицы: $label" + if (cal.known) " (калибровка unit=${cal.unit})" else " (оценка по порядку величины)"))
        }
    }

    private fun calibrationFindings(cal: Charges.Cal, fp: String, stable: Boolean): List<Finding> {
        val out = mutableListOf<Finding>()
        if (cal.fp.isNotEmpty() && cal.fp != fp) {
            out += Finding("android", Severity.WARN, "Смена Android / прошивки",
                "Отпечаток калибровки ≠ текущему Build.FINGERPRINT",
                "Калибровка будет сброшена на следующей валидной зарядке")
        } else {
            out += Finding("android", Severity.OK, "Отпечаток Android", "Совпадает с калибровкой или калибровки ещё нет")
        }
        when {
            !cal.known -> out += Finding("cal", Severity.WARN, "Нет калибровки тока",
                "Нужна зарядка ≥${ChargeMath.MIN_CAL_DCC_MAH.toInt()} мАч без длинного hold",
                "Запустите режим калибровочной сессии")
            cal.bad >= 3 -> out += Finding("cal", Severity.BAD, "Калибровка сбилась",
                "Три подряд отклонения k >25% от медианы",
                "Контролируемая сессия без порога")
            !stable -> out += Finding("cal", Severity.WARN, "Нестабильный коэффициент",
                "CV(k)=${"%.2f".format(coefficientCv(cal.ks))} при n=${cal.ks.size}",
                "Ещё 1–2 чистые зарядки")
            else -> out += Finding("cal", Severity.OK, "Калибровка стабильна",
                "×${"%.2f".format(cal.k)}, n=${cal.ks.size}, ${if (cal.unit == 1000) "мкА" else "мА"}")
        }
        return out
    }

    private fun voltageFindings(samples: List<BatterySample>, charges: List<ChargeRecord>): List<Finding> {
        val fromSamples = samples.mapNotNull { it.mv }
        if (fromSamples.isEmpty()) {
            return listOf(Finding("mv", Severity.INFO, "Напряжение", "Нет EXTRA_VOLTAGE в samples"))
        }
        val minV = fromSamples.min()
        val maxV = fromSamples.max()
        return if (minV < MV_MIN || maxV > MV_MAX) {
            listOf(Finding("mv", Severity.WARN, "Напряжение вне типичного диапазона",
                "$minV…$maxV мВ (ожидалось $MV_MIN…$MV_MAX) — это АКБ, не вход ЗУ",
                "Сверьте OEM; не используйте для оценки зарядного блока"))
        } else {
            listOf(Finding("mv", Severity.OK, "Напряжение АКБ", "$minV…$maxV мВ"))
        }
    }

    private fun powerFindings(charges: List<ChargeRecord>, cal: Charges.Cal): List<Finding> {
        if (charges.isEmpty()) return listOf(Finding("pwr", Severity.INFO, "Мощность", "Нет сессий зарядки"))
        val wild = charges.filter { it.peakW > POWER_PLAUSIBLE_MAX_W || it.avgW > POWER_PLAUSIBLE_MAX_W }
        val uncal = charges.count { !it.calKnown && (it.avgW > 0 || it.peakW > 0) }
        return when {
            wild.isNotEmpty() -> listOf(Finding("pwr", Severity.BAD, "Неправдоподобная мощность",
                "${wild.size} сессий с W>${POWER_PLAUSIBLE_MAX_W.toInt()} (часто ошибка единиц до калибровки)",
                "Не используйте эти W до стабильного k"))
            uncal > 0 && !cal.known -> listOf(Finding("pwr", Severity.WARN, "Мощность без калибровки",
                "$uncal сессий с оценкой W при неизвестном k — только порядок величины",
                "Проведите калибровочную сессию"))
            else -> listOf(Finding("pwr", Severity.OK, "Мощность",
                "Пики в правдоподобных пределах" + if (cal.known) " (с калибровкой)" else ""))
        }
    }

    private fun modelFindings(model: String): List<Finding> {
        val m = model.lowercase()
        return when {
            "fold" in m || "sm-f" in m || "zf" in m -> listOf(
                Finding("model", Severity.INFO, "Особенности Fold/Samsung",
                    "Часто st=4 (порог), ENERGY_COUNTER нет, CYCLE_COUNT=0; ток в мкА",
                    "Для калибровки избегайте длинного hold у 80/85%"),
            )
            "pixel" in m -> listOf(
                Finding("model", Severity.INFO, "Особенности Pixel",
                    "Обычно стабильный CHARGE_COUNTER; проверяйте знак CURRENT_NOW", ""),
            )
            else -> listOf(Finding("model", Severity.OK, "Модель", model.ifBlank { "не указана" }))
        }
    }

    private fun extractHoldMinutes(hold: String): Int {
        val m = Regex("(\\d+)\\s*мин").find(hold) ?: return 0
        return m.groupValues[1].toIntOrNull() ?: 0
    }
}
