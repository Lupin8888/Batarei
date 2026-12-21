package com.example.gauges

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.gauges.shared.*
import org.json.JSONObject

@Composable
internal fun OwnerBadgePill(g: Gauge) {
    if (g.badge.isEmpty()) return
    val bg = if (g.badgeColor != 0) Color(g.badgeColor) else Color(Owners.fallbackColor(g.badge))
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(g.badge, color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

internal fun ownershipTag(g: Gauge): String = when {
    g.kind == Kind.CAR || g.kind == Kind.FUEL -> ""
    FamilyShare.isForeignFamilyRow(g) -> "Семья"
    else -> "Мои"
}

internal fun deviceKindLabel(kind: String): String = when (kind) {
    Kind.WATCH -> "часы"
    Kind.CAR -> "заряд машины"
    Kind.FUEL -> "топливо"
    Kind.BT -> "Bluetooth"
    else -> "телефон"
}

object PhoneCirclePrefs {
    const val KEY = "circlePresentation"

    fun get(c: Context): CirclePreferences = CirclePreferences.fromJson(
        runCatching { JSONObject(Cfg.p(c).getString(KEY, "{}") ?: "{}") }.getOrNull())

    fun save(c: Context, prefs: CirclePreferences) =
        Cfg.p(c).edit().putString(KEY, prefs.toJson().toString()).apply()

    fun visible(c: Context, rows: List<Gauge> = Store.load(c)): List<Gauge> =
        get(c).visible(rows, Cloud.renamedLocal(c))
}

@Composable
fun CircleOrder(
    data: List<Gauge>,
    prefs: CirclePreferences,
    ren: Map<String, String>,
    subtitle: String,
    onChange: (CirclePreferences) -> Unit,
) {
    val ordered = prefs.ordered(data, ren)
    val byKey = ordered.associateBy(CircleSlots::key)
    val keys = byKey.keys.toList()
    val active = keys.filterNot { prefs.isHidden(it, ren) }
    Text("Порядок и видимость", style = MaterialTheme.typography.titleMedium)
    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ListItem(
        headlineContent = { Text("Geely") },
        supportingContent = { Text("Заряд и топливо") },
        trailingContent = { Switch(!prefs.hideCar, { onChange(prefs.copy(hideCar = !it)) },
            Modifier.semantics { contentDescription = "Показывать заряд и топливо Geely" }) },
    )
    for (key in keys) {
        val g = byKey.getValue(key)
        val index = active.indexOf(key)
        fun move(step: Int) {
            val target = active.getOrNull(index + step) ?: return
            val reordered = keys.toMutableList()
            val from = keys.indexOf(key)
            val to = keys.indexOf(target)
            reordered[from] = target
            reordered[to] = key
            onChange(prefs.withPriority(reordered, ren))
        }
        ListItem(
            headlineContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OwnerBadgePill(g)
                    Text(g.name)
                }
            },
            supportingContent = {
                val base = when (g.kind) {
                    Kind.CAR -> "Заряд Geely"
                    Kind.FUEL -> "Топливо Geely"
                    else -> listOf(
                        ownershipTag(g),
                        if (index < 0) "Скрыто" else "",
                    ).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }
                }
                base?.let { Text(it) }
            },
            trailingContent = {
                Row {
                    IconButton({ move(-1) }, enabled = index > 0,
                        modifier = Modifier.semantics { contentDescription = "Поднять ${g.name} в порядке кругов" }) { Text("↑") }
                    IconButton({ move(1) }, enabled = index in 0 until active.lastIndex,
                        modifier = Modifier.semantics { contentDescription = "Опустить ${g.name} в порядке кругов" }) { Text("↓") }
                    if (g.kind != Kind.CAR && g.kind != Kind.FUEL) {
                        Switch(index >= 0, { onChange(prefs.setHidden(key, !it, ren)) },
                            Modifier.semantics { contentDescription = "Показывать ${g.name}" })
                    } else Spacer(Modifier.width(52.dp))   // место переключателя: стрелки в одном столбце со строками выше
                }
            },
        )
    }
    for (key in prefs.hiddenWithoutData(ordered, ren)) {
        val name = key.substringAfter('|')
        ListItem(
            headlineContent = { Text(name) },
            supportingContent = { Text("Скрыто · пока нет данных") },
            trailingContent = { Switch(false, { onChange(prefs.setHidden(key, false, ren)) },
                Modifier.semantics { contentDescription = "Показывать $name" }) },
        )
    }
    if (prefs.priority.isNotEmpty()) {
        TextButton({ onChange(prefs.copy(priority = emptyList())) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("Восстановить порядок по умолчанию")
        }
    }
}
