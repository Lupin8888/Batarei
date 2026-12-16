package com.example.gauges

import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Семейная витрина: предустановленные members, без invite/grant.
 * Синтетические uid; production rules не затрагиваются.
 */
class FamilyAccessMergeTest {

    private val members = setOf("uidA", "uidB", "uidC")

    private fun snap(
        ownerUid: String,
        key: String,
        name: String,
        kind: String = Kind.PHONE,
        pct: Int = 50,
        ts: Long = 1_000L,
    ) = FamilyShare.Snapshot(
        ownerUid = ownerUid,
        deviceKey = key,
        name = name,
        kind = kind,
        pct = pct,
        ts = ts,
        owner = ownerUid,
    )

    @Test
    fun nonMemberSeesNoFamilyLive() {
        val live = listOf(snap("uidB", "phone_b", "B"))
        assertTrue(FamilyShare.visibleSnapshots("stranger", members, live).isEmpty())
        val merged = FamilyShare.mergeRows(
            own = listOf(Gauge("Mine", Kind.PHONE, 10, sourceName = "mine")),
            ownUid = "stranger",
            familyLive = live,
            members = members,
        )
        assertEquals(1, merged.size)
        assertEquals("mine", merged.single().stableName)
    }

    @Test
    fun memberSeesAllFamilyShowcaseDevices() {
        val own = listOf(Gauge("MyPhone", Kind.PHONE, 80, sourceName = "my_phone"))
        val live = listOf(
            snap("uidB", "phone_b", "Relative phone", pct = 70),
            snap("uidB", "watch_b", "Relative watch", Kind.WATCH, pct = 55),
            snap("uidC", "bt_buds", "Buds", Kind.BT, pct = 40),
        )
        val merged = FamilyShare.mergeRows(own, "uidA", live, members)
        assertEquals(4, merged.size)
        assertTrue(merged.any { it.kind == Kind.WATCH && it.pct == 55 })
        assertTrue(merged.any { it.kind == Kind.BT && it.pct == 40 })
    }

    @Test
    fun mergeDropsCarAndFuelEvenIfPresentInLive() {
        val live = listOf(
            snap("uidB", "car", "Geely · заряд", Kind.CAR, 47),
            snap("uidB", "phone_b", "Phone", pct = 10),
        )
        val merged = FamilyShare.mergeRows(emptyList(), "uidA", live, members)
        assertEquals(1, merged.size)
        assertEquals(Kind.PHONE, merged.single().kind)
    }

    @Test
    fun dedupePrefersOwnRowSameKey() {
        val own = listOf(Gauge("Same", Kind.PHONE, 99, owner = "uidA", sourceName = "dev1"))
        val live = listOf(snap("uidA", "dev1", "Same", pct = 1))
        val merged = FamilyShare.mergeRows(own, "uidA", live, members)
        assertEquals(1, merged.size)
        assertEquals(99, merged.single().pct)
    }

    @Test
    fun dropMemberRemovesTheirRows() {
        val rows = listOf(
            Gauge("Mine", Kind.PHONE, 80, owner = "uidA", sourceName = "mine"),
            Gauge("Theirs", Kind.PHONE, 55, owner = "uidB", sourceName = "phone_b"),
        )
        val after = FamilyShare.dropMember(rows, "uidB")
        assertEquals(1, after.size)
        assertEquals("mine", after.single().stableName)
    }

    @Test
    fun markStaleWhenOlderThanMaxAge() {
        val now = 10_000L
        val rows = listOf(
            Gauge("Fresh", Kind.PHONE, 1, ts = 9_500L, sourceName = "a"),
            Gauge("Old", Kind.PHONE, 2, ts = 1_000L, sourceName = "b"),
        )
        val marked = FamilyShare.markStale(rows, now, maxAgeMs = 2_000L)
        assertFalse(FamilyShare.isStale(marked[0]))
        assertTrue(FamilyShare.isStale(marked[1]))
    }

    @Test
    fun rowIdStableAcrossDisplayNameChange() {
        val a = FamilyShare.rowId("u1", Kind.PHONE, "id_abc")
        val b = FamilyShare.rowId("u1", Gauge("New Label", Kind.PHONE, 1, sourceName = "id_abc"))
        assertEquals(a, b)
        assertFalse(a == FamilyShare.rowId("u2", Kind.PHONE, "id_abc"))
    }

    @Test
    fun snapshotFromGaugeSkipsGeelyAllowsWatchAndBt() {
        assertNull(
            FamilyShare.snapshotFromGauge(
                "uidA",
                Gauge("Geely · заряд", Kind.CAR, 47, sourceName = "car"),
            ),
        )
        val watch = FamilyShare.snapshotFromGauge(
            "uidA",
            Gauge("Часы", Kind.WATCH, 60, sourceName = "watch"),
        )
        assertEquals(Kind.WATCH, watch!!.kind)
        val bt = FamilyShare.snapshotFromGauge(
            "uidA",
            Gauge("Buds", Kind.BT, 30, sourceName = "aa:bb"),
        )
        assertEquals(Kind.BT, bt!!.kind)
    }

    @Test
    fun outsiderMemberListCannotReadEvenWithLiveData() {
        assertFalse(FamilyShare.canReadFamilyLive("uidX", members))
        assertTrue(FamilyShare.canReadFamilyLive("uidA", members))
    }
}
