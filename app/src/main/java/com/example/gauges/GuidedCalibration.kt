package com.example.gauges

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Управляемая калибровка: пошаговый мастер.
 * Прерывание не портит действующий chargeCal — кандидат хранится отдельно до подтверждения.
 *
 * Шаги: PRECHECK → CONDITIONS → INSTRUCT → COLLECT → QUALITY → COMPUTE → COMPARE → CONTROL → CONFIRM
 */
object GuidedCalibration {
    private const val PREF = "guidedCalJson"
    const val TARGET_DELTA_PCT = 30
    const val TARGET_MAH = 300
    /** Контрольный сеанс: короче основного, но достаточно для проверки k (±15%). */
    const val CONTROL_DELTA_PCT = 15
    const val CONTROL_MAH = 150
    const val CONTROL_TOLERANCE = 0.15

    enum class Step(val title: String, val index: Int) {
        PRECHECK("Предварительная диагностика", 0),
        CONDITIONS("Пригодность условий", 1),
        INSTRUCT("Инструкция", 2),
        COLLECT("Сбор измерений", 3),
        QUALITY("Качество данных", 4),
        COMPUTE("Расчёт коэффициента", 5),
        COMPARE("Сравнение с действующим", 6),
        CONTROL("Контрольный сеанс", 7),
        CONFIRM("Подтверждение", 8),
        DONE("Готово", 9),
        ABORTED("Прервано", -1),
    }

    data class Candidate(
        val unit: Int,
        val sign: Int,
        val k: Double,
        val integ: Double,
        val dccMah: Double,
        val deltaPct: Int,
        val holdRatio: Double,
        val integShare: Double,
    )

    data class LivePoint(
        val ts: Long,
        val pct: Int?,
        val cur: Int?,
        val cc: Int?,
        val tempDc: Int?,
        val mv: Int?,
        val st: Int,
        val amps: Double?,
    )

