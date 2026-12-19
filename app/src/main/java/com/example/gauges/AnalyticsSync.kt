package com.example.gauges

import android.content.Context
import android.os.Build
import com.example.gauges.shared.Kind
import com.example.gauges.shared.fbKey
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.ServerValue
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Межустройственная аналитика в личном пространстве Firebase:
 * `/s/{uid}/analytics/devices/{deviceKey}/…`
 *
 * SCHEMA 2: стабильный deviceId, автосводки, компактные ряды для удалённых графиков,
 * ночные окна, диагностика-мета, алерты, family grants.
 * Сырые тики тока не передаются — только агрегаты (квота Spark + энергия).
 */
object AnalyticsSync {
    const val SCHEMA = 2
    private const val PATH = "analytics"
    private const val PREF_PENDING = "analyticsPendingSids"
    private const val PREF_ACK = "analyticsAckSids"
    private val io = Executors.newSingleThreadExecutor()

    @Deprecated("Используйте DeviceIdentity.stableId", ReplaceWith("DeviceIdentity.stableId(c)"))
    fun deviceKey(name: String): String = fbKey(name)

    fun localDeviceKey(c: Context): String {
        val id = DeviceIdentity.stableId(c)
        DeviceIdentity.rememberAlias(c, DeviceIdentity.legacyKey(c))
        return id
    }

    fun capabilitiesFor(kind: String, hasCurrent: Boolean, hasCc: Boolean, hasEnergy: Boolean, hasTemp: Boolean, hasMv: Boolean, hasCyc: Boolean): DeviceTelemetryCapabilities {
        return when (kind) {
            Kind.WATCH -> DeviceTelemetryCapabilities(
                kind = kind, hasPercent = true, hasTemperature = hasTemp,
                hasCurrent = false, hasChargeCounter = false, hasEnergyCounter = false,
                hasVoltage = false, hasHardwareCycles = false,
                notes = listOf("Часы: обычно только % заряда через Wear Data Layer"),
            )
            Kind.BT -> DeviceTelemetryCapabilities(
                kind = kind, hasPercent = true, hasTemperature = false,
                hasCurrent = false, hasChargeCounter = false, hasEnergyCounter = false,
                hasVoltage = false, hasHardwareCycles = false,
                notes = listOf("Bluetooth-гаджет: только системный % заряда"),
            )
            Kind.CAR, Kind.FUEL -> DeviceTelemetryCapabilities(
                kind = kind, hasPercent = true, hasTemperature = false,
                hasCurrent = false, hasChargeCounter = false, hasEnergyCounter = false,
                hasVoltage = false, hasHardwareCycles = false,
                notes = listOf("Geely: заряд/топливо из журнала, без кулонометрии"),
            )
            else -> DeviceTelemetryCapabilities(
                kind = kind, hasPercent = true, hasTemperature = hasTemp,
                hasCurrent = hasCurrent, hasChargeCounter = hasCc, hasEnergyCounter = hasEnergy,
                hasVoltage = hasMv, hasHardwareCycles = hasCyc,
            )
        }
    }

    fun publishMeta(c: Context, caps: DeviceTelemetryCapabilities, calText: String) {
        if (!Cloud.active()) return
        val key = localDeviceKey(c)
        val payload = mapOf(
            "schemaVer" to SCHEMA,
            "deviceId" to key,
            "aliases" to DeviceIdentity.aliases(c).toList(),
            "name" to Cfg.sourceName(c),
            "label" to Cfg.name(c),
            "owner" to Cfg.ownerName(c),
            "ownerKey" to Cfg.ownerKey(c),
            "kind" to Kind.PHONE,
            "form" to Cfg.form(c),
            "model" to Build.MODEL,
            "android" to Build.VERSION.RELEASE,
            "fingerprint" to DeviceIdentity.fingerprint(c),
            "appVer" to BuildConfig.VERSION_NAME,
            "appCode" to BuildConfig.VERSION_CODE,
            "cal" to calText,
            "passport" to CalibrationPassport.toSyncMap(c),
            "caps" to mapOf(
                "pct" to caps.hasPercent,
                "temp" to caps.hasTemperature,
                "cur" to caps.hasCurrent,
                "cc" to caps.hasChargeCounter,
                "energy" to caps.hasEnergyCounter,
                "mv" to caps.hasVoltage,
                "cyc" to caps.hasHardwareCycles,
            ),
            "notes" to caps.notes,
            "updatedAt" to ServerValue.TIMESTAMP,
        )
        try {
            Cloud.root()?.child(PATH)?.child("devices")?.child(key)?.child("meta")?.setValue(payload)
            if (Cloud.familyMemberConfirmed) {
                val uid = Cloud.uid()
                if (uid != null) {
                    val famMeta = payload + ("ownerUid" to uid)
                    Cloud.familyHistory(uid)?.child(key)?.child("meta")?.setValue(famMeta)
                }
            }
        } catch (_: Exception) { }
    }

