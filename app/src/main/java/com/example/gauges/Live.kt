package com.example.gauges

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.BluetoothDevice
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.work.*
import com.example.gauges.shared.*
import com.google.android.gms.wearable.*
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.*
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

// ───────── Настройки и локальный кэш ─────────
object Cfg {
    fun p(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    fun sourceName(c: Context) = p(c).getString("name", Build.MODEL).orEmpty().ifBlank { Build.MODEL }
    /**
     * Имя записи часов в базе. Если часы переименовали до 0.28 (старый узел renamed: старый ключ → новое имя),
     * старая запись скрыта — пишем в новую, иначе видна только застывшая копия, а часы не узнают себя (0.33).
     */
    fun sourceWatchName(c: Context) = Renames.canon(p(c).getString("watch", "Часы").orEmpty().ifBlank { "Часы" }, Cloud.renamedLocal(c))
    fun name(c: Context) = DeviceNames.label(Kind.PHONE, sourceName(c), Cloud.deviceNamesLocal(c))
    fun watchName(c: Context) = DeviceNames.label(Kind.WATCH, sourceWatchName(c), Cloud.deviceNamesLocal(c))
    fun ownerName(c: Context) = p(c).getString("ownerName", "") ?: ""
    fun ownerKey(c: Context) = ownerName(c).takeIf { it.isNotBlank() }?.let { Owners.key(it) } ?: ""
    fun ownerBadge(c: Context) = ownerName(c).takeIf { it.isNotBlank() }?.let { Owners.letter(it) } ?: ""
    fun ownerColor(c: Context) = p(c).getInt("ownerColor", Owners.palette[0])
    /** Форма корпуса этого телефона: из настроек или по модели (Z Fold → складной). */
    /** Выбор в настройках: "" — автоматически по модели (так же читается старое «выключено» до 0.19), иначе phone/fold/tab. */
    fun formChoice(c: Context) = p(c).getString("form", null) ?: ""
    /** Действующая форма корпуса для данных и иконки: "fold", "tab" или "" (обычный телефон). */
    fun form(c: Context) = when (val f = formChoice(c)) { "" -> Form.detect(Build.MODEL); Form.PHONE -> ""; else -> f }
}

object Store {
    private const val FAMILY_ROWS = "familyRows"
    private const val FAMILY_UID = "familyRowsUid"

    fun save(c: Context, rows: List<Gauge>) =
        Cfg.p(c).edit().putString("rows", rows.toJsonString()).putLong("updated", System.currentTimeMillis()).apply()
    fun load(c: Context): List<Gauge> = gaugesFromJson(Cfg.p(c).getString("rows", "[]"))
    fun updated(c: Context) = Cfg.p(c).getLong("updated", 0L)

    /** Offline cache чужих семейных строк, привязанный к Firebase uid. */
    fun loadFamilyCache(c: Context): Pair<String?, List<Gauge>> {
        val uid = Cfg.p(c).getString(FAMILY_UID, null)
        val rows = gaugesFromJson(Cfg.p(c).getString(FAMILY_ROWS, "[]"))
        return uid to FamilyShare.foreignOnly(rows)
    }

    fun saveFamilyCache(c: Context, uid: String?, rows: List<Gauge>) {
        val foreign = FamilyShare.foreignOnly(rows)
        val ed = Cfg.p(c).edit()
        if (uid.isNullOrBlank() || foreign.isEmpty()) {
            ed.remove(FAMILY_UID).remove(FAMILY_ROWS)
        } else {
            ed.putString(FAMILY_UID, uid).putString(FAMILY_ROWS, foreign.toJsonString())
        }
        ed.apply()
    }

    fun clearFamilyCache(c: Context) = saveFamilyCache(c, null, emptyList())
}

// ───────── Firebase Realtime Database ─────────
/**
 * С 0.32 общей группы нет. У каждого человека своё пространство /s/{uid} (вход через Google): устройства, названия,
 * владельцы, диагностика. Чужие пространства закрыты правилами базы.
 * Geely — общий узел /cars/geely, читают Ник и Катя (правило по почте), пишет только скрипт журнала.
 * Номер версии для автообновления — /app, открыт на чтение всем (без входа).
 */
object Cloud {
    val configured get() = BuildConfig.FB_DB_URL.isNotBlank()

    fun init(c: Context) {
        if (!configured || FirebaseApp.getApps(c).isNotEmpty()) return
        FirebaseApp.initializeApp(c, FirebaseOptions.Builder()
            .setApiKey(BuildConfig.FB_API_KEY).setApplicationId(BuildConfig.FB_APP_ID)
            .setProjectId(BuildConfig.FB_PROJECT).setDatabaseUrl(BuildConfig.FB_DB_URL).build())
        db().setPersistenceEnabled(true)         // работает и без сети, догоняет при подключении
    }
    private fun db() = FirebaseDatabase.getInstance(BuildConfig.FB_DB_URL)
    fun goOnline() { if (configured) runCatching { db().goOnline() } }
    /** Принудительный переподъём WebSocket (Wi-Fi ↔ 4G/5G или «зависший» сокет). */
    fun reconnect() { if (configured) runCatching { db().goOffline(); db().goOnline() } }
    fun connectedRef(): DatabaseReference = db().getReference(".info/connected")
    /** Номер версии для автообновления (открыт всем). */
    fun app(): DatabaseReference = db().getReference("app")
    /** Общая машина (Ник и Катя). */
    fun geely(): DatabaseReference = db().getReference("cars").child("geely")
    /** Вошёл через Google — uid личного пространства, иначе null. */
    fun uid(): String? = try { FirebaseAuth.getInstance().currentUser?.takeIf { !it.isAnonymous }?.uid } catch (e: Exception) { null }
    fun email(): String? = try { FirebaseAuth.getInstance().currentUser?.takeIf { !it.isAnonymous }?.email } catch (e: Exception) { null }
    /** Личное пространство (только после входа). */
    fun root(): DatabaseReference? = uid()?.let { db().getReference("s").child(it) }
    /** Семейная витрина CURRENT (члены семьи; не личный /s). */
    fun familyLive(): DatabaseReference? = if (active()) db().getReference(FamilyShare.LIVE_PATH) else null
    /** Семейная read-only проекция истории (члены семьи; не личный /s). */
    fun familyHistory(ownerUid: String): DatabaseReference? =
        if (active() && ownerUid.isNotBlank()) db().getReference(FamilyShare.HISTORY_PATH).child(ownerUid) else null
    /** Только свой узел membership — parent `/members` list read запрещён rules. */
    fun familyMembership(uid: String = uid().orEmpty()): DatabaseReference? =
        if (active() && uid.isNotBlank()) db().getReference(FamilyShare.CONFIG_MEMBERS).child(uid) else null
    /** Право просматривать чужие устройства семьи (односторонний доступ: только владелец-наблюдатель). */
    fun familyViewer(uid: String = uid().orEmpty()): DatabaseReference? =
        if (active() && uid.isNotBlank()) db().getReference(FamilyShare.CONFIG_VIEWERS).child(uid) else null
    /** Admin mirror списка peers для подписок на live/{peer} (только для viewers). */
    fun familyPeers(): DatabaseReference? = if (active()) db().getReference(FamilyShare.CONFIG_PEERS) else null
    /** Можно ли обмениваться данными: только после входа через Google. */
    fun active() = configured && uid() != null
    private fun targets(): List<DatabaseReference> = if (configured) listOfNotNull(root()) else emptyList()
    private fun key(n: String) = fbKey(n)

    /** Вход через Google (окно выбора аккаунта). Возвращает текст ошибки или null. */
    suspend fun signInGoogle(a: android.app.Activity): String? = try {
        val opt = com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption.Builder(BuildConfig.WEB_CLIENT_ID).build()
        val res = androidx.credentials.CredentialManager.create(a).getCredential(a,
            androidx.credentials.GetCredentialRequest.Builder().addCredentialOption(opt).build())
        val cred = res.credential
        val type = com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        if (cred !is androidx.credentials.CustomCredential || cred.type != type) "Неизвестный способ входа"
        else {
            val tok = com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.createFrom(cred.data).idToken
            FirebaseAuth.getInstance().signInWithCredential(
                com.google.firebase.auth.GoogleAuthProvider.getCredential(tok, null)).await()
            null
        }
    } catch (e: androidx.credentials.exceptions.GetCredentialCancellationException) { "Вход отменён" }
    catch (e: androidx.credentials.exceptions.NoCredentialException) { "На телефоне нет аккаунта Google" }
    catch (e: Exception) { e.message ?: e.toString() }

