package com.example.gauges

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.gauges.shared.CircleSlots
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.w3c.dom.Document
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * Placed-widget gate on emulator: real [AppWidgetHost] bind + visible [AppWidgetHostView],
 * Glance update, and frame evidence captured from the host view (not ArcRenderer alone).
 *
 * Uses [Instrumentation.startActivitySync] + [Activity.finish] — not ActivityScenario —
 * because scenario.close() / AppWidgetHost binders can stall the instrumentation runner
 * forever on API 29 after a real PASS (suite stuck at Tests 3/4).
 *
 * Never call [Instrumentation.waitForIdleSync] after [AppWidgetHost.startListening]: widget
 * binder callbacks keep the main looper non-idle and the suite freezes at Tests 3/4 with
 * evidence already PASS.
 *
 * One UI / physical launcher: NOT verified.
 */
@RunWith(AndroidJUnit4::class)
class FamilyWidgetHostInstrumentedTest {

    private val c get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var artifactDir: File
    private var hostActivity: WidgetHostTestActivity? = null

    @Before
    fun clear() {
        Cfg.p(c).edit().clear().apply()
        artifactDir = File(c.getExternalFilesDir(null), "widget-host").apply { mkdirs() }
        artifactDir.listFiles()?.forEach { it.delete() }
        grantBindPermissionOrFail()
    }