    /** Идемпотентная запись сессии по sid — повторная отправка не создаёт дубликат. */
    fun publishCharge(c: Context, rep: JSONObject) {
        if (!Cloud.active()) return
        val sid = rep.optString("sid").ifBlank { return }
        markPending(c, sid)
        val key = localDeviceKey(c)
        val payload = mutableMapOf<String, Any?>(
            "schemaVer" to SCHEMA,
            "sid" to sid,
            "dev" to rep.optString("dev"),
            "owner" to rep.optString("owner"),
            "start" to rep.optLong("start"),
            "end" to rep.optLong("end"),
            "min" to rep.optInt("min"),
            "pct0" to rep.optInt("pct0"),
            "pct1" to rep.optInt("pct1"),
            "pctMax" to rep.optInt("pctMax"),
            "type" to rep.optString("type"),
            "avgW" to rep.optDouble("avgW"),
            "peakW" to rep.optDouble("peakW"),
            "peakA" to rep.optDouble("peakA"),
            "hold" to rep.optString("hold"),
            "care" to rep.optInt("care"),
            "cal" to rep.optString("cal"),
            "calKnown" to rep.optBoolean("calKnown"),
            "cyc" to rep.optInt("cyc", -1),
            "ver" to rep.optString("ver"),
            "updatedAt" to ServerValue.TIMESTAMP,
        )
        if (!rep.isNull("mah")) payload["mah"] = rep.optInt("mah")
        if (!rep.isNull("speed")) payload["speed"] = rep.optDouble("speed")
        if (!rep.isNull("tmin")) payload["tmin"] = rep.optDouble("tmin")
        if (!rep.isNull("tmax")) payload["tmax"] = rep.optDouble("tmax")
        if (!rep.isNull("capEst")) payload["capEst"] = rep.optInt("capEst")
        io.execute {
            try {
                val ref = Cloud.root()?.child(PATH)?.child("devices")?.child(key)?.child("charges")?.child(sid)
                ref?.setValue(payload)?.addOnSuccessListener { ack(c, sid) }
                if (Cloud.familyMemberConfirmed) {
                    val uid = Cloud.uid()
                    if (uid != null) {
                        Cloud.familyHistory(uid)?.child(key)?.child("charges")?.child(sid)?.setValue(payload)
                    }
                }
            } catch (_: Exception) { }
        }
    }

    fun publishSummary(c: Context, report: PeriodReport) {
        if (!Cloud.active()) return
        val key = localDeviceKey(c)
        val payload = mapOf(
            "schemaVer" to SCHEMA,
            "period" to report.period.name,
            "windowStart" to report.windowStartTs,
            "windowEnd" to report.windowEndTs,
            "daysWithData" to report.daysWithData,
            "sampleCount" to report.sampleCount,
            "chargeCount" to report.chargeCount,
            "totalChargedMah" to report.totalChargedMah,
            "equivalentCycles" to report.equivalentCycles,
            "avgPowerW" to report.avgPowerW,
            "peakPowerW" to report.peakPowerW,
            "avgNightDrainPctPerHour" to report.avgNightDrainPctPerHour,
            "deepSleepRatio" to report.deepSleepRatio,
            "minTempC" to report.minTempC,
            "maxTempC" to report.maxTempC,
            "avgCareScore" to report.avgCareScore,
            "estimatedCapacityMah" to report.health.estimatedCapacityMah,
            "sohPct" to report.health.sohPct,
            "hwCycles" to report.health.measuredHardwareCycles,
            "confidence" to report.health.confidence.label,
            "hasUncalibratedPower" to report.hasUncalibratedPower,
            "appVer" to BuildConfig.VERSION_NAME,
            "updatedAt" to ServerValue.TIMESTAMP,
        )
        io.execute {
            try {
                Cloud.root()?.child(PATH)?.child("devices")?.child(key)
                    ?.child("summaries")?.child(report.period.name.lowercase())?.setValue(payload)
                Cloud.root()?.child(PATH)?.child("devices")?.child(key)
                    ?.child("meta")?.child("lastSyncAt")?.setValue(ServerValue.TIMESTAMP)
            } catch (_: Exception) { }
        }
    }