    /** Переименования из базы: старый ключ → новое название. */
    fun renamed(s: DataSnapshot): Map<String, String> = parseRenamedNode(s.child("renamed"))
    fun parseRenamedNode(s: DataSnapshot?): Map<String, String> =
        s?.children?.mapNotNull { r -> r.getValue(String::class.java)?.let { r.key!! to it } }?.toMap() ?: emptyMap()
    fun renamedLocal(c: Context) = Renames.fromJson(Cfg.p(c).getString("renamed", null))

    fun deviceNames(s: DataSnapshot): Map<String, String> = parseDeviceNamesNode(s.child(DeviceNames.PATH))
    fun parseDeviceNamesNode(s: DataSnapshot?): Map<String, String> =
        s?.children?.mapNotNull { child ->
            val name = child.getValue(String::class.java)?.takeIf(DeviceNames::valid) ?: return@mapNotNull null
            child.key?.let { it to name }
        }?.toMap() ?: emptyMap()

    fun deviceNamesLocal(c: Context) = Renames.fromJson(Cfg.p(c).getString(DeviceNames.PATH, null))

    suspend fun rename(g: Gauge, name: String) {
        require(DeviceNames.supported(g) && DeviceNames.valid(name))
        require(!FamilyShare.isForeignFamilyRow(g)) { "Чужие устройства семьи нельзя переименовывать" }
        check(active()) { "Сначала войдите через Google" }
        targets().forEach { it.child(DeviceNames.PATH).child(DeviceNames.key(g.kind, g.stableName)).setValue(name).await() }
    }

    @Volatile var familyMemberConfirmed: Boolean = false

    fun put(g: Gauge, publishFamily: Boolean = familyMemberConfirmed, onFamilyFailure: (() -> Unit)? = null) {
        val v = mapOf("name" to g.name, "kind" to g.kind, "pct" to g.pct, "temp" to g.temp,
            "charging" to g.charging, "ts" to ServerValue.TIMESTAMP, "owner" to g.owner, "form" to g.form)
        targets().forEach { it.child("devices").child(key(g.name)).setValue(v) }
        if (publishFamily) putFamilyLive(g, onFamilyFailure)
    }

    /**
     * Публикует только CURRENT showcase-поля в `/family/live/{uid}/{deviceKey}`.
     * Phone/watch через [put]; BT — при реальном BATTERY_LEVEL; Geely не пишется.
     * Rules на сервере режут не-членов; клиент не хардкодит список семьи.
     */
    fun putFamilyLive(g: Gauge, onFailure: (() -> Unit)? = null) {
        val id = uid()
        if (id == null) { onFailure?.invoke(); return }
        val snap = FamilyShare.snapshotFromGauge(id, g) ?: return
        val ref = familyLive()?.child(id)?.child(snap.deviceKey)
        if (ref == null) { onFailure?.invoke(); return }
        val payload = FamilyShare.toFirebaseMap(snap).toMutableMap()
        if (snap.ts <= 0L) payload["ts"] = ServerValue.TIMESTAMP
        try {
            ref.setValue(payload).addOnFailureListener { onFailure?.invoke() }
        } catch (_: Exception) {
            onFailure?.invoke()
        }
    }

    fun clearFamilyLive(deviceKey: String, onComplete: ((Boolean) -> Unit)? = null) {
        val id = uid()
        val k = key(deviceKey.trim())
        if (id == null || k.isBlank()) {
            onComplete?.invoke(false)
            return
        }
        val ref = familyLive()?.child(id)?.child(k)
        if (ref == null) {
            onComplete?.invoke(false)
            return
        }
        try {
            ref.removeValue()
                .addOnSuccessListener { onComplete?.invoke(true) }
                .addOnFailureListener { onComplete?.invoke(false) }
        } catch (_: Exception) {
            onComplete?.invoke(false)
        }
    }

    fun clearDevice(
        deviceKey: String,
        clearFamily: Boolean = familyMemberConfirmed,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        val k = key(deviceKey.trim())
        if (k.isBlank()) {
            onComplete?.invoke(false)
            return
        }
        val tasks = mutableListOf<com.google.android.gms.tasks.Task<Void>>()
        targets().forEach { root ->
            runCatching { tasks += root.child("devices").child(k).removeValue() }
            runCatching { tasks += root.child("diag").child("phones").child(k).removeValue() }
        }
        if (clearFamily) {
            val id = uid()
            val ref = if (id != null) familyLive()?.child(id)?.child(k) else null
            if (ref != null) runCatching { tasks += ref.removeValue() }
        }
        if (tasks.isEmpty()) {
            onComplete?.invoke(false)
            return
        }
        try {
            com.google.android.gms.tasks.Tasks.whenAll(tasks)
                .addOnSuccessListener { onComplete?.invoke(true) }
                .addOnFailureListener { onComplete?.invoke(false) }
        } catch (_: Exception) {
            onComplete?.invoke(false)
        }
    }

    fun parseMembershipFlag(s: DataSnapshot): Boolean =
        s.getValue(Boolean::class.java) == true || s.getValue(String::class.java) == "true"

    fun parseFamilyPeers(s: DataSnapshot): Set<String> =
        s.children.mapNotNull { child ->
            val on = child.getValue(Boolean::class.java) == true ||
                child.getValue(String::class.java) == "true"
            child.key?.takeIf { on }
        }.toSet()

    fun parseFamilyLiveOwner(ownerUid: String, s: DataSnapshot): List<FamilyShare.Snapshot> {
        val devices = mutableMapOf<String, Any?>()
        for (d in s.children) {
            val node = mutableMapOf<String, Any?>()
            for (f in d.children) node[f.key!!] = f.value
            devices[d.key!!] = node
        }
        return FamilyShare.parseLiveOwner(ownerUid, devices)
    }

    /** Диагностика (версии, ход обновления часов) — /diag в базе, чтобы проверять без доступа к устройствам. */
    fun diag(k: String, v: Map<String, Any?>) { try { targets().forEach { it.child("diag").child(k).setValue(v) } } catch (e: Exception) { } }

    /** Диагностика по постоянному ключу телефона. */
    fun putPhoneDiag(c: Context) = diag("phones/" + key(Cfg.sourceName(c)), mapOf("name" to Cfg.name(c), "ver" to BuildConfig.VERSION_NAME,
        "code" to BuildConfig.VERSION_CODE, "seen" to Cfg.p(c).getInt("upCode", 0), "model" to Build.MODEL,
        "form" to Cfg.form(c), "deviceId" to DeviceIdentity.stableId(c), "ts" to ServerValue.TIMESTAMP))

    fun parsePhoneDiagNode(s: DataSnapshot?): List<FamilyShare.PhoneDiagEntry> =
        s?.children?.mapNotNull { d ->
            val k = d.key?.trim().orEmpty()
            if (k.isEmpty()) return@mapNotNull null
            FamilyShare.PhoneDiagEntry(
                key = k,
                model = d.child("model").getValue(String::class.java).orEmpty(),
                code = (d.child("code").value as? Number)?.toInt() ?: 0,
                deviceId = d.child("deviceId").getValue(String::class.java).orEmpty(),
                ts = (d.child("ts").value as? Number)?.toLong() ?: 0L,
                name = d.child("name").getValue(String::class.java).orEmpty(),
            )
        } ?: emptyList()

    /** Владелец этого телефона — в общий справочник (цвет и буква одинаковы на всех устройствах). */
    fun putOwner(c: Context) {
        if (Cfg.ownerKey(c).isEmpty()) return
        val n = Cfg.ownerName(c)
        val v = mapOf("name" to n, "letter" to Owners.letter(n), "color" to Cfg.ownerColor(c))
        targets().forEach { it.child("owners").child(Cfg.ownerKey(c)).setValue(v) }
    }

    fun owners(s: DataSnapshot): Map<String, Owner> = parseOwnersNode(s.child("owners"))