    data class State(
        val step: Step = Step.PRECHECK,
        val startedAt: Long = 0L,
        val pct0: Int? = null,
        val cc0: Int? = null,
        val holdMs: Long = 0L,
        val integMs: Long = 0L,
        val integRawHour: Double = 0.0,
        val lastPct: Int? = null,
        val lastCc: Int? = null,
        val lastCur: Int? = null,
        val lastSt: Int = -1,
        val lastTs: Long = 0L,
        val samples: Int = 0,
        val points: List<LivePoint> = emptyList(),
        val candidate: Candidate? = null,
        val controlPct0: Int? = null,
        val controlCc0: Int? = null,
        val controlHoldMs: Long = 0L,
        val controlIntegMs: Long = 0L,
        val controlInteg: Double = 0.0,
        val controlStartedAt: Long = 0L,
        val controlOk: Boolean? = null,
        val controlNote: String = "",
        val journalWasOn: Boolean = false,
        val resultNote: String = "",
    ) {
        fun toJson(): JSONObject {
            val o = JSONObject()
                .put("step", step.name)
                .put("startedAt", startedAt)
                .put("pct0", pct0 ?: JSONObject.NULL)
                .put("cc0", cc0 ?: JSONObject.NULL)
                .put("holdMs", holdMs)
                .put("integMs", integMs)
                .put("integRawHour", integRawHour)
                .put("lastPct", lastPct ?: JSONObject.NULL)
                .put("lastCc", lastCc ?: JSONObject.NULL)
                .put("lastCur", lastCur ?: JSONObject.NULL)
                .put("lastSt", lastSt)
                .put("lastTs", lastTs)
                .put("samples", samples)
                .put("controlPct0", controlPct0 ?: JSONObject.NULL)
                .put("controlCc0", controlCc0 ?: JSONObject.NULL)
                .put("controlHoldMs", controlHoldMs)
                .put("controlIntegMs", controlIntegMs)
                .put("controlInteg", controlInteg)
                .put("controlStartedAt", controlStartedAt)
                .put("controlOk", controlOk ?: JSONObject.NULL)
                .put("controlNote", controlNote)
                .put("journalWasOn", journalWasOn)
                .put("resultNote", resultNote)
            candidate?.let { c ->
                o.put(
                    "candidate",
                    JSONObject()
                        .put("unit", c.unit).put("sign", c.sign).put("k", c.k)
                        .put("integ", c.integ).put("dccMah", c.dccMah)
                        .put("deltaPct", c.deltaPct).put("holdRatio", c.holdRatio)
                        .put("integShare", c.integShare),
                )
            }
            val pts = JSONArray()
            points.takeLast(120).forEach { p ->
                pts.put(
                    JSONObject()
                        .put("ts", p.ts).put("pct", p.pct ?: JSONObject.NULL)
                        .put("cur", p.cur ?: JSONObject.NULL).put("cc", p.cc ?: JSONObject.NULL)
                        .put("tempDc", p.tempDc ?: JSONObject.NULL).put("mv", p.mv ?: JSONObject.NULL)
                        .put("st", p.st).put("amps", p.amps ?: JSONObject.NULL),
                )
            }
            o.put("points", pts)
            return o
        }

        companion object {
            fun fromJson(o: JSONObject): State {
                val step = runCatching { Step.valueOf(o.optString("step", Step.PRECHECK.name)) }.getOrDefault(Step.PRECHECK)
                val cand = o.optJSONObject("candidate")?.let {
                    Candidate(
                        unit = it.optInt("unit"),
                        sign = it.optInt("sign"),
                        k = it.optDouble("k"),
                        integ = it.optDouble("integ"),
                        dccMah = it.optDouble("dccMah"),
                        deltaPct = it.optInt("deltaPct"),
                        holdRatio = it.optDouble("holdRatio"),
                        integShare = it.optDouble("integShare"),
                    )
                }
                val pts = o.optJSONArray("points")?.let { a ->
                    (0 until a.length()).mapNotNull { i ->
                        val p = a.optJSONObject(i) ?: return@mapNotNull null
                        LivePoint(
                            ts = p.optLong("ts"),
                            pct = if (p.isNull("pct")) null else p.optInt("pct"),
                            cur = if (p.isNull("cur")) null else p.optInt("cur"),
                            cc = if (p.isNull("cc")) null else p.optInt("cc"),
                            tempDc = if (p.isNull("tempDc")) null else p.optInt("tempDc"),
                            mv = if (p.isNull("mv")) null else p.optInt("mv"),
                            st = p.optInt("st"),
                            amps = if (p.isNull("amps")) null else p.optDouble("amps"),
                        )
                    }
                }.orEmpty()
                return State(
                    step = step,
                    startedAt = o.optLong("startedAt"),
                    pct0 = o.optNullableInt("pct0"),
                    cc0 = o.optNullableInt("cc0"),
                    holdMs = o.optLong("holdMs"),
                    integMs = o.optLong("integMs"),
                    integRawHour = o.optDouble("integRawHour"),
                    lastPct = o.optNullableInt("lastPct"),
                    lastCc = o.optNullableInt("lastCc"),
                    lastCur = o.optNullableInt("lastCur"),
                    lastSt = o.optInt("lastSt", -1),
                    lastTs = o.optLong("lastTs"),
                    samples = o.optInt("samples"),
                    points = pts,
                    candidate = cand,
                    controlPct0 = o.optNullableInt("controlPct0"),
                    controlCc0 = o.optNullableInt("controlCc0"),
                    controlHoldMs = o.optLong("controlHoldMs"),
                    controlIntegMs = o.optLong("controlIntegMs"),
                    controlInteg = o.optDouble("controlInteg"),
                    controlStartedAt = o.optLong("controlStartedAt"),
                    controlOk = if (o.isNull("controlOk")) null else o.optBoolean("controlOk"),
                    controlNote = o.optString("controlNote"),
                    journalWasOn = o.optBoolean("journalWasOn"),
                    resultNote = o.optString("resultNote"),
                )
            }

            private fun JSONObject.optNullableInt(key: String): Int? =
                if (!has(key) || isNull(key)) null else optInt(key)
        }
    }

    fun load(c: Context): State = try {
        State.fromJson(JSONObject(Cfg.p(c).getString(PREF, "{}") ?: "{}"))
    } catch (_: Exception) {
        State()
    }

    fun save(c: Context, s: State) {
        Cfg.p(c).edit().putString(PREF, s.toJson().toString()).apply()
    }

    fun isActive(c: Context): Boolean {
        val st = load(c)
        return st.startedAt > 0L && st.step != Step.DONE && st.step != Step.ABORTED
    }

    fun begin(c: Context, pct: Int?, cc: Int?): State {
        val journalWasOn = Journal.on(c)
        if (!journalWasOn) {
            Cfg.p(c).edit().putBoolean(Journal.KEY, true).apply()
            runCatching { Journal.event(c, "guided-cal") }
        }
        // Параллельно отмечаем классическую CalibrationSession для совместимости тиков Live.
        CalibrationSession.start(c, pct, cc)
        val s = State(
            step = Step.PRECHECK,
            startedAt = System.currentTimeMillis(),
            pct0 = pct,
            cc0 = cc,
            lastPct = pct,
            lastCc = cc,
            journalWasOn = journalWasOn,
        )
        save(c, s)
        return s
    }

