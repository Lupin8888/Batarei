package com.example.gauges

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.glance.action.ActionParameters
import com.example.gauges.shared.CircleSlots
import com.example.gauges.shared.Kind
import com.example.gauges.shared.tempText
import kotlinx.coroutines.launch

/** Окно выбора устройства для одного круга виджета (касание по кругу или по «+»). */
class PickActivity : ComponentActivity() {
    companion object {
        val KEY_WIDGET = ActionParameters.Key<Int>("widget")
        val KEY_SLOT = ActionParameters.Key<Int>("slot")
        val KEY_COUNT = ActionParameters.Key<Int>("circleCount")
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val wid = intent.getIntExtra(KEY_WIDGET.name, -1)
        val slot = intent.getIntExtra(KEY_SLOT.name, -1)
        if (wid < 0 || slot < 0) { finish(); return }
        val rows = Store.load(this)
        val prefs = PhoneCirclePrefs.get(this)
        val ren = Cloud.renamedLocal(this)
        val data = prefs.visible(rows, ren)
        val count = intent.getIntExtra(KEY_COUNT.name, slot + 1).coerceAtLeast(slot + 1)
        val pins = Slots.get(this, wid)
        val resolved = CircleSlots.resolve(pins, count, rows, prefs, ren)
        val current = resolved[slot]
        val pinned = pins[slot]

        setContent {
            // Give a cold Glance session time to start while the user chooses a destination.
            LaunchedEffect(wid) { updateCircleWidget(applicationContext, wid) }
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(shape = MaterialTheme.shapes.extraLarge) {
                    val scope = rememberCoroutineScope()
                    var swapping by remember { mutableStateOf(false) }
                    val destinations = resolved.indices.filter { it != slot && !CircleSlots.locked(pins[it], resolved[it], prefs, ren) }
                    val canSwap = current != null && !CircleSlots.locked(pinned, current, prefs, ren) && destinations.isNotEmpty()
                    fun commit(edit: () -> Unit) {
                        edit()
                        scope.launch { updateCircleWidget(applicationContext, wid); finish() }
                    }
                    fun pick(v: String?) = commit { Slots.set(this@PickActivity, wid, slot, v) }
                    Column(Modifier.padding(vertical = 16.dp).widthIn(min = 280.dp).verticalScroll(rememberScrollState())) {
                        Text("Круг ${slot + 1}", style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                        Text(if (current == null) "Сейчас: пусто" else "Сейчас: ${current.name}",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 24.dp))
                        Spacer(Modifier.height(8.dp))
                        if (swapping) {
                            Text("Куда переместить круг?", modifier = Modifier.padding(horizontal = 24.dp))
                            destinations.forEach { target ->
                                ListItem(
                                    headlineContent = { Text("Круг ${target + 1} · ${resolved[target]?.name ?: "пусто"}") },
                                    modifier = Modifier.clickable {
                                        commit {
                                            Slots.save(this@PickActivity, wid,
                                                CircleSlots.swap(pins, slot, target, resolved, prefs, ren))
                                        }
                                    },
                                )
                            }
                            TextButton({ swapping = false }) { Text("Назад к выбору устройства") }
                            return@Column
                        }
                        if (canSwap) TextButton({ swapping = true }, Modifier.padding(horizontal = 12.dp)) {
                            Text("Поменять местами")
                        }
                        val ownData = data.filterNot { FamilyShare.isForeignFamilyRow(it) }
                        val familyData = data.filter { FamilyShare.isForeignFamilyRow(it) }
                        val showSections = familyData.isNotEmpty()
                        if (showSections) {
                            Text(
                                "Мои устройства",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                            )
                        }
                        ownData.forEach { g ->
                            DevicePickItem(g, current) { pick(Slots.key(g)) }
                        }
                        if (showSections) {
                            HorizontalDivider(Modifier.padding(vertical = 4.dp))
                            Text(
                                "Семья",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                            )
                            familyData.forEach { g ->
                                DevicePickItem(g, current) { pick(Slots.key(g)) }
                            }
                        }
                        HorizontalDivider()
                        if (pinned != null) TextButton({ pick(null) }, Modifier.padding(horizontal = 12.dp)) {
                            Text("Автоматически (по порядку)")
                        }
                        if (current != null) TextButton({ pick(Slots.EMPTY) }, Modifier.padding(horizontal = 12.dp)) {
                            Text("Оставить пустым")
                        }
                        TextButton({
                            startActivity(Intent(this@PickActivity, WidgetSettingsActivity::class.java)
                                .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, wid).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            finish()
                        }, Modifier.padding(horizontal = 12.dp)) { Text("Настройки виджета") }
                        TextButton({
                            startActivity(Intent(this@PickActivity, DevicesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            finish()
                        }, Modifier.padding(horizontal = 12.dp)) { Text("Порядок и видимость устройств") }
                        TextButton({
                            startActivity(Intent(this@PickActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            finish()
                        }, Modifier.padding(horizontal = 12.dp)) { Text("Настройки приложения") }
                    }
                }
            }
        }
    }

    @Composable
    private fun DevicePickItem(
        g: com.example.gauges.shared.Gauge,
        current: com.example.gauges.shared.Gauge?,
        onClick: () -> Unit,
    ) {
        val here = current != null && Slots.key(current) == Slots.key(g)
        val kind = when (g.kind) {
            Kind.WATCH -> "часы"; Kind.CAR -> "заряд машины"; Kind.FUEL -> "топливо"
            Kind.BT -> "Bluetooth"; else -> "телефон"
        }
        ListItem(
            headlineContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    OwnerBadgePill(g)
                    Text(g.name + if (here) "  ✓" else "")
                }
            },
            supportingContent = { Text(listOf(kind, tempText(g.temp)).filter { it.isNotEmpty() }.joinToString(" · ")) },
            trailingContent = { Text("${g.pct}%") },
            modifier = Modifier.clickable(onClick = onClick),
        )
    }
}