    fun parseOwnersNode(s: DataSnapshot?): Map<String, Owner> = s?.children?.associate { o ->
        val n = o.child("name").getValue(String::class.java) ?: ""
        val rawLetter = o.child("letter").getValue(String::class.java)
        val derived = Owners.letter(n)
        val letter = when {
            rawLetter.isNullOrBlank() -> derived
            rawLetter.length == 1 && derived.length == 2 -> derived
            else -> rawLetter
        }
        o.key!! to Owner(o.key!!, n, letter,
            o.child("color").getValue(Int::class.java) ?: Owners.palette.last())
    } ?: emptyMap()

    /** geely — узел /cars/geely (отдельно от личного пространства). */
    fun parse(s: DataSnapshot, ren: Map<String, String>, geely: DataSnapshot? = null): List<Gauge> =
        parseDevicesNode(s.child("devices"), ren, geely ?: s.child("geely"))

    fun parseDevicesNode(devices: DataSnapshot?, ren: Map<String, String>, geely: DataSnapshot? = null): List<Gauge> {
        val out = mutableListOf<Gauge>()
        devices?.children?.forEach { d ->
            if (d.key in ren) return@forEach
            out += Gauge(d.child("name").getValue(String::class.java) ?: d.key ?: "?",
                d.child("kind").getValue(String::class.java) ?: Kind.PHONE,
                d.child("pct").getValue(Int::class.java) ?: 0,
                d.child("temp").getValue(Double::class.java),
                d.child("charging").getValue(Boolean::class.java) ?: false,
                d.child("ts").getValue(Long::class.java) ?: 0L,
                form = d.child("form").getValue(String::class.java) ?: "",
                owner = d.child("owner").getValue(String::class.java) ?: "")
        }
        geely?.takeIf { it.exists() }?.let { g ->
            g.child("charge").getValue(Int::class.java)?.let {
                out += Gauge("Geely · заряд", Kind.CAR, it, ts = g.child("ts").getValue(Long::class.java) ?: 0L,
                    note = g.child("src").getValue(String::class.java) ?: "")
            }
            g.child("fuel").getValue(Int::class.java)?.let {
                out += Gauge("Geely · топливо", Kind.FUEL, it, ts = g.child("fuelTs").getValue(Long::class.java) ?: 0L)
            }
        }
        return out
    }
}

/** Ограниченный экспоненциальный интервал переподписки при обрыве/отмене слушателя Firebase. */
internal object SyncPolicy {
    const val HEARTBEAT_MS = 10 * 60_000L
    const val SCREEN_ON_SYNC_MS = 2 * 60_000L

