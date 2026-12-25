package com.example.gauges

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Этап 2 аналитики (0.41): отчёт по каждой зарядке этого телефона + автокалибровка тока.
 * Источник — те же снимки, что у журнала (Journal.snapshot): по событиям батареи и по таймеру сервиса
 * (5 с при зарядке). Работает независимо от переключателя журнала. мАч — только по счётчику (cc),
 * ток — для мощности и пиков. Отчёт хранится на телефоне (charges.db) и уходит строкой в лист «Зарядки».
 */
object Charges {
    const val KEY_REPORTS = "chargeReports"   // отчёты о зарядках (по умолчанию включены)
    private const val STATE = "chargeSession"
    private const val CAL = "chargeCal"
    private const val MERGE_MS = 120_000L     // сняли и вернули на ЗУ за 2 мин — та же зарядка
    private const val MAX_GAP_MS = 60_000L    // ток интегрируем только по замерам не реже раза в минуту
    fun on(c: Context) = Cfg.p(c).getBoolean(KEY_REPORTS, true)

    // ───────── сессия зарядки (переживает перезапуск сервиса) ─────────
    private class S(val o: JSONObject) {
        var start: Long get() = o.optLong("start"); set(v) { o.put("start", v) }
        var last: Long get() = o.optLong("last"); set(v) { o.put("last", v) }
        var unplugAt: Long get() = o.optLong("unplugAt", 0); set(v) { o.put("unplugAt", v) }
        fun i(k: String, d: Int = 0) = o.optInt(k, d)
        fun l(k: String, d: Long = 0) = o.optLong(k, d)
        fun d(k: String, d: Double = 0.0) = o.optDouble(k, d)
        fun put(k: String, v: Any) { o.put(k, v) }
    }

    @Volatile private var cur: S? = null
    @Volatile private var prev: Journal.Row? = null

    private fun load(c: Context): S? = cur ?: Cfg.p(c).getString(STATE, null)?.let { try { S(JSONObject(it)) } catch (e: Exception) { null } }?.also { cur = it }
    private fun save(c: Context, s: S?) { cur = s; Cfg.p(c).edit().apply { if (s == null) remove(STATE) else putString(STATE, s.o.toString()) }.apply() }

    /** Каждый снимок батареи (событие или таймер). Вызывается из сервиса в главном потоке. */
    fun sample(c: Context, r: Journal.Row) {
        Critical.check(c, r)
        if (!on(c)) return
        var s = load(c)
        val plugged = r.plug > 0
        val p = prev; prev = r
        if (s == null) {
            if (!plugged) return
            s = S(JSONObject()); s.start = r.ts
            s.put("pct0", r.pct); s.put("cc0", r.cc ?: Int.MIN_VALUE); s.put("plug", r.plug)
            s.put("tmin", r.t ?: 9999); s.put("tmax", r.t ?: -9999); s.put("cyc", r.cyc ?: -1)
            s.put("fp", Build.FINGERPRINT)
        } else if (s.unplugAt > 0) {
            if (plugged && r.ts - s.unplugAt <= MERGE_MS) s.unplugAt = 0                  // вернули на ЗУ — продолжаем
            else if (r.ts - s.unplugAt > MERGE_MS || plugged) { finish(c, s); save(c, null); prev = null; if (plugged) sample(c, r); return }
        }
        if (!plugged) { if (s.unplugAt == 0L) { s.unplugAt = r.ts; s.put("pct1", r.pct); r.cc?.let { s.put("cc1", it) } }; save(c, s); return }
        // накопление
        s.put("plug", if (s.i("plug") != r.plug && s.l("plugMix") == 0L) { s.put("plugMix", 1L); r.plug } else r.plug)
        r.t?.let { t -> s.put("tmin", min(s.i("tmin", 9999), t)); s.put("tmax", max(s.i("tmax", -9999), t)) }
        s.put("pct1", r.pct); s.put("pctMax", max(s.i("pctMax"), r.pct)); r.cc?.let { s.put("cc1", it) }
        val dtMs = if (p != null && p.plug > 0 && s.last > 0) (r.ts - s.last).coerceAtLeast(0) else 0
        if (dtMs in 1..MAX_GAP_MS && r.cur != null && p?.cur != null) {
            val h = dtMs / 3_600_000.0
            s.put("integ", s.d("integ") + (r.cur + p.cur) / 2.0 * h)          // сырые единицы × ч
            s.put("integMs", s.l("integMs") + dtMs)
            if (r.mv != null && p.mv != null) s.put("pInteg", s.d("pInteg") + (r.cur.toDouble() * r.mv + p.cur.toDouble() * p.mv) / 2.0 * h) // сырые×мВ×ч
        }
        if (dtMs in 1..10 * 60_000L) {
            val dt = dtMs.toDouble()
            r.t?.let { t -> addBand(s, t, dt) }
            if (r.st == 4) s.put("holdMs", s.l("holdMs") + dtMs)                // держит порог (не заряжается на ЗУ)
            if (r.pct >= 100) s.put("fullMs", s.l("fullMs") + dtMs)
            if (r.scr == 1) s.put("scrMs", s.l("scrMs") + dtMs)
        }
        if (r.st == 4 && s.i("holdPct", -1) < 0) { s.put("holdPct", r.pct); Journal.event(c, "porog") }
        // Фиксируем пики обоих знаков и максимальный модуль тока, чтобы до первой калибровки
        // (когда направление знака тока ещё не известно) не потерять пик и не ошибиться в единицах мА/мкА.
        r.cur?.let { raw ->
            val absRaw = abs(raw)
            if (absRaw > s.i("maxAbsCur")) s.put("maxAbsCur", absRaw)
            if (raw > s.i("peakPosRaw")) { s.put("peakPosRaw", raw); r.mv?.let { s.put("peakPosMv", it) } }
            if (raw < s.i("peakNegRaw")) { s.put("peakNegRaw", raw); r.mv?.let { s.put("peakNegMv", it) } }
            val sg = cal(c).sign
            if (raw * sg > s.i("peakRaw") * sg) { s.put("peakRaw", raw); r.mv?.let { s.put("peakMv", it) } }
        }
        s.last = r.ts
        save(c, s)
    }

