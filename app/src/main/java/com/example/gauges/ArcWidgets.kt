package com.example.gauges

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.graphics.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.*
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.layout.*
import com.example.gauges.shared.*
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * «Круги» в стиле Samsung «Состояние аккумулятора»: дуга с разрывом внизу, иконка внутри,
 * число в разрыве, ⚡ при зарядке, мелкая температура под числом. Рисуется одной картинкой
 * точно под размер виджета, поэтому выглядит одинаково на любом лаунчере.
 */
class ArcWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // Сетка не задана заранее: сколько кругов помещается в реальный размер виджета,
        // столько и рисуем. Растянули — круги добавились, сузили — лишние ушли.
        val appId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        provideContent {
            val revision = widgetRevision(context, appId)
            Content(context, appId, revision)
        }
    }

    @Composable
    private fun Content(c: Context, appId: Int, revision: Int) {
        val size: DpSize = LocalSize.current
        val d = c.resources.displayMetrics.density
        val rawW = max(1, (size.width.value * d).toInt())
        val rawH = max(1, (size.height.value * d).toInt())
        val m = ArcRenderer.cappedRenderMetrics(rawW, rawH, d)
        val st = remember(revision) { WCfg.of(c, appId) }
        val g = ArcRenderer.grid(m.widthPx, m.heightPx, m.density, st.scale, st.rowMode)
        val count = g.cols * g.rows
        val slots = remember(revision, count) { Slots.resolve(c, appId, count, Store.load(c)) }
        val bmp = ArcRenderer.render(c, m.widthPx, m.heightPx, g, slots, st, m.density)
        Box(GlanceModifier.fillMaxSize()) {
            Image(ImageProvider(bmp), "Заряд устройств", GlanceModifier.fillMaxSize(),
                contentScale = androidx.glance.layout.ContentScale.FillBounds)
            // Невидимые «кнопки» поверх кругов: касание круга → выбор устройства для этого места.
            // В строке/столбце Glance не больше 10 элементов, поэтому длинные ряды делим на группы по 10.
            Column(GlanceModifier.fillMaxSize().padding(horizontal = (g.padX / m.density).dp, vertical = (g.padY / m.density).dp)) {
                (0 until g.rows).chunked(10).forEach { rowGroup ->
                    Column {
                        rowGroup.forEach { r ->
                            Row(GlanceModifier.height((g.ch / m.density).dp)) {
                                (0 until g.cols).chunked(10).forEach { colGroup ->
                                    Row {
                                        colGroup.forEach { col ->
                                            val i = r * g.cols + col
                                            Box(GlanceModifier.width((g.cw / m.density).dp).height((g.ch / m.density).dp)
                                                .clickable(actionStartActivity<PickActivity>(
                                                    actionParametersOf(PickActivity.KEY_WIDGET to appId, PickActivity.KEY_SLOT to i,
                                                        PickActivity.KEY_COUNT to slots.size)))) {}
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Размер кругов: множитель к базовому диаметру, ползунок в настройках. От него зависит, сколько кругов влезет. */
object SizeCfg {
    const val BASE_DP = 29f        // диаметр круга при 100 % (как в 0.9 на внешнем экране Fold)
    const val DEF = 1.0f
    const val MAX = 3.0f
    fun scale(c: Context) = Cfg.p(c).getFloat("circleScale", DEF)
    fun set(c: Context, v: Float) { Cfg.p(c).edit().putFloat("circleScale", v).apply() }
    /** Какой размер вообще помещается по высоте и ширине виджета (в долях от 100 %). */
    fun maxFit(wPx: Int, hPx: Int, dens: Float) = min(hPx / 1.41f, wPx / 1.90f) / (BASE_DP * dens)
}

/**
 * Настройки одного виджета. Если у виджета своих настроек нет, берутся общие из приложения.
 * Свои задаются из самого виджета: долгое нажатие → «Настройки» или касание круга → «Настройки виджета».
 */
data class WSet(val scale: Float, val bgOn: Boolean, val bgAlpha: Float, val fsTemp: Float, val fsCharge: Float, val rowMode: Int = 0)

object WCfg {
    private val styleKeys = listOf("circleScale", "bgOn", "bgAlpha", "fsTemp", "fsCharge", "rowMode")

    fun affects(id: Int, key: String) = key in styleKeys || styleKeys.any { k(it, id) == key }

    private fun k(key: String, id: Int) = "${key}_w$id"
    /** Виджет стоит на экране блокировки (хост сообщает категорию keyguard). */
    fun onLockScreen(c: Context, id: Int) = try {
        android.appwidget.AppWidgetManager.getInstance(c).getAppWidgetOptions(id)
            .getInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, -1) ==
            android.appwidget.AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD
    } catch (e: Exception) { false }
    fun of(c: Context, id: Int): WSet {
        val p = Cfg.p(c)
        return WSet(
            p.getFloat(k("circleScale", id), SizeCfg.scale(c)),
            p.getBoolean(k("bgOn", id), if (onLockScreen(c, id)) false else BgCfg.on(c)),   // на экране блокировки — без фона
            p.getFloat(k("bgAlpha", id), BgCfg.alpha(c)),
            p.getFloat(k("fsTemp", id), FontCfg.temp(c)),
            p.getFloat(k("fsCharge", id), FontCfg.charge(c)),
            p.getInt(k("rowMode", id), 0).coerceIn(0, 2))
    }
    /** Сохраняет только то, что поменяли в этом виджете; остальное продолжает идти из общих настроек. */
    fun save(c: Context, id: Int, old: WSet, s: WSet) = Cfg.p(c).edit().apply {
        if (s.scale != old.scale) putFloat(k("circleScale", id), s.scale)
        if (s.bgOn != old.bgOn) putBoolean(k("bgOn", id), s.bgOn)
        if (s.bgAlpha != old.bgAlpha) putFloat(k("bgAlpha", id), s.bgAlpha)
        if (s.fsTemp != old.fsTemp) putFloat(k("fsTemp", id), s.fsTemp)
        if (s.fsCharge != old.fsCharge) putFloat(k("fsCharge", id), s.fsCharge)
        if (s.rowMode != old.rowMode) putInt(k("rowMode", id), s.rowMode.coerceIn(0, 2))
    }.apply()
    /** Есть ли у этого виджета свои (личные) настройки поверх общих. */
    fun hasOverrides(c: Context, id: Int): Boolean {
        val p = Cfg.p(c)
        return styleKeys.any { p.contains(k(it, id)) }
    }
    /** Есть ли хотя бы у одного виджета личные настройки. */
    fun hasAnyOverrides(c: Context): Boolean =
        Cfg.p(c).all.keys.any { name -> styleKeys.any { name.startsWith("${it}_w") } }
    /** Активные ID всех виджетов «Круги» на экране. */
    fun activeWidgetIds(c: Context): List<Int> {
        val am = AppWidgetManager.getInstance(c)
        return arcReceivers.flatMap { am.getAppWidgetIds(android.content.ComponentName(c, it)).toList() }.distinct()
    }
    /** Явный сброс личных настроек всех виджетов (по кнопке пользователя). */
    fun clearAll(c: Context, vararg keys: String) {
        val target = if (keys.isEmpty()) styleKeys else keys.toList()
        val p = Cfg.p(c); val e = p.edit()
        p.all.keys.filter { name -> target.any { name.startsWith("${it}_w") } }.forEach { e.remove(it) }
        e.apply()
    }
    fun reset(c: Context, id: Int) = Cfg.p(c).edit().apply {
        styleKeys.forEach { remove(k(it, id)) }
    }.apply()
}

/** Фон «Кругов»: включён или нет и насколько плотный (0–100 %). Без фона круги лежат прямо на обоях. */
object BgCfg {
    fun on(c: Context) = Cfg.p(c).getBoolean("bgOn", true)
    fun alpha(c: Context) = Cfg.p(c).getFloat("bgAlpha", 1f)
    fun set(c: Context, on: Boolean, alpha: Float) {
        Cfg.p(c).edit().putBoolean("bgOn", on).putFloat("bgAlpha", alpha).apply()
    }
}

/**
 * Какое устройство в каком круге. Для каждого виджета хранится карта «номер места → устройство».
 * Место без выбора заполняется по порядку оставшимися устройствами; когда устройства кончились — «+».
 * "-" — место нарочно оставлено пустым.
 */
object Slots {
    const val EMPTY = CircleSlots.EMPTY
    fun key(g: Gauge) = CircleSlots.key(g)
    fun preferenceKey(id: Int) = "slots_$id"
    fun get(c: Context, id: Int): Map<Int, String> = try {
        val o = JSONObject(Cfg.p(c).getString(preferenceKey(id), "{}") ?: "{}")
        o.keys().asSequence().associate { it.toInt() to o.getString(it) }
    } catch (e: Exception) { emptyMap() }
    /** value = null — вернуть место в автозаполнение. */
    fun set(c: Context, id: Int, slot: Int, value: String?) =
        save(c, id, CircleSlots.set(get(c, id), slot, value, Cloud.renamedLocal(c)))

    fun save(c: Context, id: Int, slots: Map<Int, String>) {
        val json = JSONObject()
        slots.forEach { (key, value) -> json.put(key.toString(), value) }
        Cfg.p(c).edit().putString(preferenceKey(id), json.toString()).apply()
    }

    fun clear(c: Context, id: Int) = Cfg.p(c).edit().remove(preferenceKey(id)).apply()

    fun resolve(c: Context, id: Int, n: Int, data: List<Gauge>): List<Gauge?> =
        CircleSlots.resolve(get(c, id), n, data, PhoneCirclePrefs.get(c), Cloud.renamedLocal(c))

}

/** Размер шрифта в «Кругах»: множители к базовому размеру, настраиваются ползунками. */
object FontCfg {
    const val DEF_TEMP = 1.10f     // градусы +10 %
    const val DEF_CHARGE = 0.90f   // заряд −10 %
    fun temp(c: Context) = Cfg.p(c).getFloat("fsTemp", DEF_TEMP)
    fun charge(c: Context) = Cfg.p(c).getFloat("fsCharge", DEF_CHARGE)
    fun set(c: Context, temp: Float, charge: Float) {
        Cfg.p(c).edit().putFloat("fsTemp", temp).putFloat("fsCharge", charge).apply()
    }
}

object ArcRenderer {
    private const val BG = 0xFF1E2024.toInt()
    /** Предел площади Bitmap виджета (~1.68 МБ ARGB_8888): защита от IPC-лимита RemoteViews на Fold. */
    const val MAX_BITMAP_PIXELS = 420_000

    data class RenderMetrics(val widthPx: Int, val heightPx: Int, val density: Float)

    fun cappedRenderMetrics(wPx: Int, hPx: Int, dens: Float, maxPixels: Int = MAX_BITMAP_PIXELS): RenderMetrics {
        val w = max(1, wPx)
        val h = max(1, hPx)
        val safeDens = if (dens > 0f) dens else 1f
        val area = w.toLong() * h.toLong()
        if (area <= maxPixels.toLong()) return RenderMetrics(w, h, safeDens)
        val scale = sqrt(maxPixels.toDouble() / area.toDouble()).toFloat()
        return RenderMetrics(
            widthPx = max(1, (w * scale).toInt()),
            heightPx = max(1, (h * scale).toInt()),
            density = safeDens * scale,
        )
    }

    /** Сетка кругов под размер виджета: круг фиксированного размера, число кругов — сколько влезет. */
    class Grid(val cols: Int, val rows: Int, val padX: Float, val padY: Float, val cw: Float, val ch: Float, val d: Float)

    fun grid(w: Int, h: Int, dens: Float, scale: Float, rowMode: Int = 0): Grid {
        // Круг не может быть больше, чем позволяют высота и ширина виджета: иначе места считались бы
        // под крупный круг, а рисовался бы мелкий — кругов меньше, промежутки шире (ошибка 0.10–0.11 при 150 %).
        val dia = if (rowMode == 2) {
            SizeCfg.BASE_DP * dens * scale.coerceAtLeast(0.45f)
        } else {
            SizeCfg.BASE_DP * dens * min(scale, SizeCfg.maxFit(w, h, dens))
        }
        val slotW = dia * 1.30f            // ширина места под круг (круг + зазор)
        val slotH = dia * 1.17f            // высота места: дуга + число снизу
        val padX = if (rowMode == 2) min(dia * 0.30f, w * 0.12f) else dia * 0.30f
        val padY = if (rowMode == 2) min(dia * 0.12f, h * 0.06f) else dia * 0.12f
        val cols = max(1, ((w - 2 * padX) / slotW).toInt())
        val autoRows = max(1, ((h - 2 * padY) / slotH).toInt())
        val rows = when (rowMode) {
            1 -> 1
            2 -> 2
            else -> autoRows
        }
        val cw = (w - 2 * padX) / cols
        val ch = if (rowMode == 2) max(1f, (h - 2 * padY) / 2f) else (h - 2 * padY) / rows
        val circleDia = min(cw * 0.82f, ch * 0.86f)
        return Grid(cols, rows, padX, padY, cw, ch, circleDia)
    }

    /** Какой слот под точкой (x, y) в координатах Bitmap (или null за пределами сетки). */
    fun hit(g: Grid, x: Float, y: Float): Int? {
        if (g.cols <= 0 || g.rows <= 0 || g.cw <= 0f || g.ch <= 0f) return null
        if (x < g.padX || y < g.padY) return null
        val col = ((x - g.padX) / g.cw).toInt()
        val row = ((y - g.padY) / g.ch).toInt()
        if (col !in 0 until g.cols || row !in 0 until g.rows) return null
        return row * g.cols + col
    }

    fun render(c: Context, w: Int, h: Int, g: Grid, slots: List<Gauge?>, st: WSet,
               dens: Float = c.resources.displayMetrics.density, selected: Int? = null): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        // фон: «таблетка» для одной строки, скруглённый прямоугольник для нескольких
        val bgA = if (st.bgOn) st.bgAlpha.coerceIn(0f, 1f) else 0f
        val halo = BG.takeIf { bgA >= 0.999f }
        p.color = BG; p.alpha = (bgA * 255).toInt()
        val r = if (g.rows == 1) min(h / 2f, 40 * dens) else min(28 * dens, h * 0.14f)
        if (bgA > 0f) cv.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, p)

        slots.forEachIndexed { i, gg ->
            val cx = g.padX + g.cw * (i % g.cols) + g.cw / 2
            val cy = g.padY + g.ch * (i / g.cols) + g.ch / 2
            GaugeArt.drawGauge(c, cv, cx, cy, g.d, gg, st.fsTemp, st.fsCharge, halo)
            if (i == selected) GaugeArt.drawSelected(cv, cx, cy, g.d)
        }
        return bmp
    }
}

// Четыре записи в списке «Виджеты» отличаются только начальным размером: дальше виджет тянется как угодно
class ArcReceiver2x1 : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = ArcWidget() }
class ArcReceiver2x2 : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = ArcWidget() }
class ArcReceiver4x1 : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = ArcWidget() }
class ArcReceiver4x2 : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = ArcWidget() }
/** Длинная строка в один ряд — для экрана блокировки (LockStar берёт размер из minWidth/minHeight и не даёт тянуть). */
class ArcReceiverLine : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = ArcWidget() }

/** Все виджеты «Круги» (для обновления и расчёта предельного размера). */
val arcReceivers = listOf(ArcReceiver2x1::class.java, ArcReceiver2x2::class.java, ArcReceiver4x1::class.java,
    ArcReceiver4x2::class.java, ArcReceiverLine::class.java)

/**
 * Glance keeps compositions alive between updates. Observe the app's preferences in an active
 * composition so a change redraws it immediately, even when Glance's own state has not changed.
 */
@Composable
internal fun widgetRevision(c: Context, circleId: Int? = null): Int {
    val prefs = Cfg.p(c)
    return produceState(0, prefs, circleId) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "rows" || key == "renamed" || key == DeviceNames.PATH ||
                key == PhoneCirclePrefs.KEY ||
                (circleId == null && key == "updated") ||
                (circleId != null && (key == Slots.preferenceKey(circleId) || WCfg.affects(circleId, key)))
            ) value++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        value++ // Pick up changes between the initial read and registration.
        awaitDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.value
}

/**
 * Склеивает серию запросов на перерисовку виджетов, не отменяя идущий проход Glance.
 * Если во время обновления пришли новые данные, сразу выполняется ещё один проход.
 */
internal class WidgetUpdateCoalescer(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val runUpdate: suspend () -> Unit,
) {
    private val lock = Any()
    private var running: Job? = null
    private var pending = false

    fun request() {
        synchronized(lock) {
            if (running?.isActive == true) {
                pending = true
                return
            }
            pending = false
            running = scope.launch(dispatcher) {
                try {
                    while (true) {
                        runUpdate()
                        val again = synchronized(lock) {
                            val next = pending
                            pending = false
                            if (!next) running = null
                            next
                        }
                        if (!again) break
                    }
                } finally {
                    synchronized(lock) {
                        if (running === coroutineContext[Job]) running = null
                    }
                }
            }
        }
    }

    fun cancel() {
        synchronized(lock) {
            pending = false
            running?.cancel()
            running = null
        }
    }
}

/** Request a composition for this widget if there is no active Glance session. */
suspend fun updateCircleWidget(c: Context, id: Int) {
    if (AppWidgetManager.getInstance(c).getAppWidgetInfo(id) == null) return
    try {
        ArcWidget().update(c, GlanceAppWidgetManager(c).getGlanceIdBy(id))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("CircleWidget", "Could not update widget $id", e)
    }
}

/** Обновить все виджеты «Батарей» сразу — по номерам виджетов из системы (надёжно после обновлений). */
suspend fun updateAllWidgets(c: Context) {
    val awm = android.appwidget.AppWidgetManager.getInstance(c)
    val gm = GlanceAppWidgetManager(c)
    suspend fun upd(receiver: Class<*>, w: GlanceAppWidget) =
        awm.getAppWidgetIds(android.content.ComponentName(c, receiver)).forEach { id ->
            var lastErr: Exception? = null
            for (attempt in 0..1) {
                try {
                    w.update(c, gm.getGlanceIdBy(id))
                    lastErr = null
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErr = e
                    if (attempt == 0) delay(250)
                }
            }
            if (lastErr != null) {
                Log.w("BatareiWidget", "Could not update ${receiver.simpleName} #$id", lastErr)
            }
        }
    upd(BatteryWidgetReceiver::class.java, BatteryWidget())
    val arc = ArcWidget()
    arcReceivers.forEach { upd(it, arc) }
}