    fun shouldPublish(
        prev: BattState?,
        curr: BattState,
        lastPushMs: Long,
        nowMs: Long,
        force: Boolean = false,
    ): Boolean {
        if (force || prev == null) return true
        if (prev.pct != curr.pct || prev.charging != curr.charging || tempText(prev.temp) != tempText(curr.temp)) {
            return true
        }
        return lastPushMs <= 0L || (nowMs - lastPushMs) >= HEARTBEAT_MS
    }
}

internal class ReconnectBackoff(
    private val baseMs: Long = 2_000L,
    private val maxMs: Long = 60_000L,
) {
    private var step = 0

    fun nextDelayMs(): Long {
        val shift = step.coerceAtMost(20)
        val delay = (baseMs shl shift).coerceAtMost(maxMs)
        if (delay < maxMs) step++
        return delay
    }

    fun reset() {
        step = 0
    }
}

// ───────── Онлайн-сервис телефона ─────────
/**
 * Постоянно работающий сервис. Ничего не опрашивает по таймеру:
 *  • своя батарея — системное событие ACTION_BATTERY_CHANGED, отправка при изменении;
 *  • наушники и BT-гаджеты — событие BATTERY_LEVEL_CHANGED;
 *  • другие устройства и Geely — подписка Firebase (push по открытому соединению);
 *  • изменения сразу уходят в виджет, в уведомление и на часы.
 */
class LiveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var me: BattState? = null
    private var meTs: Long = 0L
    private var sentMe: BattState? = null
    private var lastPushMs: Long = 0L
    private var firebaseConnected: Boolean = false
    private var activeNetwork: Network? = null
    private var wasOffline: Boolean = false
    private var plugged: Boolean = false
    private var screenOn: Boolean = true
    private var samplerJob: Job? = null
    private var remote: List<Gauge> = emptyList()
    private var owners: Map<String, Owner> = emptyMap()
    private var names: Map<String, String> = emptyMap()
    private var legacyNames: Map<String, String> = emptyMap()
    private val bt = linkedMapOf<String, Gauge>()
    private var familyMembership: FamilyShare.Membership = FamilyShare.Membership.Unknown
    private var familyViewer: FamilyShare.Membership = FamilyShare.Membership.Unknown
    private var familyPeers: Set<String> = emptySet()
    private var familyPeersListener: Pair<DatabaseReference, ValueEventListener>? = null
    private val familyLiveByOwner = linkedMapOf<String, List<FamilyShare.Snapshot>>()
    /** Последний badgeColor, который устройство само опубликовало. Store хранит уже показанный цвет. */
    private val lastPublishedBadge = mutableMapOf<String, Int>()
    private val familyPeerListeners = linkedMapOf<String, Pair<DatabaseReference, ValueEventListener>>()
    private var attachedUid: String? = null
    private var devicesSnap: DataSnapshot? = null
    private var ownersSnap: DataSnapshot? = null
    private var renamedSnap: DataSnapshot? = null
    private var deviceNamesSnap: DataSnapshot? = null
    private var diagPhonesSnap: DataSnapshot? = null
    private var diagPhones: List<FamilyShare.PhoneDiagEntry> = emptyList()
    private var geelySnap: DataSnapshot? = null
    private val appWatchers = mutableListOf<Pair<DatabaseReference, ValueEventListener>>()
    private val userWatchers = mutableListOf<Pair<DatabaseReference, ValueEventListener>>()
    private val reconnectBackoff = ReconnectBackoff()
    private var attachJob: Job? = null
    private var reconnectJob: Job? = null
    private var authListener: FirebaseAuth.AuthStateListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var rebuildJob: Job? = null
    private val widgetCoalescer = WidgetUpdateCoalescer(scope) { updateAllWidgets(this@LiveService) }
    private val publishedFamilyShowcase = mutableMapOf<String, FamilyShare.Snapshot>()
    private var notifChannelReady = false
    private val displayPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PhoneCirclePrefs.KEY || key == StatusIcon.KEY) refreshNotification(Store.load(this))
    }

    private val repost = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { scope.launch { delay(400); refreshNotification(Store.load(c)) } }
    }

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val st = Battery.fromIntent(i)
            val nowPlugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) > 0
            me = st
            plugged = nowPlugged
            val snap = Journal.snapshot(c, "bat", i)
            meTs = snap.ts
            Journal.onBattery(c, snap)
            Reports.recordSample(c, snap)
            Charges.sample(c, snap)   // отчёт о зарядке и «Критично» (0.41)
            GuidedCalibration.tick(c, snap.pct, snap.cc, snap.st, snap.cur, snap.t, snap.mv, snap.ts)
            ensureSampler()
            if (publishOwnPhone(c, st, meTs.takeIf { it > 0L } ?: System.currentTimeMillis())) {
                rebuild()
            }
        }
    }

    private fun hasActiveNetwork(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Публикует текущее состояние этого телефона в /s и /family/live при изменении, по heartbeat или force. */
    private fun publishOwnPhone(
        c: Context,
        state: BattState? = null,
        ts: Long = System.currentTimeMillis(),
        force: Boolean = false,
    ): Boolean {
        val st = state ?: Battery.read(c)
        me = st
        meTs = ts
        if (!SyncPolicy.shouldPublish(sentMe, st, lastPushMs, ts, force)) return false
        sentMe = st
        lastPushMs = ts
        val phoneGauge = Gauge(
            Cfg.sourceName(c), Kind.PHONE, st.pct, st.temp, st.charging, ts,
            form = Cfg.form(c), owner = Cfg.ownerKey(c),
            badge = Cfg.ownerBadge(c), badgeColor = Cfg.ownerColor(c),
        )
        if (familyMembership == FamilyShare.Membership.Yes) {
            val familySnap = Cloud.uid()?.let { FamilyShare.snapshotFromGauge(it, phoneGauge) }
            if (familySnap != null) publishedFamilyShowcase[familySnap.deviceKey] = familySnap
            Cloud.put(phoneGauge, publishFamily = true) {
                if (familySnap != null) scope.launch {
                    FamilyShare.invalidateShowcaseKey(publishedFamilyShowcase, familySnap.deviceKey, familySnap)
                }
            }
        } else {
            Cloud.put(phoneGauge, publishFamily = false)
        }
        return true
    }

    /** Принудительная синхронизация (watchdog / экран / переключение сети): оживляет сокет и освежает виджет. */
    private fun syncNow(reason: String, reconnectIfDisconnected: Boolean = true) {
        if (Cloud.configured && reconnectIfDisconnected && !firebaseConnected && hasActiveNetwork()) {
            Log.i("LiveService", "Reconnecting Firebase ($reason)")
            Cloud.reconnect()
            val uid = Cloud.uid()
            if (uid != null && (attachedUid != uid || (userWatchers.isEmpty() && attachJob?.isActive != true))) {
                attachUserWatchers(uid)
            }
        }
        publishOwnPhone(this, force = true)
        if (familyMembership == FamilyShare.Membership.Yes) {
            republishOwnFamilyShowcase(this, force = true)
        }
        rebuild(immediate = true)
    }

    @SuppressLint("MissingPermission")
    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d: BluetoothDevice = (if (Build.VERSION.SDK_INT >= 33)
                i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)) ?: return
            val name = try { d.name } catch (e: SecurityException) { null } ?: d.address
            when (i.action) {
                BT_BATTERY -> {
                    val lvl = i.getIntExtra(BT_BATTERY_LEVEL, -1)
                    if (lvl in 0..100) {
                        val g = Gauge(name, Kind.BT, lvl, ts = System.currentTimeMillis(), owner = Cfg.ownerKey(c),
                            badge = Cfg.ownerBadge(c), badgeColor = Cfg.ownerColor(c), sourceName = d.address)
                        bt[d.address] = g
                        if (familyMembership == FamilyShare.Membership.Yes) {
                            val snap = Cloud.uid()?.let { FamilyShare.snapshotFromGauge(it, g) }
                            if (snap != null) publishedFamilyShowcase[snap.deviceKey] = snap
                            Cloud.putFamilyLive(g) {   // только при подтверждённом членстве и реальном BATTERY_LEVEL
                                if (snap != null) scope.launch {
                                    FamilyShare.invalidateShowcaseKey(publishedFamilyShowcase, snap.deviceKey, snap)
                                }
                            }
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    bt.remove(d.address)
                    publishedFamilyShowcase.remove(fbKey(d.address))
                    if (familyMembership == FamilyShare.Membership.Yes) Cloud.clearFamilyLive(d.address)
                }
            }
            rebuild()
        }
    }

    /** Экран, «Не беспокоить» (режим «Сон» Samsung), выключение телефона — в журнал и событийную аналитику. */
    private val journalEvents = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_ON -> screenOn = true
                Intent.ACTION_SCREEN_OFF -> screenOn = false
            }
            val ev = when (i.action) {
                Intent.ACTION_SCREEN_ON -> "scr_on"; Intent.ACTION_SCREEN_OFF -> "scr_off"
                Intent.ACTION_SHUTDOWN -> "shutdown"; else -> "dnd"
            }
            val snap = Journal.snapshot(c, ev)
            Reports.recordSample(c, snap)
            Journal.record(c, snap)
            ensureSampler()
            if (i.action == Intent.ACTION_SCREEN_ON) {
                val age = System.currentTimeMillis() - lastPushMs
                if (age >= SyncPolicy.SCREEN_ON_SYNC_MS || !firebaseConnected) {
                    syncNow("screen_on")
                }
            }
        }
    }

    /**
     * Запускает опрос тока только когда он действительно нужен:
     *  • на зарядке — каждые 5 с (ток и мощность);
     *  • при включённом экране и включённой «разведке» — каждые 30 с;
     *  • после отключения ЗУ — один отложенный контроль для закрытия сессии.
     * Без ЗУ и с выключенным экраном корутина завершается — нулевые пробуждения во сне.
     */
    private fun ensureSampler() {
        if (samplerJob?.isActive == true) return
        val needsLoop = plugged || (screenOn && Journal.on(this)) || Charges.hasPendingUnplug(this)
        if (!needsLoop) return
        samplerJob = scope.launch {
            while (true) {
                val intervalMs = when {
                    plugged -> 5_000L
                    Charges.hasPendingUnplug(this@LiveService) -> 30_000L
                    screenOn && Journal.on(this@LiveService) -> 30_000L
                    else -> break
                }
                delay(intervalMs)
                if (plugged) {
                    val snap = Journal.snapshot(this@LiveService, "tick")
                    Journal.record(this@LiveService, snap)
                    Reports.recordSample(this@LiveService, snap)
                    if (snap.plug > 0) {
                        Charges.sample(this@LiveService, snap)
                        GuidedCalibration.tick(
                            this@LiveService, snap.pct, snap.cc, snap.st, snap.cur, snap.t, snap.mv, snap.ts,
                        )
                        if (sentMe?.pct != snap.pct) {
                            publishOwnPhone(this@LiveService, force = true)
                            rebuild()
                        }
                    } else {
                        plugged = false
                        Charges.closeIfDone(this@LiveService)
                    }
                } else {
                    if (Charges.hasPendingUnplug(this@LiveService)) Charges.closeIfDone(this@LiveService)
                    if (screenOn && Journal.on(this@LiveService)) Journal.tick(this@LiveService)
                    if (!plugged && !Charges.hasPendingUnplug(this@LiveService) && !(screenOn && Journal.on(this@LiveService))) break
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIF_ID, notification("Подключаюсь…"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        screenOn = getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        Cfg.p(this).registerOnSharedPreferenceChangeListener(displayPrefsListener)
        names = Cloud.deviceNamesLocal(this)
        legacyNames = Cloud.renamedLocal(this)
        // Свои устройства отдельно: чужой family cache не попадает в remote (регрессия 7ee6411)
        remote = FamilyShare.seedOwnRemote(Store.load(this))
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        registerReceiver(journalEvents, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SHUTDOWN)
            addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        })
        ensureSampler()
        Sheet.kick(this)   // отчёты, не ушедшие в Таблицу раньше
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(repost, IntentFilter(ACTION_REPOST), RECEIVER_NOT_EXPORTED)
        else registerReceiver(repost, IntentFilter(ACTION_REPOST))
        val f = IntentFilter().apply { addAction(BT_BATTERY); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(btReceiver, f, RECEIVER_EXPORTED) else registerReceiver(btReceiver, f)
        registerNetworkCallback()
        if (Cloud.configured) {
            val c = this
            // номер версии для автообновления — всем, даже без входа (/app открыт на чтение)
            watchApp(Cloud.app()) { s ->
                val before = Cfg.p(c).getInt("upCode", 0)
                Updater.onInfo(c, Updater.parseApp(s))
                if (Cfg.p(c).getInt("upCode", 0) != before) Cloud.putPhoneDiag(c)   // «видит обновление» — в диагностику
            }
            watchApp(Cloud.connectedRef()) { s ->
                val connected = s.getValue(Boolean::class.java) == true
                val was = firebaseConnected
                firebaseConnected = connected
                if (connected && !was) {
                    reconnectBackoff.reset()
                    publishOwnPhone(c, force = true)
                    if (familyMembership == FamilyShare.Membership.Yes) {
                        republishOwnFamilyShowcase(c, force = true)
                    }
                    rebuild(immediate = true)
                }
            }
            val al = FirebaseAuth.AuthStateListener {
                scope.launch {
                    val uid = Cloud.uid()
                    if (uid != attachedUid) attachUserWatchers(uid)
                }
            }
            authListener = al
            runCatching { FirebaseAuth.getInstance().addAuthStateListener(al) }
            attachUserWatchers(Cloud.uid())
        }
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        activeNetwork = cm.activeNetwork
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                scope.launch {
                    wasOffline = true
                }
            }

            override fun onAvailable(network: Network) {
                scope.launch {
                    val switched = activeNetwork != null && activeNetwork != network
                    val needReconnect = switched || wasOffline || !firebaseConnected
                    activeNetwork = network
                    wasOffline = false
                    if (needReconnect) Cloud.reconnect() else Cloud.goOnline()
                    Sheet.kick(this@LiveService)
                    if (Cloud.configured) {
                        val uid = Cloud.uid()
                        if (uid != null && (attachedUid != uid || (userWatchers.isEmpty() && attachJob?.isActive != true))) {
                            attachUserWatchers(uid)
                        }
                    }
                    publishOwnPhone(this@LiveService, force = true)
                    if (familyMembership == FamilyShare.Membership.Yes) {
                        republishOwnFamilyShowcase(this@LiveService, force = true)
                    }
                    rebuild(immediate = true)
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    private fun watchApp(ref: DatabaseReference, on: (DataSnapshot) -> Unit) {
        val l = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) = on(s)
            override fun onCancelled(e: DatabaseError) {
                Log.w("LiveService", "App listener cancelled: ${e.code} ${e.message}")
            }
        }
        ref.addValueEventListener(l)
        appWatchers += ref to l
    }

    private fun watchUser(
        ref: DatabaseReference,
        onCancel: ((DatabaseError) -> Unit)? = null,
        on: (DataSnapshot) -> Unit,
    ) {
        val l = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) = on(s)
            override fun onCancelled(e: DatabaseError) { onCancel?.invoke(e) }
        }
        ref.addValueEventListener(l)
        userWatchers += ref to l
    }

    private fun detachUserWatchers() {
        userWatchers.forEach { (r, l) -> r.removeEventListener(l) }
        userWatchers.clear()
        clearFamilyPeersWatcher()
    }

    private fun scheduleReconnect(reason: String) {
        if (!Cloud.configured || reconnectJob?.isActive == true) return
        val delayMs = reconnectBackoff.nextDelayMs()
        Log.w("LiveService", "Scheduling Firebase re-subscribe in ${delayMs}ms ($reason)")
        reconnectJob = scope.launch {
            delay(delayMs)
            Cloud.goOnline()
            val uid = Cloud.uid()
            if (uid != null) attachUserWatchers(uid)
        }
    }

    private fun attachUserWatchers(uid: String?) {
        attachJob?.cancel()
        reconnectJob?.cancel()
        detachUserWatchers()
        attachedUid = uid
        devicesSnap = null
        ownersSnap = null
        renamedSnap = null
        deviceNamesSnap = null
        diagPhonesSnap = null
        diagPhones = emptyList()
        cleanedRetiredSpaceKeys.clear()
        cleanedRetiredFamilyKeys.clear()
        cleaningRetiredKeys.clear()
        publishedFamilyShowcase.clear()
        if (uid.isNullOrBlank()) {
            Cloud.familyMemberConfirmed = false
            familyMembership = FamilyShare.Membership.Unknown
            familyViewer = FamilyShare.Membership.Unknown
            familyPeers = emptySet()
            rebuild(immediate = true)
            return
        }
        val c = this
        val myRoot = Cloud.root() ?: return
        if (Cfg.p(c).getBoolean("ownerColorPending", false)) {
            Cloud.putOwner(c)
            Cfg.p(c).edit().putBoolean("ownerColorPending", false).apply()
        }
        Cloud.putPhoneDiag(c)
        attachJob = scope.launch {
            // Geely до первого снимка устройств, чтобы круг машины не мигал пустым (нет доступа — просто без машины)
            try { geelySnap = withTimeout(5_000) { Cloud.geely().get().await() } } catch (_: Exception) { }
            if (attachedUid != uid) return@launch
            watchUser(Cloud.geely(), onCancel = { e ->
                Log.w("LiveService", "Geely listener cancelled: ${e.code} ${e.message}")
            }) { s ->
                geelySnap = s
                if (devicesSnap != null) applySpace()
            }
            val onSpaceCancel: (String) -> (DatabaseError) -> Unit = { node ->
                { e ->
                    Log.w("LiveService", "Space '$node' listener cancelled: ${e.code} ${e.message}")
                    scheduleReconnect("$node:${e.code}")
                }
            }
            // Подписываемся только на лёгкие узлы виджета (~1 КБ), не на весь корень /s/{uid} с analytics (60+ КБ).
            watchUser(myRoot.child("devices"), onCancel = onSpaceCancel("devices")) { s ->
                devicesSnap = s
                reconnectBackoff.reset()
                applySpace()
            }
            watchUser(myRoot.child("owners"), onCancel = onSpaceCancel("owners")) { s ->
                ownersSnap = s
                reconnectBackoff.reset()
                applySpace()
            }
            watchUser(myRoot.child("renamed"), onCancel = onSpaceCancel("renamed")) { s ->
                renamedSnap = s
                reconnectBackoff.reset()
                applySpace()
            }
            watchUser(myRoot.child(DeviceNames.PATH), onCancel = onSpaceCancel(DeviceNames.PATH)) { s ->
                deviceNamesSnap = s
                reconnectBackoff.reset()
                applySpace()
            }
            watchUser(myRoot.child("diag").child("phones"), onCancel = onSpaceCancel("diag/phones")) { s ->
                diagPhonesSnap = s
                diagPhones = Cloud.parsePhoneDiagNode(s)
                reconnectBackoff.reset()
                purgeRetiredSelfKeys(c)
                applySpace()
            }
            // Семейная витрина: members — право публиковать свои устройства; viewers — право видеть чужие.
            Cloud.familyMembership(uid)?.let { memRef ->
                watchUser(memRef, onCancel = {
                    Cloud.familyMemberConfirmed = false
                    familyMembership = FamilyShare.Membership.No
                    familyViewer = FamilyShare.Membership.No
                    publishedFamilyShowcase.clear()
                    clearFamilyPeersWatcher()
                    Store.clearFamilyCache(c)
                    rebuild(immediate = true)
                }) { s ->
                    val joined = Cloud.parseMembershipFlag(s)
                    val prev = familyMembership
                    Cloud.familyMemberConfirmed = joined
                    familyMembership = if (joined) FamilyShare.Membership.Yes else FamilyShare.Membership.No
                    if (!joined) {
                        publishedFamilyShowcase.clear()
                        clearFamilyPeersWatcher()
                        Store.clearFamilyCache(c)
                    } else {
                        ensureFamilyPeersWatcher(c)
                        syncFamilyPeerWatchers()
                        republishOwnFamilyShowcase(c, force = prev != FamilyShare.Membership.Yes)
                    }
                    rebuild(immediate = true)
                }
            }
            Cloud.familyViewer(uid)?.let { viewerRef ->
                watchUser(viewerRef, onCancel = {
                    familyViewer = FamilyShare.Membership.No
                    clearFamilyPeersWatcher()
                    Store.clearFamilyCache(c)
                    rebuild(immediate = true)
                }) { s ->
                    val canView = Cloud.parseMembershipFlag(s)
                    familyViewer = if (canView) FamilyShare.Membership.Yes else FamilyShare.Membership.No
                    if (!canView) {
                        clearFamilyPeersWatcher()
                        Store.clearFamilyCache(c)
                    } else {
                        ensureFamilyPeersWatcher(c)
                        syncFamilyPeerWatchers()
                    }
                    rebuild(immediate = true)
                }
            }
        }
    }

    private fun enrichOwnBadge(c: Context, g: Gauge): Gauge {
        if (g.kind == Kind.CAR || g.kind == Kind.FUEL || FamilyShare.isForeignFamilyRow(g)) return g
        val ownerKey = g.owner.ifBlank { Cfg.ownerKey(c) }
        val localOwner = Cfg.ownerKey(c).takeIf { it.isNotEmpty() }?.let {
            Owner(it, Cfg.ownerName(c), Cfg.ownerBadge(c), Cfg.ownerColor(c))
        }
        val info = if (ownerKey == Cfg.ownerKey(c)) localOwner else owners[ownerKey]
        val badge = g.badge.ifBlank { info?.letter ?: ownerKey.takeIf { it.isNotEmpty() }?.let(Owners::letter).orEmpty() }
        val color = when {
            g.badgeColor != 0 -> g.badgeColor
            info != null && info.color != 0 -> info.color
            ownerKey.isNotEmpty() -> Owners.fallbackColor(ownerKey)
            else -> 0
        }
        return g.copy(owner = ownerKey, badge = badge, badgeColor = color)
    }

    /** Ключи этого планшета: текущее имя и локальные aliases. На телефоне набор пуст. */
    private fun confirmedTabletKeys(c: Context): Set<String> {
        if (Cfg.form(c) != Form.TAB) return emptySet()
        return DeviceIdentity.aliases(c) + DeviceIdentity.legacyKey(c) + fbKey(Cfg.sourceName(c))
    }

    private val cleanedRetiredSpaceKeys = mutableSetOf<String>()
    private val cleanedRetiredFamilyKeys = mutableSetOf<String>()
    private val cleaningRetiredKeys = mutableSetOf<String>()

    private fun retiredKeysForThisDevice(c: Context): Set<String> =
        FamilyShare.retiredSelfKeysFromDiag(
            currentSourceName = Cfg.sourceName(c),
            currentModel = Build.MODEL,
            currentCode = BuildConfig.VERSION_CODE,
            currentDeviceId = DeviceIdentity.stableId(c),
            aliases = DeviceIdentity.aliases(c),
            diagPhones = diagPhones,
        )

    private fun hasLocalPairedWatch(c: Context): Boolean =
        Cfg.p(c).all.keys.any { it.startsWith("wearSeen_") }

    private fun purgeRetiredSelfKeys(c: Context) {
        if (Cloud.uid().isNullOrBlank()) return
        val retired = retiredKeysForThisDevice(c)
        val famConfirmed = familyMembership == FamilyShare.Membership.Yes
        for (oldKey in retired) {
            val needSpace = oldKey !in cleanedRetiredSpaceKeys
            val needFamily = famConfirmed && oldKey !in cleanedRetiredFamilyKeys
            if (!needSpace && !needFamily) continue
            if (!cleaningRetiredKeys.add(oldKey)) continue
            publishedFamilyShowcase.remove(oldKey)
            if (needSpace) {
                Cloud.clearDevice(oldKey, clearFamily = famConfirmed) { ok ->
                    scope.launch {
                        cleaningRetiredKeys.remove(oldKey)
                        if (ok) {
                            cleanedRetiredSpaceKeys.add(oldKey)
                            if (famConfirmed) cleanedRetiredFamilyKeys.add(oldKey)
                        }
                    }
                }
            } else {
                Cloud.clearFamilyLive(oldKey) { ok ->
                    scope.launch {
                        cleaningRetiredKeys.remove(oldKey)
                        if (ok) cleanedRetiredFamilyKeys.add(oldKey)
                    }
                }
            }
        }
    }

    /** При входе в семью / догрузке устройств / смене цвета — публикует только локальный телефон и его периферию. */
    private fun republishOwnFamilyShowcase(c: Context, force: Boolean = false) {
        if (familyMembership != FamilyShare.Membership.Yes) return
        val uid = Cloud.uid().orEmpty()
        if (uid.isBlank()) return
        purgeRetiredSelfKeys(c)
        val myName = Cfg.sourceName(c)
        val current = me?.let {
            Gauge(
                myName, Kind.PHONE, it.pct, it.temp, it.charging, meTs.takeIf { t -> t > 0L } ?: System.currentTimeMillis(),
                form = Cfg.form(c), owner = Cfg.ownerKey(c),
                badge = Cfg.ownerBadge(c), badgeColor = Cfg.ownerColor(c),
            )
        }
        val myWatchKey = fbKey(Cfg.sourceWatchName(c))
        val localWatch = if (hasLocalPairedWatch(c)) {
            remote.firstOrNull {
                it.kind == Kind.WATCH && !FamilyShare.isForeignFamilyRow(it) && fbKey(it.stableName) == myWatchKey
            }
        } else null
        val ownShowcase = FamilyShare.localShowcaseCandidates(
            localPhone = current,
            localWatch = localWatch,
            localBt = bt.values,
        )
        val candidates = ownShowcase.map { enrichOwnBadge(c, it) }
        FamilyShare.diffShowcaseToPublish(uid, candidates, publishedFamilyShowcase, force = force)
            .forEach { gauge ->
                val safeKey = fbKey(gauge.stableName.trim())
                val cached = publishedFamilyShowcase[safeKey]
                Cloud.putFamilyLive(gauge) {
                    if (cached != null) scope.launch {
                        FamilyShare.invalidateShowcaseKey(publishedFamilyShowcase, cached.deviceKey, cached)
                    }
                }
            }
    }

    private fun clearFamilyPeersWatcher() {
        familyPeersListener?.let { (r, l) -> r.removeEventListener(l) }
        familyPeersListener = null
        familyPeers = emptySet()
        clearFamilyPeerWatchers()
    }

    private fun ensureFamilyPeersWatcher(c: Context) {
        if (familyMembership != FamilyShare.Membership.Yes || familyViewer != FamilyShare.Membership.Yes) {
            clearFamilyPeersWatcher()
            return
        }
        if (familyPeersListener != null) return
        val peersRef = Cloud.familyPeers() ?: return
        val l = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                familyPeers = Cloud.parseFamilyPeers(s)
                syncFamilyPeerWatchers()
                if (familyMembership == FamilyShare.Membership.Yes) republishOwnFamilyShowcase(c)
                rebuild()
            }
            override fun onCancelled(e: DatabaseError) {
                familyPeers = emptySet()
                clearFamilyPeerWatchers()
                rebuild()
            }
        }
        peersRef.addValueEventListener(l)
        familyPeersListener = peersRef to l
    }

    private fun clearFamilyPeerWatchers() {
        familyPeerListeners.values.forEach { (r, l) -> r.removeEventListener(l) }
        familyPeerListeners.clear()
        familyLiveByOwner.clear()
    }

    /** Подписка на live/{peerUid} только для подтверждённого viewer — parent /family/live не читаем. */
    private fun syncFamilyPeerWatchers() {
        if (familyMembership != FamilyShare.Membership.Yes || familyViewer != FamilyShare.Membership.Yes) {
            clearFamilyPeerWatchers()
            return
        }
        val want = familyPeers - Cloud.uid().orEmpty()
        (familyPeerListeners.keys - want).forEach { gone ->
            familyPeerListeners.remove(gone)?.let { (r, l) -> r.removeEventListener(l) }
            familyLiveByOwner.remove(gone)
        }
        for (peer in want) {
            if (peer in familyPeerListeners) continue
            val ref = Cloud.familyLive()?.child(peer) ?: continue
            val l = object : ValueEventListener {
                override fun onDataChange(s: DataSnapshot) {
                    familyLiveByOwner[peer] = Cloud.parseFamilyLiveOwner(peer, s)
                    rebuild()
                }
                override fun onCancelled(e: DatabaseError) {
                    familyLiveByOwner.remove(peer)
                    rebuild()
                }
            }
            ref.addValueEventListener(l)
            familyPeerListeners[peer] = ref to l
        }
    }

    /** Снимок дочерних узлов пространства → виджеты, уведомление, часы. */
    private fun applySpace() {
        val c = this
        val ren = renamedSnap?.let(Cloud::parseRenamedNode) ?: legacyNames
        val newNames = deviceNamesSnap?.let(Cloud::parseDeviceNamesNode) ?: names
        val changed = names != newNames || legacyNames != ren
        val prefs = Cfg.p(c)
        val oldName = Cfg.name(c)
        if (renamedSnap != null || deviceNamesSnap != null) {
            prefs.edit().apply {
                if (renamedSnap != null) putString("renamed", Renames.toJson(ren))
                if (deviceNamesSnap != null) putString(DeviceNames.PATH, Renames.toJson(newNames))
            }.apply()
        }
        names = newNames
        legacyNames = ren
        val newRemote = if (devicesSnap != null) Cloud.parseDevicesNode(devicesSnap, ren, geelySnap) else remote
        val newOwners = ownersSnap?.let(Cloud::parseOwnersNode) ?: owners
        val dataChanged = remote != newRemote || owners != newOwners
        remote = newRemote
        owners = newOwners
        val myKey = Cfg.ownerKey(c)
        val remoteColor = newOwners[myKey]?.color ?: 0
        if (ownersSnap != null && myKey.isNotEmpty() && remoteColor != 0 &&
            remoteColor != Cfg.ownerColor(c) &&
            !Cfg.p(c).getBoolean("ownerColorPending", false)
        ) {
            // Существующая синхронизация /s/{uid}/owners: другие телефоны того же аккаунта принимают выбранный цвет.
            Cfg.p(c).edit().putInt("ownerColor", remoteColor).apply()
            if (familyMembership == FamilyShare.Membership.Yes) republishOwnFamilyShowcase(c)
        } else if (ownersSnap != null && myKey.isNotEmpty() && myKey !in newOwners) {
            Cloud.putOwner(c)
        }
        if (changed || dataChanged) {
            if (familyMembership == FamilyShare.Membership.Yes) republishOwnFamilyShowcase(c)
            rebuild(immediate = changed)
        }
        if (oldName != Cfg.name(c)) Cloud.putPhoneDiag(c)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == ACTION_SYNC) syncNow("watchdog")
        return START_STICKY
    }
    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() {
        Cfg.p(this).unregisterOnSharedPreferenceChangeListener(displayPrefsListener)
        networkCallback?.let { cb ->
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        authListener?.let { al -> runCatching { FirebaseAuth.getInstance().removeAuthStateListener(al) } }
        authListener = null
        attachJob?.cancel()
        reconnectJob?.cancel()
        unregisterReceiver(battery); unregisterReceiver(btReceiver); unregisterReceiver(repost); unregisterReceiver(journalEvents)
        detachUserWatchers()
        appWatchers.forEach { (r, l) -> r.removeEventListener(l) }
        appWatchers.clear()
        widgetCoalescer.cancel()
        scope.cancel(); super.onDestroy()
    }

    /** Склеивает данные и обновляет виджет/уведомление/часы. Пачка событий за 300 мс → одно обновление. */
    private fun rebuild(immediate: Boolean = false) {
        rebuildJob?.cancel()
        rebuildJob = scope.launch {
            if (!immediate) delay(300)
            val c = this@LiveService
            val myName = Cfg.sourceName(c)
            val rows = mutableListOf<Gauge>()
            me?.let { rows += Gauge(myName, Kind.PHONE, it.pct, it.temp, it.charging, meTs.takeIf { t -> t > 0L } ?: System.currentTimeMillis(),
                form = Cfg.form(c), owner = Cfg.ownerKey(c),
                badge = Cfg.ownerBadge(c), badgeColor = Cfg.ownerColor(c)) }
            purgeRetiredSelfKeys(c)
            val retired = retiredKeysForThisDevice(c)
            rows += remote.filterNot {
                (it.kind == Kind.PHONE && it.stableName == myName && me != null) ||
                    (it.kind == Kind.PHONE && fbKey(it.stableName) in retired)
            }
            rows += bt.values
            val uid = Cloud.uid().orEmpty()
            val (offlineUid, offlineForeign) = Store.loadFamilyCache(c)
            // remote уже только own; на всякий случай не пропускаем foreign в own-базу
            val ownRows = FamilyShare.ownOnly(rows)
            val pack = FamilyShare.composeDisplay(
                ownRows = ownRows,
                live = familyLiveByOwner.values.flatten(),
                offlineForeign = offlineForeign,
                offlineUid = offlineUid,
                currentUid = uid,
                membership = familyMembership,
                peers = familyPeers,
                nowMs = System.currentTimeMillis(),
                offlineStaleMs = 0L,
                viewer = familyViewer,
                renamed = Cloud.renamedLocal(c),
                confirmedTabletKeys = confirmedTabletKeys(c),
            )
            Store.saveFamilyCache(c, pack.cacheUid, pack.foreignCache)
            // свой владелец известен сразу, даже до ответа Firebase
            val own = Cfg.ownerKey(c).takeIf { it.isNotEmpty() }?.let { k ->
                mapOf(k to Owner(k, Cfg.ownerName(c), Owners.letter(Cfg.ownerName(c)), Cfg.ownerColor(c))) } ?: emptyMap()
            val previous = Store.load(c)
            val shown = previous.filter { FamilyShare.isForeignFamilyRow(it) && it.badgeColor != 0 }
                .associate { it.owner to it.badgeColor }
            val syncedOwners = (own + owners).toMutableMap()
            for (owner in pack.rows.map { it.owner }.filter { it.isNotEmpty() && it != Cfg.ownerKey(c) }.distinct()) {
                val shownColor = shown[owner] ?: syncedOwners[owner]?.color ?: 0
                val color = Owners.markingColor(owner, pack.rows, lastPublishedBadge, shownColor)
                if (color == 0) continue
                val base = syncedOwners[owner] ?: Owner(owner, owner, Owners.letter(owner), color)
                syncedOwners[owner] = base.copy(color = color)
            }
            val badged = Owners.applyBadges(
                pack.rows.map { DeviceNames.apply(it, names) },
                syncedOwners,
                Cfg.ownerKey(c),
            )
            val sorted = badged.sortedWith(compareBy({ Kind.order.indexOf(it.kind) },
                { if (it.kind == Kind.PHONE && it.stableName == myName) 0 else 1 }))
            pack.rows.filter { FamilyShare.isForeignFamilyRow(it) && it.badgeColor != 0 }
                .forEach { lastPublishedBadge[it.stableName] = it.badgeColor }
            Store.save(c, sorted)
            if (familyMembership == FamilyShare.Membership.Yes) {
                republishOwnFamilyShowcase(c)
            }
            refreshNotification(sorted)
            scope.launch { sendToWatch(c, sorted) }
            widgetCoalescer.request()
        }
    }

    private fun refreshNotification(rows: List<Gauge>) {
        val vis = PhoneCirclePrefs.visible(this, rows).filter { it.kind != Kind.BT }
        // Geely одной записью: «Geely ⚡47% ⛽44%» на месте первой из строк заряд/топливо (0.35)
        val car = vis.filter { it.kind == Kind.CAR || it.kind == Kind.FUEL }
        val carText = car.firstOrNull()?.let { first ->
            first.name.substringBefore(" · ") + " " + car.sortedBy { if (it.kind == Kind.CAR) 0 else 1 }.joinToString(" ") { (if (it.kind == Kind.CAR) "⚡" else "⛽") + "${it.pct}%" }
        }
        var carDone = false
        val text = vis.mapNotNull { g ->
            if (g.kind == Kind.CAR || g.kind == Kind.FUEL) { if (carDone) null else { carDone = true; carText } }
            // «ZF8 77%/28°»; без температуры — просто «77%» (0.34)
            else "${g.name.substringBefore(" · ")} ${g.pct}%" + tempText(g.temp).let { if (it.isEmpty()) "" else "/$it" }
        }.joinToString(" · ")
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        if (!notifChannelReady) {
            val nm = getSystemService(NotificationManager::class.java)
            // 0.38: новый канал. Старый «live» был IMPORTANCE_MIN — у части телефонов Samsung такие значки
            // не попадают в строку состояния; LOW — без звука, но значок показывается. На заблокированном экране содержимое скрыто.
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Онлайн-режим", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_SECRET
            })
            if (nm.getNotificationChannel(OLD_CHANNEL) != null) nm.deleteNotificationChannel(OLD_CHANNEL)
            notifChannelReady = true
        }
        // значок в строке состояния — данные только этого устройства, вид из настроек (0.36, 0.37)
        return Notification.Builder(this, CHANNEL).setSmallIcon(StatusIcon.make(this, me) ?: Icon.createWithResource(this, com.example.gauges.shared.R.drawable.ic_g_phone))
            .setContentTitle("Батареи онлайн").setContentText(text).setOngoing(true)
            .setStyle(Notification.BigTextStyle().bigText(text))   // все устройства видны, когда уведомление раскрыто
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            // смахнули уведомление (Android 14+ это позволяет) — сразу возвращаем, иначе пропадает и значок у часов (0.38)
            .setDeleteIntent(PendingIntent.getBroadcast(this, 1, Intent(ACTION_REPOST).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    companion object {
        const val NOTIF_ID = 1; const val CHANNEL = "status"; const val OLD_CHANNEL = "live"
        const val ACTION_REPOST = "com.example.gauges.REPOST_NOTIFICATION"
        const val ACTION_SYNC = "com.example.gauges.ACTION_SYNC"
        const val BT_BATTERY = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        const val BT_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"
        fun start(c: Context) = try { c.startForegroundService(Intent(c, LiveService::class.java)) } catch (e: Exception) { null }
        fun sync(c: Context) = try { c.startForegroundService(Intent(c, LiveService::class.java).setAction(ACTION_SYNC)) } catch (e: Exception) { null }
    }
}

/** Отправляет все индикаторы на часы (Data Layer, срочно). */
suspend fun sendToWatch(c: Context, rows: List<Gauge>) = try {
    val legacy = Cloud.renamedLocal(c)
    val labels = rows.filter { it.name != it.stableName }.associate { fbKey(it.stableName) to it.name }
    val req = PutDataMapRequest.create(Paths.ROWS).apply {
        dataMap.putString("json", rows.toJsonString())
        dataMap.putString("ren", Renames.toJson(legacy + labels))   // слоты часов до 0.12 используют отображаемые имена
        dataMap.putString("identityRen", Renames.toJson(legacy))
        dataMap.putString("watchName", Cfg.watchName(c))
        dataMap.putString("sourceWatchName", Cfg.sourceWatchName(c))
        dataMap.putLong("ts", System.currentTimeMillis())
    }.asPutDataRequest().setUrgent()
    Wearable.getDataClient(c).putDataItem(req).await(); Unit
} catch (e: Exception) { }

/** Часы → телефон: сразу пишем в Firebase, подписка вернёт это в виджет за доли секунды. */
class WatchListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        // настройка экрана, изменённая на самих часах
        events.filter { it.dataItem.uri.path == Paths.WCFG_BACK }.forEach { e ->
            PhoneWatchCfg.receive(this, DataMapItem.fromDataItem(e.dataItem).dataMap.getString("json"))
        }
        events.filter { it.dataItem.uri.path == Paths.WATCH }.forEach { e ->
            val m = DataMapItem.fromDataItem(e.dataItem).dataMap
            val watchTs = m.getLong("ts").takeIf { it > 0L } ?: System.currentTimeMillis()
            Cloud.put(Gauge(Cfg.sourceWatchName(this), Kind.WATCH, m.getInt("pct"),
                if (m.containsKey("temp")) m.getDouble("temp") else null, m.getBoolean("charging"), watchTs,
                owner = Cfg.ownerKey(this), badge = Cfg.ownerBadge(this), badgeColor = Cfg.ownerColor(this)))
            // автообновление часов: версия часов приходит вместе с зарядом (у старых часов её нет → 0)
            val node = e.dataItem.uri.host ?: return@forEach
            val ver = if (m.containsKey("ver")) m.getInt("ver") else 0
            Cloud.diag("watch", mapOf("ver" to ver, "allowed" to (if (m.containsKey("allowed")) m.getBoolean("allowed") else null),
                "upd" to (m.getString("upd") ?: ""), "phone" to Cfg.name(this), "ts" to ServerValue.TIMESTAMP,
                "cfgTs" to (if (m.containsKey("cfgTs")) m.getLong("cfgTs") else null),
                "scr" to (if (m.containsKey("scrDp")) m.getInt("scrDp") else null)))
            WearPush.remember(this, node, ver)
            Cfg.p(this).edit().putLong("wearSeen_$node", System.currentTimeMillis())
                .putString("wearUpd_$node", m.getString("upd") ?: "").apply {
                    if (m.containsKey("allowed")) putBoolean("wearAllowed_$node", m.getBoolean("allowed"))
                    if (m.containsKey("cfgTs")) putLong("wearCfgTs_$node", m.getLong("cfgTs"))   // какую настройку экрана часы применили
                    if (m.containsKey("scrDp")) putInt("wearScr_$node", m.getInt("scrDp"))       // размер экрана часов для предпросмотра
                }.apply()
            val app = applicationContext
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { WearPush.maybeSend(app, node, ver) }
        }
        LiveService.start(this)
    }
}