    /** Минуты в температурных полосах для бережности (ключи в десятых °C). */
    private fun addBand(s: S, t: Int, dtMs: Double) {
        val k = when { t >= 410 -> "h41"; t >= 380 -> "h38"; t >= 350 -> "h35"; t < 0 -> "c0"; t < 50 -> "c5"; t < 100 -> "c10"; else -> null } ?: return
        s.put(k, s.d(k) + dtMs / 60_000.0)
    }

    /** Есть ли незакрытая зарядка, ждущая истечения MERGE_MS после отключения ЗУ. */
    fun hasPendingUnplug(c: Context): Boolean = (load(c)?.unplugAt ?: 0L) > 0L

    /** Отключили ЗУ больше 2 минут назад — закрыть зарядку (вызывается сервисом по таймеру). */
    fun closeIfDone(c: Context) {
        val s = load(c) ?: return
        if (s.unplugAt > 0 && System.currentTimeMillis() - s.unplugAt > MERGE_MS) { finish(c, s); save(c, null); prev = null }
    }

    // ───────── калибровка тока ─────────
    data class Cal(val unit: Int, val sign: Int, val ks: List<Double>, val bad: Int, val fp: String) {
        val k get() = if (ks.isEmpty()) 1.0 else ks.sorted()[ks.size / 2]
        val known get() = ks.isNotEmpty()
        fun text(ccScaled: Boolean = false): String = if (!known) "ток: ещё не откалиброван (нужна зарядка ≥ 30 мАч)" else
            "ток: ${if (unit == 1000) "мкА" else "мА"}, ${if (sign > 0) "«+» = заряд" else "«−» = заряд"}, " +
                (if (ccScaled) "счётчик ×${"%.2f".format(k)}" else "поправка ÷${"%.2f".format(k)}") +
                " (${ks.size} зар.)" + if (bad >= 3) " · калибровка сбилась" else ""
        fun toJson() = JSONObject().put("unit", unit).put("sign", sign).put("ks", JSONArray(ks)).put("bad", bad).put("fp", fp)
    }

    fun cal(c: Context): Cal = try {
        val o = JSONObject(Cfg.p(c).getString(CAL, null) ?: "{}")
        val a = o.optJSONArray("ks") ?: JSONArray()
        Cal(o.optInt("unit", 0), o.optInt("sign", 1), (0 until a.length()).map { a.getDouble(it) }, o.optInt("bad"), o.optString("fp"))
    } catch (e: Exception) { Cal(0, 1, emptyList(), 0, "") }