    /**
     * Компактный ряд для удалённых графиков: суточные точки (не сырые samples).
     * Адаптивная детализация: день → до 24 точек pct/temp; иначе bucket периода.
     */
    fun publishSeries(c: Context, samples: List<BatterySample>, maxPoints: Int = 48) {
        if (!Cloud.active() || samples.isEmpty()) return
        val key = localDeviceKey(c)
        val sorted = samples.sortedBy { it.ts }
        val step = ((sorted.last().ts - sorted.first().ts) / maxPoints.coerceAtLeast(1)).coerceAtLeast(60_000L)
        val points = ArrayList<Map<String, Any?>>(maxPoints)
        var bucketStart = sorted.first().ts
        var last: BatterySample? = null
        var tMin = Double.POSITIVE_INFINITY
        var tMax = Double.NEGATIVE_INFINITY
        fun flush(endTs: Long) {
            val s = last ?: return
            points += mapOf(
                "t" to endTs,
                "pct" to s.pct,
                "tmin" to tMin.takeIf { it.isFinite() },
                "tmax" to tMax.takeIf { it.isFinite() },
                "plug" to s.plugged,
            )
            tMin = Double.POSITIVE_INFINITY
            tMax = Double.NEGATIVE_INFINITY
        }
        for (s in sorted) {
            while (s.ts >= bucketStart + step && last != null) {
                flush(bucketStart + step)
                bucketStart += step
            }
            last = s
            s.tempC?.let {
                if (it < tMin) tMin = it
                if (it > tMax) tMax = it
            }
        }
        flush(sorted.last().ts)
        val payload = mapOf(
            "schemaVer" to SCHEMA,
            "kind" to "dailyPctTemp",
            "from" to sorted.first().ts,
            "to" to sorted.last().ts,
            "n" to points.size,
            "points" to points.takeLast(maxPoints),
            "updatedAt" to ServerValue.TIMESTAMP,
        )
        val dailyBuckets = buildDailySeriesBuckets(sorted, maxPointsPerDay = 24)
        io.execute {
            try {
                val devRef = Cloud.root()?.child(PATH)?.child("devices")?.child(key)
                devRef?.child("series")?.child("overview")?.setValue(payload)
                val daysRef = devRef?.child("days")
                for ((dayKey, dayPayload) in dailyBuckets) {
                    daysRef?.child(dayKey)?.setValue(dayPayload + ("updatedAt" to ServerValue.TIMESTAMP))
                }
                if (Cloud.familyMemberConfirmed) {
                    val uid = Cloud.uid()
                    val famDays = uid?.let { Cloud.familyHistory(it)?.child(key)?.child("days") }
                    for ((dayKey, dayPayload) in dailyBuckets) {
                        famDays?.child(dayKey)?.setValue(dayPayload + ("updatedAt" to ServerValue.TIMESTAMP))
                    }
                    uid?.let { Cloud.familyHistory(it)?.child(key)?.child("meta")?.child("lastSyncAt")?.setValue(ServerValue.TIMESTAMP) }
                }
            } catch (_: Exception) { }
        }
    }

