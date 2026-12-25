package com.example.gauges

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class WidgetRecoveryTest {

    @Test
    fun cappedRenderMetricsKeepsNormalWidgetUnchanged() {
        val m = ArcRenderer.cappedRenderMetrics(540, 330, 3.0f)
        assertEquals(540, m.widthPx)
        assertEquals(330, m.heightPx)
        assertEquals(3.0f, m.density, 1e-4f)
    }

    @Test
    fun cappedRenderMetricsCapsLargeFoldWidgetAndPreservesGrid() {
        val rawW = 1200
        val rawH = 900
        val rawD = 3.5f
        val m = ArcRenderer.cappedRenderMetrics(rawW, rawH, rawD)
        assertTrue(
            "bitmap area ${m.widthPx * m.heightPx} must stay <= ${ArcRenderer.MAX_BITMAP_PIXELS}",
            m.widthPx.toLong() * m.heightPx.toLong() <= ArcRenderer.MAX_BITMAP_PIXELS.toLong(),
        )
        val rawGrid = ArcRenderer.grid(rawW, rawH, rawD, 1.0f)
        val cappedGrid = ArcRenderer.grid(m.widthPx, m.heightPx, m.density, 1.0f)
        assertEquals(rawGrid.cols, cappedGrid.cols)
        assertEquals(rawGrid.rows, cappedGrid.rows)
        assertEquals(rawGrid.cw / rawD, cappedGrid.cw / m.density, 0.5f)
        assertEquals(rawGrid.ch / rawD, cappedGrid.ch / m.density, 0.5f)
    }

    @Test
    fun twoRowWidgetOnNarrowFold921NeverOverlapsRows() {
        val cases = listOf(
            Triple(900, 330, 3.0f),   // внешний экран Fold 9:21 (~300×110 dp)
            Triple(720, 240, 3.0f),   // компактный 2-рядный виджет (~240×80 dp)
            Triple(1080, 420, 3.5f),
        )
        val scales = listOf(0.8f, 1.0f, 1.6f, 2.2f, SizeCfg.MAX)
        for ((rawW, rawH, dens) in cases) {
            val m = ArcRenderer.cappedRenderMetrics(rawW, rawH, dens)
            for (scale in scales) {
                val g = ArcRenderer.grid(m.widthPx, m.heightPx, m.density, scale, rowMode = 2)
                assertEquals(2, g.rows)
                assertTrue("circleDia=${g.d} must fit row height ch=${g.ch} (scale=$scale)", g.d <= g.ch * 0.86f + 1e-3f)
                assertTrue("circleDia=${g.d} must fit col width cw=${g.cw} (scale=$scale)", g.d <= g.cw * 0.82f + 1e-3f)
                assertTrue("vertical pads must leave room for 2 rows", g.padY * 2f < m.heightPx)
                assertTrue("horizontal pads must leave room for cols", g.padX * 2f < m.widthPx)
            }
        }
    }

    @Test
    fun widgetUpdateCoalescerDoesNotCancelInFlightAndRunsTrailingPass() = runBlocking {
        val startedFirst = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val finishedSecond = CompletableDeferred<Unit>()
        val firstCancelled = AtomicBoolean(false)
        val runs = AtomicInteger(0)

        val coalescer = WidgetUpdateCoalescer(this, Dispatchers.Default) {
            val n = runs.incrementAndGet()
            if (n == 1) {
                startedFirst.complete(Unit)
                try {
                    releaseFirst.await()
                } catch (t: Throwable) {
                    firstCancelled.set(true)
                    throw t
                }
            } else if (n == 2) {
                finishedSecond.complete(Unit)
            }
        }

        coalescer.request()
        withTimeout(3_000) { startedFirst.await() }
        // Burst while first pass is still running: must coalesce into one trailing pass without cancelling pass 1.
        coalescer.request()
        coalescer.request()
        coalescer.request()
        releaseFirst.complete(Unit)
        withTimeout(3_000) { finishedSecond.await() }

        assertFalse("in-flight widget update must not be cancelled", firstCancelled.get())
        assertEquals(2, runs.get())
        coalescer.cancel()
    }

    @Test
    fun reconnectBackoffGrowsBoundedAndResets() {
        val b = ReconnectBackoff(baseMs = 2_000L, maxMs = 60_000L)
        assertEquals(2_000L, b.nextDelayMs())
        assertEquals(4_000L, b.nextDelayMs())
        assertEquals(8_000L, b.nextDelayMs())
        assertEquals(16_000L, b.nextDelayMs())
        assertEquals(32_000L, b.nextDelayMs())
        assertEquals(60_000L, b.nextDelayMs())
        assertEquals(60_000L, b.nextDelayMs())
        b.reset()
        assertEquals(2_000L, b.nextDelayMs())
    }
}
