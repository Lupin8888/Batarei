package com.example.gauges.shared

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject

/** Один индикатор: устройство, машина, топливо или Bluetooth-гаджет. */
data class Gauge(
    val name: String,
    val kind: String,
    val pct: Int,
    val temp: Double? = null,      // °C, null — устройство не отдаёт
    val charging: Boolean = false,
    val ts: Long = 0L,             // когда получены данные
    val note: String = "",
    val form: String = "",        // форма корпуса: "fold" — складной, "tab" — планшет; пусто — обычный
    val owner: String = "",       // ключ владельца
    val badge: String = "",       // значок владельца: «Н», «Н2»…
    val badgeColor: Int = 0,      // цвет значка
    val sourceName: String = "",  // неизменяемое имя записи для закреплённых мест
) {
    val stableName get() = sourceName.ifEmpty { name }

    fun toJson(): JSONObject = JSONObject().put("n", name).put("k", kind).put("p", pct)
        .put("c", charging).put("ts", ts).put("note", note)
        .put("f", form).put("o", owner).put("b", badge).put("bc", badgeColor)
        .apply {
            temp?.let { put("t", it) }
            if (sourceName.isNotEmpty()) put("sn", sourceName)
        }

    companion object {
        fun fromJson(o: JSONObject) = Gauge(
            o.getString("n"), o.optString("k", Kind.PHONE), o.optInt("p"),
            if (o.has("t")) o.getDouble("t") else null,
            o.optBoolean("c"), o.optLong("ts"), o.optString("note"),
            o.optString("f"), o.optString("o"), o.optString("b"), o.optInt("bc"), o.optString("sn"),
        )
    }
}

object Kind {
    const val PHONE = "phone"; const val WATCH = "watch"; const val CAR = "car"
    const val FUEL = "fuel"; const val BT = "bt"
    val order = listOf(PHONE, WATCH, CAR, FUEL, BT)
}

fun List<Gauge>.toJsonString(): String = JSONArray().also { a -> forEach { a.put(it.toJson()) } }.toString()
fun gaugesFromJson(s: String?): List<Gauge> = try {
    val a = JSONArray(s ?: "[]"); (0 until a.length()).map { Gauge.fromJson(a.getJSONObject(it)) }
} catch (e: Exception) { emptyList() }

/** Пути Data Layer между телефоном и часами. */
object Paths {
    const val WATCH = "/gauges/watch"   // часы → телефон: заряд и температура часов
    const val ROWS = "/gauges/rows"     // телефон → часы: все индикаторы
    const val WCFG = "/gauges/wcfg"     // телефон → часы: настройка экрана часов
    const val WCFG_BACK = "/gauges/watchcfg"   // часы → телефон: настройка, изменённая на часах (подпадает под фильтр /gauges/watch)
}

/** Цвета: красный до 15 %, жёлтый до 30 %, дальше зелёный. */
object Palette {
    const val RED = 0xFFE5484D.toInt()
    const val YELLOW = 0xFFF5C524.toInt()
    const val GREEN = 0xFF30A46C.toInt()
    const val TRACK = 0xFF2A303B.toInt()
    const val TEXT_DIM = 0xFFA0A8B5.toInt()
    fun forPct(p: Int) = when { p <= 15 -> RED; p <= 30 -> YELLOW; else -> GREEN }
    const val ICE = 0xFF7CC4FA.toInt()    // холодно: ниже 10 °C
    const val BLUE = 0xFF3B82F6.toInt()   // мороз: ниже 0 °C
    /** Температура батареи (0.40, вариант А): жара — жёлтый с 38 °C, красный с 41 °C; холод — голубой ниже 10 °C, синий ниже 0 °C. */
    fun forTemp(t: Double) = when { t >= 41 -> RED; t >= 38 -> YELLOW; t < 0 -> BLUE; t < 10 -> ICE; else -> TEXT_DIM }
    /** 20 отрезков по 5 %, чтобы дуга комплекции меняла цвет ровно на 15 % и 30 %. */
    val ramp: IntArray = IntArray(20) { i -> forPct(i * 5 + 1) }
}