    /** Группирует замеры в суточные бакеты `yyyy-MM-dd` (без перезаписи прошлых дней). */
    fun buildDailySeriesBuckets(
        samples: List<BatterySample>,
        maxPointsPerDay: Int = 24,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Map<String, Map<String, Any?>> {
        if (samples.isEmpty()) return emptyMap()
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }
        val byDay = samples.sortedBy { it.ts }.groupBy { fmt.format(Date(it.ts)) }
        val out = LinkedHashMap<String, Map<String, Any?>>(byDay.size)
        for ((dayKey, daySamples) in byDay) {
            val sorted = daySamples.sortedBy { it.ts }
            val points: List<Map<String, Any?>>
            if (sorted.size <= maxPointsPerDay) {
                // Keep original ticks when the day is already within the cap.
                points = sorted.map { s ->
                    mapOf(
                        "t" to s.ts,
                        "pct" to s.pct,
                        "tmin" to s.tempC,
                        "tmax" to s.tempC,
                        "plug" to s.plugged,
                    )
                }
            } else {
                val step = ((sorted.last().ts - sorted.first().ts) / maxPointsPerDay.coerceAtLeast(1)).coerceAtLeast(60_000L)
                val downsampled = ArrayList<Map<String, Any?>>(maxPointsPerDay)
                var bucketStart = sorted.first().ts
                var last: BatterySample? = null
                var tMin = Double.POSITIVE_INFINITY
                var tMax = Double.NEGATIVE_INFINITY
                fun flush(endTs: Long) {
                    val s = last ?: return
                    downsampled += mapOf(
                        "t" to endTs,
                        "pct" to s.pct,
                        "tmin" to tMin.takeIf { it.isFinite() },
                        "tmax" to tMax.takeIf { it.isFinite() },
                        "plug" to s.plugged,
                    )
                    tMin = Double.POSITIVE_INFINITY
                    tMax = Double.NEGATIVE_INFINITY
                }
                for (s in sorted) {
                    while (s.ts >= bucketStart + step && last != null) {
                        flush(bucketStart + step)
                        bucketStart += step
                    }
                    last = s
                    s.tempC?.let {
                        if (it < tMin) tMin = it
                        if (it > tMax) tMax = it
                    }
                }
                flush(sorted.last().ts)
                points = downsampled
            }
            out[dayKey] = mapOf(
                "schemaVer" to SCHEMA,
                "day" to dayKey,
                "from" to sorted.first().ts,
                "to" to sorted.last().ts,
                "n" to points.size,
                "points" to points.takeLast(maxPointsPerDay),
            )
        }
        return out
    }

    fun publishNightWindows(c: Context, windows: List<NightDrainWindow>) {
        if (!Cloud.active() || windows.isEmpty()) return
        val key = localDeviceKey(c)
        val recent = windows.takeLast(14)
        io.execute {
            try {
                val root = Cloud.root()?.child(PATH)?.child("devices")?.child(key)?.child("nights") ?: return@execute
                val famRoot = if (Cloud.familyMemberConfirmed) {
                    Cloud.uid()?.let { Cloud.familyHistory(it)?.child(key)?.child("nights") }
                } else null
                for (w in recent) {
                    val id = "${w.startTs}"
                    val row = mapOf(
                        "schemaVer" to SCHEMA,
                        "start" to w.startTs,
                        "end" to w.endTs,
                        "min" to w.durationMin,
                        "pct0" to w.pct0,
                        "pct1" to w.pct1,
                        "rate" to w.drainPctPerHour,
                        "mahDrop" to w.mahDrop,
                        "deepSleep" to w.deepSleepRatio,
                        "rating" to w.rating,
                        "tmin" to w.tmin,
                        "tmax" to w.tmax,
                    )
                    root.child(id).setValue(row)
                    famRoot?.child(id)?.setValue(row)
                }
            } catch (_: Exception) { }
        }
    }

    fun publishAlerts(c: Context, alerts: List<BaselineAlerts.Alert>) {
        if (!Cloud.active()) return
        val key = localDeviceKey(c)
        io.execute {
            try {
                val root = Cloud.root()?.child(PATH)?.child("devices")?.child(key)?.child("alerts") ?: return@execute
                for (a in alerts) {
                    root.child(a.fingerprint).setValue(
                        mapOf(
                            "schemaVer" to SCHEMA,
                            "level" to a.level.name,
                            "kind" to a.kind.name,
                            "title" to a.title,
                            "detected" to a.detected,
                            "comparedTo" to a.comparedTo,
                            "deviation" to a.deviation,
                            "durationNote" to a.durationNote,
                            "sampleSize" to a.sampleSize,
                            "confidence" to a.confidence.label,
                            "actions" to a.actions,
                            "updatedAt" to ServerValue.TIMESTAMP,
                        ),
                    )
                }
            } catch (_: Exception) { }
        }
    }

