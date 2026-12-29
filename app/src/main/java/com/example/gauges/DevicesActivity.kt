package com.example.gauges

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.gauges.shared.*
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Раздел «Устройства»: этот телефон (версия, обновления), часы, подключённые к нему (версия приложения на часах,
 * разрешение на обновления, отправка новой версии), Bluetooth-гаджеты и все устройства в системе.
 */
class DevicesActivity : ComponentActivity() {
    companion object {
        const val EXTRA_SHOW_ORDER = "show_order"
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    @Composable
    private fun Screen() {
        val c = this
        var tick by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (true) { delay(2_000); tick++ } }
        var nodes by remember { mutableStateOf<List<Node>?>(null) }
        LaunchedEffect(tick / 5) {   // список часов — раз в 10 с
            nodes = try { Wearable.getNodeClient(c).connectedNodes.await() } catch (e: Exception) { emptyList() }
        }
        val rows = observeDeviceRows()
        val p = Cfg.p(c)
        val scope = rememberCoroutineScope()
        var circles by remember { mutableStateOf(PhoneCirclePrefs.get(c)) }
        var phoneMsg by remember { mutableStateOf("") }
        var watchMsg by remember { mutableStateOf("") }
        var renameTarget by remember { mutableStateOf<Gauge?>(null) }
        var renameStatus by remember { mutableStateOf("") }
        var renameJob by remember { mutableStateOf<Job?>(null) }

        renameTarget?.let { target ->
            var draft by remember(target) { mutableStateOf(target.name) }
            val name = draft.trim()
            val valid = DeviceNames.valid(name)
            AlertDialog(
                onDismissRequest = { renameTarget = null },
                title = { Text("Переименовать устройство") },
                text = {
                    OutlinedTextField(draft, { draft = it }, label = { Text("Название в «Батареях»") },
                        singleLine = true, isError = draft.isNotEmpty() && !valid,
                        supportingText = { Text("${name.length} / ${DeviceNames.MAX_LENGTH}") })
                },
                confirmButton = {
                    TextButton(enabled = valid && name != target.name, onClick = {
                        renameTarget = null
                        renameStatus = "Синхронизация имени «$name»…"
                        renameJob?.cancel()
                        renameJob = scope.launch {
                            try {
                                Cloud.rename(target, name)
                                renameStatus = "Имя «$name» сохранено"
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                renameStatus = "Не удалось сохранить имя. Попробуйте ещё раз."
                            }
                        }
                    }) { Text("Сохранить") }
                },
                dismissButton = { TextButton({ renameTarget = null }) { Text("Отмена") } },
            )
        }

        Column(Modifier.padding(20.dp).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton({ finish() }, contentPadding = PaddingValues(0.dp)) { Text("‹ Назад") }
            Text("Устройства", style = MaterialTheme.typography.titleLarge)

            var showOrder by remember { mutableStateOf(intent.getBooleanExtra(EXTRA_SHOW_ORDER, false)) }
            OutlinedButton({ showOrder = !showOrder }, Modifier.fillMaxWidth()) {
                Text(if (showOrder) "Свернуть порядок и видимость" else "Порядок и видимость устройств")
            }
            if (showOrder) CircleOrder(rows, circles, Cloud.renamedLocal(c),
                "На этом телефоне или планшете: ↑ — раньше, ↓ — дальше вправо или на следующий ряд. Закреплённые места виджета имеют приоритет.",
            ) {
                PhoneCirclePrefs.save(c, it)
                circles = it
                scope.launch { updateAllWidgets(c) }
            }

            // ── этот телефон ──
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Этот телефон · ${Cfg.name(c)}", style = MaterialTheme.typography.titleMedium)
                    Text("Батареи ${BuildConfig.VERSION_NAME} · ${formName(Cfg.form(c))} · ${android.os.Build.MODEL}",
                        style = MaterialTheme.typography.bodySmall)
                    val up = remember(tick) { Updater.pending(c) }
                    if (up != null) {
                        Text("Доступна версия ${up.name}", color = MaterialTheme.colorScheme.primary)
                        Button({
                            startActivity(Intent(c, MainActivity::class.java).setAction(Updater.ACTION_UPDATE)
                                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                        }, Modifier.fillMaxWidth()) { Text("Обновить") }
                    }
                    OutlinedButton({ phoneMsg = "Проверяю…"; scope.launch { phoneMsg = Updater.checkNow(c) } },
                        Modifier.fillMaxWidth()) { Text("Проверить обновления") }
                    if (phoneMsg.isNotEmpty()) Text(phoneMsg, style = MaterialTheme.typography.bodySmall)
                }
            }

            // ── часы ──
            Text("Часы", style = MaterialTheme.typography.titleMedium)
            val ns = nodes
            when {
                ns == null -> Text("Ищу часы…", style = MaterialTheme.typography.bodySmall)
                ns.isEmpty() -> {
                    Text("К этому телефону часы сейчас не подключены.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton({ startActivity(Intent(c, WatchScreenActivity::class.java)) }, Modifier.fillMaxWidth()) {
                        Text("Настроить экран часов")
                    }
                }
            }
            ns.orEmpty().forEach { n ->
                val ver = p.getInt("wearVer_${n.id}", -1)
                val allowed = if (p.contains("wearAllowed_${n.id}")) p.getBoolean("wearAllowed_${n.id}", false) else null
                val upd = p.getString("wearUpd_${n.id}", "") ?: ""
                val seen = p.getLong("wearSeen_${n.id}", 0L)
                val g = rows.firstOrNull { it.kind == Kind.WATCH && it.stableName == Cfg.sourceWatchName(c) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(g?.name ?: n.displayName, style = MaterialTheme.typography.titleMedium)
                        Text(listOfNotNull("Подключены" + if (n.isNearby) " напрямую" else " через облако",
                            g?.let { "${it.pct} %" }, g?.temp?.let { tempText(it) },
                            ageText(seen).takeIf { it.isNotEmpty() }?.let { "данные $it назад" }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                        Text("Приложение на часах: " + when {
                            ver > 0 -> "0.$ver" + if (ver >= BuildConfig.WEAR_CODE) " — последняя" else " (есть 0.${BuildConfig.WEAR_CODE})"
                            ver == 0 -> "старая версия без автообновления"
                            else -> "ещё нет данных"
                        })
                        when (allowed) {
                            true -> Text("Обновления разрешены", style = MaterialTheme.typography.bodySmall)
                            false -> Text("Обновления не разрешены: откройте «Батареи» на часах → «Разрешить обновления»",
                                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            null -> Unit
                        }
                        if (upd.isNotEmpty()) Text("Последнее обновление: $upd", style = MaterialTheme.typography.bodySmall)
                        if (ver in 1 until BuildConfig.WEAR_CODE) Button({
                            watchMsg = "Отправляю…"; scope.launch { watchMsg = WearPush.sendNow(c, n.id, ver) }
                        }, Modifier.fillMaxWidth()) { Text("Отправить 0.${BuildConfig.WEAR_CODE} на часы") }
                        if (watchMsg.isNotEmpty()) Text(watchMsg, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton({ startActivity(Intent(c, WatchScreenActivity::class.java)) }, Modifier.fillMaxWidth()) {
                            Text("Настроить экран часов")
                        }
                    }
                }
            }

            // ── Bluetooth ──
            Text("Bluetooth-гаджеты", style = MaterialTheme.typography.titleMedium)
            val bt = rows.filter { it.kind == Kind.BT }
            if (bt.isEmpty()) Text("Сейчас нет подключённых гаджетов, которые сообщают заряд.", style = MaterialTheme.typography.bodySmall)
            bt.forEach { DeviceRow(it) }

            // ── все в системе ──
            HorizontalDivider()
            Text("Все устройства в системе", style = MaterialTheme.typography.titleMedium)
            if (renameStatus.isNotEmpty()) Text(renameStatus, style = MaterialTheme.typography.bodySmall)
            rows.filter { it.kind != Kind.BT }.forEach { row ->
                val edit: (() -> Unit)? = if (Cloud.active() && DeviceNames.supported(row)) {
                    { renameTarget = row }
                } else null
                DeviceRow(row, edit)
            }
        }
    }

    @Composable
    private fun DeviceRow(g: Gauge, rename: (() -> Unit)? = null) {
        val extra = listOf(
            ownershipTag(g),
            if (g.kind == Kind.PHONE) formName(g.form) else "",
            tempText(g.temp), if (g.charging) "заряжается" else "",
            ageText(g.ts).let { if (it.isEmpty()) "" else "$it назад" }).filter { it.isNotEmpty() }.joinToString(" · ")
        ListItem(
            headlineContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    OwnerBadgePill(g)
                    Text(g.name)
                }
            },
            supportingContent = { if (extra.isNotEmpty()) Text(extra) },
            trailingContent = {
                Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                    Text("${g.pct}%", style = MaterialTheme.typography.titleMedium)
                    if (rename != null) TextButton(rename) { Text("Переименовать") }
                }
            })
    }

    private fun formName(f: String) = when (f) { Form.FOLD -> "складной"; Form.TAB -> "планшет"; else -> "телефон" }
}

@Composable
internal fun observeDeviceRows(): List<Gauge> {
    val c = LocalContext.current
    val prefs = Cfg.p(c)
    var rows by remember(prefs) { mutableStateOf(Store.load(c)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "rows") rows = Store.load(c)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        rows = Store.load(c)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return rows
}
