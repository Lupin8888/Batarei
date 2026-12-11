package com.example.gauges

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders.*
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.example.gauges.shared.*
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.ByteArrayOutputStream

/**
 * Плитка «Батареи»: одна картинка, нарисованная тем же рисовальщиком, что экран часов и виджеты телефона
 * (значки владельцев, температура в верхнем разрыве, молния зарядки). По настройке с телефона —
 * та же сетка, что на экране часов, или первые 4 места крупно. Нажатие открывает приложение.
 */
class GaugeTileService : TileService() {

    private companion object {
        const val IMG = "grid"
        @Volatile var cache: Png? = null   // последняя картинка
    }

    class Png(val first: String, val second: ByteArray, val px: Int)

    /** Нарисовать плитку; версия ресурса — по содержимому, чтобы система брала свежую картинку. */
    private fun draw(sizeDp: Int, dens: Float): Png {
        val cfg = WStore.cfg(this)
        val all = WStore.all(this)
        val px = (sizeDp * dens).toInt().coerceAtLeast(100)
        val lay = if (cfg.tile == WatchCfg.TILE_FOUR) WatchGrid.four(px.toFloat(), dens)
            else WatchGrid.layout(px.toFloat(), dens, cfg.scale)
        val bmp = WatchGrid.render(this, px, lay, WatchGrid.resolve(cfg, lay.places.size, all, WStore.ren(this)), cfg)
        val bytes = ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bmp.recycle()
        val v = "g" + bytes.contentHashCode().toUInt().toString(16) + "_" + sizeDp
        return Png(v, bytes, px).also { cache = it }
    }

    override fun onTileRequest(req: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val dc = req.deviceConfiguration
        val sizeDp = dc.screenWidthDp.takeIf { it > 0 } ?: resources.configuration.screenWidthDp
        val ver = draw(sizeDp, dc.screenDensity.takeIf { it > 0f } ?: resources.displayMetrics.density).first
        val open = ModifiersBuilders.Clickable.Builder().setId("open").setOnClick(
            ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder().setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name).build()).build()).build()
        val img = Image.Builder().setResourceId(IMG).setWidth(dp(sizeDp.toFloat())).setHeight(dp(sizeDp.toFloat())).build()
        val root = Box.Builder().setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open).build())
            .addContent(img).build()
        return Futures.immediateFuture(
            TileBuilders.Tile.Builder().setResourcesVersion(ver)
                .setFreshnessIntervalMillis(0)   // без таймера: плитку обновляют push-события
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root)).build())
    }

    override fun onTileResourcesRequest(req: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> {
        val c = cache?.takeIf { it.first == req.version }
            ?: draw(req.deviceConfiguration.screenWidthDp.takeIf { it > 0 } ?: resources.configuration.screenWidthDp,
                req.deviceConfiguration.screenDensity.takeIf { it > 0f } ?: resources.displayMetrics.density)
        val inline = ResourceBuilders.InlineImageResource.Builder().setData(c.second)
            .setWidthPx(c.px).setHeightPx(c.px).setFormat(ResourceBuilders.IMAGE_FORMAT_UNDEFINED).build()
        return Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(req.version)
            .addIdToImageMapping(IMG, ResourceBuilders.ImageResource.Builder().setInlineResource(inline).build()).build())
    }
}
