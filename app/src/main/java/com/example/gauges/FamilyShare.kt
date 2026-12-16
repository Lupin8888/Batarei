package com.example.gauges

import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind

/**
 * Семейная витрина текущих показаний (продуктовое решение 16.12.2026 + ревью PR #18).
 *
 * Членство: `/family/config/members/{uid}` (Admin; клиент читает **только свой** узел).
 * Список peers для подписок: `/family/config/peers` (Admin mirror, один узел).
 * Live: `/family/live/{ownerUid}/…` читается только пока owner ещё в members (нет parent `.read`).
 * Удаление участника (Admin multi-path): members + peers + live/{uid}.
 */
object FamilyShare {
    const val CONFIG_MEMBERS = "family/config/members"
    const val CONFIG_PEERS = "family/config/peers"
    const val LIVE_PATH = "family/live"
    private const val FOREIGN_PREFIX = "f/"

    val TELEMETRY_FIELDS = setOf(
        "name", "kind", "pct", "temp", "charging", "ts", "form", "owner", "deviceKey", "ownerUid",
    )

    fun isShowcaseKind(kind: String) = kind == Kind.PHONE || kind == Kind.WATCH || kind == Kind.BT

    /** Стабильный sourceName для чужой строки: не сливается с одноимённым своим устройством. */
    fun foreignSourceName(ownerUid: String, deviceKey: String) = "$FOREIGN_PREFIX$ownerUid/$deviceKey"

    fun isForeignFamilyRow(g: Gauge) = g.stableName.startsWith(FOREIGN_PREFIX)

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
        /** name — человекочитаемое; sourceName уникален; owner — ключ бейджа (не Firebase uid). */
        fun toGauge() = Gauge(
            name = name,
            kind = kind,
            pct = pct,
            temp = temp,
            charging = charging,
            ts = ts,
            form = form,
            owner = owner,
            sourceName = foreignSourceName(ownerUid, deviceKey),
        )
    }

    fun rowId(ownerUid: String, kind: String, deviceKey: String) =
        listOf(ownerUid, kind, deviceKey).joinToString("|")

    fun rowId(ownerUid: String, g: Gauge): String {
        val key = if (isForeignFamilyRow(g)) {
            g.stableName.removePrefix(FOREIGN_PREFIX).substringAfter('/', g.stableName)
        } else g.stableName
        val account = if (isForeignFamilyRow(g)) {
            g.stableName.removePrefix(FOREIGN_PREFIX).substringBefore('/', "")
        } else ownerUid
        return rowId(account.ifBlank { ownerUid }, g.kind, key)
    }

    fun canReadFamilyLive(viewerUid: String, members: Set<String>): Boolean =
        viewerUid.isNotBlank() && viewerUid in members

    fun visibleSnapshots(
        viewerUid: String,
        members: Set<String>,
        live: List<Snapshot>,
    ): List<Snapshot> {
        if (!canReadFamilyLive(viewerUid, members)) return emptyList()
        return live.filter { it.ownerUid in members && isShowcaseKind(it.kind) }
    }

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

    fun dropMember(rows: List<Gauge>, removedUid: String): List<Gauge> =
        rows.filterNot { isForeignFamilyRow(it) && it.stableName.startsWith("$FOREIGN_PREFIX$removedUid/") }

    fun markStale(rows: List<Gauge>, nowMs: Long, maxAgeMs: Long): List<Gauge> =
        rows.map { g ->
            if (g.ts > 0L && nowMs - g.ts > maxAgeMs) {
                g.copy(note = listOf(g.note, "stale").filter { it.isNotBlank() }.joinToString(" "))
            } else g
        }

    fun isStale(g: Gauge) = g.note.contains("stale")

    fun snapshotFromGauge(ownerUid: String, g: Gauge): Snapshot? {
        if (!isShowcaseKind(g.kind)) return null
        // В live пишем реальный deviceKey, не foreign prefix
        val key = when {
            isForeignFamilyRow(g) -> return null
            g.stableName.isNotBlank() -> g.stableName
            else -> return null
        }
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
            owner = g.owner,
        )
    }

    fun toFirebaseMap(snap: Snapshot): Map<String, Any?> = buildMap {
        put("name", snap.name)
        put("kind", snap.kind)
        put("pct", snap.pct)
        snap.temp?.let { put("temp", it) }
        put("charging", snap.charging)
        put("ts", snap.ts)
        if (snap.form.isNotEmpty()) put("form", snap.form)
        if (snap.owner.isNotEmpty()) put("owner", snap.owner)
        put("deviceKey", snap.deviceKey)
        put("ownerUid", snap.ownerUid)
    }

    @Suppress("UNCHECKED_CAST")
    fun membersFromMap(raw: Map<String, *>?): Set<String> {
        if (raw.isNullOrEmpty()) return emptySet()
        return raw.mapNotNull { (k, v) ->
            when (v) {
                true, "true", 1, 1L -> k
                is Boolean -> if (v) k else null
                else -> null
            }
        }.toSet()
    }

    @Suppress("UNCHECKED_CAST")
    fun parseLiveTree(raw: Map<String, *>?): List<Snapshot> {
        if (raw.isNullOrEmpty()) return emptyList()
        val out = mutableListOf<Snapshot>()
        for ((ownerUid, devicesAny) in raw) {
            val devices = devicesAny as? Map<String, *> ?: continue
            for ((deviceKey, nodeAny) in devices) {
                val node = nodeAny as? Map<String, *> ?: continue
                val kind = (node["kind"] as? String) ?: continue
                if (!isShowcaseKind(kind)) continue
                val name = (node["name"] as? String) ?: deviceKey
                val pct = when (val p = node["pct"]) {
                    is Number -> p.toInt()
                    else -> continue
                }
                val ts = when (val t = node["ts"]) {
                    is Number -> t.toLong()
                    else -> 0L
                }
                out += Snapshot(
                    ownerUid = (node["ownerUid"] as? String) ?: ownerUid,
                    deviceKey = (node["deviceKey"] as? String) ?: deviceKey,
                    name = name,
                    kind = kind,
                    pct = pct,
                    temp = (node["temp"] as? Number)?.toDouble(),
                    charging = node["charging"] as? Boolean ?: false,
                    ts = ts,
                    form = node["form"] as? String ?: "",
                    owner = node["owner"] as? String ?: "",
                )
            }
        }
        return out
    }

    fun parseLiveOwner(ownerUid: String, devices: Map<String, *>?): List<Snapshot> =
        parseLiveTree(mapOf(ownerUid to (devices ?: emptyMap<String, Any>())))
}