    /** Единицы до первой калибровки — по порядку величины: больше 20 000 похоже на мкА. */
    private fun unitGuess(raw: Int, c: Cal) = if (c.unit != 0) c.unit else if (abs(raw) > 20_000) 1000 else 1

    fun isCcScaled(c: Context, cal: Cal = cal(c)): Boolean =
        DevicePassport.isScaledChargeCounter(cal.known, cal.k, DevicePassport.ensureDesignCapacity(c))

    /** Сырой ток → амперы с учётом единиц, знака и поправки устройства. */
    fun amps(raw: Int, c: Cal, ccScaled: Boolean = false) =
        raw.toDouble() * c.sign / unitGuess(raw, c) / (if (c.known && !ccScaled) c.k else 1.0) / 1000.0

    /**
     * ∫ток / Δcc после зарядки: единицы (×1 мА или ×1000 мкА) — по порядку величины, знак — по знаку отношения,
     * свой коэффициент k хранится по устройству (медиана последних 10). Обновился Android — история с нуля.
     * Сбилась: три зарядки подряд k отличается от своей медианы больше чем на 25%.
     * Сессии с длительным удержанием порога / малым активным зарядом коэффициент не обновляют (0.45).
     */
    private fun calibrate(
        c: Context,
        integ: Double,
        dcc: Double,
        integShare: Double,
        holdRatio: Double,
        deltaPct: Int,
        durationMin: Double,
    ): String {
        when (val decision = ChargeMath.evaluateCalibration(integ, dcc, integShare, holdRatio, deltaPct, durationMin)) {
            is CalibrationDecision.Reject -> {
                val note = "без калибровки: ${decision.reason}"
                Cfg.p(c).edit().putString("lastCalNote", note).apply()
                CalibrationPassport.recordReject(
                    c, reason = decision.reason, source = "auto",
                    holdRatio = holdRatio, dccMah = dcc, deltaPct = deltaPct,
                )
                return note
            }
            is CalibrationDecision.Accept -> {
                val unit = decision.unit
                val sign = decision.sign
                val k = decision.k
                var old = cal(c)
                var note = ""
                if (old.fp.isNotEmpty() && old.fp != Build.FINGERPRINT) {
                    old = Cal(0, 1, emptyList(), 0, Build.FINGERPRINT)
                    note = "Android обновился — калибровка заново; "
                    CalibrationPassport.markRecheckRequired(c, "Обновление Android — история k сброшена")
                }
                if (old.known && (old.unit != unit || old.sign != sign)) note += "единицы/знак сменились; "
                val off = old.known && abs(k / old.k - 1) > 0.25
                val bad = if (off) old.bad + 1 else 0
                // выброс не портит медиану, пока не повторится трижды подряд (тогда это новая норма)
                val ks = if (off && bad < 3) old.ks else (old.ks + k).takeLast(10)
                val n = Cal(unit, sign, ks, bad, Build.FINGERPRINT)
                val applied = !(off && bad < 3)
                Cfg.p(c).edit().putString(CAL, n.toJson().toString()).putString(
                    "lastCalNote",
                    note + "${if (unit == 1000) "мкА" else "мА"} ×${"%.2f".format(k)}",
                ).apply()
                if (applied) {
                    CalibrationPassport.recordAccept(
                        c, unit, sign, n.k, ks, "auto",
                        note + "${if (unit == 1000) "мкА" else "мА"} ×${"%.2f".format(k)}",
                        holdRatio = holdRatio, dccMah = dcc, deltaPct = deltaPct,
                    )
                } else {
                    CalibrationPassport.recordReject(
                        c,
                        reason = "выброс ×${"%.2f".format(k)} (откл. ${(100 * (k / old.k - 1)).roundToInt()}%, bad=$bad/3) — медиана не изменена",
                        source = "auto-outlier",
                        holdRatio = holdRatio, dccMah = dcc, deltaPct = deltaPct,
                        k = k, unit = unit, sign = sign,
                    )
                }
                return note + "${if (unit == 1000) "мкА" else "мА"} ×${"%.2f".format(k)}" +
                    (if (off) " (откл. ${(100 * (k / old.k - 1)).roundToInt()}%)" else "") +
                    (if (bad >= 3) " — калибровка сбилась" else "")
            }
        }
    }

