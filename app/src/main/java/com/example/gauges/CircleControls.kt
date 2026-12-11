package com.example.gauges

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Один и тот же набор настроек «Кругов» для экрана приложения (общие) и для окна одного виджета (личные).
 * Порядок, подписи и диапазоны везде одинаковые: размер кругов → шрифт → фон.
 * onChange — значение двигается (перерисовать подпись/предпросмотр), onCommit — палец отпущен (сохранить).
 */
@Composable
fun CircleControls(st: WSet, maxScale: Float, sizeNote: String?, onChange: (WSet) -> Unit, onCommit: (WSet) -> Unit,
                   minScale: Float = 0.6f, showBg: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val shown = st.scale.coerceIn(minScale, maxScale)
        Text("Размер кругов: ${pct(shown)}")
        Slider(shown, { onChange(st.copy(scale = it)) }, valueRange = minScale..maxScale, onValueChangeFinished = { onCommit(st) })
        if (sizeNote != null) Text(sizeNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)

        Spacer(Modifier.height(4.dp))
        Text("Шрифт температуры (сверху): ${pct(st.fsTemp)}")
        Slider(st.fsTemp, { onChange(st.copy(fsTemp = it)) }, valueRange = 0.6f..1.6f, onValueChangeFinished = { onCommit(st) })
        Text("Шрифт заряда (снизу): ${pct(st.fsCharge)}")
        Slider(st.fsCharge, { onChange(st.copy(fsCharge = it)) }, valueRange = 0.6f..1.6f, onValueChangeFinished = { onCommit(st) })

        if (!showBg) return@Column   // на часах фон всегда чёрный
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Фон", Modifier.weight(1f))
            Switch(st.bgOn, { val n = st.copy(bgOn = it); onChange(n); onCommit(n) })
        }
        if (st.bgOn) {
            Text("Плотность фона: ${pct(st.bgAlpha)}")
            Slider(st.bgAlpha, { onChange(st.copy(bgAlpha = it)) }, valueRange = 0.1f..1f, onValueChangeFinished = { onCommit(st) })
        } else Text("Круги лежат прямо на обоях.", style = MaterialTheme.typography.bodySmall)
    }
}

private fun pct(v: Float) = "${(v * 100).roundToInt()} %"

/** Общие настройки «Кругов» из приложения. */
object CommonCircles {
    fun load(c: Context) = WSet(SizeCfg.scale(c), BgCfg.on(c), BgCfg.alpha(c), FontCfg.temp(c), FontCfg.charge(c))
    val DEFAULT = WSet(SizeCfg.DEF, true, 1f, FontCfg.DEF_TEMP, FontCfg.DEF_CHARGE)

    /** Записать только изменённые группы: каждая общая настройка снимает личные значения этой группы у всех виджетов. */
    fun save(c: Context, old: WSet, s: WSet) {
        if (s.scale != old.scale) SizeCfg.set(c, s.scale)
        if (s.fsTemp != old.fsTemp || s.fsCharge != old.fsCharge) FontCfg.set(c, s.fsTemp, s.fsCharge)
        if (s.bgOn != old.bgOn || s.bgAlpha != old.bgAlpha) BgCfg.set(c, s.bgOn, s.bgAlpha)
    }

    /**
     * Верх ползунка в приложении: сколько помещается в самый крупный виджет «Круги» на экране.
     * Без этого в приложении можно было поставить 300 %, а виджеты показывали бы свой предел.
     */
    fun maxScale(c: Context): Float {
        val am = AppWidgetManager.getInstance(c); val dens = c.resources.displayMetrics.density
        val fits = arcReceivers
            .flatMap { am.getAppWidgetIds(ComponentName(c, it)).toList() }
            .map { id ->
                val o = am.getAppWidgetOptions(id)
                val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0); val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
                if (w <= 0 || h <= 0) SizeCfg.MAX else SizeCfg.maxFit((w * dens).toInt(), (h * dens).toInt(), dens)
            }
        return (fits.maxOrNull() ?: SizeCfg.MAX).coerceIn(0.61f, SizeCfg.MAX)
    }
}
