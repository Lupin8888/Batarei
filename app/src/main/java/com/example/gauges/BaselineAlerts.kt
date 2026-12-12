package com.example.gauges

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Персональный baseline и умные алерты деградации (ТЗ §4).
 *
 * Два профиля на deviceKey:
 * - [LongTermBaseline] — эталон «здорового» периода; обновляется только при стабильных
 *   хороших наблюдениях, никогда не «подстраивается» под деградацию.
 * - [AdaptiveProfile] — EWMA краткосрочного поведения для отделения временных изменений.
 *
 * Метод: медиана + MAD для эталона (устойчив к выбросам); EWMA (α=0.2) для адаптивного;
 * пороги в единицах robust z = |x − median| / (1.4826·MAD). Минимальная выборка и окна
 * заданы константами — деградация не объявляется по одной ночи/зарядке.
 */
object BaselineAlerts {
    const val MIN_NIGHTS_LONG = 7
    const val MIN_CAP_SAMPLES_LONG = 5
    const val MIN_SPEED_SAMPLES = 5
    const val ADAPTIVE_ALPHA = 0.2
    const val COOLDOWN_MS = 36L * 3_600_000L
    const val MIN_WORSEN_STREAK = 3

    /** Robust z для WARN / CRITICAL по ночному расходу и ёмкости. */
    const val Z_WATCH = 1.5
    const val Z_WARN = 2.5
    const val Z_CRIT = 3.5

    /** Абсолютные температурные пороги — без baseline (ТЗ §4). */
    const val TEMP_INFO_C = 38.0
    const val TEMP_WARN_C = 41.0
    const val TEMP_CRIT_C = 45.0

    enum class Level(val label: String) {
        INFO("Информация"),
        WATCH("Наблюдение"),
        WARN("Предупреждение"),
        CRITICAL("Критическое"),
    }

    enum class Kind(val label: String) {
        NIGHT_DRAIN("Ночной расход"),
        CAPACITY("Ёмкость / SOH"),
        CHARGE_SPEED("Скорость зарядки"),
        TEMP_REST("Температура покоя"),
        TEMP_CHARGE("Температура зарядки"),
        SENSOR("Датчик / калибровка"),
        CONDITION_SHIFT("Смена условий"),
    }

    data class Observation(
        val ts: Long,
        val nightDrainPctPerHour: Double? = null,
        val capEstMah: Int? = null,
        val sohPct: Double? = null,
        val restTempC: Double? = null,
        val chargeTempMaxC: Double? = null,
        val chargeSpeedPctPerHour: Double? = null,
        val calStable: Boolean? = null,
        val screenHeavy: Boolean = false,
        val androidChanged: Boolean = false,
        val chargerChanged: Boolean = false,
    )

    data class LongTermBaseline(
        val nightMedian: Double? = null,
        val nightMad: Double? = null,
        val nightN: Int = 0,
        val capMedian: Double? = null,
        val capMad: Double? = null,
        val capN: Int = 0,
        val sohMedian: Double? = null,
        val speedMedian: Double? = null,
        val speedMad: Double? = null,
        val speedN: Int = 0,
        val restTempMedian: Double? = null,
        val chargeTempMedian: Double? = null,
        val builtFromTs: Long = 0L,
        val builtToTs: Long = 0L,
    )

    data class AdaptiveProfile(
        val nightEwma: Double? = null,
        val capEwma: Double? = null,
        val speedEwma: Double? = null,
        val updatedAt: Long = 0L,
    )

    data class Alert(
        val level: Level,
        val kind: Kind,
        val title: String,
        val detected: String,
        val comparedTo: String,
        val deviation: String,
        val durationNote: String,
        val sampleSize: Int,
        val confidence: Confidence,
        val actions: List<String>,
        val fingerprint: String,
    )

