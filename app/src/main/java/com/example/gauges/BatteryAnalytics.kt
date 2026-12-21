package com.example.gauges

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Происхождение показателя аналитики:
 * - MEASURED: прямое измерение датчиков Android (%, °C, мВ, счётчик мАч, аппаратные циклы > 0, deep sleep).
 * - CALCULATED: точный расчёт по накопленным замерам/сессиям (мощность, скорость %/ч, ночной расход, сводки).
 * - ESTIMATED: статистическая оценка по выборке с порогом достаточности данных (остаточная ёмкость, SOH).
 */
enum class DataOrigin(val label: String) {
    MEASURED("Измерено"),
    CALCULATED("Расчёт"),
    ESTIMATED("Оценка"),
}

enum class ReportPeriod(val label: String, val days: Int) {
    DAY("День", 1),
    WEEK("Неделя", 7),
    MONTH("Месяц", 30),
}

enum class Confidence(val label: String) {
    INSUFFICIENT("Недостаточно данных"),
    LOW("Низкая"),
    MEDIUM("Средняя"),
    HIGH("Высокая"),
}

data class BatterySample(
    val ts: Long,
    val el: Long,
    val up: Long,
    val ev: String,
    val pct: Int,
    val tempDc: Int?,
    val mv: Int?,
    val plug: Int,
    val st: Int,
    val cur: Int?,
    val cc: Int?,
    val cyc: Int?,
    val scr: Int,
    val dnd: Int,
) {
    val tempC: Double? get() = tempDc?.div(10.0)
    val plugged: Boolean get() = plug > 0
}

data class ChargeRecord(
    val start: Long,
    val end: Long,
    val durationMin: Int,
    val pct0: Int,
    val pct1: Int,
    val pctMax: Int,
    val mah: Int?,
    val type: String,
    val avgW: Double,
    val peakW: Double,
    val peakA: Double,
    val speedPctPerHour: Double?,
    val tmin: Double?,
    val tmax: Double?,
    val hold: String,
    val care: Int,
    val calText: String,
    val calKnown: Boolean,
    val capEst: Int?,
    val cyc: Int,
    val ver: String,
    val dev: String = "",
    val owner: String = "",
) {
    companion object {
        fun fromJson(o: JSONObject): ChargeRecord {
            val start = o.optLong("start")
            val end = o.optLong("end", start)
            val pct0 = o.optInt("pct0")
            val pct1 = o.optInt("pct1", pct0)
            val durMin = o.optInt("min", ((end - start) / 60_000.0).roundToInt().coerceAtLeast(0))
            val speed = if (o.has("speed") && !o.isNull("speed")) o.optDouble("speed")
            else ChargeMath.chargeSpeedPctPerHour(pct0, pct1, (end - start) / 60_000.0)
            val calStr = o.optString("cal", "")
            val calKnown = if (o.has("calKnown")) o.optBoolean("calKnown")
            else !calStr.contains("не откалиброван", ignoreCase = true) && calStr.isNotBlank()
            return ChargeRecord(
                start = start,
                end = end,
                durationMin = durMin,
                pct0 = pct0,
                pct1 = pct1,
                pctMax = o.optInt("pctMax", pct1),
                mah = if (o.isNull("mah")) null else o.optInt("mah"),
                type = o.optString("type", "—"),
                avgW = o.optDouble("avgW", 0.0),
                peakW = o.optDouble("peakW", 0.0),
                peakA = o.optDouble("peakA", 0.0),
                speedPctPerHour = speed,
                tmin = if (o.isNull("tmin")) null else o.optDouble("tmin"),
                tmax = if (o.isNull("tmax")) null else o.optDouble("tmax"),
                hold = o.optString("hold", ""),
                care = o.optInt("care", 0),
                calText = calStr,
                calKnown = calKnown,
                capEst = if (o.isNull("capEst")) null else o.optInt("capEst").takeIf { it in 300..30_000 },
                cyc = o.optInt("cyc", -1),
                ver = o.optString("ver", ""),
                dev = o.optString("dev", ""),
                owner = o.optString("owner", ""),
            )
        }
    }
}

data class NightDrainWindow(
    val startTs: Long,
    val endTs: Long,
    val durationMin: Int,
    val pct0: Int,
    val pct1: Int,
    val pctDrop: Int,
    val drainPctPerHour: Double,
    val mahDrop: Int?,
    val deepSleepRatio: Double?,
    val screenOnRatio: Double,
    val dndRatio: Double,
    val tmin: Double?,
    val tmax: Double?,
    val rating: String,
)

