package com.example.gauges

import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Лист «Зарядки» в Google Таблице Ника (0.41). Каждый телефон дописывает строки сам через Sheets API
 * с разрешением своего аккаунта Google (одно нажатие «Подключить Таблицу»). Без сети или без разрешения
 * строки ждут в charges.db и уходят позже. Доступ к Таблице раздаёт Ник.
 */
object Sheet {
    const val KEY = "sheetOn"
    private const val STATUS = "sheetStatus"
    val id: String get() = BuildConfig.SHEET_ID
    private val io = Executors.newSingleThreadExecutor()
    val request: AuthorizationRequest get() = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/spreadsheets"))).build()

    fun connected(c: Context) = Cfg.p(c).getBoolean(KEY, false)
    fun status(c: Context) = Cfg.p(c).getString(STATUS, "") ?: ""
    private fun status(c: Context, s: String) = Cfg.p(c).edit().putString(STATUS, s).apply()
    fun url() = "https://docs.google.com/spreadsheets/d/$id"

    /** Разрешение получено в приложении — включаем отправку. */
    fun onConnected(c: Context) { Cfg.p(c).edit().putBoolean(KEY, true).apply(); status(c, "подключена"); kick(c) }

    fun kick(c: Context) { val app = c.applicationContext; io.execute { flush(app) } }

    private const val PREF_SHEET_SIDS = "sheetSentSids"

    /** Защита листа «Зарядки» от повторной записи одной сессии (sid), без смены 20-столбцовой схемы. */
    internal fun alreadySentSid(c: Context, sid: String): Boolean {
        if (sid.isBlank()) return false
        return Cfg.p(c).getStringSet(PREF_SHEET_SIDS, emptySet())?.contains(sid) == true
    }

    internal fun rememberSentSids(c: Context, sids: Collection<String>) {
        val set = (Cfg.p(c).getStringSet(PREF_SHEET_SIDS, emptySet()) ?: emptySet()).toMutableSet()
        var changed = false
        for (s in sids) if (s.isNotBlank() && set.add(s)) changed = true
        if (changed) {
            val trimmed = if (set.size > 2000) set.toList().takeLast(1500).toSet() else set
            Cfg.p(c).edit().putStringSet(PREF_SHEET_SIDS, trimmed).apply()
        }
    }

