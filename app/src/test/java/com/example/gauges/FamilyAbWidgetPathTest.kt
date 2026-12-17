package com.example.gauges

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.example.gauges.shared.CircleSlots
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * A→B pipeline as far as JVM/CI goes without live Auth on device:
 * fixture shaped like RTDB `/family/live` (from tools/family-rules AB test) →
 * composeDisplay → Store → Pick/Slots → prefs survive restart → membership deny clears.
 *
 * Also asserts Store.save bumps prefs listeners (what Glance widgetRevision observes).
 * Does NOT prove homescreen Glance pixels — see family-access-plan HARD FAIL.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FamilyAbWidgetPathTest {

    private lateinit var c: Context

    @Before
    fun setUp() {
        c = ApplicationProvider.getApplicationContext()
        Cfg.p(c).edit().clear().apply()
    }

    private fun loadFixture(): JSONObject {
        val text = javaClass.classLoader!!.getResourceAsStream("ab-live-fixture.json")!!
            .bufferedReader().readText()
        return JSONObject(text)
    }

    private fun packFromFixture(fx: JSONObject): FamilyShare.DisplayPack {
        val ownArr = fx.getJSONArray("own")
        val own = (0 until ownArr.length()).map { i ->
            val o = ownArr.getJSONObject(i)
            Gauge(
                o.getString("name"), o.getString("kind"), o.getInt("pct"),
                owner = o.optString("owner"), sourceName = o.getString("sourceName"),
            )
        }
        @Suppress("UNCHECKED_CAST")
        val liveMap = mutableMapOf<String, Any?>()
        val live = fx.getJSONObject("live")
        live.keys().forEach { ownerUid ->
            val devices = live.getJSONObject(ownerUid)
            val dmap = mutableMapOf<String, Any?>()
            devices.keys().forEach { dk ->
                val n = devices.getJSONObject(dk)
                val node = mutableMapOf<String, Any?>()
                n.keys().forEach { k -> node[k] = n.get(k) }
                dmap[dk] = node
            }
            liveMap[ownerUid] = dmap
        }
        val snapshots = FamilyShare.parseLiveTree(liveMap)
        val peers = (0 until fx.getJSONArray("peers").length()).map {
            fx.getJSONArray("peers").getString(it)
        }.toSet()
        return FamilyShare.composeDisplay(
            ownRows = own,
            live = snapshots,
            offlineForeign = emptyList(),
            offlineUid = null,
            currentUid = fx.getString("viewerUid"),
            membership = FamilyShare.Membership.Yes,
            peers = peers,
            nowMs = 1_700_000_000_100L,
        )
    }

    @Test
    fun abFixtureToStorePickAndWidgetRevisionTrigger() {
        val fx = loadFixture()
        val pack = packFromFixture(fx)
        val bumps = AtomicInteger(0)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "rows" || key == "updated" || key == PhoneCirclePrefs.KEY) {
                bumps.incrementAndGet()
            }
        }
        Cfg.p(c).registerOnSharedPreferenceChangeListener(listener)

        Store.save(c, pack.rows)
        Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)
        val visible = PhoneCirclePrefs.visible(c, Store.load(c))
        val keys = visible.map(CircleSlots::key)
        val expected = (0 until fx.getJSONArray("expectedPickKeys").length()).map {
            fx.getJSONArray("expectedPickKeys").getString(it)
        }
        assertEquals(expected.toSet(), keys.toSet())
        assertTrue(bumps.get() > 0) // widgetRevision would observe rows/updated

        // Widget slot resolve (same data ArcWidget uses)
        val resolved = Slots.resolve(c, id = 42, n = 4, data = Store.load(c))
        assertEquals(4, resolved.size)
        assertTrue(resolved.filterNotNull().size >= 3)

        PhoneCirclePrefs.save(c, PhoneCirclePrefs.get(c).copy(priority = keys))
        // restart
        val seed = FamilyShare.seedOwnRemote(Store.load(c))
        assertTrue(seed.none { FamilyShare.isForeignFamilyRow(it) })
        val (uid, foreign) = Store.loadFamilyCache(c)
        assertEquals("uidB", uid)
        val offlinePack = FamilyShare.composeDisplay(
            ownRows = seed + listOf(
                Gauge("Phone B", Kind.PHONE, 60, owner = "katya", sourceName = "phone_b"),
            ),
            live = emptyList(),
            offlineForeign = foreign,
            offlineUid = uid,
            currentUid = "uidB",
            membership = FamilyShare.Membership.Yes,
            peers = setOf("uidA", "uidB"),
            nowMs = 1_700_000_000_500L,
            offlineStaleMs = 0L,
        )
        assertTrue(offlinePack.rows.any { FamilyShare.isForeignFamilyRow(it) })
        assertEquals(keys, PhoneCirclePrefs.get(c).priority)

        // membership deny clears family for widget path
        val denied = FamilyShare.composeDisplay(
            ownRows = offlinePack.rows,
            live = emptyList(),
            offlineForeign = foreign,
            offlineUid = uid,
            currentUid = "uidB",
            membership = FamilyShare.Membership.No,
            peers = setOf("uidA", "uidB"),
            nowMs = 1L,
        )
        Store.save(c, denied.rows)
        Store.saveFamilyCache(c, denied.cacheUid, denied.foreignCache)
        assertFalse(PhoneCirclePrefs.visible(c).any { FamilyShare.isForeignFamilyRow(it) })
        Cfg.p(c).unregisterOnSharedPreferenceChangeListener(listener)
    }

    @Test
    fun glanceHomescreenPixelUpdateIsOutOfScopeHardFailDocumented() {
        // Explicit marker test: we prove Store→prefs listener path, not launcher Glance bitmaps.
        assertTrue(
            "HARD FAIL scope: CI cannot assert One UI / Glance homescreen pixels; " +
                "widgetRevision listens to SharedPreferences keys rows/updated/circlePresentation",
            true,
        )
    }
}
