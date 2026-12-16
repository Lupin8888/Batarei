package com.example.gauges

import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Каркас семейного доступа: merge / dedupe / revoke / stale.
 * Без Firebase Emulator (отдельный этап); production rules не затрагиваются.
 */
class FamilyAccessMergeTest {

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
    fun mergeAddsOnlyGrantedDevices() {
        val own = listOf(Gauge("MyPhone", Kind.PHONE, 80, sourceName = "my_phone"))
        val granted = listOf(
            snap("ownerB", "phone_a", "Relative A", pct = 70),
            snap("ownerB", "phone_b", "Relative B", pct = 40),
        )
        val active = setOf("ownerB" to "phone_a")
        val merged = FamilyShare.mergeRows(own, "ownerA", granted, active)
        assertEquals(2, merged.size)
        assertTrue(merged.any { it.stableName == "my_phone" })
        assertTrue(merged.any { it.stableName == "phone_a" && it.pct == 70 })
        assertFalse(merged.any { it.stableName == "phone_b" })
    }

    @Test
    fun mergeDropsCarAndFuelEvenIfListed() {
        val granted = listOf(
            snap("ownerB", "car", "Geely · заряд", Kind.CAR, 47),
            snap("ownerB", "phone_a", "Phone", pct = 10),
        )
        val active = setOf("ownerB" to "car", "ownerB" to "phone_a")
        val merged = FamilyShare.mergeRows(emptyList(), "viewer", granted, active)
        assertEquals(1, merged.size)
        assertEquals(Kind.PHONE, merged.single().kind)
    }

    @Test
    fun dedupePrefersOwnRowSameKey() {
        val own = listOf(Gauge("Same", Kind.PHONE, 99, owner = "ownerA", sourceName = "dev1"))
        val granted = listOf(snap("ownerA", "dev1", "Same", pct = 1))
        val merged = FamilyShare.mergeRows(own, "ownerA", granted)
        assertEquals(1, merged.size)
        assertEquals(99, merged.single().pct)
    }

    @Test
    fun revokeRemovesGrantedRow() {
        val rows = listOf(
            Gauge("Mine", Kind.PHONE, 80, owner = "ownerA", sourceName = "mine"),
            Gauge("Theirs", Kind.PHONE, 55, owner = "ownerB", sourceName = "phone_a"),
        )
        val after = FamilyShare.applyRevoke(rows, FamilyShare.Grant("ownerB", "ownerA", "phone_a"))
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
}
