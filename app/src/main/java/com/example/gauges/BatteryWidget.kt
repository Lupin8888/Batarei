package com.example.gauges

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.layout.*
import androidx.glance.text.*
import androidx.glance.unit.ColorProvider
import com.example.gauges.shared.*
import java.text.SimpleDateFormat
import java.util.*

private fun cp(argb: Int) = ColorProvider(Color(argb))

class BatteryWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val revision = widgetRevision(context)
            val (rows, updated) = remember(revision) { PhoneCirclePrefs.visible(context) to Store.updated(context) }
            Content(rows, updated)
        }
    }

    @Composable
    private fun Content(rows: List<Gauge>, upd: Long) {
        Column(GlanceModifier.fillMaxSize().background(Color(0xFF14181F)).cornerRadius(20.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp).clickable(actionStartActivity<MainActivity>())) {
            Row(GlanceModifier.fillMaxWidth().padding(bottom = 2.dp)) {
                Text("Батареи", GlanceModifier.defaultWeight(),
                    TextStyle(color = cp(0xFFFFFFFF.toInt()), fontSize = 13.sp, fontWeight = FontWeight.Bold))
                if (upd > 0) Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(upd)),
                    style = TextStyle(color = cp(Palette.TEXT_DIM), fontSize = 11.sp))
            }
            if (rows.isEmpty()) Text("Нажмите, чтобы настроить", style = TextStyle(color = cp(0xFFFFFFFF.toInt())))
            LazyColumn {
                items(rows) { r -> GaugeRow(r) }
            }
        }
    }

    @Composable
    private fun GaugeRow(r: Gauge) {
        val col = Palette.forPct(r.pct)
        val age = ageText(r.ts)
        Column(GlanceModifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Image(ImageProvider(r.icon()), r.kind, GlanceModifier.size(14.dp),
                    colorFilter = ColorFilter.tint(cp(Palette.TEXT_DIM)))
                if (r.badge.isNotEmpty()) Text(" " + r.badge, style = TextStyle(color = cp(r.badgeColor), fontSize = 12.sp, fontWeight = FontWeight.Bold))
                Text(" " + r.name + (if (age.isNotEmpty()) " · $age" else ""), GlanceModifier.defaultWeight(),
                    TextStyle(color = cp(0xFFD0D5DD.toInt()), fontSize = 12.sp), maxLines = 1)
                r.temp?.let { t ->
                    Text(tempText(t) + "  ", style = TextStyle(color = cp(Palette.forTemp(t)), fontSize = 12.sp))
                }
                Text((if (r.charging) "⚡" else "") + "${r.pct}%",
                    style = TextStyle(color = cp(0xFFFFFFFF.toInt()), fontSize = 13.sp, fontWeight = FontWeight.Bold))
            }
            LinearProgressIndicator(r.pct / 100f, GlanceModifier.fillMaxWidth().height(5.dp).padding(top = 2.dp),
                color = cp(col), backgroundColor = cp(Palette.TRACK))
        }
    }
}

class BatteryWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BatteryWidget()
}
