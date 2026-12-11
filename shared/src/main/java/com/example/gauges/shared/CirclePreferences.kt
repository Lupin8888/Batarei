package com.example.gauges.shared

import org.json.JSONArray
import org.json.JSONObject

/** Local display preferences. Watch preferences travel with WatchCfg. */
data class CirclePreferences(
    val priority: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val hideCar: Boolean = false,
) {
    fun isHidden(key: String, ren: Map<String, String>): Boolean =
        (hideCar && key.substringBefore('|') in listOf(Kind.CAR, Kind.FUEL)) ||
            hidden.any { Renames.canonKey(it, ren) == key }

    fun ordered(data: List<Gauge>, ren: Map<String, String>): List<Gauge> {
        val rank = priority.map { Renames.canonKey(it, ren) }.distinct().withIndex()
            .associate { (index, key) -> key to index }
        return data.sortedBy { rank[CircleSlots.key(it)] ?: Int.MAX_VALUE }
    }

    fun visible(data: List<Gauge>, ren: Map<String, String>): List<Gauge> =
        ordered(data, ren).filterNot { isHidden(CircleSlots.key(it), ren) }

    fun hiddenWithoutData(data: List<Gauge>, ren: Map<String, String>): List<String> {
        val available = data.mapTo(mutableSetOf(), CircleSlots::key)
        return hidden.map { Renames.canonKey(it, ren) }.distinct().filterNot { it in available }
    }

    fun setHidden(key: String, value: Boolean, ren: Map<String, String>): CirclePreferences {
        val others = hidden.filterNot { Renames.canonKey(it, ren) == key }.toSet()
        return copy(hidden = if (value) others + key else others)
    }

    fun withPriority(order: List<String>, ren: Map<String, String>): CirclePreferences =
        copy(priority = order + priority.map { Renames.canonKey(it, ren) }.distinct().filterNot { it in order })

    fun toJson(): JSONObject = JSONObject().put("priority", JSONArray(priority))
        .put("hidden", JSONArray(hidden.toList())).put("hideCar", hideCar)

    companion object {
        fun fromJson(json: JSONObject?): CirclePreferences {
            fun read(key: String): List<String> {
                val values = json?.optJSONArray(key) ?: return emptyList()
                return (0 until values.length()).mapNotNull { values.optString(it).takeIf(String::isNotEmpty) }
            }
            return CirclePreferences(read("priority"), read("hidden").toSet(), json?.optBoolean("hideCar") ?: false)
        }
    }
}

object CircleSlots {
    const val EMPTY = "-"

    fun key(g: Gauge) = g.kind + "|" + g.stableName

    fun set(slots: Map<Int, String>, index: Int, value: String?, ren: Map<String, String>): Map<Int, String> =
        slots.toMutableMap().apply {
            remove(index)
            if (value != null) {
                if (value != EMPTY) entries.removeAll { Renames.canonKey(it.value, ren) == value }
                put(index, value)
            }
        }

    fun swap(slots: Map<Int, String>, first: Int, second: Int, resolved: List<Gauge?>,
             prefs: CirclePreferences, ren: Map<String, String>): Map<Int, String> {
        if (first == second || first !in resolved.indices || second !in resolved.indices) return slots
        // A hidden or temporarily missing pin stays assigned to its original position.
        if (locked(slots[first], resolved[first], prefs, ren) || locked(slots[second], resolved[second], prefs, ren)) return slots
        val withoutPair = slots - first - second
        return set(set(withoutPair, first, resolved[second]?.let(::key) ?: EMPTY, ren),
            second, resolved[first]?.let(::key) ?: EMPTY, ren)
    }

    fun locked(pin: String?, gauge: Gauge?, prefs: CirclePreferences, ren: Map<String, String>): Boolean =
        pin != null && pin != EMPTY && Renames.canonKey(pin, ren).let {
            gauge == null || prefs.isHidden(it, ren)
        }

    fun resolve(slots: Map<Int, String>, count: Int, data: List<Gauge>, prefs: CirclePreferences,
                ren: Map<String, String>): List<Gauge?> {
        val pins = slots.mapValues { (_, value) -> Renames.canonKey(value, ren) }
        val visible = prefs.visible(data, ren)
        val byKey = visible.associateBy(::key)
        val used = pins.values.toSet()
        val pool = visible.filterNot { key(it) in used }.iterator()
        return List(count) { index ->
            val pin = pins[index]
            if (pin == null || prefs.isHidden(pin, ren)) {
                if (pool.hasNext()) pool.next() else null
            } else byKey[pin]
        }
    }
}
