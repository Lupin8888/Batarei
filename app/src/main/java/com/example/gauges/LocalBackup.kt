package com.example.gauges

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Полный локальный экспорт и восстановление данных приложения для безопасной миграции
 * (переустановка ≠ обновление): настройки cfg, стабильный deviceId/aliases, калибровка и паспорт,
 * порядок/видимость устройств, настройки часов, привязки и стили виджетов (с ремаппингом appWidgetId),
 * а также таблицы charges.db (r, samples) и zamery.db (s).
 */
object LocalBackup {
    const val SCHEMA_VERSION = 1
    private val WIDGET_STYLE_PREFIXES = listOf("circleScale_w", "bgOn_w", "bgAlpha_w", "fsTemp_w", "fsCharge_w")

    data class Summary(
        val schemaVersion: Int,
        val deviceId: String,
        val prefKeys: Int,
        val widgetProfiles: Int,
        val charges: Int,
        val samples: Int,
        val journalRows: Int,
        val payloadSha256: String,
    )

    data class WidgetProfile(
        val originalId: Int,
        val slotsJson: String?,
        val styles: Map<String, Any>,
    )

    fun exportJson(c: Context): String {
        val prefs = Cfg.p(c).all
        val prefsJson = JSONArray()
        val widgetIds = linkedSetOf<Int>()

        for (key in prefs.keys.sorted()) {
            val value = prefs[key] ?: continue
            extractWidgetId(key)?.let { widgetIds += it }
            val entry = JSONObject().put("k", key)
            when (value) {
                is String -> entry.put("t", "s").put("v", value)
                is Int -> entry.put("t", "i").put("v", value)
                is Long -> entry.put("t", "l").put("v", value)
                is Float -> entry.put("t", "f").put("v", value.toDouble())
                is Boolean -> entry.put("t", "b").put("v", value)
                is Set<*> -> {
                    val arr = JSONArray()
                    value.filterIsInstance<String>().sorted().forEach { arr.put(it) }
                    entry.put("t", "ss").put("v", arr)
                }
                else -> continue
            }
            prefsJson.put(entry)
        }

        val widgetsJson = JSONArray()
        for (wid in widgetIds.sorted()) {
            val wObj = JSONObject().put("originalId", wid)
            (prefs["slots_$wid"] as? String)?.let { wObj.put("slots", it) }
            val styles = JSONObject()
            for (prefix in WIDGET_STYLE_PREFIXES) {
                val fullKey = "$prefix$wid"
                val v = prefs[fullKey] ?: continue
                val baseKey = prefix.removeSuffix("_w")
                when (v) {
                    is Float -> styles.put(baseKey, JSONObject().put("t", "f").put("v", v.toDouble()))
                    is Boolean -> styles.put(baseKey, JSONObject().put("t", "b").put("v", v))
                }
            }
            wObj.put("styles", styles)
            widgetsJson.put(wObj)
        }

        val chargesArr = exportChargesTable(c)
        val samplesArr = exportSamplesTable(c)
        val journalArr = exportJournalTable(c)

        val payload = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("deviceId", DeviceIdentity.stableId(c))
            .put("exportedAt", System.currentTimeMillis())
            .put("prefs", prefsJson)
            .put("widgets", widgetsJson)
            .put("charges", chargesArr)
            .put("samples", samplesArr)
            .put("journal", journalArr)

        val payloadStr = payload.toString()
        val digest = sha256(payloadStr)
        return JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("payloadSha256", digest)
            .put("payload", payloadStr)
            .toString()
    }

    fun verify(rawJson: String): Summary {
        val env = JSONObject(rawJson)
        val schema = env.optInt("schemaVersion", -1)
        require(schema == SCHEMA_VERSION) { "Неподдерживаемая версия резервной копии: $schema" }
        val expectedSha = env.optString("payloadSha256")
        val payloadStr = env.optString("payload")
        require(expectedSha.isNotBlank() && payloadStr.isNotBlank()) { "Повреждённый контейнер резервной копии" }
        val actualSha = sha256(payloadStr)
        require(actualSha == expectedSha) { "Контрольная сумма резервной копии не совпадает" }
        val payload = JSONObject(payloadStr)
        return Summary(
            schemaVersion = schema,
            deviceId = payload.optString("deviceId"),
            prefKeys = payload.optJSONArray("prefs")?.length() ?: 0,
            widgetProfiles = payload.optJSONArray("widgets")?.length() ?: 0,
            charges = payload.optJSONArray("charges")?.length() ?: 0,
            samples = payload.optJSONArray("samples")?.length() ?: 0,
            journalRows = payload.optJSONArray("journal")?.length() ?: 0,
            payloadSha256 = actualSha,
        )
    }

