package com.example.gauges

import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.example.gauges.shared.*

/**
 * Комплекция «Заряд: слот N» для циферблата. Показывает тот же индикатор, что и N-я дуга
 * на экране «Управление» (выбор — в приложении на часах). Дуга: процент, подпись: температура.
 */
abstract class SlotComplication(private val slot: Int) : SuspendingComplicationDataSourceService() {

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? =
        build(request.complicationType, WStore.slots(this)[slot])

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        build(type, Gauge("Телефон", Kind.PHONE, 73, 31.0))

    private fun build(type: ComplicationType, g: Gauge?): ComplicationData? {
        if (g == null) return NoDataComplicationData()
        val desc = PlainComplicationText.Builder("${g.name}: ${g.pct}% ${tempText(g.temp)}").build()
        val icon = MonochromaticImage.Builder(Icon.createWithResource(this, g.icon())).build()
        val pctText = PlainComplicationText.Builder("${g.pct}%").build()
        val title = g.temp?.let { PlainComplicationText.Builder(tempText(it)).build() }
        return when (type) {
            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(g.pct.toFloat(), 0f, 100f, desc)
                .setText(pctText).setMonochromaticImage(icon)
                .setColorRamp(ColorRamp(Palette.ramp, false))
                .apply { title?.let { setTitle(it) } }
                .build()
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(pctText, desc)
                .setMonochromaticImage(icon)
                .apply { title?.let { setTitle(it) } }
                .build()
            else -> null
        }
    }
}

class Slot1Complication : SlotComplication(0)
class Slot2Complication : SlotComplication(1)
class Slot3Complication : SlotComplication(2)
class Slot4Complication : SlotComplication(3)