    /** Отправить всё, что ждёт. Вызывать из фонового потока. */
    @Synchronized fun flush(c: Context) {
        if (!connected(c) || id.isBlank()) return
        val rows = Reports.unsent(c).filter { (_, json) ->
            val sid = json.optString("sid")
            !alreadySentSid(c, sid)
        }
        if (rows.isEmpty()) {
            // Все «неотправленные» уже есть в sid-кэше — пометить sent, чтобы не крутить flush.
            val stuck = Reports.unsent(c)
            if (stuck.isNotEmpty()) Reports.markSent(c, stuck.map { it.first })
            return
        }
        var tok = token(c) ?: return
        var code = append(tok, rows.map { row(it.second) })
        if (code.first == 401) { try { GoogleAuthUtil.clearToken(c, tok) } catch (e: Exception) { }; tok = token(c) ?: return; code = append(tok, rows.map { row(it.second) }) }
        if (code.first in 200..299) {
            Reports.markSent(c, rows.map { it.first })
            rememberSentSids(c, rows.map { it.second.optString("sid") })
            status(c, "отправлено ${rows.size} · " + SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date()))
        } else status(c, "ошибка ${code.first}: ${code.second}")
    }

    private fun token(c: Context): String? = try {
        val r = Tasks.await(Identity.getAuthorizationClient(c).authorize(request), 30, TimeUnit.SECONDS)
        if (r.hasResolution()) { status(c, "нужно разрешение — нажмите «Подключить Таблицу»"); null } else r.accessToken
    } catch (e: Exception) { status(c, "нет разрешения: ${e.message ?: e}".take(140)); null }

    private val dt get() = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US)
    internal fun literalLabel(value: String): String {
        // При USER_ENTERED имена устройств и владельцев должны остаться текстом.
        return if (value.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'" + value else value
    }

    /** Строка листа «Зарядки» — порядок столбцов как в заголовке Таблицы. */
    private fun row(r: JSONObject): JSONArray {
        fun v(k: String): Any = if (r.isNull(k)) "" else r.get(k)
        return JSONArray(listOf(literalLabel(v("dev").toString()), literalLabel(v("owner").toString()), dt.format(Date(r.optLong("start"))), dt.format(Date(r.optLong("end"))),
            v("min"), v("pct0"), v("pct1"), v("mah"), v("type"), v("avgW"), v("peakW"), v("peakA"), v("tmin"), v("tmax"),
            v("hold"), v("care"), v("cal"), v("capEst"), r.optInt("cyc", -1).let { if (it < 0) "нет данных" else it }, v("ver")))
    }

    /** Значения строки сводного отчёта для листа «Сводка» (день / неделя / месяц). */
    internal fun summaryValues(dev: String, owner: String, report: PeriodReport, nowMs: Long = System.currentTimeMillis()): List<Any> {
        fun opt(v: Any?): Any = v ?: ""
        return listOf(
            dt.format(Date(nowMs)),
            literalLabel(dev),
            literalLabel(owner),
            report.period.label,
            report.daysWithData,
            report.chargeCount,
            report.totalChargedMah,
            report.equivalentCycles,
            opt(report.avgPowerW),
            opt(report.peakPowerW),
            opt(report.avgChargeSpeedPctPerHour),
            opt(report.avgNightDrainPctPerHour),
            opt(report.deepSleepRatio?.let { kotlin.math.round(it * 100).toInt() }),
            opt(report.minTempC),
            opt(report.maxTempC),
            opt(report.avgCareScore),
            opt(report.health.measuredHardwareCycles ?: "нет данных"),
            opt(report.health.estimatedCapacityMah),
            opt(report.health.sohPct),
            report.health.confidence.label,
            BuildConfig.VERSION_NAME,
        )
    }

    /** Строка сводного отчёта для листа «Сводка» (день / неделя / месяц). */
    internal fun summaryRow(dev: String, owner: String, report: PeriodReport, nowMs: Long = System.currentTimeMillis()): JSONArray =
        JSONArray(summaryValues(dev, owner, report, nowMs))

    /**
     * Сводный отчёт периода.
     * Производственная таблица содержит дашборд «Сводка_и_прогноз» (не лог строк) —
     * поэтому сводка уходит в Firebase `/s/{uid}/analytics` для межустройственного просмотра.
     * Сессии по-прежнему дописываются только в лист «Зарядки».
     */
    fun pushSummary(c: Context, report: PeriodReport): String {
        AnalyticsSync.publishSummary(c, report)
        Cfg.p(c).edit().putLong("analyticsLastSync", System.currentTimeMillis()).apply()
        val fb = if (Cloud.active()) "Firebase ✓" else "Firebase: войдите через Google"
        return "Сводка (${report.period.label}) · $fb · лист «Зарядки» без изменений (дашборд «Сводка_и_прогноз» не перезаписывается)"
    }

    private fun append(tok: String, rows: List<JSONArray>): Pair<Int, String> =
        appendToSheet(tok, "'Зарядки'!A1", rows)

    private fun appendToSheet(tok: String, sheetRange: String, rows: List<JSONArray>): Pair<Int, String> = try {
        val range = URLEncoder.encode(sheetRange, "UTF-8")
        val u = URL("https://sheets.googleapis.com/v4/spreadsheets/$id/values/$range:append?valueInputOption=USER_ENTERED&insertDataOption=OVERWRITE")
        val h = u.openConnection() as HttpURLConnection
        h.requestMethod = "POST"; h.doOutput = true; h.connectTimeout = 20_000; h.readTimeout = 30_000
        h.setRequestProperty("Authorization", "Bearer $tok"); h.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        h.outputStream.use { it.write(JSONObject().put("values", JSONArray(rows)).toString().toByteArray()) }
        val code = h.responseCode
        val msg = if (code in 200..299) "" else (h.errorStream?.bufferedReader()?.readText() ?: "").let {
            try { JSONObject(it).getJSONObject("error").getString("message") } catch (e: Exception) { it }
        }.take(160)
        h.disconnect(); code to msg
    } catch (e: Exception) { -1 to (e.message ?: e.toString()).take(160) }
}