/**
 * После перезагрузки и после установки обновления: поднять онлайн-сервис и сразу перерисовать все виджеты
 * новой версией. Виджеты на экране переустанавливать не нужно — система держит их по именам классов,
 * а имена ArcReceiver2x1/2x2/4x1/4x2 и BatteryWidgetReceiver не меняются никогда.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val ev = if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) "upd" else "boot"
        val snap = Journal.snapshot(c, ev)
        Journal.record(c, snap)
        Reports.recordSample(c, snap)
        LiveService.start(c)
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try { withTimeout(8_000) { updateAllWidgets(c.applicationContext) } } catch (e: Exception) { }
            finally { pending.finish() }
        }
        // телефон обновился — в нём может быть новая версия для часов (передача идёт под онлайн-сервисом)
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { delay(5_000); WearPush.checkAll(c.applicationContext) }
    }
}

/** Страховка: каждые 15 мин проверяет сервис, оживляет «зависший» сокет и шлёт свежий heartbeat. */
class WatchdogWorker(ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
    override fun doWork(): Result { LiveService.sync(applicationContext); return Result.success() }
}

fun startLive(c: Context) {
    LiveService.start(c)
    WorkManager.getInstance(c).enqueueUniquePeriodicWork("watchdog", ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES).build())
}