    fun abort(c: Context): State {
        val prev = load(c)
        if (!prev.journalWasOn) {
            Cfg.p(c).edit().putBoolean(Journal.KEY, false).apply()
        }
        CalibrationSession.cancel(c)
        val s = prev.copy(
            step = Step.ABORTED,
            resultNote = "прервано пользователем — действующая калибровка не изменена",
        )
        save(c, s)
        return s
    }

    fun advance(c: Context): State {
        var s = load(c)
        s = when (s.step) {
            Step.PRECHECK -> s.copy(step = Step.CONDITIONS)
            Step.CONDITIONS -> s.copy(step = Step.INSTRUCT)
            Step.INSTRUCT -> s.copy(step = Step.COLLECT)
            Step.COLLECT -> {
                val q = quality(s)
                if (!q.sufficient) s else s.copy(step = Step.QUALITY)
            }
            Step.QUALITY -> {
                val cand = computeCandidate(s) ?: return s.copy(resultNote = "не удалось вычислить k")
                s.copy(step = Step.COMPUTE, candidate = cand)
            }
            Step.COMPUTE -> s.copy(step = Step.COMPARE)
            Step.COMPARE -> s.copy(
                step = Step.CONTROL,
                controlStartedAt = System.currentTimeMillis(),
                controlPct0 = s.lastPct,
                controlCc0 = s.lastCc,
                controlHoldMs = 0L,
                controlIntegMs = 0L,
                controlInteg = 0.0,
            )
            Step.CONTROL -> {
                val ctrl = evaluateControl(s)
                s.copy(step = Step.CONFIRM, controlOk = ctrl.first, controlNote = ctrl.second)
            }
            Step.CONFIRM -> s // подтверждение отдельным apply/reject
            else -> s
        }
        save(c, s)
        return s
    }

    fun applyCandidate(c: Context): State {
        val s = load(c)
        val cand = s.candidate ?: return s
        val old = Charges.cal(c)
        val ks = if (old.known && old.unit == cand.unit && old.sign == cand.sign) {
            (old.ks + cand.k).takeLast(10)
        } else {
            listOf(cand.k)
        }
        val n = Charges.Cal(cand.unit, cand.sign, ks, 0, Build.FINGERPRINT)
        Cfg.p(c).edit().putString("chargeCal", n.toJson().toString())
            .putString("lastCalNote", "управляемая: ${if (cand.unit == 1000) "мкА" else "мА"} ×${"%.2f".format(cand.k)}")
            .apply()
        CalibrationPassport.recordAccept(
            c, cand.unit, cand.sign, cand.k, ks, "guided",
            "управляемая калибровка ×${"%.2f".format(cand.k)}" +
                if (s.controlOk == true) " + контроль OK" else " (контроль: ${s.controlNote})",
            holdRatio = cand.holdRatio, dccMah = cand.dccMah, deltaPct = cand.deltaPct,
        )
        if (!s.journalWasOn) Cfg.p(c).edit().putBoolean(Journal.KEY, false).apply()
        CalibrationSession.finish(c, "управляемая калибровка принята")
        val done = s.copy(step = Step.DONE, resultNote = "принято ×${"%.2f".format(n.k)}")
        save(c, done)
        return done
    }

    fun rejectCandidate(c: Context): State {
        val s = load(c)
        CalibrationPassport.recordReject(
            c,
            reason = "пользователь отклонил кандидат ×${"%.2f".format(s.candidate?.k ?: 0.0)}",
            source = "guided",
            holdRatio = s.candidate?.holdRatio,
            dccMah = s.candidate?.dccMah,
            deltaPct = s.candidate?.deltaPct,
            k = s.candidate?.k,
            unit = s.candidate?.unit,
            sign = s.candidate?.sign,
        )
        if (!s.journalWasOn) Cfg.p(c).edit().putBoolean(Journal.KEY, false).apply()
        CalibrationSession.cancel(c)
        val done = s.copy(step = Step.DONE, resultNote = "отклонено — действующая калибровка сохранена")
        save(c, done)
        return done
    }

