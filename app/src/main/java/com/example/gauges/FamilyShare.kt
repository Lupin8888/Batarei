package com.example.gauges

import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind

/**
 * Семейная витрина текущих показаний (продуктовое решение 16.12.2026).
 *
 * Предустановленная семья: членство проверяется **на сервере**
 * (`/family/config/members/{uid}`, пишет только Admin; в APK/Git uid/email не хардкодим).
 * После обычного входа клиент читает `/family/live/…` и сливает в Store.
 * Нет приглашений, QR, экранов выдачи/отзыва grant.
 *
 * Личные `/s/{uid}` (аналитика, история, настройки) и Geely **не** открываются семье.
 * LiveService пока не подключён — только модель + merge для тестов / будущего эмулятора.
 */
object FamilyShare {
    const val CONFIG_MEMBERS = "family/config/members"
    const val LIVE_PATH = "family/live"

    /** Whitelist полей текущей телеметрии в family live. */
    val TELEMETRY_FIELDS = setOf(
        "name", "kind", "pct", "temp", "charging", "ts", "form", "owner", "deviceKey", "ownerUid",
    )

    /** Что допускается в семейную витрину, если устройство реально публикует данные. */
    fun isShowcaseKind(kind: String) = kind == Kind.PHONE || kind == Kind.WATCH || kind == Kind.BT

    data class Snapshot(
        val ownerUid: String,
        val deviceKey: String,
        val name: String,
        val kind: String,
        val pct: Int,
        val temp: Double? = null,
        val charging: Boolean = false,
        val ts: Long = 0L,
        val form: String = "",
        val owner: String = "",
    ) {
        fun toGauge() = Gauge(
            name = name,
            kind = kind,
            pct = pct,
            temp = temp,
            charging = charging,
            ts = ts,
            form = form,
            owner = owner.ifEmpty { ownerUid },
            sourceName = deviceKey,
        )
    }

    /** Стабильный ключ дедупа: владелец-аккаунт + тип + deviceKey. */
    fun rowId(ownerUid: String, kind: String, deviceKey: String) =
        listOf(ownerUid, kind, deviceKey).joinToString("|")

    fun rowId(ownerUid: String, g: Gauge) =
        rowId(ownerUid, g.kind, g.stableName)

    /**
     * Серверная проверка членства (зеркало rules): не член семьи → пустая витрина.
     * Список members приходит с сервера / из эмулятора, не из APK.
     */
    fun canReadFamilyLive(viewerUid: String, members: Set<String>): Boolean =
        viewerUid.isNotBlank() && viewerUid in members

    /**
     * Снимки, видимые зрителю: только члены семьи, только showcase-kinds (не Geely).
     */
    fun visibleSnapshots(
        viewerUid: String,
        members: Set<String>,
        live: List<Snapshot>,
    ): List<Snapshot> {
        if (!canReadFamilyLive(viewerUid, members)) return emptyList()
        return live.filter { it.ownerUid in members && isShowcaseKind(it.kind) }
    }

    /**
     * Свои строки + семейная витрина. Свой ряд побеждает при том же rowId.
     * Geely (CAR/FUEL) из live отбрасывается всегда.
     */
    fun mergeRows(
        own: List<Gauge>,
        ownUid: String,
        familyLive: List<Snapshot>,
        members: Set<String>,
    ): List<Gauge> {
        val visible = visibleSnapshots(ownUid, members, familyLive)
        val out = LinkedHashMap<String, Gauge>()
        for (g in own) out[rowId(ownUid, g)] = g
        for (s in visible) {
            val id = rowId(s.ownerUid, s.kind, s.deviceKey)
            if (id !in out) out[id] = s.toGauge()
        }
        return out.values.toList()
    }

    /** Участника убрали из members (Admin) — его строки исчезают из кэша витрины. */
    fun dropMember(rows: List<Gauge>, removedUid: String): List<Gauge> =
        rows.filterNot { it.owner == removedUid }

    /** Потеря сети: ts старше maxAgeMs → note "stale". */
    fun markStale(rows: List<Gauge>, nowMs: Long, maxAgeMs: Long): List<Gauge> =
        rows.map { g ->
            if (g.ts > 0L && nowMs - g.ts > maxAgeMs) {
                g.copy(note = listOf(g.note, "stale").filter { it.isNotBlank() }.joinToString(" "))
            } else g
        }

    fun isStale(g: Gauge) = g.note.contains("stale")

    /** Что телефон может публиковать в /family/live (если есть реальные данные). */
    fun snapshotFromGauge(ownerUid: String, g: Gauge): Snapshot? {
        if (!isShowcaseKind(g.kind)) return null
        val key = g.stableName.ifBlank { return null }
        return Snapshot(
            ownerUid = ownerUid,
            deviceKey = key,
            name = g.name,
            kind = g.kind,
            pct = g.pct,
            temp = g.temp,
            charging = g.charging,
            ts = g.ts,
            form = g.form,
            owner = g.owner.ifEmpty { ownerUid },
        )
    }
}
