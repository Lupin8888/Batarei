package com.example.gauges

import android.content.Context
import android.os.Build

/**
 * Паспортная ёмкость модели — для оценки SoH, не измерение АКБ.
 * Неверное значение (например Fold=4000/4400 вместо 5000 или Tab S7+=7040 вместо 10090) искажает SoH.
 */
object DevicePassport {
    /** Подсказка по модели; null = не угадывать. */
    fun suggestMah(model: String = Build.MODEL): Int? {
        val m = model.lowercase()
        return when {
            "f976" in m || "zf8" in m || "fold8" in m || "fold 8" in m -> 5000
            "t975" in m || "t970" in m || "t976" in m || "tab s7+" in m || "планшет" in m -> 10090
            "fold" in m || "sm-f9" in m || "sm-f8" in m || "zf" in m ||
                "f946" in m || "f956" in m || "f936" in m -> 4400
            "s23" in m || "sm-s91" in m || "sm-s71" in m -> 5000
            "s24" in m || "sm-s92" in m -> 5000
            "a566" in m || "sm-a56" in m || "galaxy a56" in m -> 5000
            else -> null
        }
    }

    /**
     * Если паспорт не задан или содержит устаревшую ошибку — подставить/мигрировать подсказку.
     */
    fun ensureDesignCapacity(c: Context): Int? {
        val guess = suggestMah(Cfg.sourceName(c).ifBlank { Build.MODEL })
            ?: suggestMah(Build.MODEL)
        val current = Reports.designCapacityMah(c)
        if (guess == 4400 && current == 4000) {
            Reports.setDesignCapacityMah(c, 4400)
            return 4400
        }
        if (guess == 5000 && (current == 4000 || current == 4400)) {
            Reports.setDesignCapacityMah(c, 5000)
            return 5000
        }
        if (guess == 10090 && current == 7040) {
            Reports.setDesignCapacityMah(c, 10090)
            return 10090
        }
        if (current != null) return current
        if (guess == null) return null
        Reports.setDesignCapacityMah(c, guess)
        return guess
    }

    /**
     * Признак заниженного системного CHARGE_COUNTER (например SM-T975 с k≈2.43 при паспорте 10090 мАч):
     * реальный ток корректен, а ΔCHARGE_COUNTER нужно умножать на k, не деля ток на k.
     */
    fun isScaledChargeCounter(calKnown: Boolean, calK: Double, designCapacityMah: Int?): Boolean =
        calKnown && calK >= 1.8 && (designCapacityMah ?: 0) >= 8000

    fun sohQuality(sohPct: Double?): String = when {
        sohPct == null -> "missing"
        sohPct > 105.0 || sohPct < 50.0 -> "unreliable"
        else -> "ok"
    }
}