    // ───────── итог зарядки ─────────
    private fun finish(c: Context, s: S) {
        val end = if (s.unplugAt > 0) s.unplugAt else s.last
        val durMin = (end - s.start) / 60_000.0
        val cc0 = s.i("cc0", Int.MIN_VALUE); val cc1 = s.i("cc1", Int.MIN_VALUE)
        val pct0 = s.i("pct0"); val pct1 = s.i("pct1", pct0)
        if (durMin < 1.0 && pct1 == pct0) return                               // случайное касание ЗУ
        val dcc = if (cc0 != Int.MIN_VALUE && cc1 != Int.MIN_VALUE) (cc1 - cc0) / 1000.0 else Double.NaN   // мАч
        val integMs = s.l("integMs"); val share = if (end > s.start) integMs.toDouble() / (end - s.start) else 0.0
        val holdMs = s.l("holdMs")
        val holdRatio = if (end > s.start) holdMs.toDouble() / (end - s.start).toDouble() else 0.0
        val calNote = if (dcc.isNaN()) "" else calibrate(
            c, s.d("integ"), dcc, share, holdRatio, pct1 - pct0, durMin,
        )
        val cal = cal(c)
        val ccScaled = isCcScaled(c, cal)
        val effectiveSign = when {
            cal.known -> cal.sign
            s.d("integ") < 0.0 -> -1
            s.d("integ") > 0.0 -> 1
            else -> cal.sign
        }
        val selectedPeak = ChargeMath.selectChargePeak(
            s.i("peakPosRaw"), s.i("peakPosMv"),
            s.i("peakNegRaw"), s.i("peakNegMv"),
            effectiveSign,
        )
        val peakRaw = if (selectedPeak.first != 0) selectedPeak.first else s.i("peakRaw")
        val peakMv = if (selectedPeak.first != 0) selectedPeak.second else s.i("peakMv")
        val maxAbsCur = max(s.i("maxAbsCur"), abs(peakRaw))
        val unit = ChargeMath.inferUnit(cal.unit, maxAbsCur)
        val kFactor = if (cal.known && !ccScaled) cal.k else 1.0
        val dccEffective = if (!dcc.isNaN() && ccScaled) dcc * cal.k else dcc
        val peakA = if (peakRaw != 0) peakRaw.toDouble() * effectiveSign / unit / kFactor / 1000.0 else 0.0
        val peakW = peakMv.takeIf { it > 0 }?.let { peakA * it / 1000.0 } ?: 0.0
        val avgW = if (integMs > 0) s.d("pInteg") * effectiveSign / unit / kFactor / 1e6 / (integMs / 3_600_000.0) else 0.0
        val tmin = s.i("tmin", 9999).takeIf { it != 9999 }?.div(10.0); val tmax = s.i("tmax", -9999).takeIf { it != -9999 }?.div(10.0)
        val holdMin = s.l("holdMs") / 60_000.0
        val cap = if (cc1 != Int.MIN_VALUE && pct1 > 0) cc1 / 10.0 / pct1 * (if (ccScaled) cal.k else 1.0) else 0.0   // оценка полной ёмкости, мАч
        val score = care(s, pct0, cap, peakA, durMin)
        val speed = ChargeMath.chargeSpeedPctPerHour(pct0, pct1, durMin)
        val capEst = ChargeMath.estimateCapacityMah(dccEffective, pct0, pct1)
        val devName = Cfg.sourceName(c)
        val deviceId = DeviceIdentity.stableId(c)
        val displayCalNote = when {
            calNote.isEmpty() -> cal.text(ccScaled).removePrefix("ток: ")
            ccScaled -> calNote.replace("×", "cc ×")
            else -> calNote.replace("×", "÷")
        }
        val rep = JSONObject()
            .put("sid", "${deviceId}_${s.start}")
            .put("deviceId", deviceId)
            .put("dev", devName).put("owner", Cfg.ownerName(c)).put("start", s.start).put("end", end)
            .put("min", durMin.roundToInt()).put("pct0", pct0).put("pct1", pct1).put("pctMax", s.i("pctMax", pct1))
            .put("mah", if (dccEffective.isNaN()) JSONObject.NULL else dccEffective.roundToInt())
            .put("type", plugText(s.i("plug")) + if (s.l("plugMix") != 0L) " (смена)" else "")
            .put("avgW", ChargeMath.round1(avgW)).put("peakW", ChargeMath.round1(peakW)).put("peakA", ChargeMath.round1(peakA))
            .put("speed", speed ?: JSONObject.NULL)
            .put("tmin", tmin ?: JSONObject.NULL).put("tmax", tmax ?: JSONObject.NULL)
            .put("hold", if (s.i("holdPct", -1) >= 0) "${s.i("holdPct")}% · ${holdMin.roundToInt()} мин" else "")
            .put("care", score).put("cal", displayCalNote)
            .put("calKnown", cal.known)
            .put("capEst", capEst ?: JSONObject.NULL)
            .put("cyc", s.i("cyc", -1).let { if (it <= 0) -1 else it }).put("ver", BuildConfig.VERSION_NAME)
            .put("holdRatio", ChargeMath.round1(holdRatio * 100.0) / 100.0)
            .put("calRejected", calNote.startsWith("без калибровки"))
        Reports.add(c, rep)
        AnalyticsSync.publishCharge(c, rep)
        // Метаданные и автосводки — межустройственный просмотр без ручного «В Таблицу».
        val snap = Journal.snapshot(c, "cal")
        AnalyticsSync.publishMeta(
            c,
            AnalyticsSync.capabilitiesFor(
                kind = com.example.gauges.shared.Kind.PHONE,
                hasCurrent = snap.cur != null, hasCc = snap.cc != null,
                hasEnergy = false, hasTemp = snap.t != null, hasMv = snap.mv != null, hasCyc = (snap.cyc ?: -1) > 0,
            ),
            cal.text(ccScaled),
        )
        val since = System.currentTimeMillis() - 40L * 86_400_000L
        val samples = Reports.samplesSince(c, since)
        val charges = Reports.allCharges(c)
        AnalyticsSync.autoSync(
            c,
            samples,
            charges,
            designCapacityMah = DevicePassport.ensureDesignCapacity(c),
            measuredHardwareCycles = Reports.latestMeasuredCycles(c),
        )
        AnalyticsSync.retryPending(c)
    }

