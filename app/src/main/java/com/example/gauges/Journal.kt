package com.example.gauges

import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Журнал замеров батареи (0.40, этап «разведка» аналитики).
 * Пишет на самом телефоне, никуда не отправляет. Включается переключателем, по умолчанию выключен.
 * Строка — по каждому событию: смена %, температуры (0,1 °C), питания, статуса, экрана, «Не беспокоить»,
 * выключение/включение телефона; ток — по таймеру сервиса (5 с при зарядке, 30 с при включённом экране),
 * в глубоком сне телефон не будим. el − up = время глубокого сна. Храним 90 дней.
 */
object Journal {
    const val KEY = "journalOn"
    private const val KEEP_MS = 90L * 24 * 3600 * 1000
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var helper: Helper? = null
    @Volatile private var last: Row? = null

    fun on(c: Context) = Cfg.p(c).getBoolean(KEY, false)

    private class Helper(c: Context) : SQLiteOpenHelper(c.applicationContext, "zamery.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE s(ts INTEGER, el INTEGER, up INTEGER, ev TEXT, pct INTEGER, t INTEGER, mv INTEGER, " +
                "plug INTEGER, st INTEGER, cur INTEGER, avg INTEGER, cc INTEGER, cyc INTEGER, scr INTEGER, dnd INTEGER)")
            db.execSQL("CREATE INDEX s_ts ON s(ts)")
        }
        override fun onUpgrade(db: SQLiteDatabase, a: Int, b: Int) {}
    }

    private fun db(c: Context): SQLiteDatabase = (helper ?: synchronized(this) { helper ?: Helper(c).also { helper = it } }).writableDatabase

    data class Row(val ts: Long, val el: Long, val up: Long, val ev: String, val pct: Int, val t: Int?, val mv: Int?,
                   val plug: Int, val st: Int, val cur: Int?, val avg: Int?, val cc: Int?, val cyc: Int?, val scr: Int, val dnd: Int)

    private fun prop(bm: BatteryManager, id: Int): Int? = bm.getIntProperty(id).takeIf { it != Int.MIN_VALUE }   // 0 — законное значение (bypass)

    /** Снимок «сейчас»: из события батареи (или липкого последнего) и свойств контроллера заряда. */
    fun snapshot(c: Context, ev: String, intent: Intent? = null): Row {
        val i = intent ?: c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = c.getSystemService(BatteryManager::class.java)
        val lvl = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = (i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
        val t = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
        val mv = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        // 0.41: нет поля или 0 (Samsung отдаёт 0 — данных нет) → −1
        val cyc = (i?.getIntExtra("android.os.extra.CYCLE_COUNT", -1) ?: -1).let { if (it <= 0) -1 else it }
        val dnd = try { c.getSystemService(NotificationManager::class.java).currentInterruptionFilter } catch (e: Exception) { 0 }
        return Row(System.currentTimeMillis(), SystemClock.elapsedRealtime(), SystemClock.uptimeMillis(), ev,
            if (lvl < 0) -1 else lvl * 100 / scale, t, mv,
            i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0, i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1,
            prop(bm, BatteryManager.BATTERY_PROPERTY_CURRENT_NOW), prop(bm, BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE),
            prop(bm, BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER), cyc,
            if (c.getSystemService(PowerManager::class.java).isInteractive) 1 else 0, dnd)
    }

    /** Событие батареи: пишем, только если сменились %, температура, питание или статус (напряжение скачет постоянно). */
    fun onBattery(c: Context, i: Intent) {
        if (!on(c)) return
        onBattery(c, snapshot(c, "bat", i))
    }

    /** Перегрузка с уже снятым снимком, чтобы не опрашивать системные датчики повторно. */
    fun onBattery(c: Context, r: Row) {
        if (!on(c)) return
        val p = last
        if (p != null && p.pct == r.pct && p.t == r.t && p.plug == r.plug && p.st == r.st) return
        put(c, r)
    }

    fun record(c: Context, r: Row) { if (on(c)) put(c, r) }

    fun event(c: Context, ev: String) { if (on(c)) put(c, snapshot(c, ev)) }

    /** Замер тока по таймеру сервиса; во сне таймер не срабатывает, телефон не будится. */
    fun tick(c: Context) { if (on(c)) put(c, snapshot(c, "tick")) }

    private fun put(c: Context, r: Row) {
        last = r
        val app = c.applicationContext
        io.execute {
            try {
                db(app).insert("s", null, ContentValues().apply {
                    put("ts", r.ts); put("el", r.el); put("up", r.up); put("ev", r.ev); put("pct", r.pct)
                    put("t", r.t); put("mv", r.mv); put("plug", r.plug); put("st", r.st); put("cur", r.cur)
                    put("avg", r.avg); put("cc", r.cc); put("cyc", r.cyc); put("scr", r.scr); put("dnd", r.dnd)
                })
                val p = Cfg.p(app)
                if (r.ts - p.getLong("journalPruned", 0) > 24 * 3600 * 1000L) {
                    db(app).delete("s", "ts < ?", arrayOf((r.ts - KEEP_MS).toString()))
                    p.edit().putLong("journalPruned", r.ts).apply()
                }
            } catch (e: Exception) { }
        }
    }

    /** Сколько записей и с какого момента. */
    fun stats(c: Context): Pair<Int, Long> = try {
        db(c).rawQuery("SELECT COUNT(*), MIN(ts) FROM s", null).use { cur ->
            if (cur.moveToFirst()) cur.getInt(0) to (if (cur.isNull(1)) 0L else cur.getLong(1)) else 0 to 0L
        }
    } catch (e: Exception) { 0 to 0L }

    /** Весь журнал в CSV в «Загрузки/Батареи»; возвращает имя файла или текст ошибки. */
    fun export(c: Context): String = try {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        val dev = Cfg.sourceName(c).replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
        val name = "zamery_${dev}_$stamp.csv"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Батареи")
        }
        val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("нет доступа к «Загрузкам»")
        c.contentResolver.openOutputStream(uri)!!.bufferedWriter().use { w ->
            val cal = Charges.cal(c)
            w.write("# ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · app ${BuildConfig.VERSION_NAME}\n")
            w.write("# fingerprint=${Build.FINGERPRINT}\n")
            w.write("# calibration=${cal.text(Charges.isCcScaled(c, cal))} · last=${Cfg.p(c).getString("lastCalNote", "")}\n")
            w.write("# columns: raw sensor values; cur/avg — OEM units (мА or мкА); t_dC — tenths °C; cc — µAh\n")
            w.write("ts,el,up,ev,pct,t_dC,mv,plug,st,cur,avg,cc,cyc,scr,dnd\n")
            db(c).rawQuery("SELECT ts,el,up,ev,pct,t,mv,plug,st,cur,avg,cc,cyc,scr,dnd FROM s ORDER BY ts", null).use { cur ->
                while (cur.moveToNext()) {
                    w.write((0 until 15).joinToString(",") { k -> if (cur.isNull(k)) "" else cur.getString(k) }); w.write("\n")
                }
            }
        }
        name
    } catch (e: Exception) { "Ошибка: ${e.message}" }
}
