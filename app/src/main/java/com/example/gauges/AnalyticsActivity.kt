package com.example.gauges

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gauges.shared.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

/** Загружает свои удалённые устройства (`/s/{uid}/analytics/devices`) и устройства семьи (`/family/history/{peerUid}`). */
private suspend fun loadAccessibleDevices(): List<AnalyticsSync.RemoteDevice> {
    if (!Cloud.active()) return emptyList()
    val own = runCatching {
        Cloud.root()?.child("analytics")?.child("devices")?.get()?.await()?.let { AnalyticsSync.parseOwnDevices(it) }.orEmpty()
    }.getOrDefault(emptyList())
    val myUid = Cloud.uid().orEmpty()
    val family = runCatching {
        val isMember = Cloud.familyMembership(myUid)?.get()?.await()?.getValue(Boolean::class.java) == true
        val isViewer = Cloud.familyViewer(myUid)?.get()?.await()?.getValue(Boolean::class.java) == true
        if (!isMember || !isViewer) return@runCatching emptyList<AnalyticsSync.RemoteDevice>()
        val peersSnap = Cloud.familyPeers()?.get()?.await()
        @Suppress("UNCHECKED_CAST")
        val peers = FamilyShare.membersFromMap(peersSnap?.value as? Map<String, *>) - myUid
        buildList {
            for (peerUid in peers) {
                runCatching {
                    val histSnap = Cloud.familyHistory(peerUid)?.get()?.await()
                    if (histSnap != null) addAll(AnalyticsSync.parseFamilyHistoryDevices(peerUid, histSnap))
                }
            }
        }
    }.getOrDefault(emptyList())
    return own + family
}

private enum class BarMetric(val label: String, val unit: String) {
    CHARGED_MAH("Заряд", "мАч"),
    NIGHT_DRAIN("Ночь", "%/ч"),
    MAX_TEMP("Макс. t°", "°C"),
    CARE("Бережность", "0–100"),
}

/**
 * Экран «Аналитика батареи»: интерактивные графики, ночной расход, оценка остаточной ёмкости и циклов,
 * ежедневные / еженедельные / ежемесячные отчёты с явным разделением измерений, расчётов и оценок.
 */
class AnalyticsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    AnalyticsScreen()
                }
            }
        }
    }

    @Composable
    private fun AnalyticsScreen() {
        val c = this
        val scope = rememberCoroutineScope()
        var period by remember { mutableStateOf(ReportPeriod.WEEK) }
        var useCustomRange by remember { mutableStateOf(false) }
        var customFromMs by remember { mutableLongStateOf(System.currentTimeMillis() - 14L * 86_400_000L) }
        var customToMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
        var showRangeDialog by remember { mutableStateOf(false) }
        var designCap by remember { mutableStateOf(DevicePassport.ensureDesignCapacity(c)) }
        var showDesignDialog by remember { mutableStateOf(false) }
        var samples by remember { mutableStateOf<List<BatterySample>>(emptyList()) }
        var report by remember { mutableStateOf<PeriodReport?>(null) }
        var remoteCharges by remember { mutableStateOf<List<ChargeRecord>>(emptyList()) }
        var remoteDevices by remember { mutableStateOf<List<AnalyticsSync.RemoteDevice>>(emptyList()) }
        var selectedDeviceKey by remember { mutableStateOf("local") }
        var remoteMeta by remember { mutableStateOf<AnalyticsSync.RemoteDevice?>(null) }
        var remoteLive by remember { mutableStateOf<FamilyShare.Snapshot?>(null) }
        var remoteSummary by remember { mutableStateOf<Map<String, Any?>?>(null) }
        var loading by remember { mutableStateOf(true) }
        var actionMsg by remember { mutableStateOf("") }
        var cal by remember { mutableStateOf(Charges.cal(c)) }
        var refreshToken by remember { mutableIntStateOf(0) }
        val isLocal = selectedDeviceKey == "local"

        LaunchedEffect(period, useCustomRange, customFromMs, customToMs, designCap, refreshToken, selectedDeviceKey) {
            loading = true
            val now = System.currentTimeMillis()
            val windowEnd = if (useCustomRange) customToMs else now
            val windowStart = if (useCustomRange) customFromMs else (now - period.days.toLong() * 86_400_000L)
            if (isLocal) {
                val loaded = withContext(Dispatchers.IO) {
                    val s = Reports.samplesSince(c, windowStart).filter { it.ts <= windowEnd }
                    val allCharges = Reports.allCharges(c)
                    val hwCycles = Reports.latestMeasuredCycles(c)
                    val r = BatteryAnalytics.buildReportForRange(
                        fromMs = windowStart,
                        toMs = windowEnd,
                        period = period,
                        allSamples = s,
                        allCharges = allCharges,
                        measuredHardwareCycles = hwCycles,
                        designCapacityMah = designCap,
                        isCustomRange = useCustomRange,
                    )
                    Triple(s, r, allCharges)
                }
                samples = loaded.first
                report = loaded.second
                remoteCharges = emptyList()
                remoteMeta = null
                remoteLive = null
                remoteSummary = null
                cal = Charges.cal(c)
            } else {
                val remote = withContext(Dispatchers.IO) {
                    runCatching {
                        val allDevices = loadAccessibleDevices()
                        val meta = allDevices.find { it.selectionId == selectedDeviceKey }
                        val snap = when {
                            meta == null -> null
                            meta.isFamily && !meta.ownerUid.isNullOrBlank() ->
                                Cloud.familyHistory(meta.ownerUid)?.child(meta.key)?.get()?.await()
                            else ->
                                Cloud.root()?.child("analytics")?.child("devices")?.child(meta.key)?.get()?.await()
                        }
                        val liveSnap = if (meta?.isFamily == true && !meta.ownerUid.isNullOrBlank()) {
                            runCatching {
                                val ownerLive = Cloud.familyLive()?.child(meta.ownerUid)?.get()?.await()
                                @Suppress("UNCHECKED_CAST")
                                val map = ownerLive?.value as? Map<String, *>
                                FamilyShare.parseLiveOwner(meta.ownerUid, map)
                                    .find { it.deviceKey == meta.key || it.name.equals(meta.name, ignoreCase = true) }
                            }.getOrNull()
                        } else null
                        val charges = snap?.let { AnalyticsSync.parseCharges(it) }.orEmpty()
                        val filteredCharges = charges.filter { it.end >= windowStart && it.start <= windowEnd }
                        val remoteSamples = snap?.let { AnalyticsSync.parseDailySamples(it, windowStart, windowEnd) }.orEmpty()
                        val remoteNights = snap?.let { AnalyticsSync.parseNights(it, windowStart, windowEnd) }.orEmpty()
                        val summary = if (!useCustomRange) snap?.let { AnalyticsSync.parseSummary(it, period) } else null
                        val r = BatteryAnalytics.buildReportForRange(
                            fromMs = windowStart,
                            toMs = windowEnd,
                            period = period,
                            allSamples = remoteSamples,
                            allCharges = charges,
                            precomputedNights = remoteNights,
                            measuredHardwareCycles = null,
                            designCapacityMah = null,
                            isCustomRange = useCustomRange,
                        )
                        Quad(allDevices, filteredCharges, summary to liveSnap, Triple(meta, r, remoteSamples))
                    }.getOrNull()
                }
                remoteDevices = remote?.a.orEmpty()
                remoteCharges = remote?.b.orEmpty()
                remoteSummary = remote?.c?.first
                remoteLive = remote?.c?.second
                remoteMeta = remote?.d?.first
                report = remote?.d?.second
                samples = remote?.d?.third.orEmpty()
            }
            if (remoteDevices.isEmpty() && Cloud.active()) {
                remoteDevices = withContext(Dispatchers.IO) {
                    runCatching { loadAccessibleDevices() }.getOrDefault(emptyList())
                }
            }
            loading = false
        }

        if (showRangeDialog) {
            val parseFmt = remember { SimpleDateFormat("dd.MM.yyyy", Locale("ru")).apply { isLenient = false } }
            var fromText by remember(showRangeDialog) { mutableStateOf(parseFmt.format(Date(customFromMs))) }
            var toText by remember(showRangeDialog) { mutableStateOf(parseFmt.format(Date(customToMs))) }
            val parsedFrom = runCatching { parseFmt.parse(fromText.trim())?.time }.getOrNull()
            val parsedTo = runCatching {
                parseFmt.parse(toText.trim())?.time?.let { it + 86_399_999L }
            }.getOrNull()
            val validRange = parsedFrom != null && parsedTo != null && parsedFrom <= parsedTo
            AlertDialog(
                onDismissRequest = { showRangeDialog = false },
                title = { Text("Произвольный период") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(3 to "3 дн", 14 to "14 дн", 60 to "60 дн", 90 to "90 дн").forEach { (days, lbl) ->
                                OutlinedButton(
                                    onClick = {
                                        val nowTs = System.currentTimeMillis()
                                        fromText = parseFmt.format(Date(nowTs - days.toLong() * 86_400_000L))
                                        toText = parseFmt.format(Date(nowTs))
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) { Text(lbl, fontSize = 12.sp) }
                            }
                        }
                        OutlinedTextField(
                            value = fromText,
                            onValueChange = { fromText = it.take(10) },
                            label = { Text("С (ДД.ММ.ГГГГ)") },
                            singleLine = true,
                            isError = parsedFrom == null,
                        )
                        OutlinedTextField(
                            value = toText,
                            onValueChange = { toText = it.take(10) },
                            label = { Text("По (ДД.ММ.ГГГГ)") },
                            singleLine = true,
                            isError = parsedTo == null || (parsedFrom != null && parsedFrom > parsedTo),
                        )
                    }
                },
                confirmButton = {
                    TextButton(enabled = validRange, onClick = {
                        customFromMs = parsedFrom!!
                        customToMs = parsedTo!!
                        useCustomRange = true
                        showRangeDialog = false
                    }) { Text("Применить") }
                },
                dismissButton = {
                    TextButton({ showRangeDialog = false }) { Text("Отмена") }
                },
            )
        }

        if (showDesignDialog) {
            var draft by remember { mutableStateOf(designCap?.toString() ?: "") }
            val parsed = draft.trim().toIntOrNull()
            val valid = draft.isBlank() || (parsed != null && parsed in 500..30_000)
            AlertDialog(
                onDismissRequest = { showDesignDialog = false },
                title = { Text("Паспортная ёмкость (мАч)") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Номинал модели: S23 Ultra ≈ 5000, Fold/ZF8 ≈ 4400 мАч. " +
                                "Нужен для ориентировочного SOH (≥ 3 зарядок от +30 %). Неверное значение даёт SoH >100%.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it.filter(Char::isDigit).take(5) },
                            label = { Text("Ёмкость, мАч (пусто — сбросить)") },
                            singleLine = true,
                            isError = !valid,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                },
                confirmButton = {
                    TextButton(enabled = valid, onClick = {
                        val next = if (draft.isBlank()) null else parsed
                        Reports.setDesignCapacityMah(c, next)
                        designCap = next
                        showDesignDialog = false
                    }) { Text("Сохранить") }
                },
                dismissButton = {
                    TextButton({ showDesignDialog = false }) { Text("Отмена") }
                },
            )
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ finish() }, contentPadding = PaddingValues(0.dp)) { Text("‹ Назад") }
                Spacer(Modifier.weight(1f))
                TextButton({ refreshToken++ }) { Text("Обновить") }
            }
            Text(
                if (isLocal) "Аналитика · ${Cfg.name(c)}"
                else "Аналитика · ${remoteMeta?.displayTitle ?: selectedDeviceKey}",
                style = MaterialTheme.typography.titleLarge,
            )
            OriginLegend()

            Text("Устройство", style = MaterialTheme.typography.titleSmall)
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                FilterChip(
                    selected = isLocal,
                    onClick = { selectedDeviceKey = "local" },
                    label = { Text("Этот телефон") },
                )
                remoteDevices.filter { it.isFamily || it.key != AnalyticsSync.localDeviceKey(c) }.forEach { d ->
                    FilterChip(
                        selected = selectedDeviceKey == d.selectionId,
                        onClick = { selectedDeviceKey = d.selectionId },
                        label = { Text(d.displayTitle) },
                    )
                }
            }
            if (!Cloud.active()) {
                Text(
                    "Войдите через Google, чтобы видеть аналитику других своих и семейных устройств.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (!isLocal) {
                val syncFmt = remember { SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()) }
                val sync = remoteMeta?.lastSyncAt?.let { syncFmt.format(Date(it)) } ?: "нет"
                val liveLine = remoteLive?.let { lv ->
                    val ageMin = ((System.currentTimeMillis() - lv.ts) / 60_000L).coerceAtLeast(0L)
                    val tStr = lv.temp?.let { " · ${"%.1f".format(it)}°C" } ?: ""
                    val chgStr = if (lv.charging) " · ⚡" else ""
                    val staleNote = if (ageMin >= 30L) " (давно: ${ageMin} мин — устройство может быть выключено)" else ""
                    "Текущие показания: ${lv.pct}%$tStr$chgStr · ${syncFmt.format(Date(lv.ts))}$staleNote"
                }
                val prefix = if (remoteMeta?.isFamily == true) "Семейный доступ (только чтение)" else "Удалённое устройство"
                Text(
                    "$prefix · последняя синхронизация: $sync · ${remoteMeta?.cal ?: ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (liveLine != null) {
                    Text(
                        liveLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else if (remoteMeta?.isFamily == true) {
                    Text(
                        "Устройство сейчас не в сети — показана сохранённая в облаке история.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (remoteMeta != null && !remoteMeta!!.caps.hasCurrent) {
                    Text(
                        "Для этого типа доступен только % (и связанные поля). Ток, ёмкость и SOH не имитируются.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            val rangeFmt = remember { SimpleDateFormat("dd.MM.yy", Locale("ru")) }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                ReportPeriod.entries.forEach { p ->
                    FilterChip(
                        selected = !useCustomRange && period == p,
                        onClick = { useCustomRange = false; period = p },
                        label = { Text(p.label) },
                    )
                }
                FilterChip(
                    selected = useCustomRange,
                    onClick = { showRangeDialog = true },
                    label = {
                        Text(
                            if (useCustomRange) "${rangeFmt.format(Date(customFromMs))}–${rangeFmt.format(Date(customToMs))}"
                            else "Период…"
                        )
                    },
                )
            }

            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            val rep = report
            if (rep != null) {
                // ── 1. Интерактивный график заряда и температуры ──
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Кривая заряда и температуры", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            OriginBadge(DataOrigin.MEASURED)
                        }
                        if (samples.size < 2) {
                            Text(
                                "Недостаточно точек за период «${rep.periodLabel()}» (сейчас: ${samples.size}). " +
                                    "Замеры накапливаются автоматически по событиям батареи без дополнительного расхода.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            BatteryTimelineChart(
                                samples = samples,
                                cal = cal,
                                ccScaled = DevicePassport.isScaledChargeCounter(cal.known, cal.k, designCap),
                            )
                        }
                    }
                }

                // ── 2. Интерактивные столбцы по периоду ──
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Динамика за период", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            OriginBadge(DataOrigin.CALCULATED)
                        }
                        var metric by remember { mutableStateOf(BarMetric.CHARGED_MAH) }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BarMetric.entries.forEach { m ->
                                FilterChip(
                                    selected = metric == m,
                                    onClick = { metric = m },
                                    label = { Text(m.label, fontSize = 12.sp) },
                                )
                            }
                        }
                        PeriodMetricBarChart(buckets = rep.buckets, metric = metric)
                    }
                }

                // ── 3. Сводка за период (зарядка, температура, разряд) ──
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Отчёт · ${rep.periodLabel()}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Text("дней с данными: ${rep.daysWithData}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        MetricLine("Зарядок завершено", "${rep.chargeCount}", DataOrigin.MEASURED)
                        MetricLine(
                            "Получено энергии (счётчик)",
                            if (rep.measuredMahChargeCount > 0) "${rep.totalChargedMah} мАч" else "нет данных",
                            DataOrigin.MEASURED,
                        )
                        MetricLine(
                            "Эквивалентные циклы (за период)",
                            "%.2f".format(rep.equivalentCycles),
                            DataOrigin.CALCULATED,
                        )
                        val powerOrigin = if (rep.hasUncalibratedPower) DataOrigin.ESTIMATED else DataOrigin.CALCULATED
                        MetricLine(
                            "Мощность зарядки (ср / пик)",
                            if (rep.avgPowerW != null || rep.peakPowerW != null)
                                "${rep.avgPowerW?.let { "%.1f".format(it) } ?: "—"} / ${rep.peakPowerW?.let { "%.1f".format(it) } ?: "—"} Вт" +
                                    (rep.peakCurrentA?.let { " · пик %.1f А".format(it) } ?: "")
                            else "нет данных",
                            powerOrigin,
                        )
                        MetricLine(
                            "Средняя скорость зарядки",
                            rep.avgChargeSpeedPctPerHour?.let { "%.1f %%/ч".format(it) } ?: "нет данных",
                            DataOrigin.CALCULATED,
                        )
                        MetricLine(
                            "Температура (мин / ср / макс)",
                            if (rep.minTempC != null && rep.maxTempC != null)
                                "%.1f° / %s / %.1f°".format(
                                    rep.minTempC,
                                    rep.avgTempC?.let { "%.1f°".format(it) } ?: "—",
                                    rep.maxTempC,
                                )
                            else "нет данных",
                            DataOrigin.MEASURED,
                        )
                        if (rep.hotMinutes38 > 0 || rep.hotMinutes41 > 0 || rep.coldMinutes10 > 0) {
                            Text(
                                "Термонагрузка: ≥38° — ${rep.hotMinutes38.roundToInt()} мин · ≥41° — ${rep.hotMinutes41.roundToInt()} мин · <10° — ${rep.coldMinutes10.roundToInt()} мин",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider()
                        MetricLine(
                            "Расход с экраном / без экрана",
                            "${rep.screenOnDrainPctPerHour?.let { "%.1f %%/ч".format(it) } ?: "мало данных"} / " +
                                (rep.screenOffDrainPctPerHour?.let { "%.2f %%/ч".format(it) } ?: "мало данных"),
                            DataOrigin.CALCULATED,
                        )
                        MetricLine(
                            "Глубокий сон (экран выкл.)",
                            rep.deepSleepRatio?.let { "${(it * 100).roundToInt()} %" } ?: "мало данных",
                            DataOrigin.MEASURED,
                        )
                        rep.avgCareScore?.let {
                            MetricLine("Средняя бережность", "${it.roundToInt()} / 100", DataOrigin.CALCULATED)
                        }
                        val ccScaled = DevicePassport.isScaledChargeCounter(cal.known, cal.k, designCap)
                        Text(cal.text(ccScaled).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                // ── 4. Ночной расход энергии ──
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Ночной расход", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            OriginBadge(DataOrigin.CALCULATED)
                        }
                        if (rep.nightWindows.isEmpty()) {
                            Text(
                                "За период «${rep.periodLabel()}» нет завершённых ночных интервалов (≥ 3 ч без ЗУ, экран выключен, 22:00–09:00 или «Не беспокоить»).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            MetricLine(
                                "Средний ночной расход (${rep.nightWindows.size} ноч.)",
                                "%.2f %%/ч".format(rep.avgNightDrainPctPerHour ?: 0.0),
                                DataOrigin.CALCULATED,
                            )
                            val fmt = remember { SimpleDateFormat("dd.MM HH:mm", Locale("ru")) }
                            rep.nightWindows.take(5).forEach { w ->
                                val ds = w.deepSleepRatio?.let { " · сон ${(it * 100).roundToInt()}%" } ?: ""
                                val mah = w.mahDrop?.let { " · −$it мАч" } ?: ""
                                Text(
                                    "${fmt.format(Date(w.startTs))} (${w.durationMin / 60} ч ${w.durationMin % 60} м): " +
                                        "${w.pct0}→${w.pct1}% (${"%.2f".format(w.drainPctPerHour)} %/ч · ${w.rating}$ds$mah)",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }

                // ── 5. Состояние аккумулятора, ёмкость и циклы ──
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Состояние аккумулятора", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            OriginBadge(DataOrigin.ESTIMATED)
                        }
                        val h = rep.health
                        MetricLine(
                            "Аппаратные циклы (контроллер)",
                            h.measuredHardwareCycles?.toString() ?: "контроллер не отдаёт (0 / нет данных)",
                            DataOrigin.MEASURED,
                        )
                        MetricLine(
                            "Расчётные циклы за «${rep.periodLabel()}»",
                            "%.2f".format(h.equivalentCyclesInWindow),
                            DataOrigin.CALCULATED,
                        )
                        if (h.estimatedCapacityMah == null) {
                            Text(
                                "Оценка остаточной ёмкости: недостаточно данных (валидных зарядок от +30 %: ${h.validCapacitySamples} из ${BatteryAnalytics.MIN_HEALTH_SAMPLES}). " +
                                    "Отсутствующие измерения не подменяются предположениями.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            MetricLine(
                                "Оценка ёмкости (медиана по ${h.validCapacitySamples} зар.)",
                                "${h.estimatedCapacityMah} мАч" + (h.capacitySpreadMah?.let { " (±$it)" } ?: ""),
                                DataOrigin.ESTIMATED,
                            )
                            MetricLine("Уверенность оценки", h.confidence.label, DataOrigin.ESTIMATED)
                            if (h.sohPct != null && h.designCapacityMah != null) {
                                val sohLabel = if (h.sohQuality == "unreliable") {
                                    "%.1f %% · недостоверно".format(h.sohPct)
                                } else {
                                    "%.1f %%".format(h.sohPct)
                                }
                                MetricLine(
                                    "Ориентировочный SOH (от ${h.designCapacityMah} мАч)",
                                    sohLabel,
                                    DataOrigin.ESTIMATED,
                                )
                                if (h.sohQuality == "unreliable") {
                                    Text(
                                        "SoH >105% или <50% обычно из‑за неверного паспорта или шкалы %, а не «сверхздоровья». " +
                                            "Fold/ZF8 ≈ 4400 мАч.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            } else {
                                Text(
                                    "Чтобы рассчитать ориентировочный SOH (%), задайте паспортную ёмкость модели.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            h.trendMahPerCharge?.let { tr ->
                                val sign = if (tr >= 0) "+" else ""
                                Text(
                                    "Тренд по выборке: $sign${"%.1f".format(tr)} мАч на зарядку (ориентир)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (isLocal) {
                            OutlinedButton({ showDesignDialog = true }, Modifier.fillMaxWidth()) {
                                Text(
                                    if (designCap != null) "Паспортная ёмкость: $designCap мАч (изменить)"
                                    else "Задать паспортную ёмкость (мАч)"
                                )
                            }
                        }
                    }
                }

                if (!isLocal && remoteCharges.isNotEmpty()) {
                    val chFmt = remember { SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()) }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Зарядки с другого устройства", style = MaterialTheme.typography.titleMedium)
                            remoteCharges.take(12).forEach { ch ->
                                Text(
                                    "${chFmt.format(Date(ch.start))} · " +
                                        "${ch.pct0}→${ch.pct1}% · ${ch.mah?.let { "$it мАч · " } ?: ""}" +
                                        "${ch.type} · ${ch.calText}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
                if (!isLocal && remoteSummary != null) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Сводка из Firebase", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Зарядок: ${remoteSummary!!["chargeCount"] ?: "—"} · " +
                                    "мАч: ${remoteSummary!!["totalChargedMah"] ?: "—"} · " +
                                    "ночь: ${remoteSummary!!["avgNightDrainPctPerHour"] ?: "—"} %/ч · " +
                                    "SOH: ${remoteSummary!!["sohPct"] ?: "—"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                // ── 6. Экспорт и синхронизация межустройственной сводки ──
                if (isLocal) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                actionMsg = "Сохраняю отчёт…"
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) { Reports.exportReportCsv(c, rep) }
                                    actionMsg = if (res.endsWith(".csv")) "Сохранено: Загрузки/Батареи/$res" else res
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Экспорт CSV") }
                        OutlinedButton(
                            onClick = {
                                actionMsg = "Синхронизирую…"
                                scope.launch {
                                    actionMsg = withContext(Dispatchers.IO) { Sheet.pushSummary(c, rep) }
                                }
                            },
                            enabled = Cloud.active(),
                            modifier = Modifier.weight(1f),
                        ) { Text("В Firebase") }
                    }
                    OutlinedButton(
                        onClick = { startActivity(android.content.Intent(c, CalibrationLabActivity::class.java)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Calibration Lab ›") }
                }
                if (actionMsg.isNotEmpty()) {
                    Text(actionMsg, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun OriginLegend() {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        DataOrigin.entries.forEach { OriginBadge(it) }
    }
}

@Composable
private fun OriginBadge(origin: DataOrigin) {
    val bg = when (origin) {
        DataOrigin.MEASURED -> Color(0xFF1F4E3D)
        DataOrigin.CALCULATED -> Color(0xFF1E3A5F)
        DataOrigin.ESTIMATED -> Color(0xFF4F3B1B)
    }
    val fg = when (origin) {
        DataOrigin.MEASURED -> Color(0xFF8FD19E)
        DataOrigin.CALCULATED -> Color(0xFF93C5FD)
        DataOrigin.ESTIMATED -> Color(0xFFFCD34D)
    }
    Text(
        text = origin.label,
        color = fg,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun MetricLine(title: String, value: String, origin: DataOrigin) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        OriginBadge(origin)
    }
}

/**
 * Интерактивный график заряда (%) и температуры (°C).
 * Касание или ведение пальцем показывает точные показания ближайшего замера.
 */
@Composable
private fun BatteryTimelineChart(samples: List<BatterySample>, cal: Charges.Cal, ccScaled: Boolean = false) {
    var selectedIdx by remember(samples) { mutableStateOf<Int?>(null) }
    val minTs = samples.first().ts
    val maxTs = max(minTs + 1L, samples.last().ts)
    val temps = samples.mapNotNull { it.tempC }
    val minT = (temps.minOrNull() ?: 20.0).coerceAtMost(20.0)
    val maxT = (temps.maxOrNull() ?: 40.0).coerceAtLeast(minT + 10.0)
    val fmt = remember { SimpleDateFormat("dd.MM HH:mm", Locale("ru")) }

    fun pickIndex(x: Float, width: Float): Int {
        if (width <= 0f || samples.size <= 1) return 0
        val frac = (x / width).coerceIn(0f, 1f)
        val targetTs = minTs + ((maxTs - minTs) * frac).toLong()
        var best = 0
        var bestDist = Long.MAX_VALUE
        samples.forEachIndexed { idx, s ->
            val d = abs(s.ts - targetTs)
            if (d < bestDist) { bestDist = d; best = idx }
        }
        return best
    }

    val sel = selectedIdx?.let { samples.getOrNull(it) } ?: samples.last()
    val powerText = sel.cur?.let { raw ->
        val a = Charges.amps(raw, cal, ccScaled)
        val w = sel.mv?.let { a * it / 1000.0 }
        val tag = if (cal.known) "" else " (оценка)"
        if (w != null) " · ${"%.1f".format(abs(w))} Вт$tag" else ""
    } ?: ""
    Text(
        "${fmt.format(Date(sel.ts))}: ${sel.pct}%" +
            (sel.tempC?.let { " · ${"%.1f".format(it)}°C" } ?: "") +
            (sel.mv?.let { " · ${"%.2f".format(it / 1000.0)} В" } ?: "") +
            powerText +
            (if (sel.plugged) " · ⚡ ЗУ" else if (sel.scr == 1) " · экран вкл" else " · экран выкл"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
    )

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(180.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF14181F))
            .pointerInput(samples) {
                detectTapGestures { offset -> selectedIdx = pickIndex(offset.x, size.width.toFloat()) }
            }
            .pointerInput(samples) {
                detectDragGestures(
                    onDragStart = { offset -> selectedIdx = pickIndex(offset.x, size.width.toFloat()) },
                    onDrag = { change, _ -> selectedIdx = pickIndex(change.position.x, size.width.toFloat()) },
                )
            }
            .padding(horizontal = 8.dp, vertical = 12.dp),
    ) {
        val w = size.width
        val h = size.height
        val gridPaint = Color(0xFF2A303B)
        listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEach { f ->
            val y = h * f
            drawLine(gridPaint, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
        }

        fun xOf(ts: Long) = ((ts - minTs).toDouble() / (maxTs - minTs)).toFloat().coerceIn(0f, 1f) * w
        fun yPct(pct: Int) = h - (pct.coerceIn(0, 100) / 100f) * h
        fun yTemp(t: Double) = h - (((t - minT) / (maxT - minT)).toFloat().coerceIn(0f, 1f)) * h

        // Подсветка интервалов зарядки
        for (i in 1 until samples.size) {
            if (samples[i - 1].plugged) {
                val x0 = xOf(samples[i - 1].ts)
                val x1 = xOf(samples[i].ts)
                drawRect(Color(0x2230A46C), Offset(x0, 0f), Size(max(1f, x1 - x0), h))
            }
        }

        // Кривая % заряда
        val pctPath = Path()
        samples.forEachIndexed { idx, s ->
            val pt = Offset(xOf(s.ts), yPct(s.pct))
            if (idx == 0) pctPath.moveTo(pt.x, pt.y) else pctPath.lineTo(pt.x, pt.y)
        }
        drawPath(pctPath, Color(Palette.GREEN), style = Stroke(width = 4f, cap = StrokeCap.Round))

        // Кривая температуры (пунктир)
        if (temps.size >= 2) {
            val tPath = Path()
            var started = false
            samples.forEach { s ->
                val t = s.tempC ?: return@forEach
                val pt = Offset(xOf(s.ts), yTemp(t))
                if (!started) { tPath.moveTo(pt.x, pt.y); started = true } else tPath.lineTo(pt.x, pt.y)
            }
            drawPath(
                tPath,
                Color(Palette.YELLOW),
                style = Stroke(width = 2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))),
            )
        }

        // Вертикальный маркер выбранной точки
        val sx = xOf(sel.ts)
        drawLine(Color(0xAAFFFFFF), Offset(sx, 0f), Offset(sx, h), strokeWidth = 2f)
        drawCircle(Color.White, radius = 6f, center = Offset(sx, yPct(sel.pct)))
        sel.tempC?.let { drawCircle(Color(Palette.YELLOW), radius = 5f, center = Offset(sx, yTemp(it))) }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Зелёная линия: заряд (0–100%)", fontSize = 11.sp, color = Color(Palette.TEXT_DIM))
        Text("Жёлтый пунктир: t° (${minT.roundToInt()}–${maxT.roundToInt()}°)", fontSize = 11.sp, color = Color(Palette.TEXT_DIM))
    }
}

/** Интерактивная столбчатая диаграмма по интервалам (касание столбца показывает подробности). */
@Composable
private fun PeriodMetricBarChart(buckets: List<PeriodBucket>, metric: BarMetric) {
    var selected by remember(buckets, metric) { mutableStateOf<Int?>(null) }

    fun valueOf(b: PeriodBucket): Double? = when (metric) {
        BarMetric.CHARGED_MAH -> b.chargedMah.takeIf { it > 0 }?.toDouble()
        BarMetric.NIGHT_DRAIN -> b.nightDrainPctPerHour
        BarMetric.MAX_TEMP -> b.maxTempC
        BarMetric.CARE -> b.avgCare
    }

    val values = buckets.map(::valueOf)
    val maxVal = (values.filterNotNull().maxOrNull() ?: 0.0).coerceAtLeast(1.0)
    val barColor = when (metric) {
        BarMetric.CHARGED_MAH -> Color(Palette.GREEN)
        BarMetric.NIGHT_DRAIN -> Color(Palette.ICE)
        BarMetric.MAX_TEMP -> Color(Palette.YELLOW)
        BarMetric.CARE -> Color(0xFF7F77DD)
    }

    val activeIdx = selected ?: values.indexOfLast { it != null }.takeIf { it >= 0 }
    if (activeIdx != null && activeIdx in buckets.indices) {
        val b = buckets[activeIdx]
        val v = values[activeIdx]
        Text(
            "${b.label}: " + (v?.let { "${"%.1f".format(it)} ${metric.unit}" } ?: "нет данных") +
                (if (b.chargeCount > 0) " · зарядок: ${b.chargeCount}" else ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    } else {
        Text("Нет данных по метрике «${metric.label}» за выбранный период.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(130.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF14181F))
            .pointerInput(buckets, metric) {
                detectTapGestures { offset ->
                    if (buckets.isNotEmpty() && size.width > 0) {
                        selected = ((offset.x / size.width) * buckets.size).toInt().coerceIn(0, buckets.lastIndex)
                    }
                }
            }
            .padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        if (buckets.isEmpty()) return@Canvas
        val slotW = size.width / buckets.size
        val barW = (slotW * 0.58f).coerceAtLeast(6f)
        buckets.forEachIndexed { idx, _ ->
            val v = values[idx]
            val left = idx * slotW + (slotW - barW) / 2f
            if (v != null && v > 0.0) {
                val bh = ((v / maxVal).toFloat().coerceIn(0.05f, 1f)) * size.height
                drawRoundRect(
                    color = if (idx == activeIdx) Color.White else barColor,
                    topLeft = Offset(left, size.height - bh),
                    size = Size(barW, bh),
                    cornerRadius = CornerRadius(6f, 6f),
                )
            } else {
                drawRoundRect(
                    color = Color(0xFF2A303B),
                    topLeft = Offset(left, size.height - 4f),
                    size = Size(barW, 4f),
                    cornerRadius = CornerRadius(2f, 2f),
                )
            }
        }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        buckets.forEachIndexed { idx, b ->
            val show = buckets.size <= 7 || idx == 0 || idx == buckets.lastIndex || idx % 2 == 0
            Text(
                if (show) b.label else "",
                fontSize = 10.sp,
                color = if (idx == activeIdx) Color.White else Color(Palette.TEXT_DIM),
                modifier = Modifier.clickable { selected = idx },
            )
        }
    }
}