data class HealthAssessment(
    val measuredHardwareCycles: Int?,
    val equivalentCyclesInWindow: Double,
    val validCapacitySamples: Int,
    val estimatedCapacityMah: Int?,
    val capacitySpreadMah: Int?,
    val confidence: Confidence,
    val designCapacityMah: Int?,
    val sohPct: Double?,
    /** ok | unreliable | missing — SoH >105% обычно ошибка паспорта/%, не «сверхздоровье». */
    val sohQuality: String = "missing",
    val trendMahPerCharge: Double?,
)

data class PeriodBucket(
    val startTs: Long,
    val endTs: Long,
    val label: String,
    val chargeCount: Int,
    val chargedMah: Int,
    val equivalentCycles: Double,
    val avgCare: Double?,
    val avgPowerW: Double?,
    val maxTempC: Double?,
    val avgTempC: Double?,
    val nightDrainPctPerHour: Double?,
)

data class PeriodReport(
    val period: ReportPeriod,
    val windowStartTs: Long,
    val windowEndTs: Long,
    val daysWithData: Int,
    val sampleCount: Int,
    val chargeCount: Int,
    val totalChargedMah: Int,
    val measuredMahChargeCount: Int,
    val totalChargedPct: Int,
    val equivalentCycles: Double,
    val avgPowerW: Double?,
    val peakPowerW: Double?,
    val peakCurrentA: Double?,
    val avgChargeSpeedPctPerHour: Double?,
    val avgCareScore: Double?,
    val minTempC: Double?,
    val maxTempC: Double?,
    val avgTempC: Double?,
    val hotMinutes38: Double,
    val hotMinutes41: Double,
    val coldMinutes10: Double,
    val dischargePct: Int,
    val screenOnMinutes: Double,
    val screenOffMinutes: Double,
    val deepSleepRatio: Double?,
    val screenOnDrainPctPerHour: Double?,
    val screenOffDrainPctPerHour: Double?,
    val nightWindows: List<NightDrainWindow>,
    val avgNightDrainPctPerHour: Double?,
    val health: HealthAssessment,
    val buckets: List<PeriodBucket>,
    val hasUncalibratedPower: Boolean,
    val isCustomRange: Boolean = false,
) {
    fun periodLabel(timeZone: TimeZone = TimeZone.getDefault()): String {
        if (!isCustomRange) return period.label
        val fmt = SimpleDateFormat("dd.MM.yy", Locale("ru")).apply { this.timeZone = timeZone }
        return "${fmt.format(Date(windowStartTs))}–${fmt.format(Date(windowEndTs))}"
    }

    fun periodCode(timeZone: TimeZone = TimeZone.getDefault()): String {
        if (!isCustomRange) return period.name.lowercase(Locale.US)
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }
        return "custom_${fmt.format(Date(windowStartTs))}_${fmt.format(Date(windowEndTs))}"
    }
}

object ChargeMath {
    const val MIN_CAPACITY_DELTA_PCT = 30
    const val MIN_VALID_CAPACITY_MAH = 300
    const val MAX_VALID_CAPACITY_MAH = 30_000
    /** Минимальный прирост счётчика для калибровки тока (мАч). */
    const val MIN_CAL_DCC_MAH = 30.0
    /** Доля времени удержания порога, выше которой сессия не годится для калибровки. */
    const val MAX_CAL_HOLD_RATIO = 0.35
    /** Минимальная доля сессии с валидными замерами тока. */
    const val MIN_CAL_INTEG_SHARE = 0.8

    /**
     * Выбор пикового тока и напряжения именно в направлении зарядки.
     * Сохранение обоих знаков во время сессии устраняет потерю пика до первой калибровки,
     * когда направление тока контроллера (знак «−» или «+») ещё не известно.
     */
    fun selectChargePeak(
        peakPosRaw: Int,
        peakPosMv: Int,
        peakNegRaw: Int,
        peakNegMv: Int,
        sign: Int,
    ): Pair<Int, Int> = if (sign >= 0) {
        if (peakPosRaw > 0) peakPosRaw to peakPosMv else 0 to 0
    } else {
        if (peakNegRaw < 0) peakNegRaw to peakNegMv else 0 to 0
    }

