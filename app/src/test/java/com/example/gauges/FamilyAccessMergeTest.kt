package com.example.gauges

import com.example.gauges.shared.CircleSlots
import com.example.gauges.shared.Form
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Семейная витрина: members/peers/live + identity через Store/CircleSlots.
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
        owner: String = "",
    ) = FamilyShare.Snapshot(
        ownerUid = ownerUid,
        deviceKey = key,
        name = name,
        kind = kind,
        pct = pct,
        ts = ts,
        owner = owner,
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
            snap("uidB", "phone_b", "Relative phone", pct = 70, owner = "katya"),
            snap("uidB", "watch_b", "Relative watch", Kind.WATCH, pct = 55, owner = "katya"),
            snap("uidC", "bt_buds", "Buds", Kind.BT, pct = 40),
        )
        val merged = FamilyShare.mergeRows(own, "uidA", live, members)
        assertEquals(4, merged.size)
        assertTrue(merged.any { it.kind == Kind.WATCH && it.pct == 55 })
        assertTrue(merged.any { it.kind == Kind.BT && it.pct == 40 })
    }

    @Test
    fun sameDisplayNameFromTwoAccountsDoNotShareCircleKey() {
        val merged = FamilyShare.mergeRows(
            own = listOf(Gauge("S23U", Kind.PHONE, 80, owner = "nick", sourceName = "S23U")),
            ownUid = "uidA",
            familyLive = listOf(snap("uidB", "S23U", "S23U", pct = 40, owner = "katya")),
            members = members,
        )
        assertEquals(2, merged.size)
        val keys = merged.map(CircleSlots::key).toSet()
        assertEquals(2, keys.size)
        val foreign = merged.first { FamilyShare.isForeignFamilyRow(it) }
        assertEquals("S23U", foreign.name) // uid не в подписи
        assertFalse(foreign.name.contains("uidB"))
        assertTrue(foreign.stableName.startsWith("f/uidB/"))
        assertNotEquals(CircleSlots.key(merged[0]), CircleSlots.key(merged[1]))
    }

    @Test
    fun foreignRowsNotRenameSupported() {
        val foreign = snap("uidB", "phone_b", "B").toGauge()
        assertTrue(FamilyShare.isForeignFamilyRow(foreign))
        assertFalse(DeviceNames.supported(foreign))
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
    fun dedupePrefersOwnRowSameDeviceKey() {
        val own = listOf(Gauge("Same", Kind.PHONE, 99, owner = "nick", sourceName = "dev1"))
        val live = listOf(snap("uidA", "dev1", "Same", pct = 1, owner = "nick"))
        val merged = FamilyShare.mergeRows(own, "uidA", live, members)
        assertEquals(1, merged.size)
        assertEquals(99, merged.single().pct)
        assertFalse(FamilyShare.isForeignFamilyRow(merged.single()))
    }

    @Test
    fun dropMemberRemovesForeignRowsOnly() {
        val rows = listOf(
            Gauge("Mine", Kind.PHONE, 80, owner = "nick", sourceName = "mine"),
            snap("uidB", "phone_b", "Theirs", owner = "katya").toGauge(),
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
    fun snapshotFromGaugeSkipsGeelyAllowsWatchAndBt() {
        assertNull(
            FamilyShare.snapshotFromGauge(
                "uidA",
                Gauge("Geely · заряд", Kind.CAR, 47, sourceName = "car"),
            ),
        )
        assertEquals(Kind.WATCH, FamilyShare.snapshotFromGauge(
            "uidA", Gauge("Часы", Kind.WATCH, 60, sourceName = "watch"),
        )!!.kind)
        assertEquals(Kind.BT, FamilyShare.snapshotFromGauge(
            "uidA", Gauge("Buds", Kind.BT, 30, sourceName = "aa:bb"),
        )!!.kind)
        assertNull(FamilyShare.snapshotFromGauge("uidA", snap("uidB", "x", "X").toGauge()))
    }

    @Test
    fun membersFromMapIgnoresFalseEntries() {
        val raw = mapOf("uidA" to true, "uidB" to false, "uidC" to "true", "uidD" to 0)
        assertEquals(setOf("uidA", "uidC"), FamilyShare.membersFromMap(raw))
    }

    @Test
    fun seedOwnRemoteDropsForeignAndBt() {
        val stored = listOf(
            Gauge("Mine", Kind.PHONE, 1, sourceName = "mine"),
            snap("uidB", "phone_b", "B").toGauge(),
            Gauge("Buds", Kind.BT, 3, sourceName = "aa"),
        )
        val seed = FamilyShare.seedOwnRemote(stored)
        assertEquals(1, seed.size)
        assertEquals("mine", seed.single().stableName)
    }

    @Test
    fun composeMembershipNoDropsForeignEvenIfInOwnRowsBug() {
        val ownBug = listOf(
            Gauge("Mine", Kind.PHONE, 1, sourceName = "mine"),
            snap("uidB", "x", "X").toGauge(),
        )
        val pack = FamilyShare.composeDisplay(
            ownRows = ownBug,
            live = emptyList(),
            offlineForeign = listOf(snap("uidB", "y", "Y").toGauge()),
            offlineUid = "uidA",
            currentUid = "uidA",
            membership = FamilyShare.Membership.No,
            peers = members,
            nowMs = 10_000L,
        )
        assertTrue(pack.rows.none { FamilyShare.isForeignFamilyRow(it) })
        assertTrue(pack.foreignCache.isEmpty())
        assertNull(pack.cacheUid)
    }

    @Test
    fun composeOfflineKeepsStaleForeignOnlyWhenMemberAndBoundUid() {
        val offline = listOf(snap("uidB", "phone_b", "B", ts = 1_000L).toGauge())
        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(Gauge("Mine", Kind.PHONE, 1, sourceName = "mine")),
            live = emptyList(),
            offlineForeign = offline,
            offlineUid = "uidA",
            currentUid = "uidA",
            membership = FamilyShare.Membership.Yes,
            peers = members,
            nowMs = 10_000L,
            offlineStaleMs = 0L,
        )
        assertEquals(2, pack.rows.size)
        assertTrue(FamilyShare.isStale(pack.rows.first { FamilyShare.isForeignFamilyRow(it) }))
        // wrong uid binding
        val wrong = FamilyShare.composeDisplay(
            ownRows = listOf(Gauge("Mine", Kind.PHONE, 1, sourceName = "mine")),
            live = emptyList(),
            offlineForeign = offline,
            offlineUid = "other",
            currentUid = "uidA",
            membership = FamilyShare.Membership.Yes,
            peers = members,
            nowMs = 10_000L,
        )
        assertEquals(1, wrong.rows.size)
    }

    @Test
    fun composeAccountSwitchClearsForeignCache() {
        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(Gauge("Mine", Kind.PHONE, 1, sourceName = "mine")),
            live = listOf(snap("uidB", "b", "B")),
            offlineForeign = listOf(snap("uidB", "old", "Old").toGauge()),
            offlineUid = "uidOld",
            currentUid = "uidA",
            membership = FamilyShare.Membership.Yes,
            peers = members,
            nowMs = 1L,
        )
        assertEquals("uidA", pack.cacheUid)
        assertTrue(pack.foreignCache.any { it.stableName.contains("uidB/b") })
        assertFalse(pack.foreignCache.any { it.stableName.contains("/old") })
    }

    @Test
    fun parseLiveTreeReadsNestedShowcaseSkipsCar() {
        val tree = mapOf(
            "uidB" to mapOf(
                "phone_b" to mapOf(
                    "name" to "B", "kind" to Kind.PHONE, "pct" to 77, "ts" to 5L,
                    "ownerUid" to "uidB", "deviceKey" to "phone_b", "charging" to false,
                    "owner" to "katya",
                ),
                "car" to mapOf(
                    "name" to "Geely", "kind" to Kind.CAR, "pct" to 40, "ts" to 5L,
                    "ownerUid" to "uidB", "deviceKey" to "car",
                ),
            ),
        )
        val parsed = FamilyShare.parseLiveTree(tree)
        assertEquals(1, parsed.size)
        assertEquals(77, parsed.single().pct)
        val g = parsed.single().toGauge()
        assertEquals("B", g.name)
        assertEquals("katya", g.owner)
        val payload = FamilyShare.toFirebaseMap(parsed.single())
        assertTrue(payload.keys.containsAll(listOf("name", "kind", "pct", "ts", "ownerUid", "deviceKey")))
        assertFalse(payload.containsKey("history"))
        assertTrue(FamilyShare.TELEMETRY_FIELDS.containsAll(payload.keys))
    }

    @Test
    fun composeViewerNoHidesForeignEvenForMember() {
        val foreign = snap("uidB", "phone_b", "B", owner = "катя").copy(badge = "К", badgeColor = -2862210)
        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(Gauge("Mine", Kind.PHONE, 80, owner = "ольга", sourceName = "mine")),
            live = listOf(foreign),
            offlineForeign = listOf(foreign.toGauge()),
            offlineUid = "uidC",
            currentUid = "uidC",
            membership = FamilyShare.Membership.Yes,
            peers = members,
            nowMs = 10_000L,
            viewer = FamilyShare.Membership.No,
        )
        assertEquals(1, pack.rows.size)
        assertFalse(FamilyShare.isForeignFamilyRow(pack.rows.single()))
        assertTrue(pack.foreignCache.isEmpty())
        assertNull(pack.cacheUid)
    }

    @Test
    fun parseAndSerializeBadgeAndBadgeColorInFamilyLive() {
        val tree = mapOf(
            "uidNV" to mapOf(
                "phone_nv" to mapOf(
                    "name" to "SM-A566E", "kind" to Kind.PHONE, "pct" to 68, "ts" to 99L,
                    "ownerUid" to "uidNV", "deviceKey" to "phone_nv", "charging" to false,
                    "owner" to "нв", "badge" to "НВ", "badgeColor" to -1073113,
                ),
            ),
        )
        val snap = FamilyShare.parseLiveTree(tree).single()
        assertEquals("НВ", snap.badge)
        assertEquals(-1073113, snap.badgeColor)
        val g = snap.toGauge()
        assertEquals("НВ", g.badge)
        assertEquals(-1073113, g.badgeColor)
        val payload = FamilyShare.toFirebaseMap(snap)
        assertEquals("НВ", payload["badge"])
        assertEquals(-1073113, payload["badgeColor"])
        assertTrue(FamilyShare.TELEMETRY_FIELDS.containsAll(payload.keys))
    }

    @Test
    fun collapseKeepsTwoDifferentTablets() {
        val nickTab = Gauge("Планшет Ник", Kind.PHONE, 63, ts = 2_000L, form = Form.TAB, owner = "ник", sourceName = "Планшет Ник")
        val otherTab = Gauge("Tab-Other", Kind.PHONE, 40, ts = 1_000L, form = Form.TAB, owner = "ник", sourceName = "Tab-Other")
        val foreignTab = snap("uidB", "katya_tab", "Katya Tab", pct = 80, ts = 3_000L, owner = "катя")
            .copy(form = Form.TAB).toGauge()
        val collapsed = FamilyShare.collapseDuplicateTablets(
            listOf(nickTab, otherTab, foreignTab),
            currentUid = "uidA",
        )
        assertEquals(3, collapsed.count(FamilyShare::isTabletRow))
    }

    @Test
    fun collapseConfirmedRenameAndSameAccountLiveCopy() {
        val stale = Gauge("SM-T975", Kind.PHONE, 40, ts = 1_000L, form = Form.TAB, owner = "ник", sourceName = "SM-T975")
        val fresh = Gauge("Планшет Ник", Kind.PHONE, 63, ts = 2_000L, form = Form.TAB, owner = "ник", sourceName = "Планшет Ник")
        val ownLiveCopy = snap("uidA", "Планшет Ник", "Планшет Ник", pct = 61, ts = 1_500L, owner = "ник")
            .copy(form = Form.TAB).toGauge()
        val otherTab = Gauge("Tab-Other", Kind.PHONE, 55, ts = 2_500L, form = Form.TAB, owner = "ник", sourceName = "Tab-Other")
        val collapsed = FamilyShare.collapseDuplicateTablets(
            listOf(stale, fresh, ownLiveCopy, otherTab),
            currentUid = "uidA",
            renamed = mapOf("SM-T975" to "Планшет Ник"),
        )
        val tablets = collapsed.filter(FamilyShare::isTabletRow)
        assertEquals(2, tablets.size)
        assertEquals(63, tablets.first { it.stableName == "Планшет Ник" }.pct)
        assertTrue(tablets.any { it.stableName == "Tab-Other" })
        assertFalse(tablets.any { FamilyShare.isForeignFamilyRow(it) })
    }

    @Test
    fun composeDisplayShowsConfirmedTabletOnceAndKeepsAnotherTablet() {
        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(
                Gauge("Планшет Ник", Kind.PHONE, 63, ts = 2_000L, form = Form.TAB, owner = "ник", sourceName = "Планшет Ник"),
                Gauge("SM-T975", Kind.PHONE, 40, ts = 1_000L, form = Form.TAB, owner = "ник", sourceName = "SM-T975"),
                Gauge("Tab-Other", Kind.PHONE, 55, ts = 2_200L, form = Form.TAB, owner = "ник", sourceName = "Tab-Other"),
            ),
            live = listOf(
                snap("uidA", "Планшет Ник", "Планшет Ник", pct = 61, ts = 1_500L, owner = "ник").copy(form = Form.TAB),
                snap("uidB", "katya_tab", "Katya Tab", pct = 80, ts = 3_000L, owner = "катя").copy(form = Form.TAB),
            ),
            offlineForeign = emptyList(),
            offlineUid = null,
            currentUid = "uidA",
            membership = FamilyShare.Membership.Yes,
            peers = members,
            nowMs = 4_000L,
            viewer = FamilyShare.Membership.Yes,
            renamed = mapOf("SM-T975" to "Планшет Ник"),
        )
        val tablets = pack.rows.filter(FamilyShare::isTabletRow)
        assertEquals(3, tablets.size)
        assertEquals(63, tablets.first { it.stableName == "Планшет Ник" }.pct)
        assertTrue(tablets.any { it.stableName == "Tab-Other" })
        assertTrue(tablets.any { FamilyShare.isForeignFamilyRow(it) && it.owner == "катя" })
        assertFalse(tablets.any { it.stableName == "SM-T975" })
    }

    @Test
    fun diffShowcaseToPublishPublishesDelayedDevicesAndSkipsDuplicates() {
        val published = mutableMapOf<String, FamilyShare.Snapshot>()
        val phone = Gauge("ZF8", Kind.PHONE, 80, 29.0, false, ts = 1_000L, form = Form.FOLD, owner = "ник", badge = "Н", badgeColor = -13137187)
        val car = Gauge("Geely · заряд", Kind.CAR, 65, ts = 1_000L)

        // 1. Membership confirmed before /s/{uid}/devices finished loading: only phone is available
        val first = FamilyShare.diffShowcaseToPublish("uidA", listOf(phone, car), published)
        assertEquals(listOf("ZF8"), first.map { it.stableName })

        // 2. Repeated peers callback with same phone (even with newer ts): 0 redundant writes
        val repeat = FamilyShare.diffShowcaseToPublish("uidA", listOf(phone.copy(ts = 2_000L)), published)
        assertTrue(repeat.isEmpty())

        // 3. Delayed load of watch and tablet from /s/{uid}/devices: only new devices are published
        val watch = Gauge("SGW6Nik", Kind.WATCH, 71, 31.0, false, ts = 2_500L, owner = "ник", badge = "Н", badgeColor = -13137187)
        val tablet = Gauge("Планшет Ник", Kind.PHONE, 63, 27.0, false, ts = 2_500L, form = Form.TAB, owner = "ник", badge = "Н", badgeColor = -13137187)
        val delayed = FamilyShare.diffShowcaseToPublish("uidA", listOf(phone.copy(ts = 3_000L), watch, tablet), published)
        assertEquals(listOf("SGW6Nik", "Планшет Ник"), delayed.map { it.stableName })

        // 4. Owner badge color update triggers republish for affected devices
        val recolored = listOf(phone, watch, tablet).map { it.copy(badgeColor = -2862210, ts = 4_000L) }
        val updated = FamilyShare.diffShowcaseToPublish("uidA", recolored, published)
        assertEquals(3, updated.size)

        // 5. Write failure rolls back cache entry so next sync retries, without clobbering newer state
        val failedPhone = published["ZF8"]!!
        assertTrue(FamilyShare.invalidateShowcaseKey(published, "ZF8", failedPhone))
        val retried = FamilyShare.diffShowcaseToPublish("uidA", recolored, published)
        assertEquals(listOf("ZF8"), retried.map { it.stableName })

        // Newer phone state (pct=79) must NOT be invalidated by an older failed snapshot (pct=80)
        val newerPhone = phone.copy(pct = 79, badgeColor = -2862210, ts = 5_000L)
        FamilyShare.diffShowcaseToPublish("uidA", listOf(newerPhone), published)
        assertFalse(FamilyShare.invalidateShowcaseKey(published, "ZF8", failedPhone))
        assertTrue(FamilyShare.diffShowcaseToPublish("uidA", listOf(newerPhone), published).isEmpty())
    }

    @Test
    fun momUpgradeFrom049GovTo059RetiresGovWithoutTouchingSecondPhone() {
        // 1. Мама переезжает с v0.49 (ключ «ГОВ», SM-A566E, без deviceId) на v0.59 (ключ «ОВ»)
        val momDiag = listOf(
            FamilyShare.PhoneDiagEntry(key = "ГОВ", model = "SM-A566E", code = 49, deviceId = "", ts = 1_000L),
            FamilyShare.PhoneDiagEntry(key = "ОВ", model = "SM-A566E", code = 59, deviceId = "id_mom_59", ts = 2_000L),
        )
        val retiredMom = FamilyShare.retiredSelfKeysFromDiag(
            currentSourceName = "ОВ",
            currentModel = "SM-A566E",
            currentCode = 59,
            currentDeviceId = "id_mom_59",
            aliases = emptySet(),
            diagPhones = momDiag,
        )
        assertTrue("ГОВ" in retiredMom)
        assertTrue("SM-A566E" in retiredMom)
        assertFalse("ОВ" in retiredMom)

        // 2. Второй реальный телефон на том же аккаунте (другая модель, другой deviceId, либо актуальная версия) не удаляется
        val multiPhoneDiag = listOf(
            FamilyShare.PhoneDiagEntry(key = "ГОВ", model = "SM-A566E", code = 49, deviceId = ""),
            FamilyShare.PhoneDiagEntry(key = "S23", model = "SM-S918B", code = 49, deviceId = ""),
            FamilyShare.PhoneDiagEntry(key = "A56_second_59", model = "SM-A566E", code = 59, deviceId = "id_other"),
            FamilyShare.PhoneDiagEntry(key = "A56_second_id", model = "SM-A566E", code = 55, deviceId = "id_other_2"),
            FamilyShare.PhoneDiagEntry(key = "ОВ", model = "SM-A566E", code = 59, deviceId = "id_mom_59"),
        )
        val retiredMulti = FamilyShare.retiredSelfKeysFromDiag(
            currentSourceName = "ОВ",
            currentModel = "SM-A566E",
            currentCode = 59,
            currentDeviceId = "id_mom_59",
            aliases = emptySet(),
            diagPhones = multiPhoneDiag,
        )
        assertTrue("ГОВ" in retiredMulti)
        assertFalse("S23" in retiredMulti)
        assertFalse("A56_second_59" in retiredMulti)
        assertFalse("A56_second_id" in retiredMulti)

        // 3. Неоднозначность: два старых v0.49 телефона одинаковой модели без deviceId — ни один не удаляется вслепую
        val ambiguousDiag = listOf(
            FamilyShare.PhoneDiagEntry(key = "ГОВ1", model = "SM-A566E", code = 49, deviceId = ""),
            FamilyShare.PhoneDiagEntry(key = "ГОВ2", model = "SM-A566E", code = 49, deviceId = ""),
            FamilyShare.PhoneDiagEntry(key = "ОВ", model = "SM-A566E", code = 59, deviceId = "id_mom_59"),
        )
        val retiredAmbiguous = FamilyShare.retiredSelfKeysFromDiag(
            currentSourceName = "ОВ",
            currentModel = "SM-A566E",
            currentCode = 59,
            currentDeviceId = "id_mom_59",
            aliases = emptySet(),
            diagPhones = ambiguousDiag,
        )
        assertFalse("ГОВ1" in retiredAmbiguous)
        assertFalse("ГОВ2" in retiredAmbiguous)

        // 4. Совпадение стабильного deviceId при смене имени в v0.59+ надёжно чистит старый ключ
        val sameIdDiag = listOf(
            FamilyShare.PhoneDiagEntry(key = "СтароеИмя", model = "SM-A566E", code = 59, deviceId = "id_mom_59"),
            FamilyShare.PhoneDiagEntry(key = "ДругойТелефон", model = "SM-A566E", code = 59, deviceId = "id_second"),
        )
        val retiredById = FamilyShare.retiredSelfKeysFromDiag(
            currentSourceName = "НовоеИмя",
            currentModel = "SM-A566E",
            currentCode = 59,
            currentDeviceId = "id_mom_59",
            aliases = emptySet(),
            diagPhones = sameIdDiag,
        )
        assertTrue("СтароеИмя" in retiredById)
        assertFalse("ДругойТелефон" in retiredById)
    }

    @Test
    fun localShowcaseCandidatesAndRulesSanitizationPreserveTs() {
        val localPhone = Gauge("SM-A566E.v2", Kind.PHONE, 108, temp = Double.NaN, ts = 123_456L, badge = "  НВ123 ", sourceName = "a.b#c\$d[e]/f")
        val localWatch = Gauge("SGW6", Kind.WATCH, 75, temp = 30.5, ts = 120_000L, sourceName = "SGW6")
        val foreignWatch = snap("uidB", "watch_b", "ForeignWatch", Kind.WATCH, pct = 60).toGauge()
        val localBt = Gauge("A".repeat(80), Kind.BT, -5, ts = 111_000L, sourceName = "AA:BB:CC:DD")

        val candidates = FamilyShare.localShowcaseCandidates(localPhone, localWatch, listOf(localBt, foreignWatch))
        assertEquals(3, candidates.size)
        assertTrue(candidates.none(FamilyShare::isForeignFamilyRow))

        val phoneSnap = FamilyShare.snapshotFromGauge("uidA", localPhone)!!
        assertEquals("a_b_c_d_e__f", phoneSnap.deviceKey)
        assertEquals(100, phoneSnap.pct)
        assertNull(phoneSnap.temp)
        assertEquals(123_456L, phoneSnap.ts)
        assertEquals("НВ12", phoneSnap.badge)

        val map = FamilyShare.toFirebaseMap(phoneSnap)
        assertEquals("a_b_c_d_e__f", map["deviceKey"])
        assertEquals(123_456L, map["ts"])
        assertEquals(100, map["pct"])
        assertFalse(map.containsKey("temp"))
        assertTrue(FamilyShare.TELEMETRY_FIELDS.containsAll(map.keys))

        val btSnap = FamilyShare.snapshotFromGauge("uidA", localBt)!!
        assertEquals(64, btSnap.name.length)
        assertEquals(0, btSnap.pct)
        assertEquals(111_000L, btSnap.ts)
    }
}