    /**
     * Автосинхронизация после зарядки / по расписанию UI:
     * сводки day/week/month, ночи, компактный ряд, baseline-алерты.
     */
    fun autoSync(c: Context, samples: List<BatterySample>, charges: List<ChargeRecord>) {
        if (!Cloud.active()) return
        val app = c.applicationContext
        io.execute {
            try {
                val now = System.currentTimeMillis()
                for (period in ReportPeriod.entries) {
                    val report = BatteryAnalytics.buildReport(
                        period = period,
                        nowMs = now,
                        allSamples = samples,
                        allCharges = charges,
                    )
                    publishSummary(app, report)
                }
                val nights = BatteryAnalytics.detectNightDrain(samples)
                publishNightWindows(app, nights)
                val weekSamples = samples.filter { it.ts >= now - 7L * 86_400_000L }
                publishSeries(app, if (weekSamples.size >= 2) weekSamples else samples.takeLast(200))

                val obsHistory = buildObservations(charges, nights)
                val latest = obsHistory.lastOrNull() ?: return@execute
                val eval = BaselineAlerts.evaluate(obsHistory.dropLast(1), latest)
                if (eval.alerts.isNotEmpty()) publishAlerts(app, eval.alerts)
                Cfg.p(app).edit().putLong("analyticsLastSync", now).apply()
            } catch (_: Exception) { }
        }
    }

    fun buildObservations(charges: List<ChargeRecord>, nights: List<NightDrainWindow>): List<BaselineAlerts.Observation> {
        val byDay = LinkedHashMap<Long, BaselineAlerts.Observation>()
        fun dayKey(ts: Long) = ts / 86_400_000L
        for (n in nights) {
            val k = dayKey(n.endTs)
            val prev = byDay[k]
            byDay[k] = (prev ?: BaselineAlerts.Observation(ts = n.endTs)).copy(
                ts = n.endTs,
                nightDrainPctPerHour = n.drainPctPerHour,
                restTempC = n.tmin,
            )
        }
        for (ch in charges.sortedBy { it.end }) {
            val k = dayKey(ch.end)
            val prev = byDay[k]
            byDay[k] = (prev ?: BaselineAlerts.Observation(ts = ch.end)).copy(
                ts = ch.end,
                capEstMah = ch.capEst ?: prev?.capEstMah,
                chargeTempMaxC = ch.tmax ?: prev?.chargeTempMaxC,
                chargeSpeedPctPerHour = ch.speedPctPerHour ?: prev?.chargeSpeedPctPerHour,
                calStable = ch.calKnown,
            )
        }
        return byDay.values.sortedBy { it.ts }
    }

    fun retryPending(c: Context) {
        val pending = pendingSids(c) - ackSids(c)
        if (pending.isEmpty()) return
        // Повторная отправка идёт через Sheet.kick / следующую publishCharge с тем же sid (идемпотентно).
        Sheet.kick(c)
    }

    private fun markPending(c: Context, sid: String) {
        val set = pendingSids(c).toMutableSet()
        if (set.add(sid)) Cfg.p(c).edit().putStringSet(PREF_PENDING, set).apply()
    }

    private fun ack(c: Context, sid: String) {
        val ack = ackSids(c).toMutableSet()
        ack.add(sid)
        val pending = pendingSids(c).toMutableSet()
        pending.remove(sid)
        Cfg.p(c).edit().putStringSet(PREF_ACK, ack.takeLast(500).toSet()).putStringSet(PREF_PENDING, pending).apply()
    }

    private fun pendingSids(c: Context) = Cfg.p(c).getStringSet(PREF_PENDING, emptySet()) ?: emptySet()
    private fun ackSids(c: Context) = Cfg.p(c).getStringSet(PREF_ACK, emptySet()) ?: emptySet()

    private fun <T> Iterable<T>.takeLast(n: Int): List<T> {
        val list = this.toList()
        return if (list.size <= n) list else list.subList(list.size - n, list.size)
    }

    data class RemoteDevice(
        val key: String,
        val name: String,
        val label: String,
        val owner: String,
        val kind: String,
        val form: String,
        val model: String,
        val appVer: String,
        val cal: String,
        val caps: DeviceTelemetryCapabilities,
        val lastSyncAt: Long?,
        val updatedAt: Long?,
        val ownerUid: String? = null,
        val isFamily: Boolean = false,
    ) {
        val selectionId: String get() = if (isFamily && !ownerUid.isNullOrBlank()) "family:$ownerUid:$key" else "own:$key"
        val displayTitle: String
            get() {
                val base = label.ifBlank { name }
                return if (isFamily && owner.isNotBlank()) "$base · $owner" else base
            }
    }

    fun parseDevices(s: DataSnapshot): List<RemoteDevice> {
        val root = s.child(PATH).child("devices")
        if (!root.exists()) return emptyList()
        return parseDeviceNodes(root, ownerUid = null, isFamily = false)
    }