    /**
     * Восстанавливает все локальные данные после проверки контрольной суммы.
     * [widgetIdMap] задаёт соответствие «старый appWidgetId → новый appWidgetId» (если виджеты
     * были пересозданы после переустановки). Профили без явного маппинга сохраняются под прежним ID
     * и в `pendingWidgetProfiles` для последующего применения.
     */
    fun restoreJson(c: Context, rawJson: String, widgetIdMap: Map<Int, Int> = emptyMap()): Summary {
        val summary = verify(rawJson)
        val payload = JSONObject(JSONObject(rawJson).getString("payload"))

        val prefs = Cfg.p(c)
        val ed = prefs.edit().clear()
        val prefsArr = payload.optJSONArray("prefs") ?: JSONArray()
        for (i in 0 until prefsArr.length()) {
            val e = prefsArr.getJSONObject(i)
            val origKey = e.getString("k")
            val key = remapWidgetPrefKey(origKey, widgetIdMap)
            when (e.getString("t")) {
                "s" -> ed.putString(key, e.getString("v"))
                "i" -> ed.putInt(key, e.getInt("v"))
                "l" -> ed.putLong(key, e.getLong("v"))
                "f" -> ed.putFloat(key, e.getDouble("v").toFloat())
                "b" -> ed.putBoolean(key, e.getBoolean("v"))
                "ss" -> {
                    val arr = e.getJSONArray("v")
                    val set = linkedSetOf<String>()
                    for (j in 0 until arr.length()) set += arr.getString(j)
                    ed.putStringSet(key, set)
                }
            }
        }
        val widgetsArr = payload.optJSONArray("widgets") ?: JSONArray()
        if (widgetsArr.length() > 0) {
            ed.putString("backupWidgetProfiles", widgetsArr.toString())
        }
        check(ed.commit()) { "Не удалось сохранить восстановленные настройки" }

        restoreChargesAndSamples(c, payload.optJSONArray("charges") ?: JSONArray(), payload.optJSONArray("samples") ?: JSONArray())
        restoreJournal(c, payload.optJSONArray("journal") ?: JSONArray())
        return summary
    }

    /** Применяет сохранённый профиль виджета (по индексу) к новому appWidgetId после переустановки. */
    fun applySavedWidgetProfile(c: Context, profileIndex: Int, targetWidgetId: Int): Boolean {
        val raw = Cfg.p(c).getString("backupWidgetProfiles", null) ?: return false
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return false
        if (profileIndex !in 0 until arr.length()) return false
        val wObj = arr.getJSONObject(profileIndex)
        val ed = Cfg.p(c).edit()
        if (wObj.has("slots") && !wObj.isNull("slots")) {
            ed.putString(Slots.preferenceKey(targetWidgetId), wObj.getString("slots"))
        }
        val styles = wObj.optJSONObject("styles")
        if (styles != null) {
            val keys = styles.keys()
            while (keys.hasNext()) {
                val base = keys.next()
                val item = styles.getJSONObject(base)
                val targetKey = "${base}_w$targetWidgetId"
                when (item.optString("t")) {
                    "f" -> ed.putFloat(targetKey, item.getDouble("v").toFloat())
                    "b" -> ed.putBoolean(targetKey, item.getBoolean("v"))
                }
            }
        }
        return ed.commit()
    }

    internal fun extractWidgetId(key: String): Int? {
        if (key.startsWith("slots_")) return key.removePrefix("slots_").toIntOrNull()
        for (p in WIDGET_STYLE_PREFIXES) {
            if (key.startsWith(p)) return key.removePrefix(p).toIntOrNull()
        }
        return null
    }

