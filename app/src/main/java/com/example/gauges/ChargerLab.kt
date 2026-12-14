package com.example.gauges

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Лаборатория зарядных устройств: сравнение проводных и беспроводных сессий.
 * Мощность здесь — оценка на стороне АКБ (ток×напряжение), не мощность ЗУ и не потребление из сети.
 * Для КПД нужны внешние замеры на входе — поддерживается ручной ввод.
 */
object ChargerLab {
    data class ExternalMeter(
        val inputAvgW: Double?,
        val inputPeakW: Double?,
        val note: String = "",
    )

    data class SessionMetrics(
        val start: Long,
        val type: String,
        val wired: Boolean,
        val durationMin: Int,
        val pct0: Int,
        val pct1: Int,
        val mah: Int?,
        val avgW: Double,
        val peakW: Double,
        val speedPctPerHour: Double?,
        val tmin: Double?,
        val tmax: Double?,
        val deltaTempC: Double?,
        val hotMinutes35: Double?,
        val hold: String,
        val care: Int,
        val calKnown: Boolean,
        val screenHint: String,
        /** Сопоставимость: ключ для группировки похожих условий. */
        val compareKey: String,
        val external: ExternalMeter? = null,
        val estimatedEfficiency: Double? = null,
    )

    data class TypeProfile(
        val typeLabel: String,
        val sessionCount: Int,
        val avgPowerW: Double?,
        val peakPowerW: Double?,
        val avgSpeedPctPerHour: Double?,
        val avgTmaxC: Double?,
        val maxTmaxC: Double?,
        val avgDeltaTempC: Double?,
        val avgCare: Double?,
        val holdShare: Double?,
        val powerCv: Double?,
        val notes: List<String>,
    )

    data class Comparison(
        val wired: TypeProfile?,
        val wireless: TypeProfile?,
        val comparablePairs: List<Pair<SessionMetrics, SessionMetrics>>,
        val thermalInsight: String,
        val powerDisclaimer: String,
        val guidance: List<String>,
    )

    fun metricsFrom(ch: ChargeRecord, external: ExternalMeter? = null): SessionMetrics {
        val wired = ch.type.contains("провод", ignoreCase = true) ||
            ch.type.contains("USB", ignoreCase = true) ||
            ch.type.contains("док", ignoreCase = true)
        val wireless = ch.type.contains("беспровод", ignoreCase = true)
        val deltaT = if (ch.tmin != null && ch.tmax != null) ChargeMath.round1(ch.tmax - ch.tmin) else null
        val pctBand = when {
            ch.pct0 < 30 -> "low"
            ch.pct0 < 60 -> "mid"
            else -> "high"
        }
        val durBand = when {
            ch.durationMin < 20 -> "short"
            ch.durationMin < 90 -> "med"
            else -> "long"
        }
        val t0Band = when {
            ch.tmin == null -> "na"
            ch.tmin < 25 -> "cool"
            ch.tmin < 32 -> "warm"
            else -> "hot"
        }
        val kind = when {
            wireless -> "wireless"
            wired -> "wired"
            else -> "other"
        }
        val eff = if (external?.inputAvgW != null && external.inputAvgW > 0.1 && ch.avgW > 0) {
            ChargeMath.round2((ch.avgW / external.inputAvgW).coerceIn(0.0, 1.5))
        } else null
        return SessionMetrics(
            start = ch.start,
            type = ch.type,
            wired = wired && !wireless,
            durationMin = ch.durationMin,
            pct0 = ch.pct0,
            pct1 = ch.pct1,
            mah = ch.mah,
            avgW = ch.avgW,
            peakW = ch.peakW,
            speedPctPerHour = ch.speedPctPerHour,
            tmin = ch.tmin,
            tmax = ch.tmax,
            deltaTempC = deltaT,
            hotMinutes35 = null,
            hold = ch.hold,
            care = ch.care,
            calKnown = ch.calKnown,
            screenHint = "",
            compareKey = "$kind|$pctBand|$durBand|$t0Band",
            external = external,
            estimatedEfficiency = eff,
        )
    }

    /** Базовый тип без суффикса « (смена)» — для SUM/сводки, чтобы не терять сессии. */
    fun baseType(type: String): String =
        type.removeSuffix(" (смена)").trim().ifBlank { type }

    /**
     * Агрегация по типам ЗУ: учитывает и «провод (сеть) (смена)», и «беспроводная (смена)».
     * @param mergeShifted true — сливать «… (смена)» в базовый тип (итог = числу сессий).
     */
    fun aggregateByType(
        charges: List<ChargeRecord>,
        mergeShifted: Boolean = true,
    ): Map<String, TypeProfile> {
        val grouped = charges.groupBy { if (mergeShifted) baseType(it.type) else it.type.trim() }
        return grouped.mapValues { (label, list) ->
            profile(label, list.map { metricsFrom(it) })!!
        }
    }

