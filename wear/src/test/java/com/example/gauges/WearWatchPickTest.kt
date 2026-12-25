package com.example.gauges

import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WearWatchPickTest {

    @Test
    fun pickOwnWatchIgnoresForeignFamilyWatch() {
        val foreignWatch = Gauge(
            name = "Часы Кати",
            kind = Kind.WATCH,
            pct = 62,
            owner = "катя",
            badge = "К",
            sourceName = "f/uidKatya/Часы",
        )
        val phone = Gauge(name = "ZF8", kind = Kind.PHONE, pct = 80, sourceName = "ZF8")
        // Только чужие часы в списке: свои не должны подменяться чужими
        assertNull(WStore.pickOwnWatch(listOf(phone, foreignWatch), "SGW6Nik", emptyMap()))
        assertNull(WStore.pickOwnWatch(listOf(phone, foreignWatch), "Часы", emptyMap()))
    }

    @Test
    fun pickOwnWatchSelectsOwnWatchAlongsideForeignFamilyWatch() {
        val foreignWatch = Gauge(
            name = "Часы Кати",
            kind = Kind.WATCH,
            pct = 62,
            owner = "катя",
            badge = "К",
            sourceName = "f/uidKatya/Часы",
        )
        val ownWatch = Gauge(
            name = "SGW6Nik",
            kind = Kind.WATCH,
            pct = 75,
            owner = "ник",
            badge = "Н",
            sourceName = "SGW6Nik",
        )
        val picked = WStore.pickOwnWatch(listOf(foreignWatch, ownWatch), "SGW6Nik", emptyMap())
        assertEquals("SGW6Nik", picked?.stableName)
        // Даже если имя не совпало, единственные свои часы выбираются, игнорируя f/...
        val pickedFallback = WStore.pickOwnWatch(listOf(foreignWatch, ownWatch), "Часы", emptyMap())
        assertEquals("SGW6Nik", pickedFallback?.stableName)
    }
}