    fun tick(
        c: Context,
        pct: Int?,
        cc: Int?,
        st: Int,
        cur: Int?,
        tempDc: Int?,
        mv: Int?,
        now: Long = System.currentTimeMillis(),
    ): State {
        var s = load(c)
        if (s.step != Step.COLLECT && s.step != Step.CONTROL) return s
        val dt = if (s.lastTs > 0) (now - s.lastTs).coerceIn(0L, 60_000L) else 0L
        val cal = Charges.cal(c)
        val ccScaled = Charges.isCcScaled(c, cal)
        val amps = cur?.let { Charges.amps(it, cal, ccScaled) }
        val point = LivePoint(now, pct, cur, cc, tempDc, mv, st, amps)
        if (s.step == Step.COLLECT) {
            val holdAdd = if (st == 4) dt else 0L
            val integAdd = if (cur != null && cur != 0) dt else 0L
            val integInc = if (dt in 1..60_000L && cur != null && s.lastCur != null) {
                (cur + s.lastCur) / 2.0 * (dt / 3_600_000.0)
            } else 0.0
            s = s.copy(
                holdMs = s.holdMs + holdAdd,
                integMs = s.integMs + integAdd,
                integRawHour = s.integRawHour + integInc,
                lastPct = pct ?: s.lastPct,
                lastCc = cc ?: s.lastCc,
                lastCur = cur,
                lastSt = st,
                lastTs = now,
                samples = s.samples + 1,
                points = (s.points + point).takeLast(120),
            )
            CalibrationSession.tick(c, pct, cc, st, cur, dt)
        } else {
            // CONTROL
            val holdAdd = if (st == 4) dt else 0L
            val integAdd = if (cur != null && cur != 0) dt else 0L
            val integInc = if (dt in 1..60_000L && cur != null && s.lastCur != null) {
                (cur + s.lastCur) / 2.0 * (dt / 3_600_000.0)
            } else 0.0
            s = s.copy(
                controlHoldMs = s.controlHoldMs + holdAdd,
                controlIntegMs = s.controlIntegMs + integAdd,
                controlInteg = s.controlInteg + integInc,
                lastPct = pct ?: s.lastPct,
                lastCc = cc ?: s.lastCc,
                lastCur = cur,
                lastSt = st,
                lastTs = now,
                samples = s.samples + 1,
                points = (s.points + point).takeLast(120),
            )
        }
        save(c, s)
        return s
    }

    data class Quality(
        val deltaPct: Int,
        val dccMah: Double?,
        val holdRatio: Double,
        val integShare: Double,
        val sufficient: Boolean,
        val blockers: List<String>,
        val score: Int,
    )

    fun quality(s: State, now: Long = System.currentTimeMillis()): Quality {
        val deltaPct = if (s.pct0 != null && s.lastPct != null) (s.lastPct - s.pct0).coerceAtLeast(0) else 0
        val dcc = if (s.cc0 != null && s.lastCc != null) (s.lastCc - s.cc0) / 1000.0 else null
        val dur = (now - s.startedAt).coerceAtLeast(1L)
        val holdRatio = s.holdMs.toDouble() / dur
        val integShare = s.integMs.toDouble() / dur
        val blockers = mutableListOf<String>()
        if (holdRatio > ChargeMath.MAX_CAL_HOLD_RATIO) blockers += "Удержание порога ${(holdRatio * 100).toInt()}%"
        if (integShare < ChargeMath.MIN_CAL_INTEG_SHARE) blockers += "Мало замеров тока (${(integShare * 100).toInt()}%)"
        if (deltaPct < TARGET_DELTA_PCT) blockers += "Прирост $deltaPct% < $TARGET_DELTA_PCT%"
        if (dcc == null) blockers += "Нет CHARGE_COUNTER"
        else if (dcc < TARGET_MAH) blockers += "ΔмАч ${dcc.toInt()} < $TARGET_MAH"
        val score = listOf(
            if (deltaPct >= TARGET_DELTA_PCT) 25 else (deltaPct * 25 / TARGET_DELTA_PCT),
            if (dcc != null && dcc >= TARGET_MAH) 25 else ((dcc ?: 0.0) * 25 / TARGET_MAH).toInt().coerceIn(0, 25),
            if (holdRatio <= 0.1) 25 else if (holdRatio <= ChargeMath.MAX_CAL_HOLD_RATIO) 12 else 0,
            if (integShare >= ChargeMath.MIN_CAL_INTEG_SHARE) 25 else (integShare * 25 / ChargeMath.MIN_CAL_INTEG_SHARE).toInt(),
        ).sum().coerceIn(0, 100)
        return Quality(deltaPct, dcc, holdRatio, integShare, blockers.isEmpty(), blockers, score)
    }