    /**
     * Оценка единиц измерения до калибровки по максимальному наблюдаемому модулю тока.
     * Если значение > 20 000, контроллер почти наверняка отдаёт мкА, а не мА.
     */
    fun inferUnit(calUnit: Int, maxAbsCur: Int): Int =
        if (calUnit != 0) calUnit else if (abs(maxAbsCur) > 20_000) 1000 else 1

    /** Скорость зарядки (% в час) для сессий с заметной длительностью и приростом заряда. */
    fun chargeSpeedPctPerHour(pct0: Int, pct1: Int, durMin: Double): Double? {
        val delta = pct1 - pct0
        if (durMin < 3.0 || delta <= 0) return null
        return round1(delta / (durMin / 60.0))
    }

    /** Расчётная полная ёмкость по одной зарядке с приростом >= 30% и положительным Δcc. */
    fun estimateCapacityMah(dccMah: Double, pct0: Int, pct1: Int): Int? {
        val deltaPct = pct1 - pct0
        if (dccMah.isNaN() || dccMah <= 0.0 || deltaPct < MIN_CAPACITY_DELTA_PCT) return null
        val est = (dccMah / deltaPct * 100.0).roundToInt()
        return est.takeIf { it in MIN_VALID_CAPACITY_MAH..MAX_VALID_CAPACITY_MAH }
    }

    /**
     * Пригодность сессии для автокалибровки тока.
     * Сессии с длительным удержанием порога Samsung (st=4) дают завышенный ∫ток / Δcc
     * (пример ZF8 12.12.2026 13:28–15:10: Δ40 мАч, порог 91 мин → ложный ×2.09).
     * Такие сессии сохраняются в отчёте, но коэффициент не обновляют.
     */
    fun evaluateCalibration(
        integRawHour: Double,
        dccMah: Double,
        integShare: Double,
        holdRatio: Double,
        deltaPct: Int,
        durationMin: Double,
    ): CalibrationDecision {
        if (dccMah.isNaN()) return CalibrationDecision.Reject("нет счётчика заряда")
        if (abs(dccMah) < MIN_CAL_DCC_MAH) return CalibrationDecision.Reject("ΔмАч < ${MIN_CAL_DCC_MAH.toInt()}")
        if (integShare < MIN_CAL_INTEG_SHARE) return CalibrationDecision.Reject("мало замеров тока (${(integShare * 100).roundToInt()}%)")
        if (integRawHour == 0.0) return CalibrationDecision.Reject("интеграл тока нулевой")
        if (holdRatio > MAX_CAL_HOLD_RATIO) {
            return CalibrationDecision.Reject("удержание порога ${(holdRatio * 100).roundToInt()}%")
        }
        if (deltaPct < 5 && holdRatio > 0.10) {
            return CalibrationDecision.Reject("малый прирост % при удержании")
        }
        // Долгая сессия с крошечным активным зарядом — почти наверняка капельный/порог.
        if (durationMin >= 30.0 && abs(dccMah) < 80.0 && holdRatio > 0.25) {
            return CalibrationDecision.Reject("мало активного заряда при удержании")
        }
        val ratio = integRawHour / dccMah
        val unit = if (abs(ratio) > 50) 1000 else 1
        val sign = if (ratio > 0) 1 else -1
        val k = abs(ratio) / unit
        if (k !in 0.05..20.0) return CalibrationDecision.Reject("коэффициент вне разумных границ (×${"%.2f".format(k)})")
        return CalibrationDecision.Accept(unit = unit, sign = sign, k = k)
    }

    fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0
    fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}

/** Решение о калибровке по одной зарядной сессии. */
sealed class CalibrationDecision {
    data class Accept(val unit: Int, val sign: Int, val k: Double) : CalibrationDecision()
    data class Reject(val reason: String) : CalibrationDecision()
}

/** Возможности телеметрии устройства: что реально доступно, без имитации. */
data class DeviceTelemetryCapabilities(
    val kind: String,
    val hasPercent: Boolean,
    val hasTemperature: Boolean,
    val hasCurrent: Boolean,
    val hasChargeCounter: Boolean,
    val hasEnergyCounter: Boolean,
    val hasVoltage: Boolean,
    val hasHardwareCycles: Boolean,
    val notes: List<String> = emptyList(),
)

/** Состояние одного датчика на диагностическом экране. */
data class SensorReading(
    val id: String,
    val title: String,
    val raw: String,
    val normalized: String?,
    val origin: DataOrigin,
    val quality: String,
    val detail: String = "",
)

