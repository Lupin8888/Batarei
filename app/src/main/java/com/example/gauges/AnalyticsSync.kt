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
 * Хранится только агрегаты и сессии зарядки (не сырые тики тока) — экономия Spark-квоты и батареи.
 * Чужие UID недоступны правилами database.rules.json. Схема версионируется полем schemaVer.
 *
 * Локально остаётся полный журнал samples/charges; при просмотре чужого устройства
 * приложение читает только Firebase-сводки и список сессий.
 */
object AnalyticsSync {
    const val SCHEMA = 1
    private const val PATH = "analytics"
    private val io = Executors.newSingleThreadExecutor()

    fun deviceKey(name: String): String = fbKey(name)
    fun localDeviceKey(c: Context): String = deviceKey(Cfg.sourceName(c))

    /** Возможности по типу устройства — без имитации полноценной телеметрии АКБ. */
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
            "name" to Cfg.sourceName(c),
            "label" to Cfg.name(c),
            "owner" to Cfg.ownerName(c),
            "ownerKey" to Cfg.ownerKey(c),
            "kind" to Kind.PHONE,
            "form" to Cfg.form(c),
            "model" to Build.MODEL,
            "android" to Build.VERSION.RELEASE,
            "appVer" to BuildConfig.VERSION_NAME,
            "appCode" to BuildConfig.VERSION_CODE,
            "cal" to calText,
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
                Cloud.root()?.child(PATH)?.child("devices")?.child(key)?.child("charges")?.child(sid)?.setValue(payload)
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
}