fun Gauge.icon(): Int = when (kind) {
    Kind.WATCH -> R.drawable.ic_g_watch
    Kind.CAR -> R.drawable.ic_g_car
    Kind.FUEL -> R.drawable.ic_g_fuel
    Kind.BT -> R.drawable.ic_g_headset
    else -> when (form) { Form.FOLD -> R.drawable.ic_g_fold; Form.TAB -> R.drawable.ic_g_tablet; else -> R.drawable.ic_g_phone }
}

object Form {
    const val FOLD = "fold"
    const val TAB = "tab"        // планшет
    const val PHONE = "phone"    // выбрано вручную «обычный телефон» (в данных устройства пишется как "")
    /** Samsung Z Fold — SM-F9xx; Galaxy Tab — SM-X…, SM-T…, SM-P…; у других — по слову в названии модели. */
    fun detect(model: String) = when {
        Regex("SM-F9\\d", RegexOption.IGNORE_CASE).containsMatchIn(model) || model.contains("Fold", true) -> FOLD
        Regex("SM-[XTP]\\d", RegexOption.IGNORE_CASE).containsMatchIn(model) || model.contains("Tab", true) ||
            model.contains("Pad", true) -> TAB
        else -> ""
    }
}

/** Владелец устройства: имя, буква, цвет. */
data class Owner(val key: String, val name: String, val letter: String, val color: Int)

object Owners {
    /** Цвета владельцев (различимы на тёмном фоне). */
    val palette = intArrayOf(0xFF378ADD.toInt(), 0xFFD4537E.toInt(), 0xFF1D9E75.toInt(), 0xFFEF9F27.toInt(),
        0xFF7F77DD.toInt(), 0xFFD85A30.toInt(), 0xFF5DCAA5.toInt(), 0xFF888780.toInt())
    fun key(name: String) = name.trim().lowercase().replace(Regex("[.#$\\[\\]/\\s]+"), "_")

    /**
     * Короткий значок владельца (1–2 символа):
     * «Ник» → «Н», «Катя» → «К», «Ольга» → «О», «НВ» → «НВ», «Николай Васильевич» → «НВ».
     */
    fun letter(name: String): String {
        val t = name.trim()
        if (t.isEmpty()) return "?"
        val parts = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            return parts[0].first().uppercaseChar().toString() + parts[1].first().uppercaseChar().toString()
        }
        if (t.length <= 2) return t.uppercase()
        return t.first().uppercaseChar().toString()
    }

    fun fallbackColor(key: String): Int =
        palette[(key.hashCode() and 0x7fffffff) % palette.size]

    /**
     * Проставляет значки: буква/код владельца; номер добавляется, только если у одного владельца
     * несколько устройств одного типа и формы (два одинаковых S23 → «К1», «К2»).
     * Для чужих устройств семьи, чьих владельцев нет в локальном справочнике, сохраняет переданные
     * badge/badgeColor или вычисляет их по полю owner.
     */
    /**
     * Цвет значка чужого владельца. Источник — badgeColor, который его приложение
     * уже публикует в family live после выбора в настройках. Время телеметрии не участвует.
     * Store хранит уже окрашенные строки: badgeColor там равен показанному цвету,
     * а не последней публикации устройства. Сравнивать нужно с lastPublished.
     * Повторная публикация старого цвета с новым ts показанный цвет не меняет.
     */
    fun markingColor(
        owner: String,
        rows: List<Gauge>,
        lastPublished: Map<String, Int>,
        shownColor: Int,
    ): Int {
        val foreign = rows.filter { it.owner == owner && it.stableName.startsWith("f/") && it.badgeColor != 0 }
        if (foreign.isEmpty()) return shownColor
        val colors = foreign.map { it.badgeColor }.distinct()
        if (colors.size == 1) return colors.single()
        val changed = foreign.mapNotNull { row ->
            val before = lastPublished[row.stableName] ?: return@mapNotNull null
            row.badgeColor.takeIf { before != 0 && before != row.badgeColor }
        }.distinct()
        if (changed.size == 1) return changed.single()
        return shownColor
    }

    fun applyBadges(
        rows: List<Gauge>,
        owners: Map<String, Owner>,
        authoritativeOwner: String = "",
    ): List<Gauge> {
        val resolvedOwners = owners.toMutableMap()
        for (g in rows) {
            if (g.owner.isEmpty() || g.owner in resolvedOwners) continue
            val ltr = g.badge.ifBlank { letter(g.owner) }
            val published = rows.filter { it.owner == g.owner && it.stableName.startsWith("f/") && it.badgeColor != 0 }
                .map { it.badgeColor }.distinct()
            val col = published.singleOrNull()
                ?: rows.firstOrNull { it.owner == g.owner && it.badgeColor != 0 }?.badgeColor
                ?: fallbackColor(g.owner)
            resolvedOwners[g.owner] = Owner(g.owner, g.owner, ltr, col)
        }
        for ((owner, current) in resolvedOwners.toMap()) {
            if (authoritativeOwner.isNotEmpty() && owner == authoritativeOwner) continue
            val published = rows.filter { it.owner == owner && it.stableName.startsWith("f/") && it.badgeColor != 0 }
                .map { it.badgeColor }.distinct()
            val col = published.singleOrNull() ?: continue
            if (col != current.color) resolvedOwners[owner] = current.copy(color = col)
        }
        val withOwner = rows.filter { it.owner.isNotEmpty() && resolvedOwners.containsKey(it.owner) }
        val groups = withOwner.groupBy { Triple(it.owner, it.kind, it.form) }
        return rows.map { g ->
            val o = resolvedOwners[g.owner] ?: return@map if (g.badge.isNotEmpty()) {
                g.copy(badgeColor = if (g.badgeColor != 0) g.badgeColor else fallbackColor(g.badge))
            } else {
                g.copy(badge = "", badgeColor = 0)
            }
            val grp = groups[Triple(g.owner, g.kind, g.form)].orEmpty().sortedBy { it.stableName }
            val idx = if (grp.size > 1) (grp.indexOfFirst { it.stableName == g.stableName } + 1).toString() else ""
            g.copy(badge = o.letter + idx, badgeColor = o.color)
        }
    }
}

