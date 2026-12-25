package com.example.gauges

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Настройки одного виджета «Круги», открываются из самого виджета:
 * долгое нажатие → «Настройки» (системное меню One UI) или касание круга → «Настройки виджета».
 * Сверху — живой предпросмотр в размере этого виджета.
 */
class WidgetSettingsActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        // Для системного окна настройки: виджет остаётся на экране, даже если закрыть окно «назад».
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))

        val dens = resources.displayMetrics.density
        val opts = AppWidgetManager.getInstance(this).getAppWidgetOptions(id)
        val wDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250).coerceAtLeast(40)
        val hDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 50).coerceAtLeast(40)
        val data = Store.load(this)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(shape = MaterialTheme.shapes.extraLarge) {
                    var st by remember { mutableStateOf(WCfg.of(this@WidgetSettingsActivity, id)) }
                    var saved by remember { mutableStateOf(st) }
                    val scope = rememberCoroutineScope()
                    fun save(close: Boolean = false) {
                        WCfg.save(this@WidgetSettingsActivity, id, saved, st)
                        saved = st
                        scope.launch {
                            updateCircleWidget(applicationContext, id)
                            if (close) finish()
                        }
                    }

                    // предпросмотр: тот же рисовальщик и лимит Bitmap, что у виджета, в его текущем размере
                    val rawW = max(1, (wDp * dens).toInt()); val rawH = max(1, (hDp * dens).toInt())
                    val m = ArcRenderer.cappedRenderMetrics(rawW, rawH, dens)
                    val g = ArcRenderer.grid(m.widthPx, m.heightPx, m.density, st.scale, st.rowMode)
                    val bmp = remember(st) {
                        ArcRenderer.render(this@WidgetSettingsActivity, m.widthPx, m.heightPx, g,
                            Slots.resolve(this@WidgetSettingsActivity, id, g.cols * g.rows, data), st, m.density)
                    }

                    Column(Modifier.padding(20.dp).widthIn(min = 300.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Настройки виджета", style = MaterialTheme.typography.titleLarge)
                        Image(bmp.asImageBitmap(), "Предпросмотр", Modifier.fillMaxWidth().heightIn(max = 220.dp),
                            contentScale = ContentScale.Fit)
                        Text("Сейчас: ${g.cols}×${g.rows}, кругов ${g.cols * g.rows}. Размер виджета ${wDp}×${hDp} dp.",
                            style = MaterialTheme.typography.bodySmall)
                        Text("Ряды", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "Авто", 1 to "1 ряд", 2 to "2 ряда").forEach { (mode, label) ->
                                if (st.rowMode == mode) {
                                    Button({ val n = st.copy(rowMode = mode); st = n; save() }) { Text(label) }
                                } else {
                                    OutlinedButton({ val n = st.copy(rowMode = mode); st = n; save() }) { Text(label) }
                                }
                            }
                        }
                        // те же настройки и в том же порядке, что в приложении; в режиме «2 ряда» верх ползунка открыт для увеличения кругов
                        val fit = if (st.rowMode == 2) SizeCfg.MAX else SizeCfg.maxFit(m.widthPx, m.heightPx, m.density).coerceIn(0.45f, SizeCfg.MAX)
                        CircleControls(st, fit,
                            if (st.rowMode == 2) "Принудительно 2 ряда: можно увеличивать размер кругов (при крупном масштабе колонок станет меньше)."
                            else if (fit < SizeCfg.MAX) "Больше ${(fit * 100).roundToInt()} % не помещается по высоте. Растяните виджет вниз — круги станут крупнее." else null,
                            { st = it }, { st = it; save() }, minScale = 0.45f)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton({
                                WCfg.reset(this@WidgetSettingsActivity, id)
                                st = WCfg.of(this@WidgetSettingsActivity, id)
                                saved = st
                                scope.launch { updateCircleWidget(applicationContext, id) }
                            }) { Text("Как в приложении") }
                            Spacer(Modifier.weight(1f))
                            Button({ save(close = true) }) { Text("Готово") }
                        }
                    }
                }
            }
        }
    }
}