data class DeviceDiagnosticsSnapshot(
    val capturedAt: Long,
    val deviceName: String,
    val model: String,
    val androidRelease: String,
    val appVersion: String,
    val fingerprint: String,
    val capabilities: DeviceTelemetryCapabilities,
    val sensors: List<SensorReading>,
    val calibrationText: String,
    val lastCalibrationNote: String,
    val sampleMode: String,
    val lastSyncTs: Long?,
    val schemaVersion: Int,
    val health: CalibrationHealth.Report? = null,
    val session: CalibrationHealth.SessionProgress? = null,
)

object BatteryAnalytics {
    const val MIN_HEALTH_SAMPLES = 3
    private const val MIN_NIGHT_MS = 3L * 3_600_000L
    private const val MAX_SAMPLE_GAP_MS = 6L * 3_600_000L
    private const val MAX_THERMAL_GAP_MS = 30L * 60_000L
    private const val MAX_NIGHT_SCREEN_RATIO = 0.05

    /**
     * Дедупликация событийных замеров для charges.db:
     * пишем только значимые изменения (%, питание, статус, экран, DND, >=0.5°C, особые события,
     * либо интервал >= 5 минут на зарядке / >= 15 минут при разряде), не создавая лишней нагрузки.
     */
    fun shouldRecordSample(prev: BatterySample?, next: BatterySample): Boolean {
        if (prev == null) return true
        if (next.ev != "bat" && next.ev != "tick") return true
        if (prev.pct != next.pct || prev.plug != next.plug || prev.st != next.st ||
            prev.scr != next.scr || prev.dnd != next.dnd) return true
        val prevT = prev.tempDc
        val nextT = next.tempDc
        if ((prevT == null) != (nextT == null)) return true
        if (prevT != null && nextT != null && abs(prevT - nextT) >= 5) return true
        val dt = next.ts - prev.ts
        return if (next.plugged) dt >= 5L * 60_000L else dt >= 15L * 60_000L
    }