class App : Application() {
    override fun onCreate() { super.onCreate(); Cloud.init(this) }
}


/**
 * Значок в строке состояния рядом с часами: данные только своего устройства.
 * Система рисует значок квадратом и одним цветом. Вид выбирается в настройках (0.37):
 * temp — «32°» (по умолчанию), both — «76%» / «32°» в две строки (0.36), pct — «76%», app — значок приложения.
 */
object StatusIcon {
    const val KEY = "statusIcon"
    const val TEMP = "temp"; const val BOTH = "both"; const val PCT = "pct"; const val APP = "app"
    val modes = listOf(TEMP to "Температура", BOTH to "Заряд и температура", PCT to "Заряд", APP to "Значок приложения")
    fun mode(c: Context) = Cfg.p(c).getString(KEY, TEMP) ?: TEMP
    /** Уведомления приложения разрешены и канал не выключен — иначе значка у часов не будет (0.38). */
    fun allowed(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        val ch = nm.getNotificationChannel(LiveService.CHANNEL)
        return nm.areNotificationsEnabled() && (ch == null || ch.importance != NotificationManager.IMPORTANCE_NONE)
    }

    private const val S = 128
    private var lastKey: String? = null
    private var lastIcon: Icon? = null

    fun make(c: Context, st: BattState?): Icon? {
        st ?: return null
        val m = mode(c)
        val t = st.temp?.let { "%.0f".format(it) }
        // строки: основной текст + маленький знак после него («°» или «%»)
        val lines: List<Pair<String, String>> = when (m) {
            APP -> return null
            PCT -> listOf("${st.pct}" to "%")
            BOTH -> listOfNotNull("${st.pct}" to "%", t?.let { it to "°" })
            else -> t?.let { listOf(it to "°") } ?: listOf("${st.pct}" to "%")   // нет температуры — заряд
        }
        val key = m + lines.joinToString("|") { it.first + it.second }
        if (key == lastKey) return lastIcon
        lastKey = key; lastIcon = draw(lines); return lastIcon
    }

