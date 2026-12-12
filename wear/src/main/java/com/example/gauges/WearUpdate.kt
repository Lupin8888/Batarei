package com.example.gauges

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.example.gauges.shared.ApkSigning
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.io.File
import kotlinx.coroutines.launch

/**
 * Автообновление часов через телефон. Новая версия для часов приходит внутри обновления телефона;
 * телефон видит, что на часах версия старее, и передаёт файл по каналу Data Layer (Bluetooth/Wi-Fi).
 * Часы принимают файл и отдают его системе: на часах остаётся нажать «Установить».
 */
object WearUpdate {
    const val PATH = "/gauges/apk"
    private const val CHANNEL = "update"
    private const val NOTIF_ID = 7

    fun file(c: Context) = File(c.cacheDir, "update.apk")

    /** Состояние последнего обновления: видно на экране часов и уходит на телефон (а оттуда в базу). */
    private fun myCode(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode.toInt()
    /** Состояние показывается, только если записано этой же версией: после установки новой старое «ждёт…» не висит. */
    fun status(c: Context): String {
        val p = WStore.p(c)
        return if (p.getInt("updCode", 0) == myCode(c)) p.getString("upd", "") ?: "" else ""
    }
    /** Ждёт ли файл установки (уведомление могли смахнуть) — тогда нажатие на чип запускает установку заново. */
    fun waiting(c: Context) = status(c).let { it.startsWith("ждёт") || it.startsWith("файл получен") } &&
        file(c).let { it.exists() && it.length() > 0 }
    fun setStatus(c: Context, s: String) {
        WStore.p(c).edit().putString("upd", s).putInt("updCode", myCode(c)).apply()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { sendWatchState(c.applicationContext) }
    }

    /** Разрешено ли приложению ставить обновления (выдаётся один раз). */
    fun allowed(c: Context) = c.packageManager.canRequestPackageInstalls()

    /** Открыть системную настройку «Установка неизвестных приложений» для «Батарей». */
    fun openPermission(c: Context): Boolean = try {
        c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    @Suppress("DEPRECATION")
    fun install(c: Context) {
        val f = file(c); if (!f.exists() || f.length() == 0L) { setStatus(c, "файл пустой"); return }
        if (!allowed(c)) { setStatus(c, "файл получен, нет разрешения"); notify(c, "Разрешите обновления", "Нажмите и включите установку для «Батарей»",
            PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE)); return }
        try {
            val pm = c.packageManager
            val archive = pm.getPackageArchiveInfo(f.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            val installed = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            if (archive == null || archive.packageName != c.packageName ||
                archive.longVersionCode <= installed.longVersionCode ||
                !ApkSigning.isUpdateFrom(installed.signingInfo, archive.signingInfo)) {
                f.delete()
                setStatus(c, "несовместимый APK часов")
                return
            }

            val pi = pm.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(c.packageName)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = pi.createSession(params)
            var committed = false
            try {
                pi.openSession(id).use { s ->
                    s.openWrite("batarei-watch.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                    val cb = PendingIntent.getBroadcast(c, id, Intent(c, WatchInstallReceiver::class.java),
                        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    s.commit(cb.intentSender)
                    committed = true
                }
            } finally {
                if (!committed) runCatching { pi.abandonSession(id) }
            }
        } catch (e: Exception) { setStatus(c, "ошибка установки: ${e.message}"); notify(c, "Обновление не установлено", e.message ?: "ошибка", null) }
    }

    fun notify(c: Context, title: String, text: String, tap: PendingIntent?) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Обновления", NotificationManager.IMPORTANCE_HIGH))
        nm.notify(NOTIF_ID, Notification.Builder(c, CHANNEL)
            .setSmallIcon(com.example.gauges.shared.R.drawable.ic_g_watch)
            .setContentTitle(title).setContentText(text).setAutoCancel(true)
            .apply { tap?.let { setContentIntent(it) } }.build())
    }

    fun clearNotice(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
}

/** Приём файла обновления с телефона. */
class UpdateListenerService : WearableListenerService() {
    override fun onChannelOpened(ch: ChannelClient.Channel) {
        if (ch.path != WearUpdate.PATH) return
        val f = WearUpdate.file(this); f.delete()
        WearUpdate.setStatus(this, "получаю файл")
        Wearable.getChannelClient(this).receiveFile(ch, Uri.fromFile(f), false)
    }

    override fun onInputClosed(ch: ChannelClient.Channel, closeReason: Int, appErrorCode: Int) {
        if (ch.path != WearUpdate.PATH) return
        Wearable.getChannelClient(this).close(ch)
        if (closeReason == ChannelClient.ChannelCallback.CLOSE_REASON_NORMAL) WearUpdate.install(this)
        else WearUpdate.setStatus(this, "передача прервана (код $closeReason)")
    }
}

/** Ответ установщика: попросить нажать «Установить» (из фона окно сразу открыть нельзя — через уведомление). */
class WatchInstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm ?: return
                WearUpdate.setStatus(c, "ждёт нажатия «Установить»")
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { c.startActivity(confirm) } catch (e: Exception) { }   // если система разрешит — окно откроется сразу
                WearUpdate.notify(c, "Обновление «Батарей»", "Нажмите, чтобы установить",
                    PendingIntent.getActivity(c, 4, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            PackageInstaller.STATUS_SUCCESS -> { WearUpdate.clearNotice(c); WearUpdate.file(c).delete() }
            else -> { WearUpdate.setStatus(c, "отказ установщика: " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "?"))
                WearUpdate.notify(c, "Обновление не установлено",
                i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "ошибка", null) }
        }
    }
}
