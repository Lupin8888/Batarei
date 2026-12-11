package com.example.gauges.shared

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Настройка экрана часов. Задаётся на телефоне («Устройства» → часы → «Настроить экран часов»)
 * и на самих часах (касание круга → выбор устройства); обе стороны пересылают её друг другу,
 * побеждает более свежая (ts).
 */
data class WatchCfg(
    val scale: Float = 1f,                       // размер кругов: 1 = 62 dp
    val fsTemp: Float = 1.10f,                   // шрифт температуры
    val fsCharge: Float = 0.90f,                 // шрифт заряда
    val slots: Map<Int, String> = emptyMap(),    // место → ключ устройства (WatchGrid.key) или "-" — пусто
    val tile: String = TILE_SCREEN,              // плитка: как экран часов или первые 4 места
    val ts: Long = 0L,                           // когда изменено (для синхронизации телефон ↔ часы)
    val circles: CirclePreferences = CirclePreferences(),
) {
    fun toJson(): String = JSONObject().put("s", scale.toDouble()).put("ft", fsTemp.toDouble()).put("fc", fsCharge.toDouble())
        .put("tile", tile).put("ts", ts).put("circles", circles.toJson())
        .put("slots", JSONObject().also { o -> slots.forEach { (k, v) -> o.put(k.toString(), v) } }).toString()

    /** value = null — вернуть место в автозаполнение; одно устройство — одно место. */
    fun withSlot(i: Int, value: String?, ren: Map<String, String>) =
        copy(slots = CircleSlots.set(slots, i, value, ren))

    companion object {
        const val TILE_SCREEN = "screen"
        const val TILE_FOUR = "four"
        fun fromJson(s: String?): WatchCfg? = try {
            val o = JSONObject(s ?: return null)
            val so = o.optJSONObject("slots") ?: JSONObject()
            WatchCfg(o.optDouble("s", 1.0).toFloat(), o.optDouble("ft", 1.10).toFloat(), o.optDouble("fc", 0.90).toFloat(),
                so.keys().asSequence().associate { it.toInt() to so.getString(it) },
                o.optString("tile", TILE_SCREEN), o.optLong("ts", 0L), CirclePreferences.fromJson(o.optJSONObject("circles")))
        } catch (e: Exception) { null }
    }
}

/** Раскладка кругов на круглом экране: ряды по форме круга, сколько влезает при заданном размере. */
object WatchGrid {
    const val BASE_DP = 62f
    const val MIN = 0.45f
    const val MAX = 1.50f
    const val EMPTY = CircleSlots.EMPTY

    fun key(g: Gauge) = CircleSlots.key(g)

    /** d — диаметр круга, места — центры кругов; всё в тех же единицах, что size (dp или px). */
    class Layout(val d: Float, val places: List<PointF>)

    fun layout(size: Float, unit: Float, scale: Float): Layout {
        val r = size / 2 - 3 * unit
        val shift = size * 0.025f                         // чуть ниже центра: сверху время
        val d = BASE_DP * unit * scale.coerceIn(MIN, MAX)
        val cx = size / 2
        val cellX = d * 1.12f; val cellY = d * 1.17f
        val rr = r - d * 0.55f                            // круг вместе с числом снизу должен влезть в экран
        var best = listOf<PointF>()
        for (n in 1..14) {
            val pts = ArrayList<PointF>(); var ok = true
            for (i in 0 until n) {
                val y = (i - (n - 1) / 2f) * cellY + shift
                if (rr <= 0 || kotlin.math.abs(y) > rr) { ok = false; break }
                val xm = sqrt(rr * rr - y * y)
                val k = floor(2 * xm / cellX).toInt() + 1
                for (j in 0 until k) pts.add(PointF(cx + (j - (k - 1) / 2f) * cellX, size / 2 + y))
            }
            if (!ok) break
            if (pts.size > best.size) best = pts
        }
        if (best.isEmpty()) best = listOf(PointF(size / 2, size / 2 + shift))
        return Layout(d, best)
    }

    /** Плитка «первые 4 места»: 2×2 крупно, наибольший размер, который влезает. */
    fun four(size: Float, unit: Float): Layout {
        val r = size / 2 - 3 * unit
        val shift = size * 0.025f
        var d = size * 0.45f
        while (d > 10 && hypot(0.56f * d, 0.585f * d + shift) + 0.55f * d > r) d *= 0.98f
        val c = size / 2
        return Layout(d, listOf(PointF(c - 0.56f * d, c - 0.585f * d + shift), PointF(c + 0.56f * d, c - 0.585f * d + shift),
            PointF(c - 0.56f * d, c + 0.585f * d + shift), PointF(c + 0.56f * d, c + 0.585f * d + shift)))
    }

    /** Порядок автозаполнения — одинаковый на телефоне и на часах. */
    fun order(all: List<Gauge>) = all.sortedBy { Kind.order.indexOf(it.kind).let { i -> if (i < 0) 99 else i } }

    /** Устройство на каждом месте: закреплённые — на своих местах, остальные места заполняются по порядку. */
    fun resolve(cfg: WatchCfg, n: Int, data: List<Gauge>, ren: Map<String, String> = emptyMap()): List<Gauge?> =
        CircleSlots.resolve(cfg.slots, n, order(data), cfg.circles, ren)

    /** Нарисовать экран кругов (прозрачный фон; на часах фон и так чёрный). */
    fun render(c: Context, sizePx: Int, lay: Layout, gauges: List<Gauge?>, cfg: WatchCfg, selected: Int? = null): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        lay.places.forEachIndexed { i, p ->
            GaugeArt.drawGauge(c, cv, p.x, p.y, lay.d, gauges.getOrNull(i), cfg.fsTemp, cfg.fsCharge, Color.BLACK)
            if (i == selected) GaugeArt.drawSelected(cv, p.x, p.y, lay.d)
        }
        return bmp
    }

    /** Какое место под пальцем (или null). */
    fun hit(lay: Layout, x: Float, y: Float): Int? =
        lay.places.indices.minByOrNull { hypot(lay.places[it].x - x, lay.places[it].y - y) }
            ?.takeIf { hypot(lay.places[it].x - x, lay.places[it].y - y) <= lay.d * 0.6f }
}