    /** Бережность 0–100 по правилам концепта (штрафы за жару, холод, 100%, низкий старт, >1C, экран). */
    private fun care(s: S, pct0: Int, cap: Double, peakA: Double, durMin: Double): Int {
        var p = 100.0
        p -= s.d("h35") / 10 * 1 + s.d("h38") / 10 * 2 + s.d("h41") / 10 * 5
        p -= s.d("c10") / 10 * 2 + s.d("c5") / 10 * 5 + s.d("c0") / 10 * 10
        if (s.i("pctMax") >= 100) p -= 3 + (s.l("fullMs") / 60_000.0 / 30).toInt()
        if (pct0 < 10) p -= 6 else if (pct0 < 20) p -= 3
        if (cap > 0 && abs(peakA) * 1000 > cap) p -= 2
        if (durMin > 0 && s.l("scrMs") / 60_000.0 > durMin / 2) p -= 2
        return p.roundToInt().coerceIn(0, 100)
    }

    fun plugText(p: Int) = when (p) { 1 -> "провод (сеть)"; 2 -> "провод (USB)"; 4 -> "беспроводная"; 8 -> "док"; else -> "—" }
}

/** Готовые отчёты о зарядках и событийная телеметрия для аналитики: charges.db (v2, обратная совместимость с v1). */
object Reports {
    private const val KEEP_SAMPLES_MS = 90L * 24 * 3600 * 1000L
    private const val DESIGN_CAP_KEY = "designCapacityMah"
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var helper: Helper? = null
    @Volatile private var lastSample: BatterySample? = null

