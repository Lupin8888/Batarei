package com.example.gauges

import android.content.Context

/**
 * Устарело (16.12.2026): per-viewer grant / invite больше не продуктовая модель.
 * Актуальная схема — [FamilyShare] (предустановленная семья + `/family/live`).
 * Методы оставлены no-op; UI их не вызывает.
 */
@Deprecated("Use FamilyShare /family/live membership; no client grant flow")
object FamilyAccess {
    fun grantRead(viewerUid: String, label: String = "") {
        // no-op: grants cancelled by product decision
    }

    fun revoke(viewerUid: String) {
        // no-op
    }

    fun enabled(c: Context): Boolean = false

    fun setEnabled(c: Context, on: Boolean) {
        // no-op — do not persist a grant UI flag
    }
}
