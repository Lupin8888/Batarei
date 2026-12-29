package com.example.gauges

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.example.gauges.shared.Form
import com.example.gauges.shared.Owners
import androidx.compose.ui.unit.dp
import com.example.gauges.shared.ageText
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.example.gauges.shared.tempText

class MainActivity : ComponentActivity() {
    /** Разрешены ли уведомления: проверяется при каждом возврате в приложение (0.38). */
    private var notifOk by mutableStateOf(true)
    override fun onResume() { super.onResume(); notifOk = StatusIcon.allowed(this) }
    /** Окно Google «разрешить доступ к Таблицам» (0.41). */
    private var sheetMsg by mutableStateOf("")
    private val sheetAuth = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()) { res ->
        try {
            val r = com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(res.data)
            if (r.accessToken != null) { Sheet.onConnected(this); sheetMsg = "Таблица подключена" } else sheetMsg = "Разрешение не получено"
        } catch (e: Exception) { sheetMsg = "Разрешение не получено: ${e.message ?: e}" }
    }
    private fun connectSheet() {
        sheetMsg = "Запрашиваю разрешение…"
        com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(this).authorize(Sheet.request)
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) sheetAuth.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
                else { Sheet.onConnected(this); sheetMsg = "Таблица подключена" }
            }
            .addOnFailureListener { e -> sheetMsg = "Ошибка: ${e.message ?: e}" }
    }
    @SuppressLint("BatteryLife")
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            perms += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            perms += Manifest.permission.POST_NOTIFICATIONS
        if (perms.isNotEmpty()) requestPermissions(perms.toTypedArray(), 1)
        if (Cfg.p(this).contains("name")) startLive(this)
        lifecycleScope.launch { Updater.checkNow(this@MainActivity) }   // при открытии — свежая проверка версии

        val pm = getSystemService(PowerManager::class.java)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    val prefs = Cfg.p(this@MainActivity)
                    var configured by remember { mutableStateOf(prefs.contains("name")) }
                    var name by remember { mutableStateOf(Cfg.sourceName(this)) }
                    var watch by remember { mutableStateOf(Cfg.sourceWatchName(this)) }
                    val data = observeDeviceRows()
                    val rows = PhoneCirclePrefs.visible(this@MainActivity, data)
                    val unrestricted = pm.isIgnoringBatteryOptimizations(packageName)
                    Column(Modifier.padding(24.dp).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Батареи · онлайн-режим", style = MaterialTheme.typography.titleLarge)
                        Text("Версия ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
                        // личное пространство: вход через Google
                        var acct by remember { mutableStateOf(Cloud.email()) }
                        var acctMsg by remember { mutableStateOf("") }
                        val acctScope = rememberCoroutineScope()
                        if (Cloud.configured) Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                val a = acct
                                if (a != null) {
                                    Text("Аккаунт: $a", style = MaterialTheme.typography.titleMedium)
                                    Text("Ваши устройства видны только вам", style = MaterialTheme.typography.bodySmall)
                                } else {
                                    Text("Вход через Google", style = MaterialTheme.typography.titleMedium)
                                    Text("Войдите на каждом своём телефоне и планшете под одним аккаунтом Google: " +
                                        "устройства начнут обмениваться данными, видеть их будете только вы.",
                                        style = MaterialTheme.typography.bodySmall)
                                    Button({
                                        acctScope.launch {
                                            acctMsg = "Вход…"
                                            val err = Cloud.signInGoogle(this@MainActivity)
                                            if (err == null) {
                                                acct = Cloud.email(); acctMsg = ""
                                                if (configured) {
                                                    stopService(Intent(this@MainActivity, LiveService::class.java))
                                                    startLive(this@MainActivity)
                                                }
                                            } else acctMsg = err
                                        }
                                    }, Modifier.fillMaxWidth()) { Text("Войти через Google") }
                                    if (acctMsg.isNotEmpty()) Text(acctMsg)
                                }
                            }
                        }
                        var availableUpdate by remember { mutableStateOf(Updater.pending(this@MainActivity)) }
                        DisposableEffect(prefs) {
                            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                                if (key == "upCode" || key == "upName" || key == "upUrl" || key == "upNotes") availableUpdate = Updater.pending(this@MainActivity)
                            }
                            prefs.registerOnSharedPreferenceChangeListener(listener)
                            availableUpdate = Updater.pending(this@MainActivity)
                            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
                        }
                        var upState by remember { mutableStateOf("") }
                        var preparingUpdate by remember { mutableStateOf(false) }
                        val upScope = rememberCoroutineScope()
                        val up = availableUpdate
                        if (up != null) Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Доступна версия ${up.name}", style = MaterialTheme.typography.titleMedium)
                                if (up.notes.isNotBlank()) Text(up.notes)
                                Button({
                                    if (Updater.ensurePermission(this@MainActivity)) upScope.launch {
                                        preparingUpdate = true
                                        try {
                                            upState = "Скачиваю…"
                                            val err = Updater.install(this@MainActivity, up) { upState = "Скачиваю… $it %" }
                                            upState = err?.let { "Ошибка: $it" } ?: "Подтвердите установку"
                                        } finally {
                                            preparingUpdate = false
                                        }
                                    } else upState = "Разрешите установку и нажмите ещё раз"
                                }, Modifier.fillMaxWidth(), enabled = !preparingUpdate) { Text("Обновить") }
                                if (upState.isNotEmpty()) Text(upState)
                            }
                        }
                        OutlinedButton({ startActivity(Intent(this@MainActivity, DevicesActivity::class.java)) },
                            Modifier.fillMaxWidth()) { Text("Устройства: часы, гаджеты, версии ›") }
                        OutlinedButton({ startActivity(Intent(this@MainActivity, AnalyticsActivity::class.java)) },
                            Modifier.fillMaxWidth()) { Text("Аналитика батареи: устройства, графики, ночь ›") }
                        OutlinedButton({ startActivity(Intent(this@MainActivity, CalibrationLabActivity::class.java)) },
                            Modifier.fillMaxWidth()) { Text("Calibration Lab: паспорт, мастер, ёмкость, ЗУ ›") }
                        OutlinedButton({ startActivity(Intent(this@MainActivity, DiagnosticsActivity::class.java)) },
                            Modifier.fillMaxWidth()) { Text("Диагностика датчиков (классическая) ›") }
                        if (!Cloud.configured) Text("Firebase не настроен: обмен между телефонами выключен", color = MaterialTheme.colorScheme.error)
                        if (!configured) {
                            OutlinedTextField(name, { name = it }, label = { Text("Имя этого телефона") },
                                modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(watch, { watch = it }, label = { Text("Имя часов (если подключены к этому телефону)") },
                                modifier = Modifier.fillMaxWidth(), singleLine = true)
                        }
                        var owner by remember { mutableStateOf(Cfg.ownerName(this@MainActivity)) }
                        var ownerColor by remember { mutableIntStateOf(Cfg.ownerColor(this@MainActivity)) }
                        var form by remember { mutableStateOf(Cfg.form(this@MainActivity).ifEmpty { Form.PHONE }) }
                        OutlinedTextField(owner, { owner = it }, label = { Text("Чей телефон (Ник, Катя, Ольга, НВ)") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Text("Цвет значка владельца", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val badgePreview = Owners.letter(owner.ifBlank { "?" })
                            Owners.palette.forEach { col ->
                                Box(Modifier.size(if (col == ownerColor) 36.dp else 30.dp).clip(CircleShape)
                                    .background(Color(col)).clickable { ownerColor = col },
                                    contentAlignment = Alignment.Center) {
                                    if (col == ownerColor) Text(
                                        badgePreview,
                                        color = Color.White,
                                        style = if (badgePreview.length > 1) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                        }
                        Text("Тип устройства (иконка)", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(Form.PHONE to "Телефон", Form.FOLD to "Складной", Form.TAB to "Планшет").forEach { (k, t) ->
                                FilterChip(form == k, { form = k }, label = { Text(t) })
                            }
                        }
                        Button({
                            val oldSource = Cfg.sourceName(this@MainActivity)
                            val newName = name.trim()
                            prefs.edit().apply {
                                if (!configured) putString("name", newName).putString("watch", watch.trim())
                            }
                                .putString("ownerName", owner.trim()).putInt("ownerColor", ownerColor)
                                .putBoolean("ownerColorPending", true)
                                .putString("form", form).apply()
                            if (!configured) {
                                val retired = FamilyShare.retiredSelfKeys(newName, android.os.Build.MODEL, setOf(oldSource))
                                retired.forEach { oldKey ->
                                    DeviceIdentity.rememberAlias(this@MainActivity, oldKey)
                                    Cloud.clearDevice(oldKey)
                                }
                                Cloud.putPhoneDiag(this@MainActivity)
                            }
                            configured = true
                            stopService(Intent(this@MainActivity, LiveService::class.java))
                            startLive(this@MainActivity)
                            Toast.makeText(this@MainActivity, "Онлайн-режим запущен", Toast.LENGTH_SHORT).show()
                        }, Modifier.fillMaxWidth(), enabled = configured ||
                            (DeviceNames.valid(name.trim()) && DeviceNames.valid(watch.trim()))) { Text("Сохранить и запустить") }
                        if (!unrestricted) OutlinedButton({
                            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                        }, Modifier.fillMaxWidth()) { Text("Разрешить работу без ограничений батареи") }
                        HorizontalDivider()
                        // вид значка рядом с часами; сохраняется сразу, уведомление обновляет LiveService (0.37)
                        Text("Значок в строке состояния", style = MaterialTheme.typography.titleMedium)
                        Text("Рядом с часами, только для этого устройства", style = MaterialTheme.typography.bodySmall)
                        var sIcon by remember { mutableStateOf(StatusIcon.mode(this@MainActivity)) }
                        if (!notifOk) {
                            Text("Уведомления «Батарей» выключены в настройках Android — значка у часов не будет.",
                                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            OutlinedButton({
                                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                            }, Modifier.fillMaxWidth()) { Text("Включить уведомления") }
                        }
                        StatusIconChips(sIcon) { k -> sIcon = k; Cfg.p(this@MainActivity).edit().putString(StatusIcon.KEY, k).apply() }
                        HorizontalDivider()
                        // 0.40: этап «разведка» аналитики — журнал замеров на этом телефоне, по умолчанию выключен
                        Text("Аналитика · разведка", style = MaterialTheme.typography.titleMedium)
                        Text("Запись замеров батареи этого телефона: проценты, температура, ток, счётчик мАч, экран, " +
                            "«Не беспокоить». Хранится только здесь 90 дней, никуда не отправляется.",
                            style = MaterialTheme.typography.bodySmall)
                        var jOn by remember { mutableStateOf(Journal.on(this@MainActivity)) }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Записывать замеры", Modifier.weight(1f))
                            Switch(jOn, { v ->
                                jOn = v; prefs.edit().putBoolean(Journal.KEY, v).apply()
                                if (v) Journal.event(this@MainActivity, "on")
                            })
                        }
                        if (jOn) {
                            val jScope = rememberCoroutineScope()
                            var live by remember { mutableStateOf(Journal.snapshot(this@MainActivity, "view")) }
                            var jst by remember { mutableStateOf(0 to 0L) }
                            LaunchedEffect(Unit) {
                                while (true) {
                                    live = Journal.snapshot(this@MainActivity, "view")
                                    jst = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Journal.stats(this@MainActivity) }
                                    kotlinx.coroutines.delay(2_000)
                                }
                            }
                            fun v(x: Int?) = x?.toString() ?: "нет"
                            Text("Сейчас (сырые значения): ток ${v(live.cur)} · средний ${v(live.avg)} · счётчик ${v(live.cc)} · " +
                                "циклы ${v(live.cyc)} · ${v(live.mv)} мВ · ${live.t?.let { "%.1f°".format(it / 10.0) } ?: "нет"}",
                                style = MaterialTheme.typography.bodySmall)
                            val since = if (jst.second > 0) java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault())
                                .format(java.util.Date(jst.second)) else "—"
                            Text("Записей: ${jst.first}, с $since", style = MaterialTheme.typography.bodySmall)
                            var exp by remember { mutableStateOf("") }
                            OutlinedButton({
                                exp = "Сохраняю…"
                                jScope.launch {
                                    exp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Journal.export(this@MainActivity) }
                                }
                            }, Modifier.fillMaxWidth()) { Text("Сохранить замеры в «Загрузки» (CSV)") }
                            if (exp.isNotEmpty()) Text(if (exp.endsWith(".csv")) "Сохранено: Загрузки/Батареи/$exp" else exp,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider()
                        // 0.41: этап 2 аналитики — отчёт по каждой зарядке, «Критично», лист «Зарядки»
                        Text("Аналитика · зарядки", style = MaterialTheme.typography.titleMedium)
                        var repOn by remember { mutableStateOf(Charges.on(this@MainActivity)) }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Отчёт по каждой зарядке", Modifier.weight(1f))
                            Switch(repOn, { v -> repOn = v; prefs.edit().putBoolean(Charges.KEY_REPORTS, v).apply() })
                        }
                        var critOn by remember { mutableStateOf(prefs.getBoolean(Critical.KEY, true)) }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Уведомление «Критично»")
                                Text("жара ≥ 41°, холод < 0°, зарядка ниже 5°", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(critOn, { v -> critOn = v; prefs.edit().putBoolean(Critical.KEY, v).apply() })
                        }
                        var reps by remember { mutableStateOf(emptyList<org.json.JSONObject>()) }
                        var calText by remember { mutableStateOf("") }
                        var sheetSt by remember { mutableStateOf("") }
                        var queue by remember { mutableIntStateOf(0) }
                        LaunchedEffect(Unit) {
                            while (true) {
                                val (latestReps, pendingCount) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    Reports.last(this@MainActivity, 3) to Reports.pending(this@MainActivity)
                                }
                                reps = latestReps; queue = pendingCount
                                val cal = Charges.cal(this@MainActivity)
                                calText = cal.text(Charges.isCcScaled(this@MainActivity, cal)); sheetSt = Sheet.status(this@MainActivity)
                                kotlinx.coroutines.delay(3_000)
                            }
                        }
                        Text(calText.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall)
                        if (reps.isEmpty()) Text("Отчётов пока нет: появится после первой зарядки.", style = MaterialTheme.typography.bodySmall)
                        reps.forEach { r -> Card(Modifier.fillMaxWidth()) { Text(Reports.text(r), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall) } }
                        Text("Google Таблица «Батареи · аналитика», лист «Зарядки»" +
                            (if (Sheet.connected(this@MainActivity)) ": $sheetSt" else ": не подключена") +
                            (if (queue > 0) " · ждут отправки: $queue" else ""), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ connectSheet() }) { Text(if (Sheet.connected(this@MainActivity)) "Отправить сейчас" else "Подключить Таблицу") }
                            TextButton({ startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Sheet.url()))) }) { Text("Открыть") }
                        }
                        if (sheetMsg.isNotEmpty()) Text(sheetMsg, style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider()
                        Text("Вид «Кругов»", style = MaterialTheme.typography.titleMedium)
                        Text("Общие настройки по умолчанию. Личные настройки отдельных виджетов сохраняются; " +
                            "изменить конкретный виджет можно ниже или долгим нажатием на него → «Настройки».",
                            style = MaterialTheme.typography.bodySmall)
                        val scope = rememberCoroutineScope()
                        var cst by remember { mutableStateOf(CommonCircles.load(this@MainActivity)) }
                        var csaved by remember { mutableStateOf(cst) }
                        var overridesRev by remember { mutableIntStateOf(0) }
                        val cmax = remember { CommonCircles.maxScale(this@MainActivity) }
                        val activeWidgets = remember(overridesRev) { WCfg.activeWidgetIds(this@MainActivity) }
                        val hasOverrides = remember(overridesRev) { WCfg.hasAnyOverrides(this@MainActivity) }
                        val commit = { n: WSet ->
                            CommonCircles.save(this@MainActivity, csaved, n); csaved = n; cst = n
                            scope.launch { updateAllWidgets(this@MainActivity) }; Unit
                        }
                        if (activeWidgets.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                activeWidgets.forEachIndexed { idx, wid ->
                                    val custom = WCfg.hasOverrides(this@MainActivity, wid)
                                    OutlinedButton({
                                        startActivity(Intent(this@MainActivity, WidgetSettingsActivity::class.java)
                                            .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, wid))
                                    }, Modifier.fillMaxWidth()) {
                                        Text("Настроить виджет #${idx + 1}" + if (custom) " · свои настройки ›" else " ›")
                                    }
                                }
                            }
                        }
                        OutlinedButton({
                            startActivity(Intent(this@MainActivity, DevicesActivity::class.java)
                                .putExtra(DevicesActivity.EXTRA_SHOW_ORDER, true))
                        }, Modifier.fillMaxWidth()) { Text("Порядок и видимость устройств ›") }
                        CircleControls(cst, cmax,
                            if (cmax < SizeCfg.MAX) "Больше ${(cmax * 100).roundToInt()} % не помещается даже в самый крупный виджет. " +
                                "Растяните виджет вниз — круги станут крупнее. В виджетах поменьше размер ограничится сам." else null,
                            { cst = it }, commit)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton({ commit(CommonCircles.DEFAULT) }) { Text("Сбросить общие") }
                            if (hasOverrides) {
                                TextButton({
                                    WCfg.clearAll(this@MainActivity)
                                    overridesRev++
                                    scope.launch { updateAllWidgets(this@MainActivity) }
                                }) { Text("Применить ко всем") }
                            }
                        }
                        if (rows.isNotEmpty()) {
                            HorizontalDivider()
                            // список устройств свёрнут по умолчанию: одна строка-заголовок, по нажатию раскрывается
                            var open by remember { mutableStateOf(Cfg.p(this@MainActivity).getBoolean("listOpen", false)) }
                            Row(Modifier.fillMaxWidth().clickable {
                                open = !open; Cfg.p(this@MainActivity).edit().putBoolean("listOpen", open).apply()
                            }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Устройства в системе · ${rows.size}", style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f))
                                Text(if (open) "▴" else "▾", style = MaterialTheme.typography.titleMedium)
                            }
                            if (open) rows.forEach { r ->
                                val extra = listOf(tempText(r.temp), if (r.charging) "заряжается" else "",
                                    ageText(r.ts).let { if (it.isEmpty()) "" else "$it назад" }).filter { it.isNotEmpty() }.joinToString(" · ")
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(r.name, style = MaterialTheme.typography.bodyLarge)
                                        if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text("${r.pct}%", style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun StatusIconChips(sel: String, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusIcon.modes.forEach { (k, t) ->
            FilterChip(sel == k, { onPick(k) }, label = { Text(t) })
        }
    }
}
