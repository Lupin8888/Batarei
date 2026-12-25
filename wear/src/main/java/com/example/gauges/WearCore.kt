package com.example.gauges

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.work.*
import com.example.gauges.shared.*
import com.google.android.gms.wearable.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object WStore {
    fun p(c: Context): SharedPreferences = c.getSharedPreferences("wear", Context.MODE_PRIVATE)
    fun watchName(c: Context) = p(c).getString("name", "Часы") ?: "Часы"

    fun ren(c: Context) = Renames.fromJson(p(c).getString("ren", null))

    internal fun pickOwnWatch(rows: List<Gauge>, sourceName: String, ren: Map<String, String>): Gauge? {
        // Исключаем чужие семейные часы (f/...), чтобы они не перехватывали роль своих часов.
        val watches = rows.filter { it.kind == Kind.WATCH && !it.stableName.startsWith("f/") }
        val canon = Renames.canon(sourceName, ren)
        return watches.firstOrNull { it.stableName == sourceName }
            ?: watches.firstOrNull { it.stableName == canon }
            ?: watches.singleOrNull()
    }

    /** Все индикаторы: данные с телефона, а строку часов заменяем живыми данными (значок владельца — с телефона). */
    fun all(c: Context): List<Gauge> {
        val b = Battery.read(c)
        val rows0 = gaugesFromJson(p(c).getString("rows", "[]"))
        val sourceName = p(c).getString("sourceWatchName", null) ?: watchName(c)
        val mine = pickOwnWatch(rows0, sourceName, ren(c))
        val me = Gauge(watchName(c), Kind.WATCH, b.pct, b.temp, b.charging, System.currentTimeMillis(),
            owner = mine?.owner ?: "", badge = mine?.badge ?: "", badgeColor = mine?.badgeColor ?: 0,
            sourceName = mine?.stableName ?: sourceName)
        val rows = rows0.filterNot { it === mine || (it.kind == Kind.WATCH && !it.stableName.startsWith("f/") && it.stableName == sourceName) }
        return WatchGrid.order(rows + me)
    }

    /** Настройка экрана: размер, шрифты, места, плитка. Приходит с телефона или меняется здесь же. */
    fun cfg(c: Context): WatchCfg = WatchCfg.fromJson(p(c).getString("cfg", null)) ?: migrate(c)

    /**
     * Первый запуск 0.9: старые slot0..slot3 (выбор на часах) становятся местами 1–4.
     * ts = 1 — если на телефоне уже есть своя настройка, победит она; иначе телефон примет перенесённые места.
     */
    fun migrate(c: Context): WatchCfg {
        p(c).getString("cfg", null)?.let { WatchCfg.fromJson(it)?.let { return it } }
        val all = all(c)
        val slots = (0 until 4).mapNotNull { i -> slotName(c, i)?.let { n -> all.firstOrNull { it.name == n }?.let { i to WatchGrid.key(it) } } }.toMap()
        val cfg = WatchCfg(slots = slots, ts = 1L)
        p(c).edit().putString("cfg", cfg.toJson()).apply()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { sendCfgBack(c.applicationContext, cfg); pullCfg(c.applicationContext) }
        return cfg
    }

    /** Принять настройку (с телефона или своей рукой); true — применена. */
    fun applyCfg(c: Context, cfg: WatchCfg): Boolean {
        if (p(c).getString("cfg", null) != null && cfg.ts <= cfg(c).ts) return false
        p(c).edit().putString("cfg", cfg.toJson()).apply()
        pushUpdates(c)
        return true
    }

    /** Изменение на часах: сохранить, обновить плитку и комплекции, отправить на телефон. */
    fun changeCfg(c: Context, cfg: WatchCfg) {
        val n = cfg.copy(ts = maxOf(System.currentTimeMillis(), cfg(c).ts + 1))
        applyCfg(c, n)
        val app = c.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { sendCfgBack(app, n); sendWatchState(app) }
    }

    /** Старые слоты 0.8 — только для переноса. */
    private fun slotName(c: Context, i: Int): String? = p(c).getString("slot$i", null)

    /** 4 места для комплекций «Заряд: слот 1–4» — это места 1–4 экрана. */
    fun slots(c: Context, all: List<Gauge> = all(c)): List<Gauge?> = WatchGrid.resolve(cfg(c), 4, all, ren(c))
}

private val outgoingCfg = Mutex()

