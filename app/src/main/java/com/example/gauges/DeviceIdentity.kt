package com.example.gauges

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.example.gauges.shared.fbKey
import java.util.UUID

/**
 * Устойчивый идентификатор устройства для аналитики.
 *
 * Исследование deviceKey (ТЗ §3):
 * - Старый ключ = fbKey(Cfg.sourceName) (= prefs "name" / Build.MODEL).
 *   Ломается при переименовании источника, часто совпадает у одинаковых моделей,
 *   после переустановки имя снова MODEL → коллизия / «новое» устройство.
 * - Стабильный id = ANDROID_ID (или UUID при его отсутствии), хранится в prefs.
 *   Переименование отображаемого имени не меняет ключ Firebase.
 * - Прежние ключи сохраняются в aliases[], чтобы читать историю под старым путём
 *   и постепенно мигрировать записи (без потери сводок).
 */
object DeviceIdentity {
    private const val PREF_STABLE = "analyticsDeviceId"
    private const val PREF_ALIASES = "analyticsDeviceKeyAliases"

    /** Стабильный ключ узла `/analytics/devices/{id}`. */
    fun stableId(c: Context): String {
        val p = Cfg.p(c)
        val existing = p.getString(PREF_STABLE, null)?.takeIf { it.isNotBlank() }
        if (existing != null) return existing
        val androidId = runCatching {
            Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()?.takeIf { it.isNotBlank() && it != "9774d56d682e549c" }
        val raw = androidId ?: ("uuid-" + UUID.randomUUID().toString())
        val id = fbKey("id_$raw")
        p.edit().putString(PREF_STABLE, id).apply()
        rememberAlias(c, legacyKey(c))
        return id
    }

    /** Исторический ключ по отображаемому имени — только как alias. */
    fun legacyKey(c: Context): String = fbKey(Cfg.sourceName(c))

    fun rememberAlias(c: Context, alias: String) {
        if (alias.isBlank()) return
        val p = Cfg.p(c)
        val cur = aliases(c).toMutableSet()
        if (cur.add(alias)) {
            p.edit().putStringSet(PREF_ALIASES, cur).apply()
        }
    }

    fun aliases(c: Context): Set<String> =
        Cfg.p(c).getStringSet(PREF_ALIASES, emptySet())?.filter { it.isNotBlank() }?.toSet().orEmpty()

    fun fingerprint(c: Context): String =
        listOf(Build.MANUFACTURER, Build.MODEL, Build.DEVICE, Build.VERSION.RELEASE)
            .joinToString("|") { it.replace('|', '/') }
}