    internal fun remapWidgetPrefKey(key: String, widgetIdMap: Map<Int, Int>): String {
        if (widgetIdMap.isEmpty()) return key
        val oldId = extractWidgetId(key) ?: return key
        val newId = widgetIdMap[oldId] ?: return key
        if (key.startsWith("slots_")) return "slots_$newId"
        for (p in WIDGET_STYLE_PREFIXES) {
            if (key.startsWith(p)) return "$p$newId"
        }
        return key
    }

    private fun openChargesDb(c: Context): SQLiteDatabase {
        val helper = object : SQLiteOpenHelper(c.applicationContext, "charges.db", null, 3) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS r(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, sid TEXT, json TEXT, sent INTEGER DEFAULT 0)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS r_sid ON r(sid)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS samples(" +
                        "ts INTEGER, el INTEGER, up INTEGER, ev TEXT, pct INTEGER, t INTEGER, mv INTEGER, " +
                        "plug INTEGER, st INTEGER, cur INTEGER, cc INTEGER, cyc INTEGER, scr INTEGER, dnd INTEGER)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS samples_ts ON samples(ts)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onCreate(db)
        }
        return helper.writableDatabase
    }

    private fun openJournalDb(c: Context): SQLiteDatabase {
        val helper = object : SQLiteOpenHelper(c.applicationContext, "zamery.db", null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS s(ts INTEGER, el INTEGER, up INTEGER, ev TEXT, pct INTEGER, t INTEGER, mv INTEGER, " +
                        "plug INTEGER, st INTEGER, cur INTEGER, avg INTEGER, cc INTEGER, cyc INTEGER, scr INTEGER, dnd INTEGER)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS s_ts ON s(ts)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onCreate(db)
        }
        return helper.writableDatabase
    }

    private fun exportChargesTable(c: Context): JSONArray {
        val out = JSONArray()
        if (!c.getDatabasePath("charges.db").exists()) return out
        val db = openChargesDb(c)
        try {
            db.rawQuery("SELECT ts, sid, json, sent FROM r ORDER BY ts ASC, id ASC", null).use { cur ->
                while (cur.moveToNext()) {
                    out.put(
                        JSONObject()
                            .put("ts", cur.getLong(0))
                            .put("sid", if (cur.isNull(1)) JSONObject.NULL else cur.getString(1))
                            .put("json", cur.getString(2))
                            .put("sent", cur.getInt(3)),
                    )
                }
            }
        } finally {
            db.close()
        }
        return out
    }

    private fun exportSamplesTable(c: Context): JSONArray {
        val out = JSONArray()
        if (!c.getDatabasePath("charges.db").exists()) return out
        val db = openChargesDb(c)
        try {
            db.rawQuery(
                "SELECT ts, el, up, ev, pct, t, mv, plug, st, cur, cc, cyc, scr, dnd FROM samples ORDER BY ts ASC",
                null,
            ).use { cur ->
                while (cur.moveToNext()) {
                    out.put(
                        JSONObject()
                            .put("ts", cur.getLong(0))
                            .put("el", cur.getLong(1))
                            .put("up", cur.getLong(2))
                            .put("ev", if (cur.isNull(3)) "" else cur.getString(3))
                            .put("pct", cur.getInt(4))
                            .put("t", if (cur.isNull(5)) JSONObject.NULL else cur.getInt(5))
                            .put("mv", if (cur.isNull(6)) JSONObject.NULL else cur.getInt(6))
                            .put("plug", cur.getInt(7))
                            .put("st", cur.getInt(8))
                            .put("cur", if (cur.isNull(9)) JSONObject.NULL else cur.getInt(9))
                            .put("cc", if (cur.isNull(10)) JSONObject.NULL else cur.getInt(10))
                            .put("cyc", if (cur.isNull(11)) JSONObject.NULL else cur.getInt(11))
                            .put("scr", cur.getInt(12))
                            .put("dnd", cur.getInt(13)),
                    )
                }
            }
        } finally {
            db.close()
        }
        return out
    }

    private fun exportJournalTable(c: Context): JSONArray {
        val out = JSONArray()
        if (!c.getDatabasePath("zamery.db").exists()) return out
        val db = openJournalDb(c)
        try {
            db.rawQuery(
                "SELECT ts, el, up, ev, pct, t, mv, plug, st, cur, avg, cc, cyc, scr, dnd FROM s ORDER BY ts ASC",
                null,
            ).use { cur ->
                while (cur.moveToNext()) {
                    out.put(
                        JSONObject()
                            .put("ts", cur.getLong(0))
                            .put("el", cur.getLong(1))
                            .put("up", cur.getLong(2))
                            .put("ev", if (cur.isNull(3)) "" else cur.getString(3))
                            .put("pct", cur.getInt(4))
                            .put("t", if (cur.isNull(5)) JSONObject.NULL else cur.getInt(5))
                            .put("mv", if (cur.isNull(6)) JSONObject.NULL else cur.getInt(6))
                            .put("plug", cur.getInt(7))
                            .put("st", cur.getInt(8))
                            .put("cur", if (cur.isNull(9)) JSONObject.NULL else cur.getInt(9))
                            .put("avg", if (cur.isNull(10)) JSONObject.NULL else cur.getInt(10))
                            .put("cc", if (cur.isNull(11)) JSONObject.NULL else cur.getInt(11))
                            .put("cyc", if (cur.isNull(12)) JSONObject.NULL else cur.getInt(12))
                            .put("scr", cur.getInt(13))
                            .put("dnd", cur.getInt(14)),
                    )
                }
            }
        } finally {
            db.close()
        }
        return out
    }

    private fun restoreChargesAndSamples(c: Context, charges: JSONArray, samples: JSONArray) {
        val db = openChargesDb(c)
        try {
            db.beginTransaction()
            try {
                db.delete("r", null, null)
                db.delete("samples", null, null)
                for (i in 0 until charges.length()) {
                    val o = charges.getJSONObject(i)
                    db.insertOrThrow(
                        "r",
                        null,
                        ContentValues().apply {
                            put("ts", o.getLong("ts"))
                            if (o.isNull("sid")) putNull("sid") else put("sid", o.getString("sid"))
                            put("json", o.getString("json"))
                            put("sent", o.optInt("sent", 0))
                        },
                    )
                }
                for (i in 0 until samples.length()) {
                    val o = samples.getJSONObject(i)
                    db.insertOrThrow(
                        "samples",
                        null,
                        ContentValues().apply {
                            put("ts", o.getLong("ts"))
                            put("el", o.getLong("el"))
                            put("up", o.getLong("up"))
                            put("ev", o.optString("ev", ""))
                            put("pct", o.getInt("pct"))
                            putOptInt(this, "t", o)
                            putOptInt(this, "mv", o)
                            put("plug", o.getInt("plug"))
                            put("st", o.getInt("st"))
                            putOptInt(this, "cur", o)
                            putOptInt(this, "cc", o)
                            putOptInt(this, "cyc", o)
                            put("scr", o.getInt("scr"))
                            put("dnd", o.getInt("dnd"))
                        },
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
    }

    private fun restoreJournal(c: Context, journal: JSONArray) {
        if (journal.length() == 0 && !c.getDatabasePath("zamery.db").exists()) return
        val db = openJournalDb(c)
        try {
            db.beginTransaction()
            try {
                db.delete("s", null, null)
                for (i in 0 until journal.length()) {
                    val o = journal.getJSONObject(i)
                    db.insertOrThrow(
                        "s",
                        null,
                        ContentValues().apply {
                            put("ts", o.getLong("ts"))
                            put("el", o.getLong("el"))
                            put("up", o.getLong("up"))
                            put("ev", o.optString("ev", ""))
                            put("pct", o.getInt("pct"))
                            putOptInt(this, "t", o)
                            putOptInt(this, "mv", o)
                            put("plug", o.getInt("plug"))
                            put("st", o.getInt("st"))
                            putOptInt(this, "cur", o)
                            putOptInt(this, "avg", o)
                            putOptInt(this, "cc", o)
                            putOptInt(this, "cyc", o)
                            put("scr", o.getInt("scr"))
                            put("dnd", o.getInt("dnd"))
                        },
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
    }

    private fun putOptInt(cv: ContentValues, col: String, o: JSONObject) {
        if (!o.has(col) || o.isNull(col)) cv.putNull(col) else cv.put(col, o.getInt(col))
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
