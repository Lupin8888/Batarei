package com.example.gauges

import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind

/**
 * Каркас выборочного семейного доступа (проекция share, не чтение чужого `/s/{uid}`).
 * Пока только модель + merge для unit-тестов / эмулятора; LiveService и production rules не подключены.
 */
object FamilyShare {
    /** Whitelist полей текущей телеметрии в share-снимке. */
    val TELEMETRY_FIELDS = setOf(
        "name", "kind", "pct", "temp", "charging", "ts", "form", "owner", "deviceKey", "ownerUid",
    )

    data class Grant(
        val ownerUid: String,
        val viewerUid: String,
        val deviceKey: String,
        val read: Boolean = true,
    )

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

    /** Стабильный ключ дедупа: владелец + тип + deviceKey (не отображаемое имя). */
    fun rowId(ownerUid: String, kind: String, deviceKey: String) =
        listOf(ownerUid, kind, deviceKey).joinToString("|")

    fun rowId(ownerUid: String, g: Gauge) =
        rowId(ownerUid, g.kind, g.stableName)

    /**
     * Склеивает свои строки с выданными снимками.
     * Geely (CAR/FUEL) из share отбрасывается — машина не входит в семейный grant.
     * Дубликаты: свой ряд побеждает при совпадении rowId; иначе первый granted.
     */
    fun mergeRows(
        own: List<Gauge>,
        ownUid: String,
        granted: List<Snapshot>,
        activeGrants: Set<Pair<String, String>> = emptySet(),
    ): List<Gauge> {
        val allowed = if (activeGrants.isEmpty()) {
            granted
        } else {
            granted.filter { (it.ownerUid to it.deviceKey) in activeGrants && it.kind != Kind.CAR && it.kind != Kind.FUEL }
        }
        val out = LinkedHashMap<String, Gauge>()
        for (g in own) out[rowId(ownUid, g)] = g
        for (s in allowed) {
            if (s.kind == Kind.CAR || s.kind == Kind.FUEL) continue
            val id = rowId(s.ownerUid, s.kind, s.deviceKey)
            if (id !in out) out[id] = s.toGauge()
        }
        return out.values.toList()
    }

    /** После отзыва: убрать строки владельца/устройства; оставшиеся не помечаем свежими. */
    fun applyRevoke(rows: List<Gauge>, ownerUid: String, deviceKey: String): List<Gauge> =
        rows.filterNot { it.owner == ownerUid && it.stableName == deviceKey ||
            (it.sourceName == deviceKey && it.owner == ownerUid) }

    fun applyRevoke(rows: List<Gauge>, grant: Grant): List<Gauge> =
        applyRevoke(rows, grant.ownerUid, grant.deviceKey)

    /** Потеря сети / устаревание: ts старше maxAgeMs → note "stale". */
    fun markStale(rows: List<Gauge>, nowMs: Long, maxAgeMs: Long): List<Gauge> =
        rows.map { g ->
            if (g.ts > 0L && nowMs - g.ts > maxAgeMs) {
                g.copy(note = listOf(g.note, "stale").filter { it.isNotBlank() }.joinToString(" "))
            } else g
        }

    fun isStale(g: Gauge) = g.note.contains("stale")
}