/** Ключ записи в Firebase по названию устройства. */
fun fbKey(n: String) = n.replace(Regex("[.#$\\[\\]/]"), "_")

/**
 * Переименования устройств: старый ключ → новое название (в базе /renamed).
 * Записи со старыми названиями удаляются, а закреплённые места на виджетах и часах
 * по старому названию сами переходят на новое.
 */
object Renames {
    fun canon(name: String, ren: Map<String, String>): String {
        var n = name; var i = 0
        while (i++ < 10) n = ren[fbKey(n)]?.takeIf { it != n } ?: break
        return n
    }
    /** Ключ места "kind|name" → с актуальным названием. */
    fun canonKey(k: String, ren: Map<String, String>): String {
        val i = k.indexOf('|'); if (i < 0 || ren.isEmpty()) return k
        return k.substring(0, i + 1) + canon(k.substring(i + 1), ren)
    }
    fun toJson(m: Map<String, String>): String = JSONObject().also { o -> m.forEach { (k, v) -> o.put(k, v) } }.toString()
    fun fromJson(s: String?): Map<String, String> = try {
        val o = JSONObject(s ?: "{}"); o.keys().asSequence().associateWith { o.getString(it) }
    } catch (e: Exception) { emptyMap() }
}

fun tempText(t: Double?): String = t?.let { "%.0f°".format(it) } ?: ""

/** «5 мин», «3 ч», «2 дн» — возраст данных; пусто, если свежее 20 минут. */
fun ageText(ts: Long, now: Long = System.currentTimeMillis()): String {
    if (ts <= 0) return ""
    val m = (now - ts) / 60_000
    return when { m < 20 -> ""; m < 60 -> "$m мин"; m < 48 * 60 -> "${m / 60} ч"; else -> "${m / 1440} дн" }
}

data class BattState(val pct: Int, val temp: Double?, val charging: Boolean)

object Battery {
    fun read(c: Context): BattState {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return BattState(0, null, false)
        return fromIntent(i)
    }

    /** Разбор системного события ACTION_BATTERY_CHANGED. */
    fun fromIntent(i: Intent): BattState {
        val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)  // десятые доли °C
        return BattState(
            lvl * 100 / scale,
            if (t == Int.MIN_VALUE) null else t / 10.0,
            st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL,
        )
    }
}