    data class Evaluation(
        val baseline: LongTermBaseline,
        val adaptive: AdaptiveProfile,
        val alerts: List<Alert>,
        val skippedReason: String? = null,
    )

    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 0) (s[m - 1] + s[m]) / 2.0 else s[m]
    }

    fun mad(values: List<Double>, med: Double? = median(values)): Double? {
        if (med == null || values.isEmpty()) return null
        return median(values.map { abs(it - med) })
    }

    fun robustZ(value: Double, med: Double?, mad: Double?): Double? {
        if (med == null || mad == null) return null
        val scale = 1.4826 * mad
        // Нулевой MAD (все точки эталона одинаковы): оцениваем относительный сдвиг,
        // чтобы не получать ∞/NaN и всё же ловить устойчивый уход от эталона.
        if (scale < 1e-9) {
            val delta = abs(value - med)
            if (delta < 1e-9) return 0.0
            val rel = delta / maxOf(abs(med), 0.25)
            return rel * Z_WARN // ~2.5 «варнов» при удвоении / сдвиге на 0.25 %/ч
        }
        return (value - med) / scale
    }

    fun ewma(prev: Double?, next: Double, alpha: Double = ADAPTIVE_ALPHA): Double =
        if (prev == null) next else alpha * next + (1 - alpha) * prev

    /**
     * Долгосрочный эталон: только «нормальная» половина истории (лучшие наблюдения),
     * чтобы деградация не стала новой нормой.
     */
    fun buildLongTerm(history: List<Observation>): LongTermBaseline {
        if (history.isEmpty()) return LongTermBaseline()
        val nights = history.mapNotNull { it.nightDrainPctPerHour }.filter { it.isFinite() && it >= 0 }
        val caps = history.mapNotNull { it.capEstMah?.toDouble() }.filter { it in 300.0..30_000.0 }
        val sohs = history.mapNotNull { it.sohPct }.filter { it.isFinite() && it in 1.0..150.0 }
        val speeds = history.mapNotNull { it.chargeSpeedPctPerHour }.filter { it.isFinite() && it > 0 }
        val restT = history.mapNotNull { it.restTempC }.filter { it.isFinite() }
        val chgT = history.mapNotNull { it.chargeTempMaxC }.filter { it.isFinite() }

        // Для ночного расхода эталон — нижние 70% (меньший расход = здоровее).
        val nightRef = nights.sorted().let { if (it.size >= MIN_NIGHTS_LONG) it.take((it.size * 0.7).toInt().coerceAtLeast(MIN_NIGHTS_LONG)) else it }
        // Для ёмкости — верхние 70%.
        val capRef = caps.sortedDescending().let { if (it.size >= MIN_CAP_SAMPLES_LONG) it.take((it.size * 0.7).toInt().coerceAtLeast(MIN_CAP_SAMPLES_LONG)) else it }
        val speedRef = speeds.sortedDescending().let { if (it.size >= MIN_SPEED_SAMPLES) it.take((it.size * 0.7).toInt().coerceAtLeast(MIN_SPEED_SAMPLES)) else it }

        val nMed = median(nightRef)
        val cMed = median(capRef)
        val sMed = median(speedRef)
        return LongTermBaseline(
            nightMedian = nMed,
            nightMad = mad(nightRef, nMed),
            nightN = nightRef.size,
            capMedian = cMed,
            capMad = mad(capRef, cMed),
            capN = capRef.size,
            sohMedian = median(sohs),
            speedMedian = sMed,
            speedMad = mad(speedRef, sMed),
            speedN = speedRef.size,
            restTempMedian = median(restT),
            chargeTempMedian = median(chgT),
            builtFromTs = history.minOf { it.ts },
            builtToTs = history.maxOf { it.ts },
        )
    }

    fun updateAdaptive(prev: AdaptiveProfile, obs: Observation, now: Long = obs.ts): AdaptiveProfile {
        var night = prev.nightEwma
        var cap = prev.capEwma
        var speed = prev.speedEwma
        obs.nightDrainPctPerHour?.takeIf { it.isFinite() && it >= 0 }?.let { night = ewma(night, it) }
        obs.capEstMah?.takeIf { it in 300..30_000 }?.let { cap = ewma(cap, it.toDouble()) }
        obs.chargeSpeedPctPerHour?.takeIf { it.isFinite() && it > 0 }?.let { speed = ewma(speed, it) }
        return AdaptiveProfile(nightEwma = night, capEwma = cap, speedEwma = speed, updatedAt = now)
    }

    /**
     * Оценка алертов. [recentWorseCount] — число подряд идущих ухудшений по тому же kind
     * (защита от единичных выбросов). [lastAlertAt] — fingerprint → ts для cooldown/дедупа.
     */
    fun evaluate(
        history: List<Observation>,
        latest: Observation,
        recentWorseCount: Map<Kind, Int> = emptyMap(),
        lastAlertAt: Map<String, Long> = emptyMap(),
        now: Long = latest.ts,
    ): Evaluation {
        val baseline = buildLongTerm(history)
        val adaptive = history.fold(AdaptiveProfile()) { acc, o -> updateAdaptive(acc, o) }
            .let { updateAdaptive(it, latest, now) }

        if (latest.androidChanged || latest.chargerChanged || latest.screenHeavy) {
            val cond = Alert(
                level = Level.INFO,
                kind = Kind.CONDITION_SHIFT,
                title = "Смена условий наблюдения",
                detected = when {
                    latest.androidChanged -> "Обновление Android"
                    latest.chargerChanged -> "Смена зарядного устройства / типа"
                    else -> "Высокая активность экрана в окне"
                },
                comparedTo = "Долгосрочный эталон временно не применяется как вердикт деградации",
                deviation = "—",
                durationNote = "текущее окно",
                sampleSize = history.size,
                confidence = Confidence.MEDIUM,
                actions = listOf("Повторить оценку через несколько сопоставимых ночей/зарядок"),
                fingerprint = "condition-${latest.ts / 86_400_000L}",
            )
            return Evaluation(baseline, adaptive, listOf(cond), skippedReason = "condition_shift")
        }

        val out = mutableListOf<Alert>()

        // Температура зарядки — абсолютные пороги, без baseline.
        latest.chargeTempMaxC?.let { t ->
            val lvl = when {
                t >= TEMP_CRIT_C -> Level.CRITICAL
                t >= TEMP_WARN_C -> Level.WARN
                t >= TEMP_INFO_C -> Level.INFO
                else -> null
            }
            if (lvl != null) {
                out += Alert(
                    level = lvl,
                    kind = Kind.TEMP_CHARGE,
                    title = "Температура при зарядке",
                    detected = "Макс. $t °C",
                    comparedTo = "Абсолютные пороги ${TEMP_INFO_C.toInt()}/${TEMP_WARN_C.toInt()}/${TEMP_CRIT_C.toInt()} °C (без baseline)",
                    deviation = "+${ChargeMath.round1(t - TEMP_INFO_C)} °C от информационного порога",
                    durationNote = "текущая / последняя сессия",
                    sampleSize = 1,
                    confidence = Confidence.HIGH,
                    actions = listOf("Снять чехол", "Заряжать в прохладе", "Избегать зарядки под нагрузкой"),
                    fingerprint = "temp-chg-${lvl.name}-${latest.ts / 3_600_000L}",
                )
            }
        }

        latest.nightDrainPctPerHour?.let { rate ->
            if (baseline.nightN >= MIN_NIGHTS_LONG) {
                val z = robustZ(rate, baseline.nightMedian, baseline.nightMad)
                val streak = recentWorseCount[Kind.NIGHT_DRAIN] ?: 0
                val lvl = levelFromZ(z, higherIsWorse = true)
                if (lvl != null && streak + 1 >= MIN_WORSEN_STREAK) {
                    out += metricAlert(
                        level = lvl,
                        kind = Kind.NIGHT_DRAIN,
                        title = "Устойчивый рост ночного расхода",
                        detected = "$rate %/ч",
                        baselineLabel = "медиана эталона ${baseline.nightMedian} %/ч (n=${baseline.nightN})",
                        z = z,
                        streak = streak + 1,
                        sampleSize = baseline.nightN,
                        actions = listOf(
                            "Проверить автозапуск и фон приложений",
                            "Сравнить с глубоким сном на экране аналитики",
                            "Исключить ночную активность экрана",
                        ),
                    )
                }
            }
        }

        latest.capEstMah?.let { cap ->
            if (baseline.capN >= MIN_CAP_SAMPLES_LONG) {
                val z = robustZ(cap.toDouble(), baseline.capMedian, baseline.capMad)
                val streak = recentWorseCount[Kind.CAPACITY] ?: 0
                // Для ёмкости хуже = меньше значения → инвертируем знак z
                val worseZ = z?.let { -it }
                val lvl = levelFromZ(worseZ, higherIsWorse = true)
                if (lvl != null && streak + 1 >= MIN_WORSEN_STREAK) {
                    out += metricAlert(
                        level = lvl,
                        kind = Kind.CAPACITY,
                        title = "Снижение расчётной ёмкости",
                        detected = "$cap мАч" + (latest.sohPct?.let { " (SOH ${ChargeMath.round1(it)}%)" } ?: ""),
                        baselineLabel = "медиана эталона ${baseline.capMedian?.toInt()} мАч (n=${baseline.capN})",
                        z = worseZ,
                        streak = streak + 1,
                        sampleSize = baseline.capN,
                        actions = listOf(
                            "Нужны ≥${MIN_CAP_SAMPLES_LONG} валидных зарядок ≥+30%",
                            "Сверить с аппаратными циклами, если доступны",
                            "Не делать вывод по одной сессии",
                        ),
                    )
                }
            }
        }

        latest.chargeSpeedPctPerHour?.let { sp ->
            if (baseline.speedN >= MIN_SPEED_SAMPLES) {
                val z = robustZ(sp, baseline.speedMedian, baseline.speedMad)
                val worseZ = z?.let { -it }
                val streak = recentWorseCount[Kind.CHARGE_SPEED] ?: 0
                val lvl = levelFromZ(worseZ, higherIsWorse = true)
                if (lvl != null && streak + 1 >= MIN_WORSEN_STREAK && !latest.chargerChanged) {
                    out += metricAlert(
                        level = lvl,
                        kind = Kind.CHARGE_SPEED,
                        title = "Замедление зарядки при сопоставимых условиях",
                        detected = "$sp %/ч",
                        baselineLabel = "медиана эталона ${baseline.speedMedian} %/ч (n=${baseline.speedN})",
                        z = worseZ,
                        streak = streak + 1,
                        sampleSize = baseline.speedN,
                        actions = listOf("Проверить кабель и блок", "Учесть температуру и порог 80/85%"),
                    )
                }
            }
        }

        if (latest.calStable == false) {
            out += Alert(
                level = Level.WATCH,
                kind = Kind.SENSOR,
                title = "Нестабильная калибровка тока",
                detected = "Последние сессии отклонены или коэффициент скачет",
                comparedTo = "Стабильный коэффициент калибровки устройства",
                deviation = "качество измерений снижено",
                durationNote = "текущий период",
                sampleSize = history.size,
                confidence = Confidence.MEDIUM,
                actions = listOf("Провести контролируемую зарядку без удержания порога", "Открыть экран диагностики"),
                fingerprint = "cal-unstable-${now / 86_400_000L}",
            )
        }

        val filtered = out.filter { a ->
            val prev = lastAlertAt[a.fingerprint]
            prev == null || now - prev >= COOLDOWN_MS
        }

        val skip = when {
            baseline.nightN < MIN_NIGHTS_LONG && baseline.capN < MIN_CAP_SAMPLES_LONG ->
                "insufficient_baseline"
            else -> null
        }
        return Evaluation(baseline, adaptive, filtered, skippedReason = skip)
    }

    private fun levelFromZ(z: Double?, higherIsWorse: Boolean): Level? {
        if (z == null || !z.isFinite()) return null
        val v = if (higherIsWorse) z else -z
        return when {
            v >= Z_CRIT -> Level.CRITICAL
            v >= Z_WARN -> Level.WARN
            v >= Z_WATCH -> Level.WATCH
            else -> null
        }
    }

    private fun metricAlert(
        level: Level,
        kind: Kind,
        title: String,
        detected: String,
        baselineLabel: String,
        z: Double?,
        streak: Int,
        sampleSize: Int,
        actions: List<String>,
    ): Alert {
        val conf = when {
            sampleSize >= 14 && streak >= 5 -> Confidence.HIGH
            sampleSize >= MIN_NIGHTS_LONG && streak >= MIN_WORSEN_STREAK -> Confidence.MEDIUM
            else -> Confidence.LOW
        }
        return Alert(
            level = level,
            kind = kind,
            title = title,
            detected = detected,
            comparedTo = baselineLabel,
            deviation = z?.let { "robust z = ${ChargeMath.round2(it)} (пороги $Z_WATCH/$Z_WARN/$Z_CRIT)" } ?: "—",
            durationNote = "устойчиво $streak окон подряд (мин. $MIN_WORSEN_STREAK)",
            sampleSize = sampleSize,
            confidence = conf,
            actions = actions,
            fingerprint = "${kind.name}-$level-$streak",
        )
    }

    /** Вспомогательная оценка разброса для тестов/доков. */
    fun sampleStd(values: List<Double>): Double? {
        if (values.size < 2) return null
        val m = values.average()
        return sqrt(values.sumOf { val d = it - m; d * d } / (values.size - 1))
    }
}
