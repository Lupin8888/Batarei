package com.example.gauges

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gauges.shared.*
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

/** Настройка экрана часов на телефоне: хранение и пересылка на часы. */
object PhoneWatchCfg {
    private val outgoing = Mutex()

    fun get(c: Context): WatchCfg = WatchCfg.fromJson(Cfg.p(c).getString("watchCfg", null)) ?: WatchCfg()

    /** Сохранить и сразу отправить на часы (срочный DataItem; если часы не рядом — дойдёт при подключении). */
    fun save(c: Context, cfg: WatchCfg) {
        val n = cfg.copy(ts = maxOf(System.currentTimeMillis(), get(c).ts + 1, cfg.ts + 1))
        Cfg.p(c).edit().putString("watchCfg", n.toJson()).apply()
        val app = c.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { send(app, n) }
    }

    private suspend fun send(c: Context, cfg: WatchCfg) = outgoing.withLock {
        if (cfg.ts != get(c).ts) return@withLock
        try {
            val req = PutDataMapRequest.create(Paths.WCFG).apply {
                dataMap.putString("json", cfg.toJson()); dataMap.putLong("ts", cfg.ts)
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(c).putDataItem(req).await()
        } catch (e: Exception) { }
    }

    /** Пришла настройка, изменённая на часах: берём, если она свежее нашей. */
    fun receive(c: Context, json: String?) {
        if (json == null) return
        val inc = WatchCfg.fromJson(json) ?: return
        val local = get(c)
        if (inc.ts <= local.ts) return
        if (local.circles != CirclePreferences() && !JSONObject(json).has("circles")) {
            // Часы 0.10 могли поменять место до установки 0.11. Сохраняем видимость и порядок.
            save(c, inc.copy(circles = local.circles))
        } else {
            Cfg.p(c).edit().putString("watchCfg", inc.toJson()).apply()
        }
    }
}

/**
 * «Устройства» → часы → «Настроить экран часов». Живой предпросмотр круглого экрана часов:
 * размер кругов (меньше — больше кругов), шрифты, выбор устройства касанием по кругу, плитка.
 * Каждое изменение сразу уходит на часы и сразу применяется там.
 */
class WatchScreenActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    @Composable
    private fun Screen() {
        val c = this
        val p = Cfg.p(c)
        var cfg by remember { mutableStateOf(PhoneWatchCfg.get(c)) }
        var tick by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (true) { delay(1_500); tick++ } }
        // настройку могли поменять на часах — подхватываем
        LaunchedEffect(tick) { val now = PhoneWatchCfg.get(c); if (now.ts > cfg.ts) cfg = now }
        var nodes by remember { mutableStateOf<List<String>?>(null) }
        LaunchedEffect(tick / 4) {
            nodes = try { Wearable.getNodeClient(c).connectedNodes.await().map { it.id } } catch (e: Exception) { emptyList() }
        }
        val data = observeDeviceRows()
        val ren = Cloud.renamedLocal(c)
        val visible = cfg.circles.visible(WatchGrid.order(data), ren)
        val scrDp = remember(nodes) { nodes.orEmpty().map { p.getInt("wearScr_$it", 0) }.firstOrNull { it > 0 } ?: 227 }
        var pick by remember { mutableStateOf<Int?>(null) }
        val commit: (WatchCfg) -> Unit = { n -> PhoneWatchCfg.save(c, n); cfg = PhoneWatchCfg.get(c) }

        var swapFrom by remember { mutableStateOf<Int?>(null) }
        val prevDp = 280.dp
        val prevPx = with(LocalDensity.current) { prevDp.roundToPx() }
        val lay = remember(cfg.scale, prevPx, scrDp) { WatchGrid.layout(prevPx.toFloat(), prevPx.toFloat() / scrDp, cfg.scale) }
        val gauges = WatchGrid.resolve(cfg, lay.places.size, data, ren)
        val bmp = remember(cfg, lay, gauges, pick, swapFrom) { WatchGrid.render(c, prevPx, lay, gauges, cfg, swapFrom ?: pick) }

