package com.example.gauges

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.gauges.shared.CirclePreferences
import com.example.gauges.shared.CircleSlots
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class WidgetConfigPreserveAndSwapTest {

    private lateinit var c: Context

    @Before
    fun setUp() {
        c = ApplicationProvider.getApplicationContext()
        Cfg.p(c).edit().clear().commit()
    }

    @Test
    fun savingCommonCirclesPreservesPerWidgetOverrides() {
        val base = CommonCircles.load(c)
        val custom = WSet(
            scale = 1.45f,
            bgOn = false,
            bgAlpha = 0.45f,
            fsTemp = 1.35f,
            fsCharge = 1.15f,
            rowMode = 2,
        )
        WCfg.save(c, 101, base, custom)
        assertTrue(WCfg.hasOverrides(c, 101))
        assertTrue(WCfg.hasAnyOverrides(c))
        assertFalse(WCfg.hasOverrides(c, 202))

        // Change all global settings in the in-app configurator.
        val updatedGlobal = WSet(
            scale = 0.85f,
            bgOn = true,
            bgAlpha = 0.70f,
            fsTemp = 0.80f,
            fsCharge = 0.75f,
        )
        CommonCircles.save(c, base, updatedGlobal)

        // Customized widget #101 MUST keep its personal settings.
        val w101 = WCfg.of(c, 101)
        assertEquals(1.45f, w101.scale, 1e-4f)
        assertFalse(w101.bgOn)
        assertEquals(0.45f, w101.bgAlpha, 1e-4f)
        assertEquals(1.35f, w101.fsTemp, 1e-4f)
        assertEquals(1.15f, w101.fsCharge, 1e-4f)
        assertEquals(2, w101.rowMode)

        // Non-customized widget #202 inherits the updated global settings.
        val w202 = WCfg.of(c, 202)
        assertEquals(0.85f, w202.scale, 1e-4f)
        assertTrue(w202.bgOn)
        assertEquals(0.70f, w202.bgAlpha, 1e-4f)
        assertEquals(0.80f, w202.fsTemp, 1e-4f)
        assertEquals(0.75f, w202.fsCharge, 1e-4f)
        assertEquals(0, w202.rowMode)

        // Resetting global defaults still must not wipe widget #101.
        CommonCircles.save(c, updatedGlobal, CommonCircles.DEFAULT)
        assertEquals(custom, WCfg.of(c, 101))
    }

    @Test
    fun explicitClearAllResetsPerWidgetOverridesToGlobal() {
        val base = CommonCircles.load(c)
        WCfg.save(c, 101, base, base.copy(scale = 1.6f, bgOn = false, rowMode = 2))
        assertTrue(WCfg.hasOverrides(c, 101))

        WCfg.clearAll(c)
        assertFalse(WCfg.hasOverrides(c, 101))
        assertFalse(WCfg.hasAnyOverrides(c))
        assertEquals(base, WCfg.of(c, 101))
    }

    @Test
    fun arcRendererHitMapsCoordinatesToSlotIndex() {
        val g = ArcRenderer.grid(900, 360, 3.0f, scale = 1.0f, rowMode = 2)
        assertEquals(2, g.rows)
        assertTrue(g.cols >= 2)
        for (r in 0 until g.rows) {
            for (col in 0 until g.cols) {
                val cx = g.padX + g.cw * col + g.cw / 2f
                val cy = g.padY + g.ch * r + g.ch / 2f
                assertEquals(r * g.cols + col, ArcRenderer.hit(g, cx, cy))
            }
        }
        assertNull(ArcRenderer.hit(g, -10f, 100f))
        assertNull(ArcRenderer.hit(g, 100f, -10f))
        assertNull(ArcRenderer.hit(g, 9999f, 100f))
    }

    @Test
    fun circleSlotsSwapAndPriorityReorderWork() {
        val phone = Gauge(name = "ZF8", kind = Kind.PHONE, pct = 80, sourceName = "ZF8")
        val watch = Gauge(name = "Watch", kind = Kind.WATCH, pct = 60, sourceName = "Watch")
        val tab = Gauge(name = "Tab", kind = Kind.PHONE, pct = 90, sourceName = "Tab")
        val data = listOf(phone, watch, tab)
        val prefs = CirclePreferences()

        val initial = CircleSlots.resolve(emptyMap(), 4, data, prefs, emptyMap())
        assertEquals(listOf("ZF8", "Watch", "Tab", null), initial.map { it?.name })

        // Swap slot 0 and slot 2
        val swappedPins = CircleSlots.swap(emptyMap(), 0, 2, initial, prefs, emptyMap())
        val afterSwap = CircleSlots.resolve(swappedPins, 4, data, prefs, emptyMap())
        assertEquals(listOf("Tab", "Watch", "ZF8", null), afterSwap.map { it?.name })

        // Reorder via CirclePreferences.withPriority (used by both phone and watch lists)
        val keys = data.map(CircleSlots::key)
        val reordered = prefs.withPriority(listOf(keys[1], keys[2], keys[0]), emptyMap())
        val ordered = reordered.visible(data, emptyMap())
        assertEquals(listOf("Watch", "Tab", "ZF8"), ordered.map { it.name })
    }

    @Test
    fun syncPolicyPublishesOnChangeHeartbeatAndForce() {
        val base = com.example.gauges.shared.BattState(pct = 51, temp = 29.0, charging = true)
        val t0 = 1_000_000L
        assertTrue(SyncPolicy.shouldPublish(null, base, 0L, t0))
        // Unchanged within heartbeat window -> no duplicate push
        assertFalse(SyncPolicy.shouldPublish(base, base, t0, t0 + 60_000L))
        // Unchanged after heartbeat window -> heartbeat push to keep device online
        assertTrue(SyncPolicy.shouldPublish(base, base, t0, t0 + SyncPolicy.HEARTBEAT_MS))
        // Forced push (network switch / reconnect / watchdog) -> always publish
        assertTrue(SyncPolicy.shouldPublish(base, base, t0, t0 + 1_000L, force = true))
        // Battery percent change -> immediate publish
        assertTrue(SyncPolicy.shouldPublish(base, base.copy(pct = 52), t0, t0 + 1_000L))
    }
}
