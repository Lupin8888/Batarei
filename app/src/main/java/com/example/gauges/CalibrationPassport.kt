package com.example.gauges

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Паспорт калибровки устройства: владелец + стабильный deviceKey, история k,
 * принятые/отклонённые сессии, статус, откат к предыдущей рабочей версии.
 * Калибровки одинаковых моделей разных владельцев разделены (ключ = deviceId, не MODEL).
 */
object CalibrationPassport {
    const val ALGORITHM_VER = "cal-lab-1"
    private const val PREF = "calibrationPassport"
    private const val MAX_HISTORY = 40
    private const val MAX_DECISIONS = 80

    enum class Status(val label: String) {
        UNCALIBRATED("Не откалибровано"),
        COLLECTING("Сбор данных"),
        PRELIMINARY("Предварительная калибровка"),
        CONFIRMED("Подтверждённая калибровка"),
        DRIFT_DETECTED("Обнаружено отклонение"),
        RECHECK_REQUIRED("Требуется повторная проверка"),
    }

    data class CalSnapshot(
        val ts: Long,
        val unit: Int,
        val sign: Int,
        val k: Double,
        val ks: List<Double>,
        val source: String,
        val note: String,
        val algorithmVer: String = ALGORITHM_VER,
        val fingerprint: String = "",
    ) {
        fun toJson() = JSONObject()
            .put("ts", ts).put("unit", unit).put("sign", sign).put("k", k)
            .put("ks", JSONArray(ks)).put("source", source).put("note", note)
            .put("algorithmVer", algorithmVer).put("fingerprint", fingerprint)

        companion object {
            fun fromJson(o: JSONObject) = CalSnapshot(
                ts = o.optLong("ts"),
                unit = o.optInt("unit"),
                sign = o.optInt("sign", 1),
                k = o.optDouble("k", 1.0),
                ks = o.optJSONArray("ks")?.let { a -> (0 until a.length()).map { a.getDouble(it) } }.orEmpty(),
                source = o.optString("source"),
                note = o.optString("note"),
                algorithmVer = o.optString("algorithmVer", ALGORITHM_VER),
                fingerprint = o.optString("fingerprint"),
            )
        }
    }

    data class Decision(
        val ts: Long,
        val accepted: Boolean,
        val reason: String,
        val k: Double?,
        val unit: Int?,
        val sign: Int?,
        val source: String,
        val holdRatio: Double? = null,
        val dccMah: Double? = null,
        val deltaPct: Int? = null,
    ) {
        fun toJson() = JSONObject()
            .put("ts", ts).put("accepted", accepted).put("reason", reason)
            .put("k", k ?: JSONObject.NULL).put("unit", unit ?: JSONObject.NULL)
            .put("sign", sign ?: JSONObject.NULL).put("source", source)
            .put("holdRatio", holdRatio ?: JSONObject.NULL)
            .put("dccMah", dccMah ?: JSONObject.NULL)
            .put("deltaPct", deltaPct ?: JSONObject.NULL)

        companion object {
            fun fromJson(o: JSONObject) = Decision(
                ts = o.optLong("ts"),
                accepted = o.optBoolean("accepted"),
                reason = o.optString("reason"),
                k = if (o.isNull("k")) null else o.optDouble("k"),
                unit = if (o.isNull("unit")) null else o.optInt("unit"),
                sign = if (o.isNull("sign")) null else o.optInt("sign"),
                source = o.optString("source"),
                holdRatio = if (o.isNull("holdRatio")) null else o.optDouble("holdRatio"),
                dccMah = if (o.isNull("dccMah")) null else o.optDouble("dccMah"),
                deltaPct = if (o.isNull("deltaPct")) null else o.optInt("deltaPct"),
            )
        }
    }

    data class Passport(
        val deviceKey: String,
        val owner: String,
        val ownerKey: String,
        val model: String,
        val androidRelease: String,
        val wearHint: String,
        val algorithmVer: String,
        val status: Status,
        val statusReason: String,
        val current: CalSnapshot?,
        val history: List<CalSnapshot>,
        val decisions: List<Decision>,
        val acceptedCount: Int,
        val rejectedCount: Int,
        val lastSuccessTs: Long?,
        val confidence: Confidence,
        val kCv: Double?,
        val recheckReason: String,
    ) {
        fun summaryLine(): String {
            val kPart = current?.let {
                "${if (it.unit == 1000) "мкА" else "мА"} ×${"%.2f".format(it.k)}"
            } ?: "нет k"
            return "${status.label} · $kPart · принято $acceptedCount / отклонено $rejectedCount · ${confidence.label}"
        }
    }