private suspend fun sendCfgBack(c: Context, cfg: WatchCfg) = outgoingCfg.withLock {
    if (cfg.ts != WStore.cfg(c).ts) return@withLock
    try {
        val req = PutDataMapRequest.create(Paths.WCFG_BACK).apply {
            dataMap.putString("json", cfg.toJson()); dataMap.putLong("ts", cfg.ts)
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(c).putDataItem(req).await()
    } catch (e: Exception) { }
}

/** Забрать последнюю настройку телефона из Data Layer (на случай, если она пришла до установки 0.9). */
suspend fun pullCfg(c: Context) = try {
    val items = Wearable.getDataClient(c).getDataItems(android.net.Uri.parse("wear://*" + Paths.WCFG)).await()
    var got = false
    items.forEach { i ->
        WatchCfg.fromJson(DataMapItem.fromDataItem(i).dataMap.getString("json"))?.let { if (WStore.applyCfg(c, it)) got = true }
    }
    items.release()
    if (got) sendWatchState(c); Unit
} catch (e: Exception) { }

/** Обновить плитку и комплекции сразу после новых данных. */
fun pushUpdates(c: Context) {
    TileService.getUpdater(c).requestUpdate(GaugeTileService::class.java)
    listOf(Slot1Complication::class.java, Slot2Complication::class.java, Slot3Complication::class.java, Slot4Complication::class.java)
        .forEach { ComplicationDataSourceUpdateRequester.create(c, ComponentName(c, it)).requestUpdateAll() }
}

suspend fun sendWatchState(c: Context, b: BattState = Battery.read(c)) = try {
    val req = PutDataMapRequest.create(Paths.WATCH).apply {
        dataMap.putString("name", WStore.watchName(c))
        dataMap.putInt("pct", b.pct)
        b.temp?.let { dataMap.putDouble("temp", it) }
        dataMap.putBoolean("charging", b.charging)
        dataMap.putString("model", Build.MODEL)
        dataMap.putInt("ver", c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode.toInt())   // для автообновления
        dataMap.putBoolean("allowed", WearUpdate.allowed(c))                  // разрешена ли установка обновлений
        dataMap.putString("upd", WearUpdate.status(c))                        // что было с последним обновлением
        dataMap.putLong("cfgTs", WStore.cfg(c).ts)                           // какую настройку экрана применили
        dataMap.putInt("scrDp", c.resources.configuration.screenWidthDp)    // для предпросмотра на телефоне
        dataMap.putLong("ts", System.currentTimeMillis())
    }.asPutDataRequest().setUrgent()                       // срочно, без пакетирования
    Wearable.getDataClient(c).putDataItem(req).await(); Unit
} catch (e: Exception) { }

/**
 * Онлайн-сервис часов: слушает системное событие батареи и отправляет данные на телефон
 * в момент изменения (1 % заряда, зарядка вкл/выкл, температура на 1 °C). Таймера нет.
 */
class WatchLiveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sent: BattState? = null

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val st = Battery.fromIntent(i)
            val prev = sent
            if (prev == null || prev.pct != st.pct || prev.charging != st.charging ||
                (prev.temp == null) != (st.temp == null) ||
                abs((prev.temp ?: 0.0) - (st.temp ?: 0.0)) >= 1.0) {
                sent = st
                scope.launch { sendWatchState(c, st) }
                pushUpdates(c)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("live", "Онлайн-режим", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "live").setSmallIcon(com.example.gauges.shared.R.drawable.ic_g_watch)
            .setContentTitle("Батареи онлайн").setOngoing(true).build()
        startForeground(1, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int) = START_STICKY
    override fun onBind(i: Intent?): IBinder? = null
    override fun onDestroy() { unregisterReceiver(battery); scope.cancel(); super.onDestroy() }

    companion object {
        fun start(c: Context) = try { c.startForegroundService(Intent(c, WatchLiveService::class.java)) } catch (e: Exception) { null }
    }
}

class WatchBootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) {   // обновление встало: убрать уведомление и файл, записать итог
            WearUpdate.clearNotice(c); WearUpdate.file(c).delete()
            WearUpdate.setStatus(c, "установлена " + (c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: ""))
            WStore.migrate(c)   // 0.9: старые 4 слота → места 1–4, настройка с телефона
            pushUpdates(c)
        }
        WatchLiveService.start(c)
    }
}

/** Страховка на случай остановки сервиса системой. Данные этот таймер не передаёт. */
class WatchWatchdog(ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
    override fun doWork(): Result { WatchLiveService.start(applicationContext); return Result.success() }
}

fun scheduleWatch(c: Context) {
    WatchLiveService.start(c)
    WorkManager.getInstance(c).enqueueUniquePeriodicWork("watchdog", ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<WatchWatchdog>(15, TimeUnit.MINUTES).build())
}

/** Телефон → часы: все индикаторы. Плитка и комплекции обновляются сразу. */
class PhoneListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        events.filter { it.dataItem.uri.path == Paths.ROWS }.lastOrNull()?.let {
            val m = DataMapItem.fromDataItem(it.dataItem).dataMap
            // название часов и переименования приходят с телефона
            WStore.p(this).edit().apply {
                m.getString("watchName")?.takeIf { n -> n.isNotBlank() }?.let { n -> putString("name", n) }
                putString("sourceWatchName", m.getString("sourceWatchName"))
                (m.getString("identityRen") ?: m.getString("ren"))?.let { r -> putString("ren", r) }
                m.getString("json")?.let { j -> putString("rows", j) }
            }.apply()
            pushUpdates(this)
        }
        // настройка экрана с телефона: применить сразу и подтвердить
        events.filter { it.dataItem.uri.path == Paths.WCFG }.lastOrNull()?.let {
            WatchCfg.fromJson(DataMapItem.fromDataItem(it.dataItem).dataMap.getString("json"))?.let { cfg -> WStore.applyCfg(this, cfg) }
            val app = applicationContext
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { sendWatchState(app) }
        }
        WatchLiveService.start(this)
    }
}
