package com.example.gauges

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Режим калибровочной сессии: старт → контроль условий → достаточность → CSV → завершение.
 * Не претендует на абсолютную калибровку зарядного блока — только сверка тока АКБ с Δcc.
 */
object CalibrationSession {
    private const val PREF = "calSessionJson"

    data class State(
        val active: Boolean = false,
        val startedAt: Long = 0L,
        val pct0: Int? = null,
        val cc0: Int? = null,
        val holdMs: Long = 0L,
        val integMs: Long = 0L,
        val lastPct: Int? = null,
        val lastCc: Int? = null,
        val lastSt: Int = -1,
        val samples: Int = 0,
        val finishedAt: Long? = null,
        val resultNote: String = "",
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("active", active)
            .put("startedAt", startedAt)
            .put("pct0", pct0 ?: JSONObject.NULL)
            .put("cc0", cc0 ?: JSONObject.NULL)
            .put("holdMs", holdMs)
            .put("integMs", integMs)
            .put("lastPct", lastPct ?: JSONObject.NULL)
            .put("lastCc", lastCc ?: JSONObject.NULL)
            .put("lastSt", lastSt)
            .put("samples", samples)
            .put("finishedAt", finishedAt ?: JSONObject.NULL)
            .put("resultNote", resultNote)

        companion object {
            fun fromJson(o: JSONObject) = State(
                active = o.optBoolean("active"),
                startedAt = o.optLong("startedAt"),
                pct0 = o.optIntOrNull("pct0"),
                cc0 = o.optIntOrNull("cc0"),
                holdMs = o.optLong("holdMs"),
                integMs = o.optLong("integMs"),
                lastPct = o.optIntOrNull("lastPct"),
                lastCc = o.optIntOrNull("lastCc"),
                lastSt = o.optInt("lastSt", -1),
                samples = o.optInt("samples"),
                finishedAt = if (o.isNull("finishedAt")) null else o.optLong("finishedAt"),
                resultNote = o.optString("resultNote"),
            )

            private fun JSONObject.optIntOrNull(key: String): Int? =
                if (isNull(key) || !has(key)) null else optInt(key)
        }
    }

    fun load(c: Context): State = try {
        State.fromJson(JSONObject(Cfg.p(c).getString(PREF, "{}") ?: "{}"))
    } catch (_: Exception) { State() }

    fun save(c: Context, s: State) {
        Cfg.p(c).edit().putString(PREF, s.toJson().toString()).apply()
    }

    fun start(c: Context, pct: Int?, cc: Int?): State {
        val s = State(
            active = true,
            startedAt = System.currentTimeMillis(),
            pct0 = pct,
            cc0 = cc,
            lastPct = pct,
            lastCc = cc,
        )
        save(c, s)
        // Включаем разведку на время сессии — плотнее samples.
        if (!Journal.on(c)) {
            Cfg.p(c).edit().putBoolean(Journal.KEY, true).apply()
            runCatching { Journal.event(c, "cal-session") }
        }
        return s
    }

    fun cancel(c: Context): State {
        val s = load(c).copy(active = false, finishedAt = System.currentTimeMillis(), resultNote = "отменено")
        save(c, s)
        return s
    }

    fun tick(c: Context, pct: Int?, cc: Int?, st: Int, cur: Int?, dtMs: Long): State {
        var s = load(c)
        if (!s.active) return s
        val holdAdd = if (st == 4) dtMs.coerceAtLeast(0L) else 0L
        val integAdd = if (cur != null && cur != 0) dtMs.coerceAtLeast(0L) else 0L
        s = s.copy(
            holdMs = s.holdMs + holdAdd,
            integMs = s.integMs + integAdd,
            lastPct = pct ?: s.lastPct,
            lastCc = cc ?: s.lastCc,
            lastSt = st,
            samples = s.samples + 1,
        )
        save(c, s)
        return s
    }

    fun finish(c: Context, note: String): State {
        val s = load(c).copy(active = false, finishedAt = System.currentTimeMillis(), resultNote = note)
        save(c, s)
        Cfg.p(c).edit().putString("lastCalNote", note).apply()
        return s
    }

    fun progress(c: Context): CalibrationHealth.SessionProgress {
        val s = load(c)
        return CalibrationHealth.sessionProgress(
            active = s.active,
            startedAt = s.startedAt,
            pct0 = s.pct0,
            pctNow = s.lastPct,
            cc0 = s.cc0,
            ccNow = s.lastCc,
            holdMs = s.holdMs,
            integMs = s.integMs,
        )
    }

    /** CSV калибровочной сессии + последние samples в Downloads/Батареи/. */
    fun exportCsv(c: Context, samples: List<BatterySample>, health: CalibrationHealth.Report): Result<File> = runCatching {
        val dir = File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Батареи").apply { mkdirs() }
        val name = "cal-session-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".csv"
        val file = File(dir, name)
        val s = load(c)
        val p = progress(c)
        file.printWriter(Charsets.UTF_8).use { w ->
            w.println("key,value")
            w.println("device,${DeviceIdentity.stableId(c)}")
            w.println("model,${android.os.Build.MODEL}")
            w.println("android,${android.os.Build.VERSION.RELEASE}")
            w.println("fingerprint,${android.os.Build.FINGERPRINT}")
            w.println("app,${BuildConfig.VERSION_NAME}")
            w.println("startedAt,${s.startedAt}")
            w.println("pct0,${s.pct0}")
            w.println("pct1,${s.lastPct}")
            w.println("deltaPct,${p.deltaPct}")
            w.println("cc0,${s.cc0}")
            w.println("cc1,${s.lastCc}")
            w.println("dccMah,${p.dccMah}")
            w.println("holdRatio,${p.holdRatio}")
            w.println("integShare,${p.integShare}")
            w.println("sufficient,${p.sufficient}")
            w.println("cal,${Charges.cal(c).text()}")
            w.println("healthSummary,${health.summary}")
            w.println()
            w.println("finding_id,severity,title,detail,action")
            health.findings.forEach {
                w.println(listOf(it.id, it.severity.name, it.title, it.detail, it.action).joinToString(",") { v ->
                    "\"" + v.replace("\"", "'") + "\""
                })
            }
            w.println()
            w.println("ts,pct,tempDc,mv,plug,st,cur,cc,scr")
            samples.takeLast(500).forEach { sm ->
                w.println("${sm.ts},${sm.pct},${sm.tempDc ?: ""},${sm.mv ?: ""},${sm.plug},${sm.st},${sm.cur ?: ""},${sm.cc ?: ""},${sm.scr}")
            }
        }
        file
    }
}
