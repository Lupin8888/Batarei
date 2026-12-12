package com.example.gauges

import android.content.Context
import com.google.firebase.database.ServerValue

/**
 * Добровольный семейный доступ к аналитике (ТЗ §3).
 * Личные `/s/{uid}/…` не объединяются автоматически.
 * Владелец выдаёт grant на чтение другому Firebase uid; отзыв удаляет узел.
 */
object FamilyAccess {
    private const val PATH = "analytics/family/grants"

    fun grantRead(viewerUid: String, label: String = "") {
        if (!Cloud.active() || viewerUid.isBlank()) return
        val payload = mapOf(
            "read" to true,
            "write" to false,
            "label" to label,
            "grantedAt" to ServerValue.TIMESTAMP,
        )
        runCatching {
            Cloud.root()?.child(PATH)?.child(viewerUid)?.setValue(payload)
        }
    }

    fun revoke(viewerUid: String) {
        if (!Cloud.active() || viewerUid.isBlank()) return
        runCatching {
            Cloud.root()?.child(PATH)?.child(viewerUid)?.removeValue()
        }
    }

    fun enabled(c: Context): Boolean =
        Cfg.p(c).getBoolean("familyShareEnabled", false)

    fun setEnabled(c: Context, on: Boolean) {
        Cfg.p(c).edit().putBoolean("familyShareEnabled", on).apply()
    }
}