    private class Helper(c: Context) : SQLiteOpenHelper(c.applicationContext, "charges.db", null, 3) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE r(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, sid TEXT, json TEXT, sent INTEGER DEFAULT 0)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS r_sid ON r(sid)")
            createSamplesTable(db)
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) createSamplesTable(db)
            if (oldVersion < 3) {
                try { db.execSQL("ALTER TABLE r ADD COLUMN sid TEXT") } catch (_: Exception) { }
                try {
                    db.rawQuery("SELECT id, json FROM r WHERE sid IS NULL OR sid = ''", null).use { cur ->
                        while (cur.moveToNext()) {
                            val id = cur.getLong(0)
                            val sid = runCatching { JSONObject(cur.getString(1)).optString("sid") }.getOrDefault("")
                            if (sid.isNotBlank()) {
                                db.execSQL("UPDATE r SET sid = ? WHERE id = ?", arrayOf(sid, id.toString()))
                            }
                        }
                    }
                } catch (_: Exception) { }
                try { db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS r_sid ON r(sid)") } catch (_: Exception) { }
            }
        }
        private fun createSamplesTable(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS samples(" +
                    "ts INTEGER, el INTEGER, up INTEGER, ev TEXT, pct INTEGER, t INTEGER, mv INTEGER, " +
                    "plug INTEGER, st INTEGER, cur INTEGER, cc INTEGER, cyc INTEGER, scr INTEGER, dnd INTEGER)"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS samples_ts ON samples(ts)")
        }
    }
    private fun db(c: Context) = (helper ?: synchronized(this) { helper ?: Helper(c).also { helper = it } }).writableDatabase

    fun designCapacityMah(c: Context): Int? = Cfg.p(c).getInt(DESIGN_CAP_KEY, 0).takeIf { it in 500..30_000 }
    fun setDesignCapacityMah(c: Context, mah: Int?) = Cfg.p(c).edit().apply {
        if (mah == null || mah !in 500..30_000) remove(DESIGN_CAP_KEY) else putInt(DESIGN_CAP_KEY, mah)
    }.apply()

    /** Событийная запись телеметрии (без таймера во сне) для графиков, ночного расхода и сводок. */
    fun recordSample(c: Context, r: Journal.Row) {
        if (r.pct < 0) return
        val sample = BatterySample(
            ts = r.ts, el = r.el, up = r.up, ev = r.ev, pct = r.pct,
            tempDc = r.t, mv = r.mv, plug = r.plug, st = r.st,
            cur = r.cur, cc = r.cc, cyc = r.cyc, scr = r.scr, dnd = r.dnd,
        )
        if (!BatteryAnalytics.shouldRecordSample(lastSample, sample)) return
        lastSample = sample
        val app = c.applicationContext
        io.execute {
            try {
                val database = db(app)
                database.insert("samples", null, ContentValues().apply {
                    put("ts", sample.ts); put("el", sample.el); put("up", sample.up); put("ev", sample.ev)
                    put("pct", sample.pct); put("t", sample.tempDc); put("mv", sample.mv)
                    put("plug", sample.plug); put("st", sample.st); put("cur", sample.cur)
                    put("cc", sample.cc); put("cyc", sample.cyc); put("scr", sample.scr); put("dnd", sample.dnd)
                })
                val p = Cfg.p(app)
                if (sample.ts - p.getLong("samplesPruned", 0L) > 24L * 3600 * 1000L) {
                    database.delete("samples", "ts < ?", arrayOf((sample.ts - KEEP_SAMPLES_MS).toString()))
                    p.edit().putLong("samplesPruned", sample.ts).apply()
                }
            } catch (_: Exception) { }
        }
    }

    fun samplesSince(c: Context, sinceTs: Long): List<BatterySample> = try {
        db(c).rawQuery(
            "SELECT ts, el, up, ev, pct, t, mv, plug, st, cur, cc, cyc, scr, dnd FROM samples WHERE ts >= ? ORDER BY ts",
            arrayOf(sinceTs.toString()),
        ).use { cur ->
            buildList {
                while (cur.moveToNext()) {
                    add(
                        BatterySample(
                            ts = cur.getLong(0),
                            el = cur.getLong(1),
                            up = cur.getLong(2),
                            ev = cur.getString(3) ?: "",
                            pct = cur.getInt(4),
                            tempDc = if (cur.isNull(5)) null else cur.getInt(5),
                            mv = if (cur.isNull(6)) null else cur.getInt(6),
                            plug = cur.getInt(7),
                            st = cur.getInt(8),
                            cur = if (cur.isNull(9)) null else cur.getInt(9),
                            cc = if (cur.isNull(10)) null else cur.getInt(10),
                            cyc = if (cur.isNull(11)) null else cur.getInt(11),
                            scr = cur.getInt(12),
                            dnd = cur.getInt(13),
                        )
                    )
                }
            }
        }
    } catch (_: Exception) { emptyList() }

    fun allCharges(c: Context): List<ChargeRecord> = try {
        db(c).rawQuery("SELECT json FROM r ORDER BY ts ASC", null).use { cur ->
            buildList {
                while (cur.moveToNext()) {
                    runCatching { ChargeRecord.fromJson(JSONObject(cur.getString(0))) }.getOrNull()?.let(::add)
                }
            }
        }
    } catch (_: Exception) { emptyList() }

    fun latestMeasuredCycles(c: Context): Int? = try {
        db(c).rawQuery("SELECT MAX(cyc) FROM samples WHERE cyc > 0", null).use { cur ->
            if (cur.moveToFirst() && !cur.isNull(0)) cur.getInt(0).takeIf { it > 0 } else null
        }
    } catch (_: Exception) { null }

    fun add(c: Context, rep: JSONObject) {
        val app = c.applicationContext
        io.execute {
            try {
                val sid = rep.optString("sid")
                val database = db(app)
                if (sid.isNotBlank()) {
                    // Повторная запись той же сессии не создаёт дубликат (идемпотентность при сбоях).
                    database.delete("r", "sid = ?", arrayOf(sid))
                }
                database.insert("r", null, ContentValues().apply {
                    put("ts", rep.optLong("start"))
                    put("sid", sid.ifBlank { null })
                    put("json", rep.toString())
                    put("sent", 0)
                })
            } catch (_: Exception) { }
            Sheet.kick(app)
        }
    }

    fun last(c: Context, n: Int): List<JSONObject> = try {
        db(c).rawQuery("SELECT json FROM r ORDER BY ts DESC LIMIT ?", arrayOf(n.toString())).use { cur ->
            buildList { while (cur.moveToNext()) add(JSONObject(cur.getString(0))) }
        }
    } catch (e: Exception) { emptyList() }

    fun unsent(c: Context): List<Pair<Long, JSONObject>> = try {
        db(c).rawQuery("SELECT id, json FROM r WHERE sent = 0 ORDER BY ts LIMIT 50", null).use { cur ->
            buildList { while (cur.moveToNext()) add(cur.getLong(0) to JSONObject(cur.getString(1))) }
        }
    } catch (e: Exception) { emptyList() }

    fun markSent(c: Context, ids: List<Long>) {
        if (ids.isEmpty()) return
        try {
            val placeholders = ids.joinToString(",") { "?" }
            db(c).execSQL("UPDATE r SET sent = 1 WHERE id IN ($placeholders)", ids.map(Long::toString).toTypedArray())
        } catch (_: Exception) { }
    }

    fun pending(c: Context): Int = try {
        db(c).rawQuery("SELECT COUNT(*) FROM r WHERE sent = 0", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    } catch (e: Exception) { 0 }

    internal fun reportCsvFileName(
        devSourceName: String,
        report: PeriodReport,
        stamp: String,
        timeZone: java.util.TimeZone = java.util.TimeZone.getDefault(),
    ): String {
        val dev = devSourceName.replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
        return "report_${report.periodCode(timeZone)}_${dev}_$stamp.csv"
    }

    internal fun reportCsvHeader(
        devDisplayName: String,
        report: PeriodReport,
        timeZone: java.util.TimeZone = java.util.TimeZone.getDefault(),
    ): String = "# Батареи ${BuildConfig.VERSION_NAME} · $devDisplayName · период: ${report.periodLabel(timeZone)}"

    /** Экспорт сводного отчёта аналитики в CSV («Загрузки/Батареи»). */
    fun exportReportCsv(c: Context, report: PeriodReport): String = try {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        val name = reportCsvFileName(Cfg.sourceName(c), report, stamp)
        val values = ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/csv")
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Батареи")
        }
        val uri = c.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("нет доступа к «Загрузкам»")
        c.contentResolver.openOutputStream(uri)!!.bufferedWriter().use { w ->
            w.write("${reportCsvHeader(Cfg.name(c), report)}\n")
            w.write("metric,value,origin\n")
            w.write("days_with_data,${report.daysWithData},${DataOrigin.MEASURED.label}\n")
            w.write("samples,${report.sampleCount},${DataOrigin.MEASURED.label}\n")
            w.write("charges,${report.chargeCount},${DataOrigin.MEASURED.label}\n")
            w.write("charged_mah,${report.totalChargedMah},${DataOrigin.MEASURED.label}\n")
            w.write("equivalent_cycles,${report.equivalentCycles},${DataOrigin.CALCULATED.label}\n")
            w.write("avg_power_w,${report.avgPowerW ?: ""},${if (report.hasUncalibratedPower) DataOrigin.ESTIMATED.label else DataOrigin.CALCULATED.label}\n")
            w.write("peak_power_w,${report.peakPowerW ?: ""},${if (report.hasUncalibratedPower) DataOrigin.ESTIMATED.label else DataOrigin.CALCULATED.label}\n")
            w.write("avg_speed_pct_h,${report.avgChargeSpeedPctPerHour ?: ""},${DataOrigin.CALCULATED.label}\n")
            w.write("avg_night_drain_pct_h,${report.avgNightDrainPctPerHour ?: ""},${DataOrigin.CALCULATED.label}\n")
            w.write("deep_sleep_pct,${report.deepSleepRatio?.let { (it * 100).roundToInt() } ?: ""},${DataOrigin.MEASURED.label}\n")
            w.write("min_temp_c,${report.minTempC ?: ""},${DataOrigin.MEASURED.label}\n")
            w.write("max_temp_c,${report.maxTempC ?: ""},${DataOrigin.MEASURED.label}\n")
            w.write("measured_hw_cycles,${report.health.measuredHardwareCycles ?: ""},${DataOrigin.MEASURED.label}\n")
            w.write("estimated_capacity_mah,${report.health.estimatedCapacityMah ?: ""},${DataOrigin.ESTIMATED.label}\n")
            w.write("capacity_samples,${report.health.validCapacitySamples},${DataOrigin.MEASURED.label}\n")
            w.write("soh_pct,${report.health.sohPct ?: ""},${DataOrigin.ESTIMATED.label}\n")
        }
        name
    } catch (e: Exception) { "Ошибка: ${e.message}" }

    private val fmt get() = SimpleDateFormat("dd.MM HH:mm", Locale("ru"))
    /** Короткий текст отчёта для приложения. */
    fun text(r: JSONObject): String {
        val sb = StringBuilder()
        sb.append(fmt.format(Date(r.optLong("start")))).append(" · ").append(r.optInt("min")).append(" мин · ")
            .append(r.optInt("pct0")).append("→").append(r.optInt("pct1")).append("%")
        if (!r.isNull("mah")) sb.append(" · ").append(r.optInt("mah")).append(" мАч")
        if (!r.isNull("speed")) sb.append(" · ").append(r.optDouble("speed")).append(" %/ч")
        sb.append("\n").append(r.optString("type")).append(" · ср ").append(r.optDouble("avgW")).append(" Вт, пик ")
            .append(r.optDouble("peakW")).append(" Вт")
        if (!r.isNull("tmin")) sb.append(" · ").append(r.optDouble("tmin")).append("–").append(r.optDouble("tmax")).append("°")
        if (r.optString("hold").isNotEmpty()) sb.append("\nдержал порог ").append(r.optString("hold"))
        sb.append("\nбережность ").append(r.optInt("care")).append(" · ").append(r.optString("cal"))
        return sb.toString()
    }
}