    /**
     * Определение ночного расхода энергии по реальным интервалам без ЗУ.
     * Условия: без зарядки, длительность >= 3 часов, доля включённого экрана <= 5%,
     * перекрытие с ночным окном (22:00–09:00 локального времени) или режимом DND >= 70%.
     */
    fun detectNightDrain(
        samples: List<BatterySample>,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<NightDrainWindow> {
        if (samples.size < 2) return emptyList()
        val sorted = samples.sortedBy { it.ts }
        val result = mutableListOf<NightDrainWindow>()

        var segStart: BatterySample? = null
        var segLast: BatterySample? = null
        var totalMs = 0L
        var screenOnMs = 0L
        var dndMs = 0L
        var nightOverlapMs = 0L
        var elDeltaTotal = 0L
        var upDeltaTotal = 0L
        var hasClockDeltas = true
        var tmin = Double.POSITIVE_INFINITY
        var tmax = Double.NEGATIVE_INFINITY

        fun reset() {
            segStart = null
            segLast = null
            totalMs = 0L
            screenOnMs = 0L
            dndMs = 0L
            nightOverlapMs = 0L
            elDeltaTotal = 0L
            upDeltaTotal = 0L
            hasClockDeltas = true
            tmin = Double.POSITIVE_INFINITY
            tmax = Double.NEGATIVE_INFINITY
        }

        fun updateTemp(s: BatterySample) {
            s.tempC?.let {
                tmin = min(tmin, it)
                tmax = max(tmax, it)
            }
        }

        fun closeSegment() {
            val start = segStart
            val end = segLast
            if (start != null && end != null && totalMs >= MIN_NIGHT_MS) {
                val screenRatio = screenOnMs.toDouble() / totalMs
                val dndRatio = dndMs.toDouble() / totalMs
                val nightRatio = nightOverlapMs.toDouble() / totalMs
                val qualifies = screenRatio <= MAX_NIGHT_SCREEN_RATIO && (nightRatio >= 0.5 || dndRatio >= 0.7)
                if (qualifies && start.pct >= 0 && end.pct >= 0) {
                    val drop = (start.pct - end.pct).coerceAtLeast(0)
                    val hours = totalMs / 3_600_000.0
                    val rate = ChargeMath.round2(drop / hours)
                    val mahDrop = if (start.cc != null && end.cc != null && start.cc >= end.cc) {
                        ((start.cc - end.cc) / 1000.0).roundToInt()
                    } else null
                    val deepSleep = if (hasClockDeltas && elDeltaTotal > 0L) {
                        ((elDeltaTotal - upDeltaTotal).toDouble() / elDeltaTotal).coerceIn(0.0, 1.0)
                    } else null
                    val rating = when {
                        rate <= 0.6 -> "Отлично"
                        rate <= 1.2 -> "Норма"
                        else -> "Повышенный расход"
                    }
                    result += NightDrainWindow(
                        startTs = start.ts,
                        endTs = end.ts,
                        durationMin = (totalMs / 60_000L).toInt(),
                        pct0 = start.pct,
                        pct1 = end.pct,
                        pctDrop = drop,
                        drainPctPerHour = rate,
                        mahDrop = mahDrop,
                        deepSleepRatio = deepSleep,
                        screenOnRatio = screenRatio,
                        dndRatio = dndRatio,
                        tmin = if (tmin.isFinite()) ChargeMath.round1(tmin) else null,
                        tmax = if (tmax.isFinite()) ChargeMath.round1(tmax) else null,
                        rating = rating,
                    )
                }
            }
            reset()
        }

        for (i in sorted.indices) {
            val cur = sorted[i]
            if (cur.plugged || cur.ev == "shutdown" || cur.ev == "boot") {
                closeSegment()
                continue
            }
            val prev = segLast
            if (prev == null) {
                if (cur.scr == 0) {
                    segStart = cur
                    segLast = cur
                    updateTemp(cur)
                }
                continue
            }
            val dt = cur.ts - prev.ts
            if (dt <= 0L || dt > MAX_SAMPLE_GAP_MS) {
                closeSegment()
                if (cur.scr == 0) {
                    segStart = cur
                    segLast = cur
                    updateTemp(cur)
                }
                continue
            }
            // Если экран стал активно использоваться > 15 минут подряд, закрываем ночное окно до включения
            if (prev.scr == 1 && dt > 15L * 60_000L) {
                closeSegment()
                if (cur.scr == 0) {
                    segStart = cur
                    segLast = cur
                    updateTemp(cur)
                }
                continue
            }
            totalMs += dt
            if (prev.scr == 1) screenOnMs += dt
            if (prev.dnd >= 2) dndMs += dt
            if (isNightHour(prev.ts, timeZone) || isNightHour(cur.ts, timeZone)) nightOverlapMs += dt
            val dEl = cur.el - prev.el
            val dUp = cur.up - prev.up
            if (dEl > 0L && dUp >= 0L && dUp <= dEl + 5_000L) {
                elDeltaTotal += dEl
                upDeltaTotal += min(dUp, dEl)
            } else {
                hasClockDeltas = false
            }
            updateTemp(cur)
            segLast = cur
        }
        closeSegment()
        return result.sortedByDescending { it.startTs }
    }

    private fun isNightHour(ts: Long, timeZone: TimeZone): Boolean {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = ts }
        val h = cal.get(Calendar.HOUR_OF_DAY)
        return h >= 22 || h < 9
    }

