package com.example.gauges

import android.content.Context
import android.os.Build
import com.example.gauges.shared.Kind
import com.example.gauges.shared.fbKey
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.ServerValue
import org.json.JSONObject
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
        io.execute {
            try {
                Cloud.root()?.child(PATH)?.child("devices")?.child(key)
                    ?.child("series")?.child("overview")?.setValue(payload)
            } catch (_: Exception) { }
        }
    }

    fun publishNightWindows(c: Context, windows: List<NightDrainWindow>) {
        if (!Cloud.active() || windows.isEmpty()) return
        val key = localDeviceKey(c)
        val recent = windows.takeLast(14)
        io.execute {
            try {
                val root = Cloud.root()?.child(PATH)?.child("devices")?.child(key)?.child("nights") ?: return@execute
                for (w in recent) {
                    val id = "${w.startTs}"
                    root.child(id).setValue(
                        mapOf(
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
                        ),
                    )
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
                val daySamples = samples.filter { it.ts >= now - 86_400_000L }
                publishSeries(app, if (daySamples.size >= 2) daySamples else samples.takeLast(200))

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
    )

    fun parseDevices(s: DataSnapshot): List<RemoteDevice> {
        val root = s.child(PATH).child("devices")
        if (!root.exists()) return emptyList()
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
            )
        }.sortedBy { it.label.lowercase() }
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
}
