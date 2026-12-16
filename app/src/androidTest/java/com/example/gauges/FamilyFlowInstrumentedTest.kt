package com.example.gauges

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.gauges.shared.CircleSlots
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Minimal on-device/emulator proof: synthetic uids → compose → Store → Pick keys → prefs persist.
 * Does **not** talk to production Firebase (no secrets). Full Glance widget pixels not asserted.
 */
@RunWith(AndroidJUnit4::class)
class FamilyFlowInstrumentedTest {

    private val c get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun clear() {
        Cfg.p(c).edit().clear().apply()
    }

    @Test
    fun publishListenStorePickAndRestart() {
        val live = listOf(
            FamilyShare.Snapshot("uidA", "phone_a", "A-Phone", Kind.PHONE, 77, owner = "nick"),
            FamilyShare.Snapshot("uidA", "bt_a", "A-Buds", Kind.BT, 30),
        )
        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(Gauge("B-Phone", Kind.PHONE, 60, owner = "katya", sourceName = "phone_b")),
            live = live,
            offlineForeign = emptyList(),
            offlineUid = null,
            currentUid = "uidB",
            membership = FamilyShare.Membership.Yes,
            peers = setOf("uidA", "uidB"),
            nowMs = System.currentTimeMillis(),
        )
        Store.save(c, pack.rows)
        Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)
        val pick = PhoneCirclePrefs.visible(c, Store.load(c))
        assertEquals(3, pick.size)
        assertEquals(3, pick.map(CircleSlots::key).toSet().size)

        PhoneCirclePrefs.save(
            c,
            PhoneCirclePrefs.get(c).copy(priority = pick.map(CircleSlots::key)),
        )

        // restart simulation
        val seed = FamilyShare.seedOwnRemote(Store.load(c))
        assertTrue(seed.none { FamilyShare.isForeignFamilyRow(it) })
        val (cacheUid, foreign) = Store.loadFamilyCache(c)
        assertEquals("uidB", cacheUid)
        assertTrue(foreign.isNotEmpty())
        val after = FamilyShare.composeDisplay(
            ownRows = seed + listOf(Gauge("B-Phone", Kind.PHONE, 60, owner = "katya", sourceName = "phone_b")),
            live = emptyList(),
            offlineForeign = foreign,
            offlineUid = cacheUid,
            currentUid = "uidB",
            membership = FamilyShare.Membership.Yes,
            peers = setOf("uidA", "uidB"),
            nowMs = System.currentTimeMillis(),
            offlineStaleMs = 0L,
        )
        assertTrue(after.rows.any { FamilyShare.isForeignFamilyRow(it) })
        assertEquals(pick.map(CircleSlots::key), PhoneCirclePrefs.get(c).priority)

        // membership deny
        val denied = FamilyShare.composeDisplay(
            ownRows = after.rows,
            live = live,
            offlineForeign = foreign,
            offlineUid = cacheUid,
            currentUid = "uidB",
            membership = FamilyShare.Membership.No,
            peers = setOf("uidA", "uidB"),
            nowMs = System.currentTimeMillis(),
        )
        Store.save(c, denied.rows)
        Store.saveFamilyCache(c, denied.cacheUid, denied.foreignCache)
        assertFalse(Store.load(c).any { FamilyShare.isForeignFamilyRow(it) })
        assertTrue(Store.loadFamilyCache(c).second.isEmpty())
    }
}
