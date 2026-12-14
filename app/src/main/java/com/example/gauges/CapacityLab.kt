package com.example.gauges

import kotlin.math.roundToInt

/**
 * Оценка фактической ёмкости — отдельно от калибровки тока и системного %.
 * Не требует полного разряда 0%→100%. Не называет оценку SOH точным измерением физ. состояния.
 */
object CapacityLab {
    /** Минимальный прирост % для одной оценки (тот же порог, что ChargeMath — линейность шкалы %). */
    const val MIN_DELTA_PCT = ChargeMath.MIN_CAPACITY_DELTA_PCT
    /** Сколько независимых оценок для «рабочей» медианы. */
    const val MIN_SAMPLES = BatteryAnalytics.MIN_HEALTH_SAMPLES

    data class Sample(
        val start: Long,
        val pct0: Int,
        val pct1: Int,
        val mah: Int,
        val estMah: Int,
        val type: String,
        val holdHeavy: Boolean,
        val usable: Boolean,
        val rejectReason: String = "",
    )

    data class Assessment(
        val samples: List<Sample>,
        val usableCount: Int,
        val medianMah: Int?,
        val spreadMah: Int?,
        val relativeSpread: Double?,
        val confidence: Confidence,
        val designMah: Int?,
        /** Отношение медианы к паспорту — оценка, не измерение SOH. */
        val sohEstimatePct: Double?,
        /** ok | unreliable | missing */
        val sohQuality: String = "missing",
        val disclaimer: String,
        val guidance: List<String>,
    )

    fun evaluateSession(dccMah: Double?, pct0: Int, pct1: Int, holdRatio: Double, type: String, start: Long): Sample {
        val delta = pct1 - pct0
        val holdHeavy = holdRatio > ChargeMath.MAX_CAL_HOLD_RATIO
        if (dccMah == null || dccMah.isNaN() || dccMah <= 0) {
            return Sample(start, pct0, pct1, 0, 0, type, holdHeavy, false, "нет ΔCHARGE_COUNTER")
        }
        if (delta < MIN_DELTA_PCT) {
            return Sample(start, pct0, pct1, dccMah.roundToInt(), 0, type, holdHeavy, false,
                "Δ%=$delta < $MIN_DELTA_PCT — экстраполяция нестабильна")
        }
        // Длинный hold искажает % у порога; ёмкость по Δcc/Δ% всё ещё возможна, если Δ% набран до порога.
        val est = ChargeMath.estimateCapacityMah(dccMah, pct0, pct1)
            ?: return Sample(start, pct0, pct1, dccMah.roundToInt(), 0, type, holdHeavy, false, "оценка вне 300…30000 мАч")
        val warn = if (holdHeavy) "hold ${(holdRatio * 100).toInt()}% — используйте осторожно" else ""
        return Sample(start, pct0, pct1, dccMah.roundToInt(), est, type, holdHeavy, true, warn)
    }

    fun assess(charges: List<ChargeRecord>, designCapacityMah: Int?): Assessment {
        val samples = charges.map { ch ->
            val holdRatio = parseHoldRatio(ch)
            evaluateSession(
                dccMah = ch.mah?.toDouble(),
                pct0 = ch.pct0,
                pct1 = ch.pct1,
                holdRatio = holdRatio,
                type = ch.type,
                start = ch.start,
            )
        }.filter { it.mah > 0 || it.rejectReason.isNotBlank() }

        val usable = samples.filter { it.usable && !it.holdHeavy }.ifEmpty {
            // Если все оценки с hold — берём usable без hold-фильтра, но понижаем confidence.
            samples.filter { it.usable }
        }
        val values = usable.map { it.estMah }.sorted()
        val design = designCapacityMah?.takeIf { it in 500..30_000 }
        if (values.size < MIN_SAMPLES) {
            return Assessment(
                samples = samples.takeLast(30),
                usableCount = values.size,
                medianMah = null,
                spreadMah = null,
                relativeSpread = null,
                confidence = Confidence.INSUFFICIENT,
                designMah = design,
                sohEstimatePct = null,
                sohQuality = "missing",
                disclaimer = DISCLAIMER,
                guidance = listOf(
                    "Нужно ≥$MIN_SAMPLES зарядок с приростом ≥$MIN_DELTA_PCT% и положительным Δcc.",
                    "Полный разряд до 0% не обязателен — достаточно заметного участка шкалы.",
                    "Не смешивайте эту оценку с калибровкой тока (k) и системным индикатором %.",
                ),
            )
        }
        val median = medianOf(values)
        val q1 = percentile(values, 0.25)
        val q3 = percentile(values, 0.75)
        val iqr = (q3 - q1).roundToInt().coerceAtLeast(0)
        val rel = if (median > 0) iqr.toDouble() / median else 1.0
        val onlyHold = usable.all { it.holdHeavy }
        val confidence = when {
            onlyHold -> Confidence.LOW
            values.size >= 6 && rel <= 0.08 -> Confidence.HIGH
            values.size >= 3 && rel <= 0.15 -> Confidence.MEDIUM
            else -> Confidence.LOW
        }
        val sohEst = design?.let { ChargeMath.round1(median * 100.0 / it).coerceIn(10.0, 130.0) }
        val quality = DevicePassport.sohQuality(sohEst)
        return Assessment(
            samples = samples.takeLast(30),
            usableCount = values.size,
            medianMah = median,
            spreadMah = iqr,
            relativeSpread = ChargeMath.round2(rel),
            confidence = confidence,
            designMah = design,
            sohEstimatePct = sohEst,
            sohQuality = quality,
            disclaimer = DISCLAIMER,
            guidance = buildList {
                if (design == null) add("Укажите паспортную ёмкость — иначе доступна только абсолютная оценка мАч.")
                if (quality == "unreliable") {
                    add("SoH недостоверен (>105% или <50%): проверьте паспортную ёмкость модели (Fold/ZF8 ≈ 4400 мАч) и калибровку тока.")
                }
                if (rel > 0.15) add("Большой разброс — копите ещё сессии в похожих условиях (без длинного hold).")
                if (isEmpty()) add("Продолжайте обычное использование; пересчёт медианы обновится автоматически.")
            },
        )
    }

    const val DISCLAIMER =
        "Это расчётная оценка по кулонометрии и приросту системного %, а не лабораторное измерение физического SOH."

    private fun parseHoldRatio(ch: ChargeRecord): Double {
        val m = Regex("(\\d+)\\s*мин").find(ch.hold) ?: return 0.0
        val holdMin = m.groupValues[1].toDoubleOrNull() ?: return 0.0
        if (ch.durationMin <= 0) return 0.0
        return (holdMin / ch.durationMin).coerceIn(0.0, 1.0)
    }

    private fun medianOf(sorted: List<Int>): Int {
        if (sorted.isEmpty()) return 0
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) ((sorted[mid - 1] + sorted[mid]) / 2.0).roundToInt()
        else sorted[mid]
    }

    private fun percentile(sorted: List<Int>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        if (sorted.size == 1) return sorted[0].toDouble()
        val idx = (p * (sorted.size - 1)).coerceIn(0.0, (sorted.size - 1).toDouble())
        val lo = idx.toInt()
        val hi = (lo + 1).coerceAtMost(sorted.size - 1)
        val f = idx - lo
        return sorted[lo] * (1 - f) + sorted[hi] * f
    }
}
