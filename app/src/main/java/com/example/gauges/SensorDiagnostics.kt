package com.example.gauges

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import com.example.gauges.shared.Kind
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Диагностика датчиков батареи: сырые значения, нормализация, качество данных.
 * Не подставляет вымышленные числа — отсутствующее свойство помечается явно.
 */
object SensorDiagnostics {
    fun probe(c: Context): DeviceDiagnosticsSnapshot {
        val intent = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = c.getSystemService(BatteryManager::class.java)
        val cal = Charges.cal(c)
        val ccScaled = Charges.isCcScaled(c, cal)
        val cur = prop(bm, BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val avg = prop(bm, BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        val cc = prop(bm, BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val energyLong = try {
            bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER).takeIf { it != Long.MIN_VALUE }
        } catch (_: Exception) { null }
        val lvl = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = (intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
        val pct = if (lvl < 0) null else lvl * 100 / scale
        val temp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
        val mv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        val plug = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val st = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val cyc = (intent?.getIntExtra("android.os.extra.CYCLE_COUNT", -1) ?: -1).let { if (it <= 0) null else it }

        val sensors = buildList {
            add(SensorReading(
                id = "pct", title = "Уровень заряда",
                raw = pct?.let { "$it %" } ?: "нет",
                normalized = pct?.let { "$it %" },
                origin = DataOrigin.MEASURED,
                quality = if (pct != null) "OK" else "Нет данных",
            ))
            add(SensorReading(
                id = "temp", title = "Температура",
                raw = temp?.toString() ?: "нет",
                normalized = temp?.let { "%.1f °C".format(it / 10.0) },
                origin = DataOrigin.MEASURED,
                quality = when {
                    temp == null -> "Нет данных"
                    temp >= 410 -> "Жара"
                    temp < 0 -> "Холод"
                    else -> "OK"
                },
            ))
            add(SensorReading(
                id = "mv", title = "Напряжение",
                raw = mv?.toString() ?: "нет",
                normalized = mv?.let { "$it мВ" },
                origin = DataOrigin.MEASURED,
                quality = if (mv != null) "OK" else "Нет данных",
                detail = "Напряжение ячейки/пакета, не вход зарядного устройства",
            ))
            add(currentReading("CURRENT_NOW", "Ток сейчас", cur, cal, plug > 0, ccScaled))
            add(currentReading("CURRENT_AVERAGE", "Ток средний", avg, cal, plug > 0, ccScaled))
            add(SensorReading(
                id = "cc", title = "CHARGE_COUNTER",
                raw = cc?.toString() ?: "нет",
                normalized = cc?.let {
                    if (ccScaled) "${(it / 1000.0 * cal.k).roundToInt()} мАч (сырой ${it / 1000} × ${"%.2f".format(cal.k)})"
                    else "${it / 1000} мАч"
                },
                origin = if (ccScaled) DataOrigin.CALCULATED else DataOrigin.MEASURED,
                quality = when {
                    cc == null -> "Нет данных"
                    cc == 0 -> "Подозрительно (0)"
                    ccScaled -> "Занижен OEM · поправка ×${"%.2f".format(cal.k)}"
                    else -> "OK"
                },
                detail = "Кулонометрический счётчик Android (мкАч)",
            ))
            add(SensorReading(
                id = "energy", title = "ENERGY_COUNTER",
                raw = energyLong?.toString() ?: "нет",
                normalized = energyLong?.let { "${"%.3f".format(it / 1e9)} Вт·ч" },
                origin = DataOrigin.MEASURED,
                quality = if (energyLong != null && energyLong != 0L) "OK" else "Нет / не поддерживается",
                detail = "На многих Samsung недоступен",
            ))
            add(SensorReading(
                id = "status", title = "Состояние зарядки",
                raw = "plug=$plug st=$st",
                normalized = "${Charges.plugText(plug)} · ${statusText(st)}",
                origin = DataOrigin.MEASURED,
                quality = if (st == 4) "Удержание порога (st=4)" else "OK",
                detail = "st=4 на Samsung часто означает защиту 80/85%",
            ))
            add(SensorReading(
                id = "cyc", title = "Аппаратные циклы",
                raw = cyc?.toString() ?: "нет",
                normalized = cyc?.toString(),
                origin = DataOrigin.MEASURED,
                quality = if (cyc != null) "OK" else "Нет / Samsung отдаёт 0",
            ))
        }

        val caps = AnalyticsSync.capabilitiesFor(
            kind = Kind.PHONE,
            hasCurrent = cur != null || avg != null,
            hasCc = cc != null,
            hasEnergy = energyLong != null && energyLong != 0L,
            hasTemp = temp != null,
            hasMv = mv != null,
            hasCyc = cyc != null,
        )
        val sampleMode = when {
            CalibrationSession.load(c).active -> "Калибровочная сессия: разведка + контроль hold/Δ%/Δcc"
            plug > 0 -> "Зарядка: опрос тока ~5 с"
            Journal.on(c) -> "Экран + разведка: ток ~30 с; во сне — только события"
            else -> "Экономичный: события батареи/экрана без таймера во сне"
        }
        val since = System.currentTimeMillis() - 14L * 86_400_000L
        val samples = Reports.samplesSince(c, since)
        val charges = Reports.allCharges(c)
        val health = CalibrationHealth.analyze(
            samples = samples,
            charges = charges,
            cal = cal,
            androidFingerprint = Build.FINGERPRINT,
            designCapacityMah = Reports.designCapacityMah(c),
            model = Build.MODEL,
        )
        // Тик активной калибровочной сессии / мастера Lab
        val guided = GuidedCalibration.load(c)
        if (guided.step == GuidedCalibration.Step.COLLECT || guided.step == GuidedCalibration.Step.CONTROL) {
            GuidedCalibration.tick(c, pct, cc, st, cur, temp, mv)
        } else if (CalibrationSession.load(c).active) {
            CalibrationSession.tick(c, pct, cc, st, cur, dtMs = 2_000L)
        }
        val session = CalibrationSession.progress(c)
        return DeviceDiagnosticsSnapshot(
            capturedAt = System.currentTimeMillis(),
            deviceName = Cfg.name(c),
            model = Build.MODEL,
            androidRelease = Build.VERSION.RELEASE,
            appVersion = BuildConfig.VERSION_NAME,
            fingerprint = Build.FINGERPRINT,
            capabilities = caps,
            sensors = sensors,
            calibrationText = cal.text(ccScaled),
            lastCalibrationNote = Cfg.p(c).getString("lastCalNote", "") ?: "",
            sampleMode = sampleMode,
            lastSyncTs = Cfg.p(c).getLong("analyticsLastSync", 0L).takeIf { it > 0L },
            schemaVersion = AnalyticsSync.SCHEMA,
            health = health,
            session = session,
        )
    }

    private fun prop(bm: BatteryManager, id: Int): Int? =
        bm.getIntProperty(id).takeIf { it != Int.MIN_VALUE }

    private fun currentReading(
        id: String,
        title: String,
        raw: Int?,
        cal: Charges.Cal,
        charging: Boolean,
        ccScaled: Boolean = false,
    ): SensorReading {
        if (raw == null) {
            return SensorReading(id, title, "нет", null, DataOrigin.MEASURED, "Нет данных",
                "OEM не отдаёт свойство или значение Int.MIN_VALUE")
        }
        val unit = ChargeMath.inferUnit(cal.unit, abs(raw))
        val unitLabel = if (unit == 1000) "мкА" else "мА"
        val amps = Charges.amps(raw, cal, ccScaled)
        val quality = when {
            abs(raw) > 50_000_000 -> "Выброс"
            raw == 0 && charging -> "0 на ЗУ — возможен зависший датчик / порог"
            !cal.known -> "Нормализовано без своей калибровки"
            else -> "OK"
        }
        val factorSuffix = when {
            !cal.known -> ""
            ccScaled -> " · счётчик ×${"%.2f".format(cal.k)}"
            else -> " · ÷${"%.2f".format(cal.k)}"
        }
        return SensorReading(
            id = id, title = title,
            raw = "$raw ($unitLabel сырые)",
            normalized = "%+.3f А".format(amps) + factorSuffix,
            origin = if (cal.known) DataOrigin.CALCULATED else DataOrigin.ESTIMATED,
            quality = quality,
            detail = "Знак и единицы зависят от OEM; абсолютная калибровка без эталонного амперметра недоступна",
        )
    }

    private fun statusText(st: Int) = when (st) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "заряжается"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "разряд"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "не заряжается / порог"
        BatteryManager.BATTERY_STATUS_FULL -> "полный"
        else -> "неизвестно ($st)"
    }
}
