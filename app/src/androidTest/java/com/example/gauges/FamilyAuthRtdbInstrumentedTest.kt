package com.example.gauges

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.gauges.shared.CircleSlots
import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live Auth + RTDB A→B on Firebase **emulators** (not production).
 *
 * CI: host Auth (:9099) + Database (:9000), seed_auth_rtdb_emulator.mjs, then
 * pass uid/email/password via instrumentation arguments (see build.yml).
 *
 * Glance homescreen pixels are **not** asserted (documented HARD FAIL).
 */
@RunWith(AndroidJUnit4::class)
class FamilyAuthRtdbInstrumentedTest {

    private val c get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args get() = InstrumentationRegistry.getArguments()

    @Before
    fun clearPrefs() {
        Cfg.p(c).edit().clear().apply()
    }

    @Test
    fun authPublishListenStorePickPath() {
        val uidA = arg("uidA")
        val uidB = arg("uidB")
        val emailA = arg("emailA")
        val emailB = arg("emailB")
        val passA = arg("passA")
        val passB = arg("passB")

        assumeEmulatorsReachable()
        connectEmulators()

        val auth = FirebaseAuth.getInstance()
        val db = FirebaseDatabase.getInstance(DB_URL)

        // A publishes CURRENT showcase
        Tasks.await(auth.signInWithEmailAndPassword(emailA, passA), TIMEOUT_SEC, TimeUnit.SECONDS)
        assertEquals(uidA, auth.currentUser!!.uid)
        val payload = mapOf(
            "name" to "phone_a",
            "kind" to Kind.PHONE,
            "pct" to 81,
            "ts" to 1_700_000_000_000L,
            "charging" to false,
            "form" to "",
            "owner" to "nick",
            "ownerUid" to uidA,
            "deviceKey" to "phone_a",
        )
        Tasks.await(
            db.getReference(FamilyShare.LIVE_PATH).child(uidA).child("phone_a").setValue(payload),
            TIMEOUT_SEC,
            TimeUnit.SECONDS,
        )
        auth.signOut()

        // B reads A's live under Auth+rules
        Tasks.await(auth.signInWithEmailAndPassword(emailB, passB), TIMEOUT_SEC, TimeUnit.SECONDS)
        assertEquals(uidB, auth.currentUser!!.uid)

        val member = Tasks.await(
            db.getReference(FamilyShare.CONFIG_MEMBERS).child(uidB).get(),
            TIMEOUT_SEC,
            TimeUnit.SECONDS,
        )
        assertTrue(member.getValue(Boolean::class.java) == true)

        val peersSnap = Tasks.await(
            db.getReference(FamilyShare.CONFIG_PEERS).get(),
            TIMEOUT_SEC,
            TimeUnit.SECONDS,
        )
        val peers = peersSnap.children.mapNotNull { child ->
            child.key?.takeIf { child.getValue(Boolean::class.java) == true }
        }.toSet()
        assertTrue(peers.contains(uidA) && peers.contains(uidB))

        val liveSnap = Tasks.await(
            db.getReference(FamilyShare.LIVE_PATH).child(uidA).get(),
            TIMEOUT_SEC,
            TimeUnit.SECONDS,
        )
        assertNotNull(liveSnap.child("phone_a").child("pct").value)
        assertEquals(81L, (liveSnap.child("phone_a").child("pct").value as Number).toLong())

        try {
            Tasks.await(db.getReference("s").child(uidA).get(), TIMEOUT_SEC, TimeUnit.SECONDS)
            fail("B must not read A's /s")
        } catch (e: Exception) {
            assertTrue(
                "expected permission denied, got $e",
                e.message?.contains("Permission", ignoreCase = true) == true ||
                    e.cause?.message?.contains("Permission", ignoreCase = true) == true ||
                    e.toString().contains("Permission", ignoreCase = true),
            )
        }

        val snapshots = Cloud.parseFamilyLiveOwner(uidA, liveSnap)
        assertEquals(1, snapshots.size)
        val pack = FamilyShare.composeDisplay(
            ownRows = listOf(Gauge("Phone B", Kind.PHONE, 60, owner = "katya", sourceName = "phone_b")),
            live = snapshots,
            offlineForeign = emptyList(),
            offlineUid = null,
            currentUid = uidB,
            membership = FamilyShare.Membership.Yes,
            peers = peers,
            nowMs = System.currentTimeMillis(),
        )
        Store.save(c, pack.rows)
        Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)
        val keys = PhoneCirclePrefs.visible(c, Store.load(c)).map(CircleSlots::key).toSet()
        assertEquals(
            setOf("phone|phone_b", "phone|f/$uidA/phone_a"),
            keys,
        )
        assertFalse(FamilyShare.seedOwnRemote(Store.load(c)).any { FamilyShare.isForeignFamilyRow(it) })
        auth.signOut()
    }

    private fun arg(key: String): String {
        val v = args.getString(key)
        if (v.isNullOrBlank()) {
            fail(
                "HARD FAIL: missing instrumentation arg '$key'. " +
                    "CI must run seed_auth_rtdb_emulator.mjs and pass uid/email/password args.",
            )
        }
        return v!!
    }

    private fun assumeEmulatorsReachable() {
        val authOk = ping("http://$HOST:$AUTH_PORT/")
        val dbOk = ping("http://$HOST:$DB_PORT/.json")
        if (!authOk || !dbOk) {
            fail(
                "HARD FAIL: Firebase Auth/Database emulators not reachable from AVD at " +
                    "$HOST:$AUTH_PORT / $HOST:$DB_PORT (authOk=$authOk dbOk=$dbOk).",
            )
        }
    }

    private fun ping(url: String): Boolean = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 3_000
        conn.readTimeout = 3_000
        conn.requestMethod = "GET"
        conn.connect()
        val code = conn.responseCode
        conn.disconnect()
        code in 200..499
    } catch (_: Exception) {
        false
    }

    private fun connectEmulators() {
        synchronized(lock) {
            if (FirebaseApp.getApps(c).isEmpty()) {
                FirebaseApp.initializeApp(
                    c,
                    FirebaseOptions.Builder()
                        .setApiKey(API_KEY)
                        .setApplicationId(APP_ID)
                        .setProjectId(PROJECT)
                        .setDatabaseUrl(DB_URL)
                        .build(),
                )
            }
            if (!emulatorsWired.get()) {
                FirebaseAuth.getInstance().useEmulator(HOST, AUTH_PORT)
                FirebaseDatabase.getInstance(DB_URL).useEmulator(HOST, DB_PORT)
                emulatorsWired.set(true)
            }
        }
    }

    companion object {
        private const val HOST = "10.0.2.2"
        private const val AUTH_PORT = 9099
        private const val DB_PORT = 9000
        private const val PROJECT = "batarei-family-test"
        private const val API_KEY = "fake-api-key-for-emulator"
        private const val APP_ID = "1:123456789000:android:0123456789abcdef"
        private const val DB_URL = "https://batarei-family-test-default-rtdb.firebaseio.com"
        private const val TIMEOUT_SEC = 45L
        private val lock = Any()
        private val emulatorsWired = AtomicBoolean(false)
    }
}
