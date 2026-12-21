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
 * CI: host Auth (:9099) + Database (:9000), seed_auth_rtdb_emulator.mjs → EMU_* env.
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
        val db = connectEmulators()
        val auth = FirebaseAuth.getInstance()

        step("signIn A") {
            Tasks.await(auth.signInWithEmailAndPassword(emailA, passA), TIMEOUT_SEC, TimeUnit.SECONDS)
            assertEquals(uidA, auth.currentUser!!.uid)
            // Force ID token so RTDB emulator sees auth on the next write.
            Tasks.await(auth.currentUser!!.getIdToken(true), TIMEOUT_SEC, TimeUnit.SECONDS)
        }

        step("A reads own membership") {
            val mine = Tasks.await(
                db.getReference(FamilyShare.CONFIG_MEMBERS).child(uidA).get(),
                TIMEOUT_SEC,
                TimeUnit.SECONDS,
            )
            assertTrue(
                "members/$uidA must be true after seed; got ${mine.value}",
                mine.getValue(Boolean::class.java) == true,
            )
        }

        step("A publishes live with badge and cannot read peers") {
            val payload = mapOf(
                "name" to "phone_a",
                "kind" to Kind.PHONE,
                "pct" to 81,
                "ts" to 1_700_000_000_000L,
                "charging" to false,
                "form" to "",
                "owner" to "нв",
                "badge" to "НВ",
                "badgeColor" to -1073113,
                "ownerUid" to uidA,
                "deviceKey" to "phone_a",
            )
            Tasks.await(
                db.getReference(FamilyShare.LIVE_PATH).child(uidA).child("phone_a").setValue(payload),
                TIMEOUT_SEC,
                TimeUnit.SECONDS,
            )
            try {
                Tasks.await(db.getReference(FamilyShare.CONFIG_PEERS).get(), TIMEOUT_SEC, TimeUnit.SECONDS)
                fail("Non-viewer A must not read peers")
            } catch (e: Exception) {
                assertTrue(
                    "expected permission denied, got $e",
                    e.toString().contains("Permission", ignoreCase = true),
                )
            }
        }
        auth.signOut()

        step("signIn B") {
            Tasks.await(auth.signInWithEmailAndPassword(emailB, passB), TIMEOUT_SEC, TimeUnit.SECONDS)
            assertEquals(uidB, auth.currentUser!!.uid)
            Tasks.await(auth.currentUser!!.getIdToken(true), TIMEOUT_SEC, TimeUnit.SECONDS)
        }

        step("B (viewer) reads membership/viewer/peers/live") {
            val member = Tasks.await(
                db.getReference(FamilyShare.CONFIG_MEMBERS).child(uidB).get(),
                TIMEOUT_SEC,
                TimeUnit.SECONDS,
            )
            assertTrue(member.getValue(Boolean::class.java) == true)

            val viewer = Tasks.await(
                db.getReference(FamilyShare.CONFIG_VIEWERS).child(uidB).get(),
                TIMEOUT_SEC,
                TimeUnit.SECONDS,
            )
            assertTrue(viewer.getValue(Boolean::class.java) == true)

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
            assertEquals("НВ", liveSnap.child("phone_a").child("badge").value)

            try {
                Tasks.await(db.getReference("s").child(uidA).get(), TIMEOUT_SEC, TimeUnit.SECONDS)
                fail("B must not read A's /s")
            } catch (e: Exception) {
                assertTrue(
                    "expected permission denied, got $e",
                    e.toString().contains("Permission", ignoreCase = true),
                )
            }

            val snapshots = Cloud.parseFamilyLiveOwner(uidA, liveSnap)
            assertEquals(1, snapshots.size)
            assertEquals("НВ", snapshots.single().badge)
            val pack = FamilyShare.composeDisplay(
                ownRows = listOf(Gauge("Phone B", Kind.PHONE, 60, owner = "ник", badge = "Н", sourceName = "phone_b")),
                live = snapshots,
                offlineForeign = emptyList(),
                offlineUid = null,
                currentUid = uidB,
                membership = FamilyShare.Membership.Yes,
                peers = peers,
                nowMs = System.currentTimeMillis(),
                viewer = FamilyShare.Membership.Yes,
            )
            Store.save(c, pack.rows)
            Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)
            val keys = PhoneCirclePrefs.visible(c, Store.load(c)).map(CircleSlots::key).toSet()
            assertEquals(setOf("phone|phone_b", "phone|f/$uidA/phone_a"), keys)
            assertFalse(FamilyShare.seedOwnRemote(Store.load(c)).any { FamilyShare.isForeignFamilyRow(it) })
        }
        auth.signOut()
    }

    private fun step(name: String, block: () -> Unit) {
        try {
            block()
        } catch (e: AssertionError) {
            throw AssertionError("step '$name': ${e.message}", e)
        } catch (e: Exception) {
            throw AssertionError("step '$name' failed: $e", e)
        }
    }

    private fun arg(key: String): String {
        val v = args.getString(key)
        if (v.isNullOrBlank()) {
            fail(
                "HARD FAIL: missing instrumentation arg '$key'. " +
                    "CI must run seed_auth_rtdb_emulator.mjs and export EMU_* env.",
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

    private fun connectEmulators(): FirebaseDatabase {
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
            val auth = FirebaseAuth.getInstance()
            val db = FirebaseDatabase.getInstance()
            if (!emulatorsWired.get()) {
                // Must wire before any Auth/DB use on these instances.
                auth.useEmulator(HOST, AUTH_PORT)
                db.useEmulator(HOST, DB_PORT)
                emulatorsWired.set(true)
            }
            return db
        }
    }

    companion object {
        private const val HOST = "10.0.2.2"
        private const val AUTH_PORT = 9099
        private const val DB_PORT = 9000
        private const val PROJECT = "batarei-family-test"
        private const val API_KEY = "fake-api-key-for-emulator"
        private const val APP_ID = "1:123456789000:android:0123456789abcdef"
        // Namespace must match rules-unit-testing projectId (not *-default-rtdb).
        private const val DB_URL = "https://batarei-family-test.firebaseio.com"
        private const val TIMEOUT_SEC = 45L
        private val lock = Any()
        private val emulatorsWired = AtomicBoolean(false)
    }
}
