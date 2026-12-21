package com.example.gauges

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.gauges.shared.CirclePreferences
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import com.example.gauges.shared.WatchCfg
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LocalBackupTest {

    private lateinit var c: Context

    @Before
    fun setUp() {
        c = ApplicationProvider.getApplicationContext()
        Cfg.p(c).edit().clear().commit()
        c.deleteDatabase("charges.db")
        c.deleteDatabase("zamery.db")
    }

    @Test
    fun fullExportWipeAndRestorePreservesIdentitySettingsDatabasesAndRemappedWidgets() {
        // 1. Seed full realistic state (device ID, aliases, settings, calibration, watch, widgets, SQLite DBs)
        Cfg.p(c).edit()
            .putString("name", "ZF8")
            .putString("watch", "SGW6Nik")
            .putString("ownerName", "Ник")
            .putInt("ownerColor", -13137187)
            .putString("form", "fold")
            .putString("analyticsDeviceId", "id_947803815788a1e4")
            .putStringSet("analyticsDeviceKeyAliases", setOf("ZF8", "SGZF8UNik"))
            .putString("statusIcon", StatusIcon.BOTH)
            .putBoolean(Journal.KEY, true)
            .putString("chargeCal", Charges.Cal(1000, 1, listOf(0.99, 1.00, 1.01), 0, Build.FINGERPRINT).toJson().toString())
            .commit()

        CalibrationPassport.recordAccept(c, 1000, 1, 1.00, listOf(0.99, 1.00, 1.01), "auto", "мкА ×1,00")
        Reports.setDesignCapacityMah(c, 5000)

        val rows = listOf(
            Gauge("ZF8", Kind.PHONE, 85, 28.1, false, 1_797_682_455_000L, form = "fold", owner = "ник"),
            Gauge("S23U", Kind.PHONE, 82, 32.4, false, 1_797_682_499_000L, owner = "ник"),
        )
        Store.save(c, rows)
        PhoneCirclePrefs.save(c, CirclePreferences(priority = listOf("phone|ZF8", "phone|S23U"), hidden = setOf("watch|old"), hideCar = false))
        Cfg.p(c).edit().putString("watchCfg", WatchCfg(scale = 1.15f, slots = mapOf(0 to "phone|ZF8", 1 to "phone|S23U"), ts = 123456L).toJson()).commit()

        // Widget #101 with pinned slots and custom style (including rowMode)
        Slots.save(c, 101, mapOf(0 to "phone|ZF8", 1 to "phone|S23U"))
        WCfg.save(c, 101, WSet(1.0f, true, 1.0f, 1.1f, 0.9f, 0), WSet(1.25f, false, 0.4f, 1.2f, 0.95f, 2))

        // Seed charges.db (r + samples) and zamery.db (s) synchronously
        seedSql(c)

        // 2. Export and verify integrity
        val backup = LocalBackup.exportJson(c)
        val summary = LocalBackup.verify(backup)
        assertEquals(LocalBackup.SCHEMA_VERSION, summary.schemaVersion)
        assertEquals("id_947803815788a1e4", summary.deviceId)
        assertEquals(1, summary.widgetProfiles)
        assertEquals(1, summary.charges)
        assertEquals(2, summary.samples)
        assertEquals(1, summary.journalRows)

        // 3. Simulate full uninstall/reinstall wipe
        Cfg.p(c).edit().clear().commit()
        c.deleteDatabase("charges.db")
        c.deleteDatabase("zamery.db")
        assertTrue(Store.load(c).isEmpty())
        assertEquals(0, Reports.allCharges(c).size)

        // 4. Restore with widget ID remap (101 -> 202 as assigned by Android after reinstall)
        LocalBackup.restoreJson(c, backup, widgetIdMap = mapOf(101 to 202))

        // 5. Assert 100% preservation
        assertEquals("id_947803815788a1e4", DeviceIdentity.stableId(c))
        assertEquals(setOf("ZF8", "SGZF8UNik"), DeviceIdentity.aliases(c))
        assertEquals("ZF8", Cfg.sourceName(c))
        assertEquals("SGW6Nik", Cfg.sourceWatchName(c))
        assertEquals("Ник", Cfg.ownerName(c))
        assertEquals("fold", Cfg.form(c))
        assertEquals(StatusIcon.BOTH, StatusIcon.mode(c))
        assertEquals(5000, Reports.designCapacityMah(c))
        assertEquals(1.00, Charges.cal(c).k, 1e-4)
        assertEquals(1000, Charges.cal(c).unit)
        assertEquals(CalibrationPassport.Status.CONFIRMED, CalibrationPassport.load(c).status)
        assertEquals(listOf("phone|ZF8", "phone|S23U"), PhoneCirclePrefs.get(c).priority)
        assertEquals(1.15f, PhoneWatchCfg.get(c).scale, 1e-4f)
        assertEquals(2, Store.load(c).size)

        // Remapped widget #202 preserves both pinned slots and custom style
        assertEquals(mapOf(0 to "phone|ZF8", 1 to "phone|S23U"), Slots.get(c, 202))
        val w202 = WCfg.of(c, 202)
        assertEquals(1.25f, w202.scale, 1e-4f)
        assertEquals(false, w202.bgOn)
        assertEquals(0.4f, w202.bgAlpha, 1e-4f)
        assertEquals(2, w202.rowMode)

        // Saved widget profile can also be applied later to another newly placed widget #303
        assertTrue(LocalBackup.applySavedWidgetProfile(c, 0, 303))
        assertEquals(mapOf(0 to "phone|ZF8", 1 to "phone|S23U"), Slots.get(c, 303))
        assertEquals(1.25f, WCfg.of(c, 303).scale, 1e-4f)
        assertEquals(2, WCfg.of(c, 303).rowMode)

        // SQLite databases restored intact
        val restoredCharges = Reports.allCharges(c)
        assertEquals(1, restoredCharges.size)
        assertEquals(4974, restoredCharges.single().capEst)
        assertEquals(2, Reports.samplesSince(c, 0L).size)
        assertEquals(1, Journal.stats(c).first)
    }

    @Test(expected = IllegalArgumentException::class)
    fun verifyRejectsTamperedBackupPayload() {
        Cfg.p(c).edit().putString("name", "ZF8").commit()
        val raw = LocalBackup.exportJson(c)
        val tampered = raw.replace("ZF8", "ZF9")
        LocalBackup.verify(tampered)
    }

    private fun seedSql(c: Context) {
        val chHelper = object : SQLiteOpenHelper(c, "charges.db", null, 3) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS r(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, sid TEXT, json TEXT, sent INTEGER DEFAULT 0)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS r_sid ON r(sid)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS samples(" +
                        "ts INTEGER, el INTEGER, up INTEGER, ev TEXT, pct INTEGER, t INTEGER, mv INTEGER, " +
                        "plug INTEGER, st INTEGER, cur INTEGER, cc INTEGER, cyc INTEGER, scr INTEGER, dnd INTEGER)"
                )
            }
            override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}
        }
        chHelper.writableDatabase.use { db ->
            val rep = JSONObject()
                .put("sid", "id_947803815788a1e4_1000")
                .put("start", 1000L).put("end", 4000L).put("min", 30)
                .put("pct0", 40).put("pct1", 80).put("mah", 1990).put("capEst", 4974)
                .put("type", "провод (сеть)").put("cal", "мкА ×1,00").put("calKnown", true)
            db.insert("r", null, ContentValues().apply {
                put("ts", 1000L); put("sid", "id_947803815788a1e4_1000"); put("json", rep.toString()); put("sent", 1)
            })
            db.insert("samples", null, ContentValues().apply {
                put("ts", 1000L); put("el", 100L); put("up", 50L); put("ev", "bat"); put("pct", 40)
                put("t", 281); put("mv", 3900); put("plug", 1); put("st", 2); put("cur", 2000000)
                put("cc", 2000000); put("cyc", -1); put("scr", 0); put("dnd", 0)
            })
            db.insert("samples", null, ContentValues().apply {
                put("ts", 4000L); put("el", 3100L); put("up", 200L); put("ev", "bat"); put("pct", 80)
                put("t", 312); put("mv", 4250); put("plug", 0); put("st", 3); put("cur", -300000)
                put("cc", 3990000); put("cyc", -1); put("scr", 1); put("dnd", 0)
            })
        }

        val jHelper = object : SQLiteOpenHelper(c, "zamery.db", null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS s(ts INTEGER, el INTEGER, up INTEGER, ev TEXT, pct INTEGER, t INTEGER, mv INTEGER, " +
                        "plug INTEGER, st INTEGER, cur INTEGER, avg INTEGER, cc INTEGER, cyc INTEGER, scr INTEGER, dnd INTEGER)"
                )
            }
            override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}
        }
        jHelper.writableDatabase.use { db ->
            db.insert("s", null, ContentValues().apply {
                put("ts", 1000L); put("el", 100L); put("up", 50L); put("ev", "bat"); put("pct", 40)
                put("t", 281); put("mv", 3900); put("plug", 1); put("st", 2); put("cur", 2000000)
                put("avg", 1950000); put("cc", 2000000); put("cyc", -1); put("scr", 0); put("dnd", 0)
            })
        }
    }
}
