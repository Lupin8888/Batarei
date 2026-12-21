package com.example.gauges.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class OwnersBadgeTest {
    @Test
    fun derivesOneAndTwoLetterOwnerBadges() {
        assertEquals("Н", Owners.letter("Ник"))
        assertEquals("К", Owners.letter("Катя"))
        assertEquals("О", Owners.letter("Ольга"))
        assertEquals("НВ", Owners.letter("НВ"))
        assertEquals("НВ", Owners.letter("нв"))
        assertEquals("НВ", Owners.letter("Николай Васильевич"))
        assertEquals("?", Owners.letter("  "))
    }

    @Test
    fun preservesFamilyBadgesAndFallbackWhenOwnerMissingFromLocalMap() {
        val localOwners = mapOf(
            "ник" to Owner("ник", "Ник", "Н", Owners.palette[0]),
        )
        val rows = listOf(
            Gauge("ZF8", Kind.PHONE, 80, form = Form.FOLD, owner = "ник", sourceName = "ZF8"),
            Gauge("S23U", Kind.PHONE, 75, owner = "катя", badge = "К", badgeColor = Owners.palette[1], sourceName = "f/uidK/S23U"),
            Gauge("SM-A566E", Kind.PHONE, 70, owner = "ольга", badge = "О", badgeColor = Owners.palette[2], sourceName = "f/uidO/SM-A566E"),
            Gauge("SM-A566E", Kind.PHONE, 65, owner = "нв", badge = "НВ", badgeColor = Owners.palette[3], sourceName = "f/uidNV/SM-A566E"),
            Gauge("Watch", Kind.WATCH, 60, owner = "нв", badge = "НВ", badgeColor = Owners.palette[3], sourceName = "f/uidNV/watch"),
            Gauge("Buds", Kind.BT, 55, owner = "нв", sourceName = "f/uidNV/buds"),
            Gauge("Geely · заряд", Kind.CAR, 50, sourceName = "Geely · заряд"),
        )
        val badged = Owners.applyBadges(rows, localOwners)
        assertEquals("Н", badged[0].badge)
        assertEquals(Owners.palette[0], badged[0].badgeColor)
        assertEquals("К", badged[1].badge)
        assertEquals(Owners.palette[1], badged[1].badgeColor)
        assertEquals("О", badged[2].badge)
        assertEquals(Owners.palette[2], badged[2].badgeColor)
        assertEquals("НВ", badged[3].badge)
        assertEquals(Owners.palette[3], badged[3].badgeColor)
        assertEquals("НВ", badged[4].badge)
        assertEquals(Owners.palette[3], badged[4].badgeColor)
        // BT inherits fallback derived from owner "нв" and color from NV's resolved owner
        assertEquals("НВ", badged[5].badge)
        assertEquals(Owners.palette[3], badged[5].badgeColor)
        assertEquals("", badged[6].badge)
    }

    @Test
    fun familyLiveBadgeColorOverridesStaleLocalOwnerColor() {
        val staleKatya = 0xFFD4537E.toInt()
        val chosenKatya = 0xFF1D9E75.toInt()
        val localOwners = mapOf(
            "ник" to Owner("ник", "Ник", "Н", Owners.palette[0]),
            "катя" to Owner("катя", "Катя", "К", staleKatya),
        )
        val rows = listOf(
            Gauge("S23U", Kind.PHONE, 75, owner = "катя", badge = "К", badgeColor = chosenKatya, sourceName = "f/uidK/S23U"),
        )
        val badged = Owners.applyBadges(rows, localOwners)
        assertEquals("К", badged.single().badge)
        assertEquals(chosenKatya, badged.single().badgeColor)
    }

    @Test
    fun chosenColorSurvivesLaterTelemetryFromAnotherDevice() {
        val staleLocal = 0xFFD4537E.toInt()
        val previousChosen = 0xFFEF9F27.toInt()
        val newChosen = 0xFF1D9E75.toInt()
        val phone = Gauge("S23U", Kind.PHONE, 75, ts = 1_000L, owner = "катя", badge = "К", badgeColor = previousChosen, sourceName = "f/uidK/S23U")
        val other = Gauge("A56", Kind.PHONE, 70, ts = 1_100L, owner = "катя", badge = "К", badgeColor = previousChosen, sourceName = "f/uidK/A56")
        val afterChoice = listOf(phone.copy(badgeColor = newChosen, ts = 2_000L), other)
        val lastPublished = mutableMapOf(phone.stableName to previousChosen, other.stableName to previousChosen)
        val chosen = Owners.markingColor("катя", afterChoice, lastPublished, staleLocal)
        assertEquals(newChosen, chosen)
        afterChoice.forEach { lastPublished[it.stableName] = it.badgeColor }

        // Как Store.save после applyBadges: показанный цвет уже стоит на обеих строках.
        val stored = Owners.applyBadges(
            afterChoice,
            mapOf("катя" to Owner("катя", "Катя", "К", chosen)),
        )
        assertEquals(newChosen, stored.first { it.stableName == other.stableName }.badgeColor)
        val shown = stored.first { it.owner == "катя" }.badgeColor

        val laterOtherTelemetry = listOf(
            phone.copy(badgeColor = newChosen, ts = 2_000L),
            other.copy(pct = 40, ts = 9_000L),
        )
        for (rows in listOf(laterOtherTelemetry, laterOtherTelemetry.reversed())) {
            assertEquals(newChosen, Owners.markingColor("катя", rows, lastPublished, shown))
            val owners = mapOf(
                "ник" to Owner("ник", "Ник", "Н", Owners.palette[0]),
                "катя" to Owner("катя", "Катя", "К", shown),
            )
            val badged = Owners.applyBadges(rows, owners, authoritativeOwner = "ник")
            assertEquals(newChosen, badged.first { it.stableName == "f/uidK/S23U" }.badgeColor)
            assertEquals(newChosen, badged.first { it.stableName == "f/uidK/A56" }.badgeColor)
        }
    }
}