/**
 * Уведомление «Критично» — единственное уведомление аналитики: жара ≥ 41°, холод < 0°, зарядка ниже 5°.
 * Одно на эпизод; гаснет с запасом (жара < 40°, холод ≥ 1°, зарядка ≥ 6° или сняли с ЗУ).
 */
object Critical {
    const val KEY = "criticalOn"
    private const val CH = "critical"
    private const val ID = 41
    @Volatile private var active = ""

    fun check(c: Context, r: Journal.Row) {
        if (!Cfg.p(c).getBoolean(KEY, true)) return
        val t = r.t ?: return
        val now = when {
            t >= 410 || (active == "heat" && t >= 400) -> "heat"
            t < 0 || (active == "cold" && t < 10) -> "cold"
            (r.plug > 0 && t < 50) || (active == "chcold" && r.plug > 0 && t < 60) -> "chcold"
            else -> ""
        }
        if (now == active) return
        active = now
        val nm = c.getSystemService(NotificationManager::class.java)
        if (now.isEmpty()) { nm.cancel(ID); return }
        nm.createNotificationChannel(NotificationChannel(CH, "Критично", NotificationManager.IMPORTANCE_HIGH))
        val deg = "%.1f°".format(t / 10.0)
        val (title, text) = when (now) {
            "heat" -> "Критично: жара $deg" to "Батарея ${Cfg.name(c)} перегрета. Снимите чехол, уберите с солнца, прекратите зарядку и игры."
            "cold" -> "Критично: холод $deg" to "Батарея ${Cfg.name(c)} ниже нуля. Согрейте телефон перед зарядкой."
            else -> "Критично: зарядка в холоде $deg" to "Зарядка ниже 5° вредит батарее ${Cfg.name(c)}. Снимите с ЗУ, пока не согреется."
        }
        nm.notify(ID, Notification.Builder(c, CH).setSmallIcon(com.example.gauges.shared.R.drawable.ic_g_phone)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).build())
    }
}