    @After
    fun tearDown() {
        val activity = hostActivity
        hostActivity = null
        if (activity == null) return
        // stopListening can block forever on API 29 emulator binders — never join without a
        // short timeout, and never waitForIdleSync after startListening.
        val stopper = Thread({
            try {
                activity.host.stopListening()
            } catch (_: Throwable) {
            }
        }, "widget-host-stopListening").apply {
            isDaemon = true
            start()
        }
        try {
            stopper.join(1_500)
        } catch (_: InterruptedException) {
        }
        try {
            instr.runOnMainSync {
                try {
                    activity.clearBoundWidget()
                } catch (_: Exception) {
                }
                try {
                    activity.finish()
                } catch (_: Exception) {
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "tearDown finish ignored: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    @Test
    fun placedHostViewChargeTempBtAndSelection() {
        val ownPhone = Gauge("S23U", Kind.PHONE, 90, temp = 31.0, owner = "katya", sourceName = "phone_b")
        val foreignPhone = FamilyShare.Snapshot(
            "uidA", "S23U", "S23U", Kind.PHONE, 81, temp = 36.5, owner = "nick",
        ).toGauge()
        val foreignBt = FamilyShare.Snapshot(
            "uidA", "buds", "Buds", Kind.BT, 55, owner = "nick",
        ).toGauge()

        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(ownPhone),
            live = listOf(
                FamilyShare.Snapshot("uidA", "S23U", "S23U", Kind.PHONE, 81, temp = 36.5, owner = "nick"),
                FamilyShare.Snapshot("uidA", "buds", "Buds", Kind.BT, 55, owner = "nick"),
            ),
            offlineForeign = emptyList(),
            offlineUid = null,
            currentUid = "uidB",
            membership = FamilyShare.Membership.Yes,
            peers = setOf("uidA", "uidB"),
            nowMs = System.currentTimeMillis(),
        )
        Store.save(c, pack.rows)
        Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)

        val keys = PhoneCirclePrefs.visible(c, Store.load(c)).map(CircleSlots::key).toSet()
        assertTrue(keys.containsAll(setOf("phone|phone_b", "phone|f/uidA/S23U", "bt|f/uidA/buds")))
        assertEquals(3, keys.size)

        val dens = c.resources.displayMetrics.density
        val widthPx = (180 * dens).toInt().coerceAtLeast(220)
        val heightPx = (110 * dens).toInt().coerceAtLeast(140)

        // Host CI grantbinds before am instrument; soft in-test re-grant off the main thread
        // (never UiAutomation — disconnect stalls runner finish).
        grantBindPermissionOrFail()

        val intent = Intent(c, WidgetHostTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        hostActivity = instr.startActivitySync(intent) as WidgetHostTestActivity
        val activity = hostActivity!!
        val am = AppWidgetManager.getInstance(c)
        val provider = ComponentName(c, ArcReceiver2x1::class.java)
        val info = am.installedProviders.firstOrNull { it.provider == provider }
            ?: failGate("ArcReceiver2x1 provider not installed")

        var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        var bindError: String? = null
        instr.runOnMainSync {
            appWidgetId = activity.host.allocateAppWidgetId()
            val bound = try {
                AppWidgetManager.getInstance(activity).bindAppWidgetIdIfAllowed(appWidgetId, provider)
            } catch (e: Exception) {
                try {
                    activity.host.deleteAppWidgetId(appWidgetId)
                } catch (_: Exception) {
                }
                bindError = "bindAppWidgetIdIfAllowed threw ${e.javaClass.simpleName}: ${e.message}"
                return@runOnMainSync
            }
            if (!bound) {
                try {
                    activity.host.deleteAppWidgetId(appWidgetId)
                } catch (_: Exception) {
                }
                bindError =
                    "bindAppWidgetIdIfAllowed returned false for $provider after post-install grantbind. " +
                        "Placed-widget gate cannot be proved on this emulator."
                return@runOnMainSync
            }
            val opts = Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 180)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110)
            }
            am.updateAppWidgetOptions(appWidgetId, opts)
            activity.attachBoundWidget(appWidgetId, info, widthPx, heightPx)
        }
        bindError?.let { failGate(it) }
        assertTrue("allocated bound id required", appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID)
        assertTrue(
            "manager must list bound id",
            am.getAppWidgetIds(provider).contains(appWidgetId),
        )
        Log.i(TAG, "BOUND ok appWidgetId=$appWidgetId")

        Slots.set(c, appWidgetId, 0, CircleSlots.key(foreignPhone))
        PhoneCirclePrefs.save(
            c,
            PhoneCirclePrefs.get(c).copy(
                priority = listOf(
                    CircleSlots.key(foreignPhone),
                    CircleSlots.key(ownPhone),
                    CircleSlots.key(foreignBt),
                ),
            ),
        )

        runBlocking { updateCircleWidget(c, appWidgetId) }
        waitForHostViewReady(widthPx, heightPx)
        val frame81 = captureHostFrame("initial-81pct")
        assertFalse("host frame must not be empty", bmpSameAsEmpty(frame81))
        val dig81 = digest(frame81)
        savePng(frame81, "frame-initial-81.png")

        val updated = Store.load(c).map {
            if (it.stableName == foreignPhone.stableName) it.copy(pct = 22, temp = 41.0) else it
        }
        assertTrue(updated.any { it.kind == Kind.BT && FamilyShare.isForeignFamilyRow(it) })
        Store.save(c, updated)
        assertEquals(CircleSlots.key(foreignPhone), Slots.get(c, appWidgetId)[0])
        runBlocking { updateCircleWidget(c, appWidgetId) }
        waitForHostFrameChange(dig81, widthPx, heightPx, "charge-temp-22")
        val frame22 = captureHostFrame("changed-22pct")
        val dig22 = digest(frame22)
        savePng(frame22, "frame-changed-22.png")
        assertNotEquals("host view frame digest must change after charge/temp", dig81, dig22)
        assertTrue("host view pixels must differ after charge/temp", bitmapsDiffer(frame81, frame22))

        // Offline/restart-style: seed own, keep uid-bound foreign cache + slot pin on same bound id
        val seed = FamilyShare.seedOwnRemote(Store.load(c))
        assertTrue(seed.none { FamilyShare.isForeignFamilyRow(it) })
        val (uid, foreign) = Store.loadFamilyCache(c)
        assertEquals("uidB", uid)
        assertTrue(foreign.any { it.kind == Kind.BT })
        val offline = FamilyShare.composeDisplay(
            ownRows = seed + listOf(ownPhone.copy(pct = 88)),
            live = emptyList(),
            offlineForeign = foreign,
            offlineUid = uid,
            currentUid = "uidB",
            membership = FamilyShare.Membership.Yes,
            peers = setOf("uidA", "uidB"),
            nowMs = System.currentTimeMillis(),
            offlineStaleMs = 0L,
        )
        Store.save(c, offline.rows)
        assertEquals(CircleSlots.key(foreignPhone), Slots.get(c, appWidgetId)[0])
        runBlocking { updateCircleWidget(c, appWidgetId) }
        waitForHostFrameChange(dig22, widthPx, heightPx, "offline-redraw")
        val frameOff = captureHostFrame("offline")
        savePng(frameOff, "frame-offline.png")
        assertNotEquals(dig22, digest(frameOff))
        assertEquals(
            listOf(
                CircleSlots.key(foreignPhone),
                CircleSlots.key(ownPhone),
                CircleSlots.key(foreignBt),
            ),
            PhoneCirclePrefs.get(c).priority,
        )

        writeEvidenceXml(
            appWidgetId = appWidgetId,
            dig81 = dig81,
            dig22 = dig22,
            digOffline = digest(frameOff),
            boundIds = am.getAppWidgetIds(provider).toList(),
        )
        Log.i(TAG, "GATE PASS hostView frames boundId=$appWidgetId dig81=$dig81 dig22=$dig22")
    }

