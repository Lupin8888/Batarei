package com.example.gauges.shared

import android.content.Context
import android.graphics.*
import kotlin.math.asin
import kotlin.math.min

/**
 * Один круг «Батарей»: дуга с разрывом внизу под заряд и (если есть температура) сверху под градусы,
 * иконка в центре, значок владельца, белая молния при зарядке. Общий для виджетов телефона,
 * экрана часов, плитки часов и предпросмотра на телефоне — поэтому везде выглядит одинаково.
 *
 * haloBg — цвет фона под кругом для обводки значка и молнии; null — фон прозрачный, обводка вырезается.
 */
object GaugeArt {
    const val TRACK = 0xFF3A3D44.toInt()

    /** Тёмная обводка текста: на светлых обоях (снег, белый фон) цифры остаются видны, на тёмных она незаметна. */
    private fun outline(src: Paint, d: Float): Paint = Paint(src).apply {
        style = Paint.Style.STROKE; strokeWidth = d * 0.035f; strokeJoin = Paint.Join.ROUND
        color = 0x99000000.toInt()
    }

    private fun halo(haloBg: Int?): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        if (haloBg != null) color = haloBg else { color = Color.BLACK; xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    }

    /** Пустое место: пунктирный круг с «+», касание — выбрать устройство. */
    fun drawPlus(cv: Canvas, cx: Float, cy: Float, d: Float) {
        val rad = d * 0.40f
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = d * 0.05f; color = 0xFF5A5E66.toInt()
            pathEffect = DashPathEffect(floatArrayOf(d * 0.09f, d * 0.07f), 0f)
        }
        cv.drawCircle(cx, cy, rad, p)
        p.pathEffect = null; p.strokeWidth = d * 0.06f; p.strokeCap = Paint.Cap.ROUND; p.color = 0xFF8A8F98.toInt()
        val a = d * 0.14f
        cv.drawLine(cx - a, cy, cx + a, cy, p); cv.drawLine(cx, cy - a, cx, cy + a, p)
    }

    /** Отметка выбранного места (на часах — какое место сейчас меняем). */
    fun drawSelected(cv: Canvas, cx: Float, cy: Float, d: Float) {
        cv.drawCircle(cx, cy, d * 0.56f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = d * 0.035f; color = 0xCCFFFFFF.toInt()
        })
    }

    fun drawGauge(c: Context, cv: Canvas, cx: Float, cy: Float, d: Float, g: Gauge?, fsTemp: Float, fsCharge: Float, haloBg: Int?) {
        if (g == null) { drawPlus(cv, cx, cy, d); return }
        val stroke = d * 0.12f
        val rad = d / 2 - stroke / 2
        val top = cy - d * 0.5f + stroke / 2 - d * 0.04f
        val oval = RectF(cx - rad, top, cx + rad, top + rad * 2)
        val ocy = oval.centerY()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
        val hasT = g.temp != null

        // температура: шрифт и ширина верхнего разрыва под неё
        val tPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = d * 0.19f * fsTemp; textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val tText = g.temp?.let { tempText(it) } ?: ""
        val frost = hasT && g.temp!! < 0   // мороз: снежинка слева от градусов (0.40)
        val flakeW = if (frost) d * 0.15f else 0f
        val gap = if (hasT) {
            val half = (tPaint.measureText(tText) + flakeW) / 2 + stroke / 2 + d * 0.03f
            (2 * Math.toDegrees(asin((half / rad).coerceAtMost(0.95f).toDouble()))).toFloat().coerceIn(60f, 130f)
        } else 0f

        // дуга: разрыв внизу 90° (под заряд) и, если есть температура, разрыв сверху (под градусы)
        val segs = if (hasT) listOf(135f to 135f - gap / 2, 270f + gap / 2 to 135f - gap / 2) else listOf(135f to 270f)
        p.color = TRACK
        segs.forEach { (a0, sw) -> cv.drawArc(oval, a0, sw, false, p) }

        val pct = g.pct.coerceIn(0, 100)
        var left = (270f - gap) * pct / 100f
        p.color = Palette.forPct(pct)
        for ((a0, sw) in segs) {
            val f = min(sw, left); if (f > 0.1f) cv.drawArc(oval, a0, f, false, p); left -= f
        }

        // иконка в центре; у Geely-заряда — молния поверх машинки
        val s = (d * 0.30f).toInt()
        val ix = (cx - s / 2).toInt(); val iy = (ocy - s / 2 - (if (hasT) -d * 0.01f else d * 0.02f)).toInt()
        c.getDrawable(g.icon())?.mutate()?.let { dr ->
            dr.setBounds(ix, iy, ix + s, iy + s); dr.setTint(Color.WHITE); dr.draw(cv)
        }
        if (g.kind == Kind.CAR) {
            val k = s / 24f
            val bolt = Path().apply {
                moveTo(ix + 13.5f * k, iy + 3f * k); lineTo(ix + 7.5f * k, iy + 13f * k); lineTo(ix + 11.5f * k, iy + 13f * k)
                lineTo(ix + 10f * k, iy + 21f * k); lineTo(ix + 16.5f * k, iy + 10.5f * k); lineTo(ix + 12.5f * k, iy + 10.5f * k); close()
            }
            cv.drawPath(bolt, halo(haloBg).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * k; strokeJoin = Paint.Join.ROUND })
            cv.drawPath(bolt, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        }

        // значок владельца: цветной кружок или капсула (Н, К, О, НВ) у правого нижнего угла иконки
        if (g.badge.isNotEmpty()) {
            val r = d * 0.12f
            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; textSize = r * (if (g.badge.length > 1) 1.0f else 1.25f); textAlign = Paint.Align.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val tw = bp.measureText(g.badge)
            val bw = if (g.badge.length > 1) maxOf(r * 0.65f * (g.badge.length - 1), tw - r * 1.15f) else 0f
            val bx = cx + d * 0.12f; val by = ocy + d * 0.11f + (if (hasT) d * 0.03f else 0f)
            val rect = RectF(bx - r - bw / 2, by - r, bx + r + bw / 2, by + r)
            cv.drawRoundRect(RectF(rect).apply { inset(-d * 0.03f, -d * 0.03f) }, r + d * 0.03f, r + d * 0.03f, halo(haloBg))
            cv.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = g.badgeColor })
            val fm = bp.fontMetrics
            cv.drawText(g.badge, bx, by - (fm.ascent + fm.descent) / 2, bp)
        }

        // заряд в нижнем разрыве, белая молния слева при зарядке
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = d * (if (hasT) 0.24f else 0.30f) * fsCharge; textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val numY = oval.bottom + d * (if (hasT) 0.04f else 0.06f)
        val num = "$pct"
        cv.drawText(num, cx, numY, outline(t, d))
        cv.drawText(num, cx, numY, t)
        if (g.charging) {
            val bh = t.textSize * 0.7f; val bw = bh * 0.6f
            val bx = cx - t.measureText(num) / 2 - d * 0.03f - bw; val by = numY - bh * 1.05f
            val bolt = Path().apply {
                moveTo(bx + bw * 0.65f, by); lineTo(bx, by + bh * 0.58f); lineTo(bx + bw * 0.45f, by + bh * 0.58f)
                lineTo(bx + bw * 0.30f, by + bh); lineTo(bx + bw, by + bh * 0.38f); lineTo(bx + bw * 0.55f, by + bh * 0.38f); close()
            }
            cv.drawPath(bolt, outline(t, d))
            cv.drawPath(bolt, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        }

        // температура в верхнем разрыве, по центру линии дуги
        if (hasT) {
            tPaint.color = Palette.forTemp(g.temp!!).let { if (it == Palette.TEXT_DIM) 0xFFF2F4F7.toInt() else it }
            tPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val fm = tPaint.fontMetrics
            val ty = oval.top - (fm.ascent + fm.descent) / 2
            val tx = cx + flakeW / 2
            cv.drawText(tText, tx, ty, outline(tPaint, d))
            cv.drawText(tText, tx, ty, tPaint)
            if (frost) drawFlake(cv, tx - tPaint.measureText(tText) / 2 - flakeW / 2, oval.top, d * 0.055f, tPaint.color, d)
        }
    }

    /** Снежинка из трёх линий с тёмной обводкой — как у цифр, чтобы читалась на светлых обоях. */
    private fun drawFlake(cv: Canvas, x: Float, y: Float, r: Float, color: Int, d: Float) {
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        for (pass in 0..1) {
            line.color = if (pass == 0) 0x99000000.toInt() else color
            line.strokeWidth = if (pass == 0) d * 0.018f + d * 0.035f else d * 0.018f
            for (k in 0..2) {
                val a = Math.PI / 3 * k + Math.PI / 2
                val dx = (r * Math.cos(a)).toFloat(); val dy = (r * Math.sin(a)).toFloat()
                cv.drawLine(x - dx, y - dy, x + dx, y + dy, line)
            }
        }
    }
}
