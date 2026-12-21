package com.example.gauges

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Диагностика: датчики, проверки качества, программа измерений, режим калибровочной сессии.
 */
class DiagnosticsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { DiagnosticsScreen() }
            }
        }
    }

    @Composable
    private fun DiagnosticsScreen() {
        val c = this
        val scope = rememberCoroutineScope()
        var snap by remember { mutableStateOf(SensorDiagnostics.probe(c)) }
        var exportMsg by remember { mutableStateOf<String?>(null) }
        var exporting by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(2_000)
                snap = withContext(Dispatchers.IO) { SensorDiagnostics.probe(c) }
            }
        }
        val fmt = remember { SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()) }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Диагностика батареи", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "${snap.deviceName} · ${snap.model} · Android ${snap.androidRelease} · приложение ${snap.appVersion}",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(
                onClick = { startActivity(android.content.Intent(c, CalibrationLabActivity::class.java)) },
                Modifier.fillMaxWidth(),
            ) { Text("Открыть Calibration Lab ›") }
            Text(
                "Обновлено ${fmt.format(Date(snap.capturedAt))} · схема аналитики v${snap.schemaVersion}",
                style = MaterialTheme.typography.bodySmall,
            )

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Режим сбора", fontWeight = FontWeight.SemiBold)
                    Text(snap.sampleMode, style = MaterialTheme.typography.bodySmall)
                    Text("Калибровка", fontWeight = FontWeight.SemiBold)
                    Text(snap.calibrationText, style = MaterialTheme.typography.bodySmall)
                    if (snap.lastCalibrationNote.isNotBlank()) {
                        Text("Последняя сессия: ${snap.lastCalibrationNote}", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "Синхронизация аналитики: " +
                            (snap.lastSyncTs?.let { fmt.format(Date(it)) } ?: "ещё не было"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            snap.health?.let { h ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Проверки", fontWeight = FontWeight.SemiBold)
                        Text(h.summary, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "SOH-выборка: ${if (h.sohReady) "достаточна" else "мало"} · " +
                                "k стабилен: ${if (h.calStable) "да" else "нет"} · " +
                                "hold-gate: ${if (h.holdRejectOk) "ок" else "проверить"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        h.findings.forEach { f ->
                            Text(
                                "• [${f.severity.label}] ${f.title}: ${f.detail}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (f.action.isNotBlank()) {
                                Text(
                                    "  → ${f.action}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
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

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Калибровочная сессия", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Сверка ∫тока с ΔCHARGE_COUNTER на аккумуляторе. Не калибрует зарядный блок.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val sess = snap.session
                    if (sess == null || !sess.active) {
                        Button(
                            onClick = {
                                val pct = snap.sensors.find { it.id == "pct" }?.normalized
                                    ?.substringBefore(' ')?.toIntOrNull()
                                val ccRaw = snap.sensors.find { it.id == "cc" }?.raw
                                    ?.takeIf { it != "нет" }?.toIntOrNull()
                                CalibrationSession.start(c, pct, ccRaw)
                                snap = SensorDiagnostics.probe(c)
                                Toast.makeText(c, "Сессия начата — заряжайте без порога 80/85%", Toast.LENGTH_LONG).show()
                            },
                            Modifier.fillMaxWidth(),
                        ) { Text("Начать сессию") }
                    } else {
                        Text(
                            "Прирост ${sess.deltaPct}% (цель ≥${sess.targetDeltaPct}%) · " +
                                "ΔмАч ${sess.dccMah?.toInt() ?: "—"} (цель ≥${sess.targetMah}) · " +
                                "hold ${(sess.holdRatio * 100).toInt()}% · ток ${(sess.integShare * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (sess.sufficient) {
                            Text(
                                "Условий достаточно — можно завершить и экспортировать CSV.",
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            sess.blockers.forEach {
                                Text("• $it", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        sess.guidance.forEach {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    CalibrationSession.cancel(c)
                                    snap = SensorDiagnostics.probe(c)
                                },
                                Modifier.weight(1f),
                            ) { Text("Отменить") }
                            Button(
                                onClick = {
                                    val note = if (sess.sufficient) "калибровочная сессия: данных достаточно"
                                    else "калибровочная сессия: досрочно (${sess.blockers.firstOrNull() ?: "условия"})"
                                    CalibrationSession.finish(c, note)
                                    snap = SensorDiagnostics.probe(c)
                                },
                                Modifier.weight(1f),
                            ) { Text("Завершить") }
                        }
                    }
                    Button(
                        onClick = {
                            if (exporting) return@Button
                            val health = snap.health ?: return@Button
                            exporting = true
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    val samples = Reports.samplesSince(c, System.currentTimeMillis() - 2L * 86_400_000L)
                                    CalibrationSession.exportCsv(c, samples, health)
                                }
                                exportMsg = result.fold(
                                    onSuccess = { "CSV: ${it.absolutePath}" },
                                    onFailure = { "Ошибка экспорта: ${it.message}" },
                                )
                                exporting = false
                            }
                        },
                        Modifier.fillMaxWidth(),
                        enabled = snap.health != null && !exporting,
                    ) { Text(if (exporting) "Экспорт…" else "Экспорт CSV диагностики") }
                    exportMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }

            Text("Датчики", style = MaterialTheme.typography.titleMedium)
            snap.sensors.forEach { s ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(s.title, fontWeight = FontWeight.SemiBold)
                        Text("Сырое: ${s.raw}", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Норм./расчёт: ${s.normalized ?: "—"} · ${s.origin.label}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text("Качество: ${s.quality}", style = MaterialTheme.typography.bodySmall)
                        if (s.detail.isNotBlank()) {
                            Text(
                                s.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Возможности устройства", fontWeight = FontWeight.SemiBold)
                    val caps = snap.capabilities
                    Text(
                        "%: ${yn(caps.hasPercent)} · °C: ${yn(caps.hasTemperature)} · ток: ${yn(caps.hasCurrent)} · " +
                            "счётчик: ${yn(caps.hasChargeCounter)} · энергия: ${yn(caps.hasEnergyCounter)} · " +
                            "мВ: ${yn(caps.hasVoltage)} · циклы: ${yn(caps.hasHardwareCycles)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    caps.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                }
            }
            TextButton({ finish() }, Modifier.fillMaxWidth()) { Text("Закрыть") }
        }
    }

    private fun yn(v: Boolean) = if (v) "да" else "нет"
}
