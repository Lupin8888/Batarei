package com.example.gauges

import android.os.Bundle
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
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Диагностический экран: датчики, качество данных, калибровка, режим опроса.
 * Различает измеренные / нормализованные / расчётные значения; пустые поля не заполняет.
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
        var snap by remember { mutableStateOf(SensorDiagnostics.probe(c)) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(2_000)
                snap = SensorDiagnostics.probe(c)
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
            Text("Обновлено ${fmt.format(Date(snap.capturedAt))} · схема аналитики v${snap.schemaVersion}",
                style = MaterialTheme.typography.bodySmall)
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
                        "Последняя синхронизация аналитики: " +
                            (snap.lastSyncTs?.let { fmt.format(Date(it)) } ?: "ещё не было"),
                        style = MaterialTheme.typography.bodySmall,
                    )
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
                        if (s.detail.isNotBlank()) Text(s.detail, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    Text(
                        "Абсолютная калибровка тока/напряжения относительно зарядного устройства " +
                            "требует внешнего эталонного прибора. Программная проверка сверяет ∫ток с ΔCHARGE_COUNTER " +
                            "и отбрасывает сессии с удержанием порога.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton({ finish() }, Modifier.fillMaxWidth()) { Text("Закрыть") }
        }
    }

    private fun yn(v: Boolean) = if (v) "да" else "нет"
}
