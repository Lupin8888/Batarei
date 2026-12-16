package com.example.gauges

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.gauges.shared.CirclePreferences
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

/**
 * Store / PhoneCirclePrefs: family cache bound to uid, settings survive "restart".
 * Runs on CI JVM via Robolectric (Android SDK jars) — not a full Glance widget on emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FamilyCacheStoreTest {

    private lateinit var c: Context

    @Before
    fun setUp() {
        c = ApplicationProvider.getApplicationContext()
        Cfg.p(c).edit().clear().apply()
    }

    @Test
    fun storeSeedAfterMembershipDenyHasNoForeign() {
        val foreign = FamilyShare.Snapshot("uidB", "phone_b", "B", Kind.PHONE, 40, owner = "katya").toGauge()
        val own = Gauge("Mine", Kind.PHONE, 80, owner = "nick", sourceName = "mine")
        Store.save(c, listOf(own, foreign))
        Store.saveFamilyCache(c, "uidA", listOf(foreign))

        // membership deny → compose clears cache
        val pack = FamilyShare.composeDisplay(
            ownRows = FamilyShare.seedOwnRemote(Store.load(c)),
            live = emptyList(),
            offlineForeign = Store.loadFamilyCache(c).second,
            offlineUid = Store.loadFamilyCache(c).first,
            currentUid = "uidA",
            membership = FamilyShare.Membership.No,
            peers = setOf("uidA", "uidB"),
            nowMs = 1L,
        )
        Store.save(c, pack.rows)
        Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)

        val seed = FamilyShare.seedOwnRemote(Store.load(c))
        assertEquals(1, seed.size)
        assertEquals("mine", seed.single().stableName)
        assertTrue(Store.loadFamilyCache(c).second.isEmpty())
        assertFalse(Store.load(c).any { FamilyShare.isForeignFamilyRow(it) })
    }

    @Test
    fun circlePrefsSurviveReloadWithDistinctForeignKeys() {
        val own = Gauge("S23U", Kind.PHONE, 80, owner = "nick", sourceName = "S23U")
        val foreign = FamilyShare.Snapshot("uidB", "S23U", "S23U", Kind.PHONE, 40, owner = "katya").toGauge()
        val rows = listOf(own, foreign)
        val prefs = CirclePreferences(
            priority = rows.map(CircleSlots::key),
            hidden = setOf(CircleSlots.key(foreign)),
        )
        PhoneCirclePrefs.save(c, prefs)
        Store.save(c, rows)

        // restart
        val loadedPrefs = PhoneCirclePrefs.get(c)
        val loadedRows = Store.load(c)
        assertEquals(2, loadedPrefs.priority.size)
        assertEquals(2, loadedPrefs.priority.toSet().size)
        assertTrue(loadedPrefs.isHidden(CircleSlots.key(foreign), emptyMap()))
        val visible = loadedPrefs.visible(loadedRows, emptyMap())
        assertEquals(1, visible.size)
        assertEquals("S23U", visible.single().name)
        assertFalse(FamilyShare.isForeignFamilyRow(visible.single()))
    }

    @Test
    fun publishListenStorePickPipelineSynthetic() {
        // A publishes snapshot; B merges → Store → Pick keys
        val live = listOf(
            FamilyShare.Snapshot("uidA", "phone_a", "Phone A", Kind.PHONE, 81, owner = "nick"),
            FamilyShare.Snapshot("uidA", "watch_a", "Watch A", Kind.WATCH, 50, owner = "nick"),
        )
        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(Gauge("Phone B", Kind.PHONE, 70, owner = "katya", sourceName = "phone_b")),
            live = live,
            offlineForeign = emptyList(),
            offlineUid = null,
            currentUid = "uidB",
            membership = FamilyShare.Membership.Yes,
            peers = setOf("uidA", "uidB"),
            nowMs = 5L,
        )
        Store.save(c, pack.rows)
        Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)
        val pick = PhoneCirclePrefs.visible(c, Store.load(c))
        assertEquals(3, pick.size)
        assertTrue(pick.any { it.kind == Kind.WATCH && it.name == "Watch A" })
        assertEquals(3, pick.map(CircleSlots::key).toSet().size)
        // prefs JSON round-trip (settings persistence)
        val raw = Cfg.p(c).getString(PhoneCirclePrefs.KEY, "{}")
        val again = CirclePreferences.fromJson(JSONObject(raw))
        PhoneCirclePrefs.save(c, again.copy(priority = pick.map(CircleSlots::key)))
        assertEquals(pick.map(CircleSlots::key), PhoneCirclePrefs.get(c).priority)
    }
}
