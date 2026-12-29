package com.example.gauges

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.*
import com.example.gauges.shared.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumnDefaults

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        scheduleWatch(this)
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent { MaterialTheme { Screen() } }
    }

    @Composable
    private fun Screen() {
        // Перерисовка по событию: пришли данные с телефона или изменилась батарея часов
        var tick by remember { mutableIntStateOf(0) }
        DisposableEffect(Unit) {
            val prefs = WStore.p(this@MainActivity)
            val pl = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> tick++ }
            val br = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context, i: android.content.Intent) { tick++ }
            }
            prefs.registerOnSharedPreferenceChangeListener(pl)
            registerReceiver(br, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(pl); unregisterReceiver(br) }
        }
        LaunchedEffect(Unit) { while (true) { delay(60_000); tick++ } }   // только для подписей «N мин назад»
        val all = remember(tick) { WStore.all(this) }
        val ren = remember(tick) { WStore.ren(this@MainActivity) }
        val cfg = remember(tick) { WStore.cfg(this@MainActivity) }
        var pick by remember { mutableStateOf<Int?>(null) }   // какое место меняем
        var swapFrom by remember { mutableStateOf<Int?>(null) }
        var visibility by remember { mutableStateOf(false) }
        val state = rememberScalingLazyListState(initialCenterItemIndex = 0)
        val scope = rememberCoroutineScope()
        val conf = androidx.compose.ui.platform.LocalConfiguration.current
        val dens = androidx.compose.ui.platform.LocalDensity.current.density
        val sizeDp = conf.screenWidthDp
        val sizePx = (sizeDp * dens).toInt()
        val lay = remember(cfg.scale, sizePx) { WatchGrid.layout(sizePx.toFloat(), dens, cfg.scale) }
        val gauges = WatchGrid.resolve(cfg, lay.places.size, all, ren)
        val visible = cfg.circles.visible(all, ren)
        val bmp = remember(tick, cfg, pick, swapFrom, sizePx) {
            WatchGrid.render(this@MainActivity, sizePx, lay, gauges, cfg, swapFrom ?: pick)
        }
        // настройка могла прийти с телефона, пока приложение было закрыто
        LaunchedEffect(Unit) { pullCfg(applicationContext) }
        fun choose(v: String?) {
            pick?.let { i -> WStore.changeCfg(this@MainActivity, cfg.withSlot(i, v, ren)) }
            pick = null; tick++
            scope.launch { state.animateScrollToItem(0) }
        }

        fun canUse(index: Int): Boolean =
            index in gauges.indices && !CircleSlots.locked(cfg.slots[index], gauges[index], cfg.circles, ren)

        fun saveVisibility(prefs: CirclePreferences) {
            WStore.changeCfg(this@MainActivity, cfg.copy(circles = prefs))
        }

        Scaffold(timeText = { TimeText() }, positionIndicator = { PositionIndicator(state) }) {
            ScalingLazyColumn(Modifier.fillMaxSize(), state = state, horizontalAlignment = Alignment.CenterHorizontally,
                autoCentering = AutoCenteringParams(itemIndex = 0), contentPadding = PaddingValues(0.dp),
                scalingParams = ScalingLazyColumnDefaults.scalingParams(edgeScale = 1f, edgeAlpha = 1f)) {
                // первый экран — только круги; размер и число кругов задаются на телефоне
                item {
                    Box(Modifier.size(sizeDp.dp).pointerInput(lay, swapFrom, cfg, gauges, ren) {
                        detectTapGestures(
                            onLongPress = { o ->
                                val i = WatchGrid.hit(lay, o.x, o.y) ?: return@detectTapGestures
                                if (canUse(i)) {
                                    visibility = false
                                    pick = null
                                    swapFrom = if (swapFrom == i) null else i
                                }
                            },
                            onTap = { o ->
                                val i = WatchGrid.hit(lay, o.x, o.y) ?: return@detectTapGestures
                                val from = swapFrom
                                if (from != null) {
                                    if (i == from) swapFrom = null
                                    else if (canUse(i) && canUse(from)) {
                                        val slots = CircleSlots.swap(cfg.slots, from, i, gauges, cfg.circles, ren)
                                        WStore.changeCfg(this@MainActivity, cfg.copy(slots = slots))
                                        swapFrom = null
                                    }
                                } else {
                                    visibility = false
                                    pick = if (pick == i) null else i
                                    if (pick != null) scope.launch { state.animateScrollToItem(2) }
                                }
                            },
                        )
                    }) { Image(bmp.asImageBitmap(), "Батареи", Modifier.fillMaxSize()) }
                }
                // Автообновление через телефон: один раз разрешить установку
                item {
                    // версия и состояние обновлений видны всегда; пока разрешения нет — чип ведёт в настройку
                    val ok = remember(tick) { WearUpdate.allowed(this@MainActivity) }
                    val ver = remember { packageManager.getPackageInfo(packageName, 0).versionName ?: "" }
                    val upd = remember(tick) { WearUpdate.status(this@MainActivity) }
                    var failed by remember { mutableStateOf(false) }
                    Chip(
                        onClick = {
                            if (!ok) failed = !WearUpdate.openPermission(this@MainActivity)
                            else if (WearUpdate.waiting(this@MainActivity)) WearUpdate.install(this@MainActivity)   // повторить «Установить»
                        },
                        label = { Text(if (ok) "Версия $ver · обновления ✓" else "Разрешить обновления") },
                        secondaryLabel = { Text(when {
                            !ok && failed -> "Нет экрана настройки — нужна команда ADB"
                            !ok -> "Версия $ver. Один раз: включите «Батареи»"
                            upd.isNotEmpty() -> if (WearUpdate.waiting(this@MainActivity)) "$upd — нажмите" else upd
                            else -> "Обновляются через телефон"
                        }, maxLines = 2) },
                        colors = if (ok) ChipDefaults.secondaryChipColors() else ChipDefaults.primaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    Text(when {
                        swapFrom != null -> "Выберите второе место. Нажмите на выделенный круг для отмены."
                        pick != null -> "Место ${pick!! + 1}: выберите действие"
                        else -> "Нажмите на круг для выбора или удерживайте, чтобы поменять местами"
                    }, fontSize = 11.sp, color = Color(Palette.TEXT_DIM), textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp, start = 8.dp, end = 8.dp))
                }
                val selected = pick
                if (selected != null) {
                    if (gauges.getOrNull(selected) != null && canUse(selected) && gauges.indices.any { it != selected && canUse(it) }) {
                        item {
                            CompactChip(onClick = {
                                swapFrom = selected
                                pick = null
                                scope.launch { state.animateScrollToItem(0) }
                            }, label = { Text("Поменять местами") }, colors = ChipDefaults.primaryChipColors())
                        }
                    }
                    item {
                        CompactChip(onClick = { choose(null) }, label = { Text("Автоматически") },
                            colors = ChipDefaults.secondaryChipColors())
                    }
                    item {
                        CompactChip(onClick = { choose(WatchGrid.EMPTY) }, label = { Text("Оставить пустым") },
                            colors = ChipDefaults.secondaryChipColors())
                    }
                }
                if (pick == null && swapFrom == null) {
                    item {
                        CompactChip(onClick = { visibility = !visibility },
                            label = { Text(if (visibility) "Закрыть порядок" else "Порядок и видимость") },
                            colors = ChipDefaults.secondaryChipColors())
                    }
                    if (cfg.slots.isNotEmpty() && !visibility) {
                        item {
                            CompactChip(
                                onClick = { WStore.changeCfg(this@MainActivity, cfg.copy(slots = emptyMap())) },
                                label = { Text("Сбросить закрепления") },
                                colors = ChipDefaults.secondaryChipColors(),
                            )
                        }
                    }
                }
                if (visibility) {
                    val ordered = cfg.circles.ordered(all, ren)
                    val orderedKeys = ordered.map(CircleSlots::key)
                    val activeKeys = orderedKeys.filterNot { cfg.circles.isHidden(it, ren) }
                    fun moveDevice(key: String, step: Int) {
                        val idx = activeKeys.indexOf(key)
                        val target = activeKeys.getOrNull(idx + step) ?: return
                        val reordered = orderedKeys.toMutableList()
                        val from = orderedKeys.indexOf(key)
                        val to = orderedKeys.indexOf(target)
                        if (from < 0 || to < 0) return
                        reordered[from] = target
                        reordered[to] = key
                        saveVisibility(cfg.circles.withPriority(reordered, ren))
                    }
                    item {
                        ToggleChip(checked = !cfg.circles.hideCar, onCheckedChange = {
                            saveVisibility(cfg.circles.copy(hideCar = !it))
                        }, label = { Text("Geely") }, secondaryLabel = { Text("Заряд и топливо") },
                            toggleControl = { Icon(ToggleChipDefaults.switchIcon(!cfg.circles.hideCar), null) })
                    }
                    items(ordered) { g ->
                        val key = CircleSlots.key(g)
                        val activeIdx = activeKeys.indexOf(key)
                        val isCar = g.kind == Kind.CAR || g.kind == Kind.FUEL
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Button(
                                onClick = { moveDevice(key, -1) },
                                enabled = activeIdx > 0,
                                modifier = Modifier.size(30.dp),
                                colors = ButtonDefaults.secondaryButtonColors(),
                            ) { Text("↑", fontSize = 12.sp) }
                            Button(
                                onClick = { moveDevice(key, 1) },
                                enabled = activeIdx in 0 until activeKeys.lastIndex,
                                modifier = Modifier.size(30.dp),
                                colors = ButtonDefaults.secondaryButtonColors(),
                            ) { Text("↓", fontSize = 12.sp) }
                            if (!isCar) {
                                ToggleChip(
                                    checked = !cfg.circles.isHidden(key, ren),
                                    onCheckedChange = { saveVisibility(cfg.circles.setHidden(key, !it, ren)) },
                                    label = { Text(g.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    toggleControl = { Icon(ToggleChipDefaults.switchIcon(!cfg.circles.isHidden(key, ren)), null) },
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Chip(
                                    onClick = {},
                                    enabled = false,
                                    label = { Text(g.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    secondaryLabel = { Text(if (g.kind == Kind.CAR) "Заряд" else "Топливо") },
                                    colors = ChipDefaults.secondaryChipColors(),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    items(cfg.circles.hiddenWithoutData(all, ren)) { key ->
                        ToggleChip(checked = false, onCheckedChange = {
                            saveVisibility(cfg.circles.setHidden(key, false, ren))
                        }, label = { Text(key.substringAfter('|'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            secondaryLabel = { Text("Пока нет данных") },
                            toggleControl = { Icon(ToggleChipDefaults.switchIcon(false), null) })
                    }
                    if (cfg.circles.priority.isNotEmpty()) {
                        item {
                            CompactChip(
                                onClick = { saveVisibility(cfg.circles.copy(priority = emptyList())) },
                                label = { Text("Порядок по умолчанию") },
                                colors = ChipDefaults.secondaryChipColors(),
                            )
                        }
                    }
                }
                items(if (visibility || swapFrom != null) emptyList() else visible) { g ->
                    Chip(
                        onClick = { if (pick != null) choose(WatchGrid.key(g)) },
                        label = { Text(g.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = {
                            Text(listOf("${g.pct}%", tempText(g.temp), if (g.charging) "⚡" else "", ageText(g.ts))
                                .filter { it.isNotEmpty() }.joinToString("  "))
                        },
                        icon = { Icon(painterResource(g.icon()), null, Modifier.size(ChipDefaults.IconSize), tint = Color(Palette.forPct(g.pct))) },
                        colors = ChipDefaults.secondaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