    private fun waitForHostViewReady(widthPx: Int, heightPx: Int) {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            var ready = false
            instr.runOnMainSync {
                val v = hostActivity?.hostView
                ready = v != null && v.width >= widthPx / 2 && v.height >= heightPx / 2
            }
            if (ready) {
                Thread.sleep(750)
                return
            }
            Thread.sleep(200)
        }
        failGate("AppWidgetHostView never became ready (size)")
    }

    private fun waitForHostFrameChange(
        previousDigest: String,
        widthPx: Int,
        heightPx: Int,
        label: String,
    ) {
        val deadline = System.currentTimeMillis() + 25_000
        var last = previousDigest
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(500)
            var sized = false
            instr.runOnMainSync {
                val v = hostActivity?.hostView
                sized = v != null && v.width >= widthPx / 2 && v.height >= heightPx / 2
            }
            if (!sized) continue
            val bmp = captureHostFrame("poll-$label")
            last = digest(bmp)
            if (last != previousDigest && !bmpSameAsEmpty(bmp)) return
        }
        failGate("host view frame did not change for '$label' (still $last)")
    }

    private fun captureHostFrame(label: String): Bitmap {
        var bmp: Bitmap? = null
        var captureError: String? = null
        instr.runOnMainSync {
            val v = hostActivity?.hostView
            if (v == null) {
                captureError = "hostView null while capturing $label"
                return@runOnMainSync
            }
            if (v.width <= 0 || v.height <= 0) {
                captureError = "hostView has zero size while capturing $label"
                return@runOnMainSync
            }
            v.measure(
                View.MeasureSpec.makeMeasureSpec(v.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(v.height, View.MeasureSpec.EXACTLY),
            )
            v.layout(v.left, v.top, v.left + v.width, v.top + v.height)
            val out = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            v.draw(canvas)
            bmp = out
        }
        captureError?.let { failGate(it) }
        return bmp ?: failGate("captureHostFrame produced null for $label")
    }

    private fun savePng(bmp: Bitmap, name: String) {
        val file = File(artifactDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "artifact ${file.absolutePath} bytes=${file.length()}")
    }

    private fun writeEvidenceXml(
        appWidgetId: Int,
        dig81: String,
        dig22: String,
        digOffline: String,
        boundIds: List<Int>,
    ) {
        val doc: Document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val root = doc.createElement("familyWidgetHostEvidence")
        doc.appendChild(root)
        fun el(name: String, value: String) {
            val e = doc.createElement(name)
            e.textContent = value
            root.appendChild(e)
        }
        el("gate", "PASS")
        el("appWidgetId", appWidgetId.toString())
        el("boundIds", boundIds.joinToString(","))
        el("digestInitial81", dig81)
        el("digestChanged22", dig22)
        el("digestOffline", digOffline)
        el("artifactDir", artifactDir.absolutePath)
        el("oneUiPhysical", "NOT_VERIFIED")
        val out = File(artifactDir, "evidence.xml")
        TransformerFactory.newInstance().newTransformer()
            .transform(DOMSource(doc), StreamResult(out))
        File(artifactDir, "evidence.log").writeText(
            "PASS appWidgetId=$appWidgetId dig81=$dig81 dig22=$dig22 digOffline=$digOffline\n",
        )
        publishArtifactsSurvivingUninstall()
    }

    private fun publishArtifactsSurvivingUninstall() {
        // Prefer Java I/O into /data/local/tmp (writable on emulator) — avoids UiAutomation
        // executeShellCommand, which can leave the runner unable to finish cleanly.
        val dest = File(DURABLE_ARTIFACT_DIR)
        try {
            if (dest.exists()) dest.deleteRecursively()
            dest.mkdirs()
            artifactDir.copyRecursively(dest, overwrite = true)
            dest.walkTopDown().forEach { it.setReadable(true, false) }
        } catch (e: Exception) {
            Log.e(TAG, "Java durable copy failed: ${e.message}; falling back to process shell")
            processShell("rm -rf $DURABLE_ARTIFACT_DIR")
            processShell("mkdir -p $DURABLE_ARTIFACT_DIR")
            processShell("cp -a ${artifactDir.absolutePath}/. $DURABLE_ARTIFACT_DIR/")
            processShell("chmod -R a+rX $DURABLE_ARTIFACT_DIR")
        }
        val evid = File(dest, "evidence.xml")
        Log.i(TAG, "durable artifacts at ${dest.absolutePath}: ${dest.list()?.joinToString()}")
        assertTrue("durable evidence.xml must exist at $DURABLE_ARTIFACT_DIR", evid.isFile)
    }

    private fun grantBindPermissionOrFail() {
        // Host CI already grantbinds before am instrument; in-test re-grant without UiAutomation.
        val pkg = c.packageName
        val cmds = listOf(
            "appwidget grantbind --package $pkg --user 0",
            "cmd appwidget grantbind --package $pkg --user 0",
        )
        var lastOut = ""
        var ok = false
        for (cmd in cmds) {
            lastOut = processShell(cmd)
            Log.i(TAG, "grantbind cmd='$cmd' out='$lastOut'")
            if (!lastOut.contains("Error", ignoreCase = true) &&
                !lastOut.contains("Exception", ignoreCase = true) &&
                !lastOut.contains("Unknown", ignoreCase = true)
            ) {
                ok = true
                break
            }
        }
        if (!ok) {
            // Soft: host-side grantbind may already be enough; bind itself is the hard gate.
            Log.e(TAG, "in-test grantbind soft-fail for $pkg: $lastOut (host grantbind may still hold)")
        }
    }

    /** Device shell via ProcessBuilder — not UiAutomation (avoids runner disconnect hangs). */
    private fun processShell(cmd: String): String {
        return try {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val out = p.inputStream.readBytes().toString(Charsets.UTF_8).trim()
            p.waitFor()
            out
        } catch (e: Exception) {
            "Exception: ${e.message}"
        }
    }

    private fun failGate(message: String): Nothing {
        Log.e(TAG, "GATE FAIL: $message")
        try {
            File(artifactDir, "evidence.log").writeText("FAIL $message\n")
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
            val root = doc.createElement("familyWidgetHostEvidence")
            doc.appendChild(root)
            val e = doc.createElement("gate")
            e.textContent = "FAIL"
            root.appendChild(e)
            val m = doc.createElement("message")
            m.textContent = message
            root.appendChild(m)
            TransformerFactory.newInstance().newTransformer()
                .transform(DOMSource(doc), StreamResult(File(artifactDir, "evidence.xml")))
            publishArtifactsSurvivingUninstall()
        } catch (_: Exception) {
        }
        fail(message)
        throw AssertionError(message)
    }

    private fun digest(bmp: Bitmap): String {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return MessageDigest.getInstance("SHA-256")
            .digest(out.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun bmpSameAsEmpty(bmp: Bitmap): Boolean {
        var colored = 0
        val step = maxOf(1, bmp.width / 20)
        for (x in 0 until bmp.width step step) {
            for (y in 0 until bmp.height step step) {
                val p = bmp.getPixel(x, y)
                if ((p ushr 24) != 0 && p != 0 && p != 0xFF202020.toInt()) colored++
            }
        }
        return colored < 3
    }

    private fun bitmapsDiffer(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return true
        val step = maxOf(1, a.width / 40)
        for (x in 0 until a.width step step) {
            for (y in 0 until a.height step step) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) return true
            }
        }
        return false
    }

    companion object {
        private const val TAG = "FamilyWidgetHost"
        const val DURABLE_ARTIFACT_DIR = "/data/local/tmp/batarei-widget-host"
    }
}