    /**
     * Оценка состояния аккумулятора (остаточная ёмкость, разброс, циклы, SOH).
     * При числе валидных зарядок < 3 ёмкость и SOH не выдумываются (возвращается null + INSUFFICIENT).
     */
    fun assessHealth(
        allCharges: List<ChargeRecord>,
        windowCharges: List<ChargeRecord>,
        measuredHardwareCycles: Int?,
        designCapacityMah: Int?,
    ): HealthAssessment {
        val eqCycles = ChargeMath.round2(
            windowCharges.sumOf { (it.pct1 - it.pct0).coerceAtLeast(0) } / 100.0
        )
        val valid = allCharges
            .filter { it.capEst != null && (it.pct1 - it.pct0) >= ChargeMath.MIN_CAPACITY_DELTA_PCT }
            .sortedBy { it.start }
            .takeLast(20)
        val values = valid.mapNotNull { it.capEst }
        val hwCycles = measuredHardwareCycles?.takeIf { it > 0 }
            ?: allCharges.mapNotNull { it.cyc.takeIf { c -> c > 0 } }.maxOrNull()
        val design = designCapacityMah?.takeIf { it in 500..30_000 }

        if (values.size < MIN_HEALTH_SAMPLES) {
            return HealthAssessment(
                measuredHardwareCycles = hwCycles,
                equivalentCyclesInWindow = eqCycles,
                validCapacitySamples = values.size,
                estimatedCapacityMah = null,
                capacitySpreadMah = null,
                confidence = Confidence.INSUFFICIENT,
                designCapacityMah = design,
                sohPct = null,
                sohQuality = "missing",
                trendMahPerCharge = null,
            )
        }

        val sorted = values.sorted()
        val median = medianOf(sorted).roundToInt()
        val q1 = percentile(sorted, 0.25)
        val q3 = percentile(sorted, 0.75)
        val iqr = (q3 - q1).roundToInt().coerceAtLeast(0)
        val relSpread = if (median > 0) iqr.toDouble() / median else 1.0
        val confidence = when {
            values.size >= 6 && relSpread <= 0.08 -> Confidence.HIGH
            values.size >= 3 && relSpread <= 0.15 -> Confidence.MEDIUM
            else -> Confidence.LOW
        }
        val soh = design?.let { ChargeMath.round1(median * 100.0 / it).coerceIn(10.0, 130.0) }
        val trend = if (values.size >= 6) {
            val half = values.size / 2
            val firstMed = medianOf(values.take(half).sorted())
            val secondMed = medianOf(values.drop(half).sorted())
            ChargeMath.round1((secondMed - firstMed) / half.toDouble())
        } else null

        return HealthAssessment(
            measuredHardwareCycles = hwCycles,
            equivalentCyclesInWindow = eqCycles,
            validCapacitySamples = values.size,
            estimatedCapacityMah = median,
            capacitySpreadMah = iqr,
            confidence = confidence,
            designCapacityMah = design,
            sohPct = soh,
            sohQuality = DevicePassport.sohQuality(soh),
            trendMahPerCharge = trend,
        )
    }

    /** Формирует полный ежедневный / еженедельный / ежемесячный отчёт. */
    fun buildReport(
        period: ReportPeriod,
        nowMs: Long,
        allSamples: List<BatterySample>,
        allCharges: List<ChargeRecord>,
        measuredHardwareCycles: Int? = null,
        designCapacityMah: Int? = null,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): PeriodReport = buildReportForRange(
        fromMs = nowMs - period.days.toLong() * 24L * 3_600_000L,
        toMs = nowMs,
        period = period,
        allSamples = allSamples,
        allCharges = allCharges,
        precomputedNights = null,
        measuredHardwareCycles = measuredHardwareCycles,
        designCapacityMah = designCapacityMah,
        timeZone = timeZone,
        isCustomRange = false,
    )

    /** Формирует отчёт за произвольный период [fromMs..toMs] (включая удалённые/семейные данные). */
    fun buildReportForRange(
        fromMs: Long,
        toMs: Long,
        period: ReportPeriod = ReportPeriod.WEEK,
        allSamples: List<BatterySample>,
        allCharges: List<ChargeRecord>,
        precomputedNights: List<NightDrainWindow>? = null,
        measuredHardwareCycles: Int? = null,
        designCapacityMah: Int? = null,
        timeZone: TimeZone = TimeZone.getDefault(),
        isCustomRange: Boolean = false,
    ): PeriodReport {
        val windowStart = min(fromMs, toMs)
        val nowMs = max(fromMs, toMs)
        val samples = allSamples.filter { it.ts in windowStart..nowMs }.sortedBy { it.ts }
        val charges = allCharges.filter { it.end >= windowStart && it.start <= nowMs }.sortedBy { it.start }

        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }
        val daysWithData = buildSet {
            samples.forEach { add(dayFmt.format(Date(it.ts))) }
            charges.forEach { add(dayFmt.format(Date(it.start))) }
            precomputedNights?.filter { it.endTs in windowStart..nowMs }?.forEach { add(dayFmt.format(Date(it.endTs))) }
        }.size

        val totalChargedMah = charges.mapNotNull { it.mah?.takeIf { m -> m > 0 } }.sum()
        val measuredMahCount = charges.count { (it.mah ?: 0) > 0 }
        val totalChargedPct = charges.sumOf { (it.pct1 - it.pct0).coerceAtLeast(0) }
        val eqCycles = ChargeMath.round2(totalChargedPct / 100.0)

