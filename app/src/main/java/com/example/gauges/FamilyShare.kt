package com.example.gauges

import com.example.gauges.shared.Form
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import com.example.gauges.shared.Renames
import com.example.gauges.shared.fbKey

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
    const val CONFIG_VIEWERS = "family/config/viewers"
    const val CONFIG_PEERS = "family/config/peers"
    const val LIVE_PATH = "family/live"
    const val HISTORY_PATH = "family/history"
    private const val FOREIGN_PREFIX = "f/"

    val TELEMETRY_FIELDS = setOf(
        "name", "kind", "pct", "temp", "charging", "ts", "form", "owner", "badge", "badgeColor", "deviceKey", "ownerUid",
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
        val badge: String = "",
        val badgeColor: Int = 0,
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
            badge = badge,
            badgeColor = badgeColor,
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

    fun isTabletRow(g: Gauge) = g.kind == Kind.PHONE && g.form == Form.TAB

    fun tabletDeviceKey(g: Gauge): String =
        if (isForeignFamilyRow(g)) {
            g.stableName.removePrefix(FOREIGN_PREFIX).substringAfter('/', g.stableName)
        } else g.stableName

    fun tabletAccount(g: Gauge, currentUid: String): String =
        if (isForeignFamilyRow(g)) {
            g.stableName.removePrefix(FOREIGN_PREFIX).substringBefore('/', "")
        } else currentUid

    /**
     * Подтверждённая идентичность планшета: аккаунт + канонический ключ из /renamed,
     * либо ключ из aliases текущего планшета. Одна только form=tab идентичностью не является.
     */
    fun tabletIdentity(
        g: Gauge,
        currentUid: String,
        renamed: Map<String, String>,
        confirmedTabletKeys: Set<String>,
    ): String? {
        if (!isTabletRow(g)) return null
        val account = tabletAccount(g, currentUid).ifBlank { return null }
        val key = Renames.canon(tabletDeviceKey(g), renamed)
        val confirmed = confirmedTabletKeys.any { alias ->
            Renames.canon(alias, renamed) == key || fbKey(alias) == fbKey(key)
        }
        return if (confirmed && account == currentUid) "$currentUid|self" else "$account|$key"
    }

    /**
     * Схлопывает только записи с одной подтверждённой идентичностью.
     * Разные планшеты остаются. Своя строка важнее семейной копии того же ключа.
     * Узлы истории /analytics и неподтверждённые live-ключи не удаляются.
     */
    fun collapseDuplicateTablets(
        rows: List<Gauge>,
        currentUid: String = "",
        renamed: Map<String, String> = emptyMap(),
        confirmedTabletKeys: Set<String> = emptySet(),
    ): List<Gauge> {
        val tablets = rows.filter(::isTabletRow)
        if (tablets.size <= 1) return rows
        val groups = tablets.groupBy { tabletIdentity(it, currentUid, renamed, confirmedTabletKeys) }
        val drop = mutableSetOf<Gauge>()
        for ((id, group) in groups) {
            if (id == null || group.size <= 1) continue
            val own = group.filterNot(::isForeignFamilyRow)
            val keep = (if (own.isNotEmpty()) own else group).maxBy { it.ts }
            group.filter { it !== keep }.forEach { drop += it }
        }
        return if (drop.isEmpty()) rows else rows.filterNot { it in drop }
    }

    /**
     * Старые ключи текущего устройства, оставшиеся после первичной настройки или переименования
     * (когда до сохранения имени в базу уже успел уйти Build.MODEL или прежний alias).
     */
    fun retiredSelfKeys(currentSourceName: String, model: String, aliases: Set<String>): Set<String> {
        val currentKey = fbKey(currentSourceName.trim())
        if (currentKey.isBlank()) return emptySet()
        val candidates = buildSet {
            aliases.map { fbKey(it.trim()) }.filter { it.isNotBlank() }.forEach(::add)
            val modelKey = fbKey(model.trim())
            if (modelKey.isNotBlank()) add(modelKey)
        }
        return candidates.filter { it != currentKey }.toSet()
    }

    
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
            badge = g.badge,
            badgeColor = g.badgeColor,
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
        if (snap.badge.isNotEmpty()) put("badge", snap.badge.take(4))
        if (snap.badgeColor != 0) put("badgeColor", snap.badgeColor)
        put("deviceKey", snap.deviceKey)
        put("ownerUid", snap.ownerUid)
    }

    /** Сравнение showcase-снимков без учёта времени ts, чтобы не дублировать записи в `/family/live`. */
    fun sameShowcaseContent(a: Snapshot, b: Snapshot): Boolean =
        a.ownerUid == b.ownerUid &&
            a.deviceKey == b.deviceKey &&
            a.name == b.name &&
            a.kind == b.kind &&
            a.pct == b.pct &&
            a.temp == b.temp &&
            a.charging == b.charging &&
            a.form == b.form &&
            a.owner == b.owner &&
            a.badge == b.badge &&
            a.badgeColor == b.badgeColor

    /**
     * Выбирает только новые или изменившиеся свои устройства для публикации в `/family/live`,
     * обновляя кэш [published]. Исключает как повторные пустые записи, так и пропуск устройств,
     * догрузившихся из `/s/{uid}/devices` после подтверждения membership.
     */
    fun diffShowcaseToPublish(
        ownerUid: String,
        candidates: List<Gauge>,
        published: MutableMap<String, Snapshot>,
        force: Boolean = false,
    ): List<Gauge> {
        if (ownerUid.isBlank()) return emptyList()
        val out = mutableListOf<Gauge>()
        for (g in candidates) {
            val snap = snapshotFromGauge(ownerUid, g) ?: continue
            val prev = published[snap.deviceKey]
            if (force || prev == null || !sameShowcaseContent(prev, snap)) {
                published[snap.deviceKey] = snap
                out += g
            }
        }
        return out
    }

    /**
     * Откатывает запись в кэше при сбое отправки в `/family/live`, чтобы следующий проход
     * повторил публикацию. Более свежий снимок того же устройства не затирается.
     */
    fun invalidateShowcaseKey(
        published: MutableMap<String, Snapshot>,
        deviceKey: String,
        failed: Snapshot,
    ): Boolean {
        val current = published[deviceKey] ?: return false
        if (!sameShowcaseContent(current, failed)) return false
        published.remove(deviceKey)
        return true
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
                    badge = node["badge"] as? String ?: "",
                    badgeColor = (node["badgeColor"] as? Number)?.toInt() ?: 0,
                )
            }
        }
        return out
    }

    fun parseLiveOwner(ownerUid: String, devices: Map<String, *>?): List<Snapshot> =
        parseLiveTree(mapOf(ownerUid to (devices ?: emptyMap<String, Any>())))

    /** Membership for display/cache binding (Firebase answer or cold start). */
    enum class Membership { Unknown, Yes, No }

    /** Seed for LiveService.remote: never foreign family, never BT (BT is live-local). */
    fun seedOwnRemote(stored: List<Gauge>): List<Gauge> =
        stored.filter { it.kind != Kind.BT && !isForeignFamilyRow(it) }

    fun foreignOnly(rows: List<Gauge>): List<Gauge> = rows.filter(::isForeignFamilyRow)

    fun ownOnly(rows: List<Gauge>): List<Gauge> = rows.filterNot(::isForeignFamilyRow)

    /**
     * Сборка строк для Store/виджетов с привязкой семейного кэша к uid + membership.
     * - No / uid mismatch → только свои; foreign не возвращаем в кэш.
     * - Yes + live → merge live; foreign кэш обновляется.
     * - Yes + пустой live + offline foreign → stale offline (контролируемый offline).
     * - Unknown + offline foreign для того же uid → stale until membership подтверждён.
     */
    data class DisplayPack(
        val rows: List<Gauge>,
        val foreignCache: List<Gauge>,
        val cacheUid: String?,
    )

    fun composeDisplay(
        ownRows: List<Gauge>,
        live: List<Snapshot>,
        offlineForeign: List<Gauge>,
        offlineUid: String?,
        currentUid: String,
        membership: Membership,
        peers: Set<String>,
        nowMs: Long,
        offlineStaleMs: Long = 0L,
        viewer: Membership = membership,
        renamed: Map<String, String> = emptyMap(),
        confirmedTabletKeys: Set<String> = emptySet(),
    ): DisplayPack {
        fun collapse(rows: List<Gauge>) =
            collapseDuplicateTablets(rows, currentUid, renamed, confirmedTabletKeys)
        if (currentUid.isBlank()) {
            return DisplayPack(collapse(ownOnly(ownRows)), emptyList(), null)
        }
        val boundOffline = if (offlineUid == currentUid) foreignOnly(offlineForeign) else emptyList()
        val effectiveView = when {
            membership == Membership.No || viewer == Membership.No -> Membership.No
            membership == Membership.Yes && viewer == Membership.Yes -> Membership.Yes
            else -> Membership.Unknown
        }
        return when (effectiveView) {
            Membership.No -> DisplayPack(collapse(ownOnly(ownRows)), emptyList(), null)
            Membership.Unknown -> {
                val stale = markStale(boundOffline, nowMs, offlineStaleMs)
                DisplayPack(collapse(ownOnly(ownRows) + stale), stale, currentUid.takeIf { stale.isNotEmpty() })
            }
            Membership.Yes -> {
                val members = peers + currentUid
                if (live.isNotEmpty()) {
                    val merged = collapse(mergeRows(ownOnly(ownRows), currentUid, live, members))
                    val foreign = foreignOnly(merged)
                    DisplayPack(merged, foreign, currentUid)
                } else if (boundOffline.isNotEmpty()) {
                    val stale = markStale(boundOffline, nowMs, offlineStaleMs)
                    DisplayPack(collapse(ownOnly(ownRows) + stale), stale, currentUid)
                } else {
                    DisplayPack(collapse(ownOnly(ownRows)), emptyList(), currentUid)
                }
            }
        }
    }
}