    private fun draw(lines: List<Pair<String, String>>): Icon {
        val bmp = android.graphics.Bitmap.createBitmap(S, S, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        val big = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        }
        val small = android.graphics.Paint(big)
        val one = lines.size == 1
        // одна строка: цифры вытянуты по высоте (как часы), знак маленький сверху справа
        big.textScaleX = if (one) 0.82f else 1f
        val gap = 4f
        val boxH = (S - gap * (lines.size - 1)) / lines.size
        fun widthAt(size: Float, l: Pair<String, String>): Float {
            big.textSize = size; small.textSize = size * (if (one) 0.5f else 0.62f)
            return big.measureText(l.first) + small.measureText(l.second)
        }
        val r = android.graphics.Rect()
        big.textSize = 100f; big.getTextBounds("0", 0, 1, r)
        val capPer100 = r.height() / 100f
        val size = lines.minOf { l -> minOf(100f * (S - 2) / widthAt(100f, l), boxH / capPer100) }
        big.textSize = size; small.textSize = size * (if (one) 0.5f else 0.62f)
        val capH = capPer100 * size
        lines.forEachIndexed { i, (main, sign) ->
            val w = big.measureText(main) + small.measureText(sign)
            val x = (S - w) / 2
            val base = (boxH + gap) * i + (boxH + capH) / 2
            cv.drawText(main, x, base, big)
            // в одну строку знак поднят к верху цифр, в две — стоит на строке
            cv.drawText(sign, x + big.measureText(main), if (one) base - capH + small.textSize * 0.72f else base, small)
        }
        return Icon.createWithBitmap(bmp)
    }
}