        val calibratedCharges = charges.filter { it.calKnown && it.avgW > 0.0 }
        val powerSource = calibratedCharges.ifEmpty { charges.filter { it.avgW > 0.0 } }
        val hasUncalibrated = charges.any { !it.calKnown && (it.avgW > 0.0 || it.peakW > 0.0) }
        val avgPowerW = powerSource.takeIf { it.isNotEmpty() }?.let { list ->
            val totalDur = list.sumOf { max(1, it.durationMin) }
            ChargeMath.round1(list.sumOf { it.avgW * max(1, it.durationMin) } / totalDur)
        }
        val peakPowerW = charges.mapNotNull { it.peakW.takeIf { p -> p > 0.0 } }.maxOrNull()?.let(ChargeMath::round1)
        val peakCurrentA = charges.mapNotNull { it.peakA.takeIf { a -> a > 0.0 } }.maxOrNull()?.let(ChargeMath::round1)
        val avgSpeed = charges.mapNotNull { it.speedPctPerHour }.takeIf { it.isNotEmpty() }?.average()?.let(ChargeMath::round1)
        val avgCare = charges.map { it.care }.takeIf { it.isNotEmpty() }?.average()?.let(ChargeMath::round1)

        // Температурный анализ и разряд по замерам
        val temps = buildList {
            samples.mapNotNullTo(this) { it.tempC }
            charges.mapNotNullTo(this) { it.tmin }
            charges.mapNotNullTo(this) { it.tmax }
        }
        val minTemp = temps.minOrNull()?.let(ChargeMath::round1)
        val maxTemp = temps.maxOrNull()?.let(ChargeMath::round1)
        val avgTemp = samples.mapNotNull { it.tempC }.takeIf { it.isNotEmpty() }?.average()?.let(ChargeMath::round1)

        var hot38Ms = 0L
        var hot41Ms = 0L
        var cold10Ms = 0L
        var dischargePct = 0
        var scrOnMs = 0L
        var scrOffMs = 0L
        var scrOnDrop = 0
        var scrOffDrop = 0
        var elOffTotal = 0L
        var upOffTotal = 0L

        for (i in 1 until samples.size) {
            val prev = samples[i - 1]
            val cur = samples[i]
            val dt = cur.ts - prev.ts
            if (dt <= 0L || dt > MAX_SAMPLE_GAP_MS) continue

            if (dt <= MAX_THERMAL_GAP_MS) {
                prev.tempC?.let { t ->
                    if (t >= 41.0) hot41Ms += dt
                    if (t >= 38.0) hot38Ms += dt
                    if (t < 10.0) cold10Ms += dt
                }
            }

            if (!prev.plugged && !cur.plugged && prev.ev != "shutdown" && cur.ev != "boot") {
                val drop = (prev.pct - cur.pct).coerceAtLeast(0)
                dischargePct += drop
                if (prev.scr == 1) {
                    scrOnMs += dt
                    scrOnDrop += drop
                } else {
                    scrOffMs += dt
                    scrOffDrop += drop
                    val dEl = cur.el - prev.el
                    val dUp = cur.up - prev.up
                    if (dEl > 0L && dUp >= 0L && dUp <= dEl + 5_000L) {
                        elOffTotal += dEl
                        upOffTotal += min(dUp, dEl)
                    }
                }
            }
        }

        val screenOnDrain = if (scrOnMs >= 15L * 60_000L) {
            ChargeMath.round1(scrOnDrop / (scrOnMs / 3_600_000.0))
        } else null
        val screenOffDrain = if (scrOffMs >= 60L * 60_000L) {
            ChargeMath.round2(scrOffDrop / (scrOffMs / 3_600_000.0))
        } else null
        val deepSleep = if (elOffTotal >= 30L * 60_000L) {
            ((elOffTotal - upOffTotal).toDouble() / elOffTotal).coerceIn(0.0, 1.0)
        } else null

        val nightWindows = precomputedNights
            ?.filter { it.endTs >= windowStart && it.startTs <= nowMs }
            ?.sortedByDescending { it.startTs }
            ?: detectNightDrain(samples, timeZone)
        val avgNight = nightWindows.takeIf { it.isNotEmpty() }?.map { it.drainPctPerHour }?.average()?.let(ChargeMath::round2)
        val health = assessHealth(allCharges, charges, measuredHardwareCycles, designCapacityMah)
        val buckets = buildBuckets(windowStart, nowMs, samples, charges, nightWindows, timeZone)