    fun computeCandidate(s: State, now: Long = System.currentTimeMillis()): Candidate? {
        val q = quality(s, now)
        val dcc = q.dccMah ?: return null
        return when (
            val d = ChargeMath.evaluateCalibration(
                s.integRawHour, dcc, q.integShare, q.holdRatio, q.deltaPct,
                (now - s.startedAt).coerceAtLeast(1L) / 60_000.0,
            )
        ) {
            is CalibrationDecision.Accept -> Candidate(
                unit = d.unit, sign = d.sign, k = d.k,
                integ = s.integRawHour, dccMah = dcc, deltaPct = q.deltaPct,
                holdRatio = q.holdRatio, integShare = q.integShare,
            )
            is CalibrationDecision.Reject -> null
        }
    }

    fun conditionHints(snap: DeviceDiagnosticsSnapshot): List<String> {
        val hints = mutableListOf<String>()
        val pct = snap.sensors.find { it.id == "pct" }?.normalized?.substringBefore(' ')?.toIntOrNull()
        val st = snap.sensors.find { it.id == "status" }
        if (pct != null && pct > 70) hints += "Заряд $pct% — лучше начать с 20–50%, чтобы набрать +≥$TARGET_DELTA_PCT% до порога 80/85%."
        if (st?.quality?.contains("порог") == true) hints += "Сейчас удержание порога (st=4) — снимите лимит или дождитесь активного заряда."
        if (!snap.capabilities.hasCurrent) hints += "Нет CURRENT_* — управляемая калибровка тока невозможна на этом устройстве."
        if (!snap.capabilities.hasChargeCounter) hints += "Нет CHARGE_COUNTER — калибровка по Δcc недоступна."
        if (hints.isEmpty()) hints += "Условия выглядят пригодными: подключите питание без лимита 80/85% и экран можно выключить."
        return hints
    }

    fun instructions(): List<String> = listOf(
        "Отключите защиту батареи 80/85% на время теста (или остановите заряд до срабатывания порога).",
        "Желательно начать около 20–40%. Цель: прирост ≥$TARGET_DELTA_PCT% и ≥$TARGET_MAH мАч.",
        "Не переставляйте кабель; минимизируйте игры/навигацию (нагрев и ток нагрузки искажают картину).",
        "Это сверка ∫тока с ΔCHARGE_COUNTER на АКБ — не калибровка зарядного блока и не замер из розетки.",
        "Прерывание мастера сохраняет прежний рабочий коэффициент.",
    )

    private fun evaluateControl(s: State): Pair<Boolean, String> {
        val cand = s.candidate ?: return false to "нет кандидата"
        val pct0 = s.controlPct0 ?: return false to "нет старта контроля"
        val pct1 = s.lastPct ?: return false to "нет текущего %"
        val cc0 = s.controlCc0
        val cc1 = s.lastCc
        val deltaPct = (pct1 - pct0).coerceAtLeast(0)
        val dcc = if (cc0 != null && cc1 != null) (cc1 - cc0) / 1000.0 else null
        val dur = (System.currentTimeMillis() - s.controlStartedAt).coerceAtLeast(1L)
        val holdRatio = s.controlHoldMs.toDouble() / dur
        val integShare = s.controlIntegMs.toDouble() / dur
        if (deltaPct < CONTROL_DELTA_PCT && (dcc == null || dcc < CONTROL_MAH)) {
            return false to "контрольный прирост мал (Δ%=$deltaPct, ΔмАч=${dcc?.toInt() ?: "—"})"
        }
        if (dcc == null || dcc < 30) return false to "мало Δcc для контроля"
        if (holdRatio > ChargeMath.MAX_CAL_HOLD_RATIO) return false to "контроль на пороге"
        val decision = ChargeMath.evaluateCalibration(
            s.controlInteg, dcc, integShare, holdRatio, deltaPct, dur / 60_000.0,
        )
        return when (decision) {
            is CalibrationDecision.Reject -> false to "контроль отклонён: ${decision.reason}"
            is CalibrationDecision.Accept -> {
                if (decision.unit != cand.unit || decision.sign != cand.sign) {
                    false to "единицы/знак контроля не совпали"
                } else {
                    val rel = abs(decision.k / cand.k - 1.0)
                    if (rel <= CONTROL_TOLERANCE) {
                        true to "контроль ×${"%.2f".format(decision.k)} в пределах ±${(CONTROL_TOLERANCE * 100).toInt()}%"
                    } else {
                        false to "контроль ×${"%.2f".format(decision.k)} отличается на ${(rel * 100).roundToInt()}%"
                    }
                }
            }
        }
    }
}