    fun compare(charges: List<ChargeRecord>, externals: Map<Long, ExternalMeter> = emptyMap()): Comparison {
        val all = charges.map { metricsFrom(it, externals[it.start]) }
        val wiredSessions = all.filter { it.wired }
        val wirelessSessions = all.filter { !it.wired && it.type.contains("беспровод", ignoreCase = true) }
        val wiredProfile = profile("Проводная", wiredSessions)
        val wirelessProfile = profile("Беспроводная", wirelessSessions)
        val pairs = comparablePairs(wiredSessions, wirelessSessions)
        val thermal = when {
            wiredProfile?.avgTmaxC != null && wirelessProfile?.avgTmaxC != null -> {
                val d = wirelessProfile.avgTmaxC - wiredProfile.avgTmaxC
                when {
                    d >= 2.0 -> "Беспроводная в среднем горячее на ${"%.1f".format(d)}°C (макс. температура сессии) — ожидаемо из‑за потерь индукции."
                    d <= -2.0 -> "Проводная горячее на ${"%.1f".format(-d)}°C — проверьте быструю зарядку / чехол / нагрузку."
                    else -> "Средние пики температуры проводной и беспроводной сопоставимы (Δ ${"%.1f".format(abs(d))}°C)."
                }
            }
            else -> "Недостаточно сессий обоих типов для температурного сравнения."
        }
        return Comparison(
            wired = wiredProfile,
            wireless = wirelessProfile,
            comparablePairs = pairs,
            thermalInsight = thermal,
            powerDisclaimer = POWER_DISCLAIMER,
            guidance = buildList {
                add("Сравнивайте сессии с близким % старта, длительностью и начальной температурой (ключ сопоставимости).")
                if (pairs.isEmpty() && wiredSessions.isNotEmpty() && wirelessSessions.isNotEmpty()) {
                    add("Пар сопоставимых условий пока нет — накопите зарядки в overlapping диапазонах.")
                }
                add("Ручной ввод мощности со входа ЗУ позволяет оценить КПД; без него сравнивайте только профиль на АКБ.")
                if (all.any { !it.calKnown && it.avgW > 0 }) {
                    add("Часть мощностей без калибровки тока — только порядок величины.")
                }
            },
        )
    }

    private fun profile(label: String, sessions: List<SessionMetrics>): TypeProfile? {
        if (sessions.isEmpty()) return null
        val avgW = sessions.map { it.avgW }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()?.let { ChargeMath.round1(it) }
        val peakW = sessions.maxOfOrNull { it.peakW }?.takeIf { it > 0 }?.let { ChargeMath.round1(it) }
        val speeds = sessions.mapNotNull { it.speedPctPerHour }
        val tmaxs = sessions.mapNotNull { it.tmax }
        val deltas = sessions.mapNotNull { it.deltaTempC }
        val cares = sessions.map { it.care.toDouble() }
        val holdN = sessions.count { it.hold.isNotBlank() }
        val powerCv = sessions.map { it.avgW }.filter { it > 0 }.let { cv(it) }
        return TypeProfile(
            typeLabel = label,
            sessionCount = sessions.size,
            avgPowerW = avgW,
            peakPowerW = peakW,
            avgSpeedPctPerHour = speeds.takeIf { it.isNotEmpty() }?.average()?.let { ChargeMath.round1(it) },
            avgTmaxC = tmaxs.takeIf { it.isNotEmpty() }?.average()?.let { ChargeMath.round1(it) },
            maxTmaxC = tmaxs.maxOrNull()?.let { ChargeMath.round1(it) },
            avgDeltaTempC = deltas.takeIf { it.isNotEmpty() }?.average()?.let { ChargeMath.round1(it) },
            avgCare = cares.average().let { ChargeMath.round1(it) },
            holdShare = ChargeMath.round2(holdN.toDouble() / sessions.size),
            powerCv = powerCv,
            notes = buildList {
                if (powerCv != null && powerCv > 0.35) add("Нестабильная средняя мощность между сессиями (CV=${"%.2f".format(powerCv)})")
                val avgT = tmaxs.takeIf { it.isNotEmpty() }?.average()
                if ((avgT ?: 0.0) >= 38.0) add("Средний пик ≥38°C — ограничивайте длительный контакт")
            },
        )
    }

    private fun comparablePairs(
        wired: List<SessionMetrics>,
        wireless: List<SessionMetrics>,
    ): List<Pair<SessionMetrics, SessionMetrics>> {
        val out = mutableListOf<Pair<SessionMetrics, SessionMetrics>>()
        val usedW = mutableSetOf<Long>()
        for (a in wired.sortedByDescending { it.durationMin }) {
            val b = wireless
                .filter { it.start !in usedW }
                .filter { abs(it.pct0 - a.pct0) <= 15 }
                .filter { abs(it.durationMin - a.durationMin) <= max(20, a.durationMin / 2) }
                .filter {
                    if (a.tmin == null || it.tmin == null) true
                    else abs(it.tmin - a.tmin) <= 5.0
                }
                .minByOrNull {
                    abs(it.pct0 - a.pct0) + abs(it.durationMin - a.durationMin) / 10.0
                } ?: continue
            usedW += b.start
            out += a to b
            if (out.size >= 8) break
        }
        return out
    }

    private fun cv(values: List<Double>): Double? {
        if (values.size < 2) return null
        val m = values.average()
        if (abs(m) < 1e-9) return null
        val sd = sqrt(values.sumOf { val d = it - m; d * d } / (values.size - 1))
        return ChargeMath.round2(sd / abs(m))
    }

    const val POWER_DISCLAIMER =
        "Вт в приложении — оценка энергии, поступающей в аккумулятор (ток×напряжение АКБ), а не номинал ЗУ и не потребление из розетки."
}