        return PeriodReport(
            period = period,
            windowStartTs = windowStart,
            windowEndTs = nowMs,
            daysWithData = daysWithData,
            sampleCount = samples.size,
            chargeCount = charges.size,
            totalChargedMah = totalChargedMah,
            measuredMahChargeCount = measuredMahCount,
            totalChargedPct = totalChargedPct,
            equivalentCycles = eqCycles,
            avgPowerW = avgPowerW,
            peakPowerW = peakPowerW,
            peakCurrentA = peakCurrentA,
            avgChargeSpeedPctPerHour = avgSpeed,
            avgCareScore = avgCare,
            minTempC = minTemp,
            maxTempC = maxTemp,
            avgTempC = avgTemp,
            hotMinutes38 = ChargeMath.round1(hot38Ms / 60_000.0),
            hotMinutes41 = ChargeMath.round1(hot41Ms / 60_000.0),
            coldMinutes10 = ChargeMath.round1(cold10Ms / 60_000.0),
            dischargePct = dischargePct,
            screenOnMinutes = ChargeMath.round1(scrOnMs / 60_000.0),
            screenOffMinutes = ChargeMath.round1(scrOffMs / 60_000.0),
            deepSleepRatio = deepSleep,
            screenOnDrainPctPerHour = screenOnDrain,
            screenOffDrainPctPerHour = screenOffDrain,
            nightWindows = nightWindows,
            avgNightDrainPctPerHour = avgNight,
            health = health,
            buckets = buckets,
            hasUncalibratedPower = hasUncalibrated,
            isCustomRange = isCustomRange,
        )
    }

    private fun buildBuckets(
        windowStart: Long,
        nowMs: Long,
        samples: List<BatterySample>,
        charges: List<ChargeRecord>,
        nights: List<NightDrainWindow>,
        timeZone: TimeZone,
    ): List<PeriodBucket> {
        val span = max(1L, nowMs - windowStart)
        val spanDays = ((span + 86_399_999L) / 86_400_000L).toInt().coerceAtLeast(1)
        val count = when {
            span <= 36L * 3_600_000L -> 6
            spanDays <= 10 -> spanDays.coerceAtLeast(2)
            else -> 10
        }
        val step = span / count
        val fmt = SimpleDateFormat(
            if (span <= 36L * 3_600_000L) "HH:mm" else "dd.MM",
            Locale("ru"),
        ).apply { this.timeZone = timeZone }

        return List(count) { idx ->
            val bStart = windowStart + idx * step
            val bEnd = if (idx == count - 1) nowMs + 1 else windowStart + (idx + 1) * step
            val bCharges = charges.filter { it.start in bStart until bEnd }
            val bSamples = samples.filter { it.ts in bStart until bEnd }
            val bNights = nights.filter { it.endTs in bStart until bEnd }
            val temps = buildList {
                bSamples.mapNotNullTo(this) { it.tempC }
                bCharges.mapNotNullTo(this) { it.tmax }
            }
            PeriodBucket(
                startTs = bStart,
                endTs = bEnd,
                label = fmt.format(Date(bStart)),
                chargeCount = bCharges.size,
                chargedMah = bCharges.mapNotNull { it.mah?.takeIf { m -> m > 0 } }.sum(),
                equivalentCycles = ChargeMath.round2(bCharges.sumOf { (it.pct1 - it.pct0).coerceAtLeast(0) } / 100.0),
                avgCare = bCharges.map { it.care }.takeIf { it.isNotEmpty() }?.average()?.let(ChargeMath::round1),
                avgPowerW = bCharges.mapNotNull { it.avgW.takeIf { w -> w > 0.0 } }.takeIf { it.isNotEmpty() }?.average()?.let(ChargeMath::round1),
                maxTempC = temps.maxOrNull()?.let(ChargeMath::round1),
                avgTempC = bSamples.mapNotNull { it.tempC }.takeIf { it.isNotEmpty() }?.average()?.let(ChargeMath::round1),
                nightDrainPctPerHour = bNights.map { it.drainPctPerHour }.takeIf { it.isNotEmpty() }?.average()?.let(ChargeMath::round2),
            )
        }
    }

    private fun medianOf(sorted: List<Int>): Double {
        val n = sorted.size
        if (n == 0) return 0.0
        return if (n % 2 == 1) sorted[n / 2].toDouble() else (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
    }

    private fun percentile(sorted: List<Int>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (p * (sorted.size - 1)).coerceIn(0.0, (sorted.size - 1).toDouble())
        val lo = idx.toInt()
        val hi = min(lo + 1, sorted.size - 1)
        val frac = idx - lo
        return sorted[lo] * (1.0 - frac) + sorted[hi] * frac
    }
}