        Column(Modifier.padding(20.dp).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton({ finish() }, contentPadding = PaddingValues(0.dp)) { Text("‹ Назад") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Экран часов", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                val ns = nodes
                val acks = ns.orEmpty().map { p.getLong("wearCfgTs_$it", 0L) }
                val vers = ns.orEmpty().map { p.getInt("wearVer_$it", -1) }
                Text(when {
                    ns == null -> ""
                    ns.isEmpty() -> "Часы не подключены"
                    vers.all { it in 0 until 11 } -> "Для порядка и видимости нужна 0.11"
                    acks.any { it == cfg.ts } || cfg.ts == 0L -> "Применено на часах ✓"
                    else -> "Отправлено…"
                }, style = MaterialTheme.typography.bodySmall,
                    color = if (acks.any { it == cfg.ts } || cfg.ts == 0L) Color(0xFF8FD19E) else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (swapFrom == null) "Нажмите на круг, чтобы выбрать устройство или поменять круги местами."
                else "Нажмите на место, куда хотите переместить выделенный круг.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            // ── предпросмотр круглого экрана ──
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.size(prevDp).clip(CircleShape).background(Color.Black)
                    .pointerInput(lay, swapFrom, cfg, gauges, ren) {
                        detectTapGestures(
                            onLongPress = { o ->
                                val target = WatchGrid.hit(lay, o.x, o.y) ?: return@detectTapGestures
                                if (!CircleSlots.locked(cfg.slots[target], gauges.getOrNull(target), cfg.circles, ren)) {
                                    pick = null
                                    swapFrom = if (swapFrom == target) null else target
                                }
                            },
                            onTap = { o ->
                                val target = WatchGrid.hit(lay, o.x, o.y) ?: return@detectTapGestures
                                val source = swapFrom
                                if (source == null) pick = target else {
                                    val next = CircleSlots.swap(cfg.slots, source, target, gauges, cfg.circles, ren)
                                    if (source == target || next != cfg.slots) swapFrom = null
                                    if (next != cfg.slots) commit(cfg.copy(slots = next))
                                }
                            },
                        )
                    }) {
                    Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()), fontSize = 13.sp, color = Color(0xFFCCCCCC),
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp))
                    Image(bmp.asImageBitmap(), "Экран часов", Modifier.fillMaxSize())
                }
            }
            Text("Мест на экране: ${lay.places.size} · устройств: ${visible.size}", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.CenterHorizontally))

            if (swapFrom != null) TextButton({ swapFrom = null }) { Text("Отменить перестановку") }
            var showOrder by remember { mutableStateOf(false) }
            OutlinedButton({ showOrder = !showOrder }, Modifier.fillMaxWidth()) {
                Text(if (showOrder) "Свернуть порядок и видимость" else "Порядок и видимость устройств")
            }
            if (showOrder) CircleOrder(WatchGrid.order(data), cfg.circles, ren,
                "На часах: ↑ — раньше на экране, ↓ — ближе к низу. Закреплённые места имеют приоритет.",
            ) { commit(cfg.copy(circles = it)) }

            // ── размер и шрифты: тот же блок, что у «Кругов» на телефоне ──
            var st by remember(cfg) { mutableStateOf(WSet(cfg.scale, false, 1f, cfg.fsTemp, cfg.fsCharge)) }
            CircleControls(st, WatchGrid.MAX, "Меньше размер — больше кругов на экране часов.",
                { st = it; cfg = cfg.copy(scale = it.scale, fsTemp = it.fsTemp, fsCharge = it.fsCharge) },
                { commit(cfg.copy(scale = st.scale, fsTemp = st.fsTemp, fsCharge = st.fsCharge)) },
                minScale = WatchGrid.MIN, showBg = false)

            // ── плитка и комплекции ──
            HorizontalDivider()
            Text("Плитка «Батареи»", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(cfg.tile != WatchCfg.TILE_FOUR, { commit(cfg.copy(tile = WatchCfg.TILE_SCREEN)) }, { Text("Как экран часов") })
                FilterChip(cfg.tile == WatchCfg.TILE_FOUR, { commit(cfg.copy(tile = WatchCfg.TILE_FOUR)) }, { Text("Первые 4 места") })
            }
            Text("Комплекции циферблата «Заряд: слот 1–4» показывают места 1–4 этого экрана.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ commit(cfg.copy(scale = 1f, fsTemp = 1.10f, fsCharge = 0.90f)) }, Modifier.weight(1f)) { Text("Сбросить размер") }
                Button({ finish() }, Modifier.weight(1f)) { Text("Готово") }
            }
        }

        // ── выбор устройства для места ──
        pick?.let { i ->
            val current = gauges.getOrNull(i)
            val pinned = cfg.slots[i]
            val canSwap = current != null && !CircleSlots.locked(pinned, current, cfg.circles, ren) &&
                gauges.indices.any { it != i && !CircleSlots.locked(cfg.slots[it], gauges[it], cfg.circles, ren) }
            AlertDialog(onDismissRequest = { pick = null }, confirmButton = {}, dismissButton = {
                TextButton({ pick = null }) { Text("Закрыть") }
            }, title = { Text("Место ${i + 1}") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(if (current == null) "Сейчас: пусто" else "Сейчас: ${current.name}", style = MaterialTheme.typography.bodyMedium)
                    if (canSwap) TextButton({ swapFrom = i; pick = null }) { Text("Поменять местами") }
                    visible.forEach { g ->
                        val here = current != null && WatchGrid.key(current) == WatchGrid.key(g)
                        ListItem(headlineContent = { Text(g.name + if (here) "  ✓" else "") },
                            supportingContent = { Text(listOf(deviceKindLabel(g.kind), tempText(g.temp)).filter { it.isNotEmpty() }.joinToString(" · ")) },
                            trailingContent = { Text("${g.pct}%") },
                            modifier = Modifier.clickable { commit(cfg.withSlot(i, WatchGrid.key(g), ren)); pick = null })
                    }
                    HorizontalDivider()
                    if (pinned != null) TextButton({ commit(cfg.withSlot(i, null, ren)); pick = null }) { Text("Автоматически (по порядку)") }
                    if (current != null) TextButton({ commit(cfg.withSlot(i, WatchGrid.EMPTY, ren)); pick = null }) { Text("Оставить пустым") }
                }
            })
        }
    }
}
