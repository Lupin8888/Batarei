package com.example.gauges

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Calibration Lab — лаборатория калибровки: паспорт, диагностика, мастер,
 * оценка ёмкости, сравнение ЗУ. Не дублирует Charges/ChargeMath — надстраивается над ними.
 */
class CalibrationLabActivity : ComponentActivity() {
    private enum class Tab(val label: String) {
        STATUS("Статус"), WIZARD("Мастер"), SENSORS("Датчики"),
        CAPACITY("Ёмкость"), CHARGERS("ЗУ"), HISTORY("История"),
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { LabScreen() }
            }
        }
    }

    @Composable
    private fun LabScreen() {
        val c = this
        var tab by remember { mutableStateOf(Tab.STATUS) }
        var snap by remember { mutableStateOf(SensorDiagnostics.probe(c)) }
        var passport by remember { mutableStateOf(CalibrationPassport.load(c)) }
        var guided by remember { mutableStateOf(GuidedCalibration.load(c)) }
        var charges by remember { mutableStateOf(Reports.allCharges(c)) }
        var externals by remember { mutableStateOf(loadExternals(c)) }
        var expert by remember { mutableStateOf(false) }
        val fmt = remember { SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()) }

        LaunchedEffect(Unit) {
            while (true) {
                delay(2_000)
                val needCharges = tab == Tab.CAPACITY || tab == Tab.CHARGERS || tab == Tab.HISTORY
                val (nextSnap, nextPassport, nextGuided) = withContext(Dispatchers.IO) {
                    Triple(
                        SensorDiagnostics.probe(c),
                        CalibrationPassport.load(c),
                        GuidedCalibration.load(c),
                    )
                }
                val nextCharges = if (needCharges) withContext(Dispatchers.IO) { Reports.allCharges(c) } else null
                snap = nextSnap
                passport = nextPassport
                guided = nextGuided
                if (nextCharges != null) charges = nextCharges
            }
        }

        Column(Modifier.fillMaxSize()) {
            Text(
                "Calibration Lab",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            Text(
                "${passport.owner.ifBlank { "—" }} · ${passport.model} · ${passport.deviceKey.take(12)}…",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            ScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 8.dp) {
                Tab.entries.forEach { t ->
                    Tab(
                        selected = tab == t,
                        onClick = { tab = t },
                        text = { Text(t.label, style = MaterialTheme.typography.labelLarge) },
                    )
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (tab) {
                    Tab.STATUS -> StatusTab(passport, snap, expert, { expert = it }, fmt)
                    Tab.WIZARD -> WizardTab(guided, snap, {
                        guided = it; passport = CalibrationPassport.load(c); snap = SensorDiagnostics.probe(c)
                    })
                    Tab.SENSORS -> SensorsTab(snap)
                    Tab.CAPACITY -> CapacityTab(charges)
                    Tab.CHARGERS -> ChargersTab(charges, externals) { start, meter ->
                        externals = externals + (start to meter)
                        saveExternals(c, externals)
                    }
                    Tab.HISTORY -> HistoryTab(passport, fmt)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { startActivity(android.content.Intent(c, DiagnosticsActivity::class.java)) },
                        Modifier.weight(1f),
                    ) { Text("Классическая диагностика") }
                    TextButton({ finish() }, Modifier.weight(1f)) { Text("Закрыть") }
                }
            }
        }
    }

    @Composable
    private fun StatusTab(
        passport: CalibrationPassport.Passport,
        snap: DeviceDiagnosticsSnapshot,
        expert: Boolean,
        setExpert: (Boolean) -> Unit,
        fmt: SimpleDateFormat,
    ) {
        val c = this
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Паспорт калибровки", fontWeight = FontWeight.SemiBold)
                Text(passport.status.label, style = MaterialTheme.typography.titleMedium)
                Text(passport.summaryLine(), style = MaterialTheme.typography.bodySmall)
                if (passport.recheckReason.isNotBlank()) {
                    Text("Повтор: ${passport.recheckReason}", color = MaterialTheme.colorScheme.error)
                }
                Text(
                    "Алгоритм ${passport.algorithmVer} · Android ${passport.androidRelease} · " +
                        "последний успех: ${passport.lastSuccessTs?.let { fmt.format(Date(it)) } ?: "—"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(snap.calibrationText, style = MaterialTheme.typography.bodySmall)
                if (snap.lastCalibrationNote.isNotBlank()) {
                    Text("Заметка: ${snap.lastCalibrationNote}", style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (passport.history.isNotEmpty()) {
                        OutlinedButton({
                            if (CalibrationPassport.rollback(c)) {
                                Toast.makeText(c, "Откат выполнен", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("Откат к предыдущей") }
                    }
                }
            }
        }
        snap.health?.let { h ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Сводка проверок", fontWeight = FontWeight.SemiBold)
                    Text(h.summary)
                    h.findings.take(if (expert) 99 else 4).forEach { f ->
                        Text("• [${f.severity.label}] ${f.title}", style = MaterialTheme.typography.bodySmall)
                        if (expert && f.detail.isNotBlank()) {
                            Text("  ${f.detail}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (f.action.isNotBlank()) {
                            Text("  → ${f.action}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    TextButton({ setExpert(!expert) }, Modifier.fillMaxWidth()) {
                        Text(if (expert) "Скрыть подробности" else "Подробности для опытного")
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Программа измерений", fontWeight = FontWeight.SemiBold)
                    h.measurementPlan.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        // Динамика k
        val ks = passport.current?.ks.orEmpty()
        if (ks.size >= 2) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Динамика коэффициента k", fontWeight = FontWeight.SemiBold)
                    MiniChart(ks.mapIndexed { i, v -> i.toFloat() to v.toFloat() }, Color(0xFF7CB342))
                    Text(
                        "n=${ks.size} · медиана ×${"%.2f".format(passport.current?.k)} · CV=${passport.kCv?.let { "%.2f".format(it) } ?: "—"}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    @Composable
    private fun WizardTab(
        guided: GuidedCalibration.State,
        snap: DeviceDiagnosticsSnapshot,
        onChange: (GuidedCalibration.State) -> Unit,
    ) {
        val c = this
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Управляемая калибровка", fontWeight = FontWeight.SemiBold)
                Text(
                    "Шаг: ${guided.step.title}",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (!GuidedCalibration.isActive(c) || guided.step == GuidedCalibration.Step.PRECHECK && guided.startedAt == 0L) {
                    Text(
                        "Интерактивный мастер: диагностика → условия → сбор → расчёт → контроль → подтверждение. " +
                            "Прерывание не меняет рабочий коэффициент.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = {
                            val pct = snap.sensors.find { it.id == "pct" }?.normalized
                                ?.substringBefore(' ')?.toIntOrNull()
                            val cc = snap.sensors.find { it.id == "cc" }?.raw
                                ?.takeIf { it != "нет" }?.toIntOrNull()
                            onChange(GuidedCalibration.begin(c, pct, cc))
                        },
                        Modifier.fillMaxWidth(),
                    ) { Text("Запустить мастер") }
                } else {
                    when (guided.step) {
                        GuidedCalibration.Step.PRECHECK -> {
                            Text("Диагностика:", fontWeight = FontWeight.Medium)
                            snap.health?.findings?.take(5)?.forEach {
                                Text("• [${it.severity.label}] ${it.title}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        GuidedCalibration.Step.CONDITIONS -> {
                            GuidedCalibration.conditionHints(snap).forEach {
                                Text("• $it", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        GuidedCalibration.Step.INSTRUCT -> {
                            GuidedCalibration.instructions().forEach {
                                Text("• $it", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        GuidedCalibration.Step.COLLECT, GuidedCalibration.Step.QUALITY -> {
                            val q = GuidedCalibration.quality(guided)
                            Text(
                                "Качество данных: ${q.score}/100 · Δ${q.deltaPct}% · " +
                                    "ΔмАч ${q.dccMah?.toInt() ?: "—"} · hold ${(q.holdRatio * 100).toInt()}%",
                            )
                            LinearProgressIndicator(
                                progress = { q.score / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            q.blockers.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                            LiveCharts(guided)
                        }
                        GuidedCalibration.Step.COMPUTE, GuidedCalibration.Step.COMPARE -> {
                            val cand = guided.candidate
                            val cur = Charges.cal(c)
                            if (cand != null) {
                                Text(
                                    "Кандидат: ${if (cand.unit == 1000) "мкА" else "мА"} ×${"%.2f".format(cand.k)} " +
                                        "(${if (cand.sign > 0) "+" else "−"} = заряд)",
                                )
                                Text(
                                    "Действующий: " + if (cur.known) "×${"%.2f".format(cur.k)}" else "нет",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (cur.known) {
                                    val rel = (cand.k / cur.k - 1) * 100
                                    Text("Отклонение от действующего: ${"%+.0f".format(rel)}%")
                                }
                            }
                        }
                        GuidedCalibration.Step.CONTROL -> {
                            Text(
                                "Контрольный сеанс: цель +≥${GuidedCalibration.CONTROL_DELTA_PCT}% " +
                                    "или ≥${GuidedCalibration.CONTROL_MAH} мАч; допуск ±${(GuidedCalibration.CONTROL_TOLERANCE * 100).toInt()}%.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            LiveCharts(guided)
                        }
                        GuidedCalibration.Step.CONFIRM -> {
                            Text(guided.controlNote.ifBlank { "Контроль не выполнен" })
                            Text(
                                if (guided.controlOk == true) "Можно принять новый коэффициент."
                                else "Контроль не пройден — можно отклонить или принять на свой риск.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton({ onChange(GuidedCalibration.rejectCandidate(c)) }, Modifier.weight(1f)) {
                                    Text("Отклонить")
                                }
                                Button({ onChange(GuidedCalibration.applyCandidate(c)) }, Modifier.weight(1f)) {
                                    Text("Принять")
                                }
                            }
                        }
                        GuidedCalibration.Step.DONE, GuidedCalibration.Step.ABORTED -> {
                            Text(guided.resultNote)
                        }
                    }
                    if (guided.step != GuidedCalibration.Step.CONFIRM &&
                        guided.step != GuidedCalibration.Step.DONE &&
                        guided.step != GuidedCalibration.Step.ABORTED
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ onChange(GuidedCalibration.abort(c)) }, Modifier.weight(1f)) {
                                Text("Прервать")
                            }
                            Button(
                                onClick = { onChange(GuidedCalibration.advance(c)) },
                                Modifier.weight(1f),
                                enabled = when (guided.step) {
                                    GuidedCalibration.Step.COLLECT -> GuidedCalibration.quality(guided).sufficient
                                    GuidedCalibration.Step.CONTROL -> {
                                        val pct0 = guided.controlPct0 ?: 0
                                        val pct1 = guided.lastPct ?: 0
                                        val dcc = if (guided.controlCc0 != null && guided.lastCc != null)
                                            (guided.lastCc - guided.controlCc0) / 1000.0 else 0.0
                                        (pct1 - pct0) >= GuidedCalibration.CONTROL_DELTA_PCT || dcc >= GuidedCalibration.CONTROL_MAH
                                    }
                                    else -> true
                                },
                            ) { Text("Далее") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun LiveCharts(guided: GuidedCalibration.State) {
        val pts = guided.points
        if (pts.size < 2) {
            Text("Графики появятся после нескольких замеров…", style = MaterialTheme.typography.bodySmall)
            return
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Ток (А, скорр.)", style = MaterialTheme.typography.labelMedium)
                MiniChart(
                    pts.mapIndexed { i, p -> i.toFloat() to (p.amps?.toFloat() ?: 0f) },
                    Color(0xFF42A5F5),
                )
                Text("Сырой ток vs счётчик", style = MaterialTheme.typography.labelMedium)
                val cc0 = pts.firstOrNull()?.cc
                MiniChart(
                    pts.mapIndexed { i, p ->
                        i.toFloat() to ((p.cc?.let { if (cc0 != null) (it - cc0) / 1000.0 else 0.0 } ?: 0.0).toFloat())
                    },
                    Color(0xFFFFB74D),
                )
                pts.lastOrNull()?.tempDc?.let {
                    Text("t=${"%.1f".format(it / 10.0)}°C · %=${pts.last().pct ?: "—"} · st=${pts.last().st}",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    @Composable
    private fun SensorsTab(snap: DeviceDiagnosticsSnapshot) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Режим сбора", fontWeight = FontWeight.SemiBold)
                Text(snap.sampleMode, style = MaterialTheme.typography.bodySmall)
                val caps = snap.capabilities
                Text(
                    "% ${yn(caps.hasPercent)} · °C ${yn(caps.hasTemperature)} · ток ${yn(caps.hasCurrent)} · " +
                        "cc ${yn(caps.hasChargeCounter)} · мВ ${yn(caps.hasVoltage)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        snap.sensors.forEach { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(s.title, fontWeight = FontWeight.SemiBold)
                    Text("Сырое: ${s.raw}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${s.normalized ?: "—"} · ${s.origin.label} · ${s.quality}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (s.detail.isNotBlank()) {
                        Text(s.detail, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    @Composable
    private fun CapacityTab(charges: List<ChargeRecord>) {
        val c = this
        val design = DevicePassport.ensureDesignCapacity(c)
        val a = CapacityLab.assess(charges, design)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Оценка ёмкости", fontWeight = FontWeight.SemiBold)
                Text(a.disclaimer, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (a.medianMah != null) "Медиана ${a.medianMah} мАч · разброс ±${a.spreadMah ?: "—"} · ${a.confidence.label}"
                    else "Недостаточно данных (${a.usableCount}/${CapacityLab.MIN_SAMPLES})",
                )
                a.sohEstimatePct?.let {
                    val q = if (a.sohQuality == "unreliable") " · недостоверно" else ""
                    Text(
                        "Отношение к паспорту${design?.let { " ($it мАч)" } ?: ""}: ${"%.1f".format(it)}%$q",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (a.sohQuality == "unreliable") MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
                a.guidance.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
        a.samples.takeLast(8).reversed().forEach { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Text(
                        "${s.pct0}→${s.pct1}% · ${s.mah} мАч → est ${if (s.usable) "${s.estMah} мАч" else "—"}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (s.rejectReason.isNotBlank()) {
                        Text(s.rejectReason, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    @Composable
    private fun ChargersTab(
        charges: List<ChargeRecord>,
        externals: Map<Long, ChargerLab.ExternalMeter>,
        onExternal: (Long, ChargerLab.ExternalMeter) -> Unit,
    ) {
        val cmp = ChargerLab.compare(charges, externals)
        var meterSid by remember { mutableStateOf<Long?>(null) }
        var meterW by remember { mutableStateOf("") }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Лаборатория ЗУ", fontWeight = FontWeight.SemiBold)
                Text(cmp.powerDisclaimer, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(cmp.thermalInsight)
                cmp.wired?.let { p -> ProfileBlock(p) }
                cmp.wireless?.let { p -> ProfileBlock(p) }
                cmp.guidance.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (cmp.comparablePairs.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Сопоставимые пары", fontWeight = FontWeight.SemiBold)
                    cmp.comparablePairs.take(5).forEach { (w, wl) ->
                        Text(
                            "провод ${w.pct0}→${w.pct1}% ${w.avgW}Вт ${w.tmax ?: "—"}° vs " +
                                "Qi ${wl.pct0}→${wl.pct1}% ${wl.avgW}Вт ${wl.tmax ?: "—"}°",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        Text("Ручной ввод мощности на входе ЗУ (опционально)", fontWeight = FontWeight.Medium)
        charges.takeLast(5).reversed().forEach { ch ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${ch.type} · ${ch.pct0}→${ch.pct1}% · АКБ ${ch.avgW} Вт", style = MaterialTheme.typography.bodySmall)
                    externals[ch.start]?.let {
                        Text("Внешний ввод: ${it.inputAvgW} Вт · КПД≈${
                            ChargerLab.metricsFrom(ch, it).estimatedEfficiency?.let { e -> "${(e * 100).toInt()}%" } ?: "—"
                        }", style = MaterialTheme.typography.bodySmall)
                    }
                    if (meterSid == ch.start) {
                        OutlinedTextField(
                            meterW, { meterW = it },
                            label = { Text("Средняя мощность на входе, Вт") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        Button({
                            meterW.replace(',', '.').toDoubleOrNull()?.let { w ->
                                onExternal(ch.start, ChargerLab.ExternalMeter(w, null, "ручной ввод"))
                                meterSid = null
                                meterW = ""
                            }
                        }, Modifier.fillMaxWidth()) { Text("Сохранить") }
                    } else {
                        TextButton({ meterSid = ch.start; meterW = "" }, Modifier.fillMaxWidth()) {
                            Text("Указать внешний замер")
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ProfileBlock(p: ChargerLab.TypeProfile) {
        Text(
            "${p.typeLabel}: ${p.sessionCount} сессий · ср ${p.avgPowerW ?: "—"} Вт · пик ${p.peakPowerW ?: "—"} · " +
                "tmax ${p.avgTmaxC ?: "—"}° · Δt ${p.avgDeltaTempC ?: "—"}° · бережность ${p.avgCare ?: "—"}",
            style = MaterialTheme.typography.bodySmall,
        )
        p.notes.forEach { Text("  · $it", style = MaterialTheme.typography.bodySmall) }
    }

    @Composable
    private fun HistoryTab(passport: CalibrationPassport.Passport, fmt: SimpleDateFormat) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Решения калибровки", fontWeight = FontWeight.SemiBold)
                if (passport.decisions.isEmpty()) {
                    Text("Пока пусто — появятся после авто/управляемых сессий.", style = MaterialTheme.typography.bodySmall)
                }
                passport.decisions.takeLast(20).reversed().forEach { d ->
                    Text(
                        "${fmt.format(Date(d.ts))} · ${if (d.accepted) "✓" else "✗"} ${d.source}: ${d.reason}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (passport.history.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("История коэффициентов (для отката)", fontWeight = FontWeight.SemiBold)
                    passport.history.takeLast(10).reversed().forEach { h ->
                        Text(
                            "${fmt.format(Date(h.ts))} · ×${"%.2f".format(h.k)} · ${h.source} · ${h.note}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun MiniChart(points: List<Pair<Float, Float>>, color: Color) {
        if (points.size < 2) return
        val ys = points.map { it.second }
        val minY = ys.min()
        val maxY = max(ys.max(), minY + 1e-3f)
        Canvas(Modifier.fillMaxWidth().height(72.dp)) {
            val w = size.width
            val h = size.height
            val path = Path()
            points.forEachIndexed { i, (_, y) ->
                val x = i.toFloat() / (points.size - 1) * w
                val yy = h - (y - minY) / (maxY - minY) * h
                if (i == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
            }
            drawPath(path, color, style = Stroke(width = 3f))
            // zero line if range crosses 0
            if (minY < 0 && maxY > 0) {
                val zy = h - (0f - minY) / (maxY - minY) * h
                drawLine(Color.Gray.copy(alpha = 0.4f), Offset(0f, zy), Offset(w, zy), strokeWidth = 1f)
            }
        }
    }

    private fun yn(v: Boolean) = if (v) "да" else "нет"

    private fun loadExternals(c: android.content.Context): Map<Long, ChargerLab.ExternalMeter> = try {
        val o = org.json.JSONObject(Cfg.p(c).getString("chargerLabExternals", "{}") ?: "{}")
        o.keys().asSequence().mapNotNull { k ->
            val sid = k.toLongOrNull() ?: return@mapNotNull null
            val m = o.getJSONObject(k)
            sid to ChargerLab.ExternalMeter(
                inputAvgW = if (m.isNull("avg")) null else m.optDouble("avg"),
                inputPeakW = if (m.isNull("peak")) null else m.optDouble("peak"),
                note = m.optString("note"),
            )
        }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }

    private fun saveExternals(c: android.content.Context, map: Map<Long, ChargerLab.ExternalMeter>) {
        val o = org.json.JSONObject()
        map.forEach { (k, v) ->
            o.put(
                k.toString(),
                org.json.JSONObject()
                    .put("avg", v.inputAvgW ?: org.json.JSONObject.NULL)
                    .put("peak", v.inputPeakW ?: org.json.JSONObject.NULL)
                    .put("note", v.note),
            )
        }
        Cfg.p(c).edit().putString("chargerLabExternals", o.toString()).apply()
    }
}