    fun load(c: Context): Passport {
        migrateFromChargesIfNeeded(c)
        val o = try {
            JSONObject(Cfg.p(c).getString(PREF, "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        val cal = Charges.cal(c)
        val history = o.optJSONArray("history")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                runCatching { CalSnapshot.fromJson(a.getJSONObject(i)) }.getOrNull()
            }
        }.orEmpty()
        val decisions = o.optJSONArray("decisions")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                runCatching { Decision.fromJson(a.getJSONObject(i)) }.getOrNull()
            }
        }.orEmpty()
        val current = o.optJSONObject("current")?.let {
            runCatching { CalSnapshot.fromJson(it) }.getOrNull()
        } ?: cal.takeIf { it.known }?.let {
            CalSnapshot(
                ts = o.optLong("lastSuccessTs", 0L),
                unit = it.unit, sign = it.sign, k = it.k, ks = it.ks,
                source = "legacy", note = "импорт из chargeCal",
                fingerprint = it.fp,
            )
        }
        val accepted = decisions.count { it.accepted } + if (current != null && decisions.none { it.accepted }) current.ks.size.coerceAtMost(10) else 0
        val rejected = decisions.count { !it.accepted }
        val cv = coefficientCv(current?.ks ?: cal.ks)
        val fpChanged = cal.fp.isNotEmpty() && cal.fp != Build.FINGERPRINT
        val statusReason = o.optString("statusReason")
        val recheck = when {
            fpChanged -> "Обновление Android / смена FINGERPRINT"
            cal.bad >= 3 -> "Три подряд отклонения k >25% от медианы"
            cv != null && cv > CalibrationHealth.K_CV_UNSTABLE && (current?.ks?.size ?: 0) >= 3 ->
                "Нестабильный коэффициент (CV=${"%.2f".format(cv)})"
            else -> o.optString("recheckReason")
        }
        val status = deriveStatus(cal, current, accepted, rejected, fpChanged, cv, o.optString("statusForced"))
        val confidence = when {
            status == Status.CONFIRMED && (cv ?: 1.0) <= 0.08 && accepted >= 5 -> Confidence.HIGH
            status == Status.CONFIRMED || status == Status.PRELIMINARY -> Confidence.MEDIUM
            status == Status.COLLECTING -> Confidence.LOW
            else -> Confidence.INSUFFICIENT
        }
        return Passport(
            deviceKey = DeviceIdentity.stableId(c),
            owner = Cfg.ownerName(c),
            ownerKey = Cfg.ownerKey(c),
            model = Build.MODEL,
            androidRelease = Build.VERSION.RELEASE,
            wearHint = if (c.packageManager.hasSystemFeature("android.hardware.type.watch")) "Wear OS" else "phone/tablet",
            algorithmVer = ALGORITHM_VER,
            status = status,
            statusReason = statusReason.ifBlank { status.label },
            current = current,
            history = history,
            decisions = decisions.takeLast(MAX_DECISIONS),
            acceptedCount = accepted,
            rejectedCount = rejected,
            lastSuccessTs = o.optLong("lastSuccessTs").takeIf { it > 0L } ?: current?.ts?.takeIf { it > 0L },
            confidence = confidence,
            kCv = cv,
            recheckReason = recheck,
        )
    }

    private fun deriveStatus(
        cal: Charges.Cal,
        current: CalSnapshot?,
        accepted: Int,
        rejected: Int,
        fpChanged: Boolean,
        cv: Double?,
        forced: String,
    ): Status {
        forced.takeIf { it.isNotBlank() }?.let { runCatching { Status.valueOf(it) }.getOrNull() }?.let { return it }
        if (fpChanged) return Status.RECHECK_REQUIRED
        if (cal.bad >= 3) return Status.DRIFT_DETECTED
        if (cv != null && cv > CalibrationHealth.K_CV_UNSTABLE && (current?.ks?.size ?: cal.ks.size) >= 3) {
            return Status.DRIFT_DETECTED
        }
        if (!cal.known && current == null) {
            return if (rejected > 0) Status.COLLECTING else Status.UNCALIBRATED
        }
        val n = current?.ks?.size ?: cal.ks.size
        return when {
            n >= 3 && (cv ?: 0.0) <= CalibrationHealth.K_CV_UNSTABLE && cal.bad == 0 -> Status.CONFIRMED
            n >= 1 -> Status.PRELIMINARY
            else -> Status.COLLECTING
        }
    }

    fun recordAccept(
        c: Context,
        unit: Int,
        sign: Int,
        k: Double,
        ks: List<Double>,
        source: String,
        note: String,
        holdRatio: Double? = null,
        dccMah: Double? = null,
        deltaPct: Int? = null,
    ) {
        val now = System.currentTimeMillis()
        val snap = CalSnapshot(
            ts = now, unit = unit, sign = sign, k = k, ks = ks,
            source = source, note = note, fingerprint = Build.FINGERPRINT,
        )
        val decision = Decision(
            ts = now, accepted = true, reason = note, k = k, unit = unit, sign = sign,
            source = source, holdRatio = holdRatio, dccMah = dccMah, deltaPct = deltaPct,
        )
        update(c) { o ->
            val history = historyList(o).toMutableList()
            o.optJSONObject("current")?.let { prev ->
                runCatching { CalSnapshot.fromJson(prev) }.getOrNull()?.let { history.add(it) }
            }
            o.put("history", JSONArray(history.takeLast(MAX_HISTORY).map { it.toJson() }))
            o.put("current", snap.toJson())
            o.put("lastSuccessTs", now)
            o.put("statusForced", "")
            o.put("recheckReason", "")
            appendDecision(o, decision)
        }
    }

    fun recordReject(
        c: Context,
        reason: String,
        source: String,
        holdRatio: Double? = null,
        dccMah: Double? = null,
        deltaPct: Int? = null,
        k: Double? = null,
        unit: Int? = null,
        sign: Int? = null,
    ) {
        val decision = Decision(
            ts = System.currentTimeMillis(),
            accepted = false,
            reason = reason,
            k = k,
            unit = unit,
            sign = sign,
            source = source,
            holdRatio = holdRatio,
            dccMah = dccMah,
            deltaPct = deltaPct,
        )
        update(c) { o -> appendDecision(o, decision) }
    }

    /** Откат к предыдущему рабочему снимку; журнал решений сохраняется. */
    fun rollback(c: Context): Boolean {
        val o = try {
            JSONObject(Cfg.p(c).getString(PREF, "{}") ?: "{}")
        } catch (_: Exception) {
            return false
        }
        val history = historyList(o)
        if (history.isEmpty()) return false
        val prev = history.last()
        val newHistory = history.dropLast(1)
        o.put("current", prev.toJson())
        o.put("history", JSONArray(newHistory.map { it.toJson() }))
        o.put("lastSuccessTs", prev.ts)
        o.put("statusForced", "")
        appendDecision(
            o,
            Decision(
                ts = System.currentTimeMillis(),
                accepted = true,
                reason = "откат к ×${"%.2f".format(prev.k)} (${prev.source})",
                k = prev.k,
                unit = prev.unit,
                sign = prev.sign,
                source = "rollback",
            ),
        )
        Cfg.p(c).edit().putString(PREF, o.toString()).apply()
        // Восстановить действующий chargeCal
        val cal = Charges.Cal(prev.unit, prev.sign, prev.ks.ifEmpty { listOf(prev.k) }, 0, prev.fingerprint.ifBlank { Build.FINGERPRINT })
        Cfg.p(c).edit().putString("chargeCal", cal.toJson().toString())
            .putString("lastCalNote", "откат: ${cal.text(Charges.isCcScaled(c, cal)).removePrefix("ток: ")}").apply()
        return true
    }

    fun markRecheckRequired(c: Context, reason: String) {
        update(c) { o ->
            o.put("statusForced", Status.RECHECK_REQUIRED.name)
            o.put("recheckReason", reason)
            o.put("statusReason", reason)
        }
    }

    fun toSyncMap(c: Context): Map<String, Any?> {
        val p = load(c)
        return mapOf(
            "algorithmVer" to p.algorithmVer,
            "status" to p.status.name,
            "statusLabel" to p.status.label,
            "confidence" to p.confidence.name,
            "accepted" to p.acceptedCount,
            "rejected" to p.rejectedCount,
            "lastSuccessTs" to (p.lastSuccessTs ?: 0L),
            "k" to (p.current?.k),
            "unit" to (p.current?.unit),
            "sign" to (p.current?.sign),
            "kCv" to p.kCv,
            "recheckReason" to p.recheckReason,
            "deviceKey" to p.deviceKey,
            "owner" to p.owner,
            "model" to p.model,
        )
    }

    private fun migrateFromChargesIfNeeded(c: Context) {
        val p = Cfg.p(c)
        if (p.contains(PREF) && !p.getString(PREF, "{}").isNullOrBlank() && p.getString(PREF, "{}") != "{}") return
        val cal = Charges.cal(c)
        if (!cal.known) return
        val snap = CalSnapshot(
            ts = System.currentTimeMillis(),
            unit = cal.unit, sign = cal.sign, k = cal.k, ks = cal.ks,
            source = "migrate", note = "импорт chargeCal при первом открытии Lab",
            fingerprint = cal.fp.ifBlank { Build.FINGERPRINT },
        )
        val o = JSONObject()
            .put("current", snap.toJson())
            .put("history", JSONArray())
            .put("decisions", JSONArray())
            .put("lastSuccessTs", snap.ts)
            .put("migrated", true)
        p.edit().putString(PREF, o.toString()).apply()
    }

    private fun update(c: Context, block: (JSONObject) -> Unit) {
        val o = try {
            JSONObject(Cfg.p(c).getString(PREF, "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        block(o)
        Cfg.p(c).edit().putString(PREF, o.toString()).apply()
    }

    private fun historyList(o: JSONObject): List<CalSnapshot> =
        o.optJSONArray("history")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                runCatching { CalSnapshot.fromJson(a.getJSONObject(i)) }.getOrNull()
            }
        }.orEmpty()

    private fun appendDecision(o: JSONObject, d: Decision) {
        val arr = o.optJSONArray("decisions") ?: JSONArray()
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }.toMutableList()
        list.add(d.toJson())
        while (list.size > MAX_DECISIONS) list.removeAt(0)
        o.put("decisions", JSONArray(list))
    }

    fun coefficientCv(ks: List<Double>): Double? {
        if (ks.size < 2) return null
        val m = ks.average()
        if (abs(m) < 1e-9) return null
        val varSum = ks.sumOf { val d = it - m; d * d }
        return sqrt(varSum / (ks.size - 1)) / abs(m)
    }
}
