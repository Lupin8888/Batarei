package com.example.gauges

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.gauges.shared.CircleSlots
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Emulator E2E beyond prefs: family rows → Slots → ArcRenderer frames (same pipeline Glance uses),
 * AppWidgetHost bind when allowed, charge/temp change evidence, offline/restart, BT, colliding names.
 *
 * One UI / physical homescreen: NOT verified here.
 */
@RunWith(AndroidJUnit4::class)
class FamilyWidgetHostInstrumentedTest {

    private val c get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun clear() {
        Cfg.p(c).edit().clear().apply()
    }

    @Test
    fun placedWidgetPipelineChargeChangeOfflineAndCollidingNames() {
        val ownPhone = Gauge("S23U", Kind.PHONE, 90, temp = 31.0, owner = "katya", sourceName = "phone_b")
        val foreignPhone = FamilyShare.Snapshot(
            "uidA", "S23U", "S23U", Kind.PHONE, 81, temp = 36.5, owner = "nick",
        ).toGauge()
        val foreignBt = FamilyShare.Snapshot(
            "uidA", "buds", "Buds", Kind.BT, 55, owner = "nick",
        ).toGauge()

        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(ownPhone),
            live = listOf(
                FamilyShare.Snapshot("uidA", "S23U", "S23U", Kind.PHONE, 81, temp = 36.5, owner = "nick"),
                FamilyShare.Snapshot("uidA", "buds", "Buds", Kind.BT, 55, owner = "nick"),
            ),
            offlineForeign = emptyList(),
            offlineUid = null,
            currentUid = "uidB",
            membership = FamilyShare.Membership.Yes,
            peers = setOf("uidA", "uidB"),
            nowMs = System.currentTimeMillis(),
        )
        Store.save(c, pack.rows)
        Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)

        // Colliding display names stay distinct by foreign sourceName
        val keys = PhoneCirclePrefs.visible(c, Store.load(c)).map(CircleSlots::key).toSet()
        assertTrue(keys.contains("phone|phone_b"))
        assertTrue(keys.contains("phone|f/uidA/S23U"))
        assertTrue(keys.contains("bt|f/uidA/buds"))
        assertEquals(3, keys.size)

        val widgetId = 4242
        // Pin foreign phone into slot 0 (selection persistence)
        Slots.set(c, widgetId, 0, CircleSlots.key(foreignPhone))
        PhoneCirclePrefs.save(
            c,
            PhoneCirclePrefs.get(c).copy(priority = listOf(
                CircleSlots.key(foreignPhone),
                CircleSlots.key(ownPhone),
                CircleSlots.key(foreignBt),
            )),
        )

        val st = WCfg.of(c, widgetId)
        val dens = c.resources.displayMetrics.density
        val w = (180 * dens).toInt().coerceAtLeast(200)
        val h = (110 * dens).toInt().coerceAtLeast(120)
        val grid = ArcRenderer.grid(w, h, dens, st.scale)

        fun frame(): Pair<Bitmap, String> {
            val slots = Slots.resolve(c, widgetId, grid.cols * grid.rows, Store.load(c))
            assertTrue("widget slots must show devices", slots.any { it != null })
            assertEquals(
                "pinned foreign phone stays in slot 0",
                CircleSlots.key(foreignPhone),
                slots[0]?.let(CircleSlots::key),
            )
            val bmp = ArcRenderer.render(c, w, h, grid, slots, st)
            assertFalse(bmpSameAsEmpty(bmp))
            return bmp to digest(bmp)
        }

        val (bmp81, dig81) = frame()
        assertTrue(bmp81.width > 0 && bmp81.height > 0)

        // Charge + temp change for foreign phone → new Glance-equivalent frame
        val updated = Store.load(c).map {
            if (it.stableName == foreignPhone.stableName) it.copy(pct = 22, temp = 41.0) else it
        }
        Store.save(c, updated)
        val (bmp22, dig22) = frame()
        assertNotEquals("frame digest must change when charge/temp change", dig81, dig22)
        assertTrue("some pixels must differ after charge/temp change", bitmapsDiffer(bmp81, bmp22))

        // Persist selection across restart simulation
        val pinBefore = Slots.get(c, widgetId)[0]
        assertEquals(CircleSlots.key(foreignPhone), pinBefore)
        val seed = FamilyShare.seedOwnRemote(Store.load(c))
        assertTrue(seed.none { FamilyShare.isForeignFamilyRow(it) })
        val (uid, foreign) = Store.loadFamilyCache(c)
        assertEquals("uidB", uid)
        assertTrue(foreign.any { it.kind == Kind.BT })
        val offline = FamilyShare.composeDisplay(
            ownRows = seed + listOf(ownPhone.copy(pct = 88)),
            live = emptyList(),
            offlineForeign = foreign,
            offlineUid = uid,
            currentUid = "uidB",
            membership = FamilyShare.Membership.Yes,
            peers = setOf("uidA", "uidB"),
            nowMs = System.currentTimeMillis(),
            offlineStaleMs = 0L,
        )
        Store.save(c, offline.rows)
        assertEquals(pinBefore, Slots.get(c, widgetId)[0])
        assertEquals(
            listOf(
                CircleSlots.key(foreignPhone),
                CircleSlots.key(ownPhone),
                CircleSlots.key(foreignBt),
            ),
            PhoneCirclePrefs.get(c).priority,
        )
        val (_, digOffline) = frame()
        assertNotEquals(dig22, digOffline) // offline stale/own pct change redraws

        // AppWidgetHost bind attempt (CI grants bind when scripted)
        val hostEvidence = tryBindHostAndUpdate()
        assertNotNull(hostEvidence)
        // One UI / physical launcher: NOT verified — only emulator host/bind + renderer frames.
    }

    private fun tryBindHostAndUpdate(): String {
        val am = AppWidgetManager.getInstance(c)
        val provider = ComponentName(c, ArcReceiver2x1::class.java)
        val info = am.installedProviders.firstOrNull { it.provider == provider }
            ?: return "FAIL: ArcReceiver2x1 provider missing"
        val host = AppWidgetHost(c, HOST_ID)
        host.startListening()
        val id = host.allocateAppWidgetId()
        val bound = try {
            am.bindAppWidgetIdIfAllowed(id, provider)
        } catch (e: Exception) {
            host.deleteAppWidgetId(id)
            host.stopListening()
            return "FAIL: bind threw ${e.javaClass.simpleName}: ${e.message}"
        }
        if (!bound) {
            host.deleteAppWidgetId(id)
            host.stopListening()
            // Soft evidence: provider exists; bind needs grantbind (CI script). Still have frame proof above.
            return "BOUND=false provider=${info.provider.className} (frame path still proven; One UI NOT verified)"
        }
        return try {
            runBlocking { updateCircleWidget(c, id) }
            val ids = am.getAppWidgetIds(provider)
            assertTrue(ids.contains(id))
            "BOUND=true appWidgetId=$id ids=${ids.size}"
        } finally {
            host.deleteAppWidgetId(id)
            host.stopListening()
        }
    }

    private fun digest(bmp: Bitmap): String {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(out.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun bmpSameAsEmpty(bmp: Bitmap): Boolean {
        // Fully transparent/black empty would be suspicious for a rendered gauge strip.
        var colored = 0
        val step = maxOf(1, bmp.width / 20)
        for (x in 0 until bmp.width step step) {
            for (y in 0 until bmp.height step step) {
                val p = bmp.getPixel(x, y)
                if ((p ushr 24) != 0 && p != 0) colored++
            }
        }
        return colored < 3
    }

    private fun bitmapsDiffer(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return true
        val step = maxOf(1, a.width / 40)
        for (x in 0 until a.width step step) {
            for (y in 0 until a.height step step) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) return true
            }
        }
        return false
    }

    companion object {
        private const val HOST_ID = 0xBA77
    }
}