    /** Парсит устройства из read-only семейной истории `/family/history/{ownerUid}`. */
    fun parseFamilyHistoryDevices(ownerUid: String, ownerSnap: DataSnapshot): List<RemoteDevice> {
        if (!ownerSnap.exists() || ownerUid.isBlank()) return emptyList()
        return parseDeviceNodes(ownerSnap, ownerUid = ownerUid, isFamily = true)
    }

    private fun parseDeviceNodes(root: DataSnapshot, ownerUid: String?, isFamily: Boolean): List<RemoteDevice> {
        return root.children.mapNotNull { d ->
            val meta = d.child("meta")
            if (!meta.exists()) return@mapNotNull null
            val kind = meta.child("kind").getValue(String::class.java) ?: Kind.PHONE
            val capsNode = meta.child("caps")
            val caps = capabilitiesFor(
                kind = kind,
                hasCurrent = capsNode.child("cur").getValue(Boolean::class.java) ?: (kind == Kind.PHONE),
                hasCc = capsNode.child("cc").getValue(Boolean::class.java) ?: false,
                hasEnergy = capsNode.child("energy").getValue(Boolean::class.java) ?: false,
                hasTemp = capsNode.child("temp").getValue(Boolean::class.java) ?: true,
                hasMv = capsNode.child("mv").getValue(Boolean::class.java) ?: true,
                hasCyc = capsNode.child("cyc").getValue(Boolean::class.java) ?: false,
            )
            RemoteDevice(
                key = d.key ?: return@mapNotNull null,
                name = meta.child("name").getValue(String::class.java) ?: d.key ?: "?",
                label = meta.child("label").getValue(String::class.java) ?: meta.child("name").getValue(String::class.java) ?: d.key ?: "?",
                owner = meta.child("owner").getValue(String::class.java) ?: "",
                kind = kind,
                form = meta.child("form").getValue(String::class.java) ?: "",
                model = meta.child("model").getValue(String::class.java) ?: "",
                appVer = meta.child("appVer").getValue(String::class.java) ?: "",
                cal = meta.child("cal").getValue(String::class.java) ?: "",
                caps = caps,
                lastSyncAt = meta.child("lastSyncAt").getValue(Long::class.java)
                    ?: meta.child("updatedAt").getValue(Long::class.java),
                updatedAt = meta.child("updatedAt").getValue(Long::class.java),
                ownerUid = ownerUid ?: meta.child("ownerUid").getValue(String::class.java),
                isFamily = isFamily,
            )
        }.sortedBy { it.displayTitle.lowercase() }
    }

    fun parseCharges(deviceSnap: DataSnapshot): List<ChargeRecord> {
        return deviceSnap.child("charges").children.mapNotNull { ch ->
            runCatching {
                val o = JSONObject()
                ch.children.forEach { field ->
                    val key = field.key ?: return@forEach
                    val v = field.value ?: return@forEach
                    o.put(key, v)
                }
                ChargeRecord.fromJson(o)
            }.getOrNull()
        }.sortedByDescending { it.start }
    }

    fun parseSummary(deviceSnap: DataSnapshot, period: ReportPeriod): Map<String, Any?>? {
        val node = deviceSnap.child("summaries").child(period.name.lowercase())
        if (!node.exists()) return null
        return node.children.associate { it.key!! to it.value }
    }

    fun parseSeries(deviceSnap: DataSnapshot): List<Map<String, Any?>> {
        val node = deviceSnap.child("series").child("overview").child("points")
        if (!node.exists()) return emptyList()
        return node.children.mapNotNull { p ->
            p.children.associate { it.key!! to it.value }.takeIf { it.isNotEmpty() }
        }
    }

    /** Читает историю точек `% / °C` из суточных бакетов `days/{day}` (с fallback на `series/overview`) за `[fromMs..toMs]`. */
    fun parseDailySamples(deviceSnap: DataSnapshot, fromMs: Long, toMs: Long): List<BatterySample> {
        val daysNode = deviceSnap.child("days")
        val buckets = LinkedHashMap<String, Map<String, Any?>>()
        if (daysNode.exists()) {
            for (dayChild in daysNode.children) {
                val dayKey = dayChild.key ?: continue
                val pts = dayChild.child("points").children.mapNotNull { p ->
                    p.children.associate { it.key!! to it.value }.takeIf { it.isNotEmpty() }
                }
                if (pts.isNotEmpty()) buckets[dayKey] = mapOf("day" to dayKey, "points" to pts)
            }
        }
        val fromBuckets = parseDailySamplesFromBuckets(buckets, fromMs, toMs)
        if (fromBuckets.isNotEmpty()) return fromBuckets
        val fallbackPts = parseSeries(deviceSnap)
        return if (fallbackPts.isEmpty()) emptyList()
        else parseDailySamplesFromBuckets(mapOf("overview" to mapOf("points" to fallbackPts)), fromMs, toMs)
    }

