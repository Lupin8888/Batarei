package com.example.gauges

import android.content.Context
import android.os.Build

/**
 * Паспортная ёмкость модели — для оценки SoH, не измерение АКБ.
 * Неверное значение (например Fold=4000 вместо ~4400) даёт SoH >100% как артефакт.
 */
object DevicePassport {
    /** Подсказка по модели; null = не угадывать. */
    fun suggestMah(model: String = Build.MODEL): Int? {
        val m = model.lowercase()
        return when {
            "fold" in m || "sm-f9" in m || "sm-f8" in m || "zf" in m ||
                "f946" in m || "f956" in m || "f936" in m -> 4400
            "s23" in m || "sm-s91" in m || "sm-s71" in m -> 5000
            "s24" in m || "sm-s92" in m -> 5000
            else -> null
        }
    }

    /**
     * Если паспорт не задан — подставить подсказку.
     * Известный баг: Fold/ZF8 с 4000 мАч → SoH >120%; мигрируем на 4400.
     */
    fun ensureDesignCapacity(c: Context): Int? {
        val guess = suggestMah(Cfg.sourceName(c).ifBlank { Build.MODEL })
            ?: suggestMah(Build.MODEL)
        val current = Reports.designCapacityMah(c)
        if (guess == 4400 && current == 4000) {
            Reports.setDesignCapacityMah(c, 4400)
            return 4400
        }
        if (current != null) return current
        if (guess == null) return null
        Reports.setDesignCapacityMah(c, guess)
        return guess
    }

    fun sohQuality(sohPct: Double?): String = when {
        sohPct == null -> "missing"
        sohPct > 105.0 || sohPct < 50.0 -> "unreliable"
        else -> "ok"
    }
}
