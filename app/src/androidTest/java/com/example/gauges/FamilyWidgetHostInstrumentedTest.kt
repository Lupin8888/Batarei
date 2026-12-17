package com.example.gauges

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.View
import androidx.test.core.app.ActivityScenario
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
 * Fails hard if bind / host view / frame change cannot be proved.
 * One UI / physical launcher: NOT verified.
 */
@RunWith(AndroidJUnit4::class)
class FamilyWidgetHostInstrumentedTest {

    private val c get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var artifactDir: File
    private var scenario: ActivityScenario<WidgetHostTestActivity>? = null

    @Before
    fun clear() {
        Cfg.p(c).edit().clear().apply()
        artifactDir = File(c.getExternalFilesDir(null), "widget-host").apply { mkdirs() }
        artifactDir.listFiles()?.forEach { it.delete() }
        // Grant after APK install (CI also grantbinds post-install; connected* may reinstall).
        grantBindPermissionOrFail()
    }

    @After
    fun tearDown() {
        val s = scenario
        scenario = null
        if (s == null) return
        // close() can block forever on API 29 AppWidget binders; abandon after 3s so
        // connectedDebugAndroidTest can finish (evidence already written on PASS).
        val closer = Thread({
            try {
                s.close()
            } catch (_: Throwable) {
            }
        }, "widget-host-scenario-close")
        closer.isDaemon = true
        closer.start()
        try {
            closer.join(3_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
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

        scenario = ActivityScenario.launch(WidgetHostTestActivity::class.java)
        val am = AppWidgetManager.getInstance(c)
        val provider = ComponentName(c, ArcReceiver2x1::class.java)
        val info = am.installedProviders.firstOrNull { it.provider == provider }
            ?: failGate("ArcReceiver2x1 provider not installed")

        var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        scenario!!.onActivity { activity ->
            // Re-grant on the UI thread right before bind (survives connected* reinstall).
            grantBindPermissionOrFail()
            appWidgetId = activity.host.allocateAppWidgetId()
            val bound = try {
                AppWidgetManager.getInstance(activity).bindAppWidgetIdIfAllowed(appWidgetId, provider)
            } catch (e: Exception) {
                activity.host.deleteAppWidgetId(appWidgetId)
                failGate("bindAppWidgetIdIfAllowed threw ${e.javaClass.simpleName}: ${e.message}")
            }
            if (!bound) {
                activity.host.deleteAppWidgetId(appWidgetId)
                failGate(
                    "bindAppWidgetIdIfAllowed returned false for $provider after post-install grantbind. " +
                        "Placed-widget gate cannot be proved on this emulator.",
                )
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
        assertTrue("allocated bound id required", appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID)
        assertTrue(
            "manager must list bound id",
            am.getAppWidgetIds(provider).contains(appWidgetId),
        )
        Log.i(TAG, "BOUND ok appWidgetId=$appWidgetId")

        // Selection / slots for the REAL bound id (not a fake 4242).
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

        // Change foreign phone charge+temp; BT row still in Store; selection pin retained.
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
            scenario!!.onActivity { activity ->
                val v = activity.hostView
                ready = v != null && v.width >= widthPx / 2 && v.height >= heightPx / 2
            }
            if (ready) {
                // Give Glance a moment to push RemoteViews after updateCircleWidget.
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
            waitForHostViewReady(widthPx, heightPx)
            val bmp = captureHostFrame("poll-$label")
            last = digest(bmp)
            if (last != previousDigest && !bmpSameAsEmpty(bmp)) return
        }
        failGate("host view frame did not change for '$label' (still $last)")
    }

    private fun captureHostFrame(label: String): Bitmap {
        var bmp: Bitmap? = null
        scenario!!.onActivity { activity ->
            val v = activity.hostView
                ?: failGate("hostView null while capturing $label")
            if (v.width <= 0 || v.height <= 0) {
                failGate("hostView has zero size while capturing $label")
            }
            // Force a draw of the attached RemoteViews hierarchy.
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

    /**
     * connectedDebugAndroidTest uninstalls the app after the run, wiping
     * Android/data/.../files. Copy evidence to /data/local/tmp for adb pull.
     */
    private fun publishArtifactsSurvivingUninstall() {
        val dest = DURABLE_ARTIFACT_DIR
        shell("rm -rf $dest")
        shell("mkdir -p $dest")
        val src = artifactDir.absolutePath
        shell("cp -a $src/. $dest/")
        shell("chmod -R a+rX $dest")
        val listing = shell("ls -la $dest")
        Log.i(TAG, "durable artifacts at $dest: $listing")
        assertTrue(
            "durable evidence.xml must exist at $dest",
            shell("test -f $dest/evidence.xml && echo OK").contains("OK"),
        )
    }

    /** Shell grantbind via UiAutomation; must run while [c.packageName] is installed. */
    private fun grantBindPermissionOrFail() {
        val pkg = c.packageName
        val cmds = listOf(
            "appwidget grantbind --package $pkg --user 0",
            "cmd appwidget grantbind --package $pkg --user 0",
        )
        var lastOut = ""
        var ok = false
        for (cmd in cmds) {
            lastOut = shell(cmd)
            Log.i(TAG, "grantbind cmd='$cmd' out='$lastOut'")
            // Command returns empty on success on API 29; non-empty often means error text.
            if (!lastOut.contains("Error", ignoreCase = true) &&
                !lastOut.contains("Exception", ignoreCase = true) &&
                !lastOut.contains("Unknown", ignoreCase = true)
            ) {
                ok = true
                break
            }
        }
        if (!ok) {
            failGate("post-install grantbind failed for $pkg: $lastOut")
        }
    }

    private fun shell(cmd: String): String {
        val pfd = instr.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            input.readBytes().toString(Charsets.UTF_8).trim()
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