    /** Чистая функция восстановления `BatterySample` из суточных бакетов за произвольный период. */
    @Suppress("UNCHECKED_CAST")
    fun parseDailySamplesFromBuckets(
        buckets: Map<String, Map<String, Any?>>,
        fromMs: Long,
        toMs: Long,
    ): List<BatterySample> {
        val lo = minOf(fromMs, toMs)
        val hi = maxOf(fromMs, toMs)
        val out = ArrayList<BatterySample>()
        for (bucket in buckets.values) {
            val pts = bucket["points"] as? Iterable<*> ?: continue
            for (item in pts) {
                val m = item as? Map<*, *> ?: continue
                val ts = (m["t"] as? Number)?.toLong() ?: continue
                if (ts !in lo..hi) continue
                val pct = (m["pct"] as? Number)?.toInt() ?: continue
                val tMax = (m["tmax"] as? Number)?.toDouble()
                val tMin = (m["tmin"] as? Number)?.toDouble()
                val temp = tMax ?: tMin
                val plugged = m["plug"] as? Boolean ?: false
                out += BatterySample(
                    ts = ts, el = 0L, up = 0L, ev = "sync", pct = pct,
                    tempDc = temp?.let { kotlin.math.round(it * 10.0).toInt() },
                    mv = null, plug = if (plugged) 1 else 0,
                    st = if (plugged) 2 else 3, cur = null, cc = null, cyc = null, scr = 0, dnd = 0,
                )
            }
        }
        return out.sortedBy { it.ts }
    }

    /** Читает сохранённые ночные окна `nights/{id}` за `[fromMs..toMs]`. */
    fun parseNights(deviceSnap: DataSnapshot, fromMs: Long, toMs: Long): List<NightDrainWindow> {
        val node = deviceSnap.child("nights")
        if (!node.exists()) return emptyList()
        val raw = LinkedHashMap<String, Map<String, Any?>>()
        for (n in node.children) {
            val id = n.key ?: continue
            val m = n.children.associate { it.key!! to it.value }
            if (m.isNotEmpty()) raw[id] = m
        }
        return parseNightsFromMap(raw, fromMs, toMs)
    }

    fun parseNightsFromMap(
        raw: Map<String, Map<String, Any?>>,
        fromMs: Long,
        toMs: Long,
    ): List<NightDrainWindow> {
        val lo = minOf(fromMs, toMs)
        val hi = maxOf(fromMs, toMs)
        return raw.values.mapNotNull { m ->
            val start = (m["start"] as? Number)?.toLong() ?: return@mapNotNull null
            val end = (m["end"] as? Number)?.toLong() ?: return@mapNotNull null
            if (end < lo || start > hi) return@mapNotNull null
            val pct0 = (m["pct0"] as? Number)?.toInt() ?: return@mapNotNull null
            val pct1 = (m["pct1"] as? Number)?.toInt() ?: return@mapNotNull null
            val rate = (m["rate"] as? Number)?.toDouble() ?: return@mapNotNull null
            val minDur = (m["min"] as? Number)?.toInt() ?: ((end - start) / 60_000L).toInt().coerceAtLeast(1)
            NightDrainWindow(
                startTs = start,
                endTs = end,
                durationMin = minDur,
                pct0 = pct0,
                pct1 = pct1,
                pctDrop = (pct0 - pct1).coerceAtLeast(0),
                drainPctPerHour = rate,
                mahDrop = (m["mahDrop"] as? Number)?.toInt(),
                deepSleepRatio = (m["deepSleep"] as? Number)?.toDouble(),
                screenOnRatio = 0.0,
                dndRatio = 0.0,
                tmin = (m["tmin"] as? Number)?.toDouble(),
                tmax = (m["tmax"] as? Number)?.toDouble(),
                rating = (m["rating"] as? String) ?: "—",
            )
        }.sortedByDescending { it.startTs }
    }
}
