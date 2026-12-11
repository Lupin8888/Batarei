package com.example.gauges

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.google.firebase.database.DataSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import java.net.HttpURLConnection
import java.net.URL

/**
 * Встроенный автообновлятель.
 * В Firebase лежит узел app = {code, name, url, notes}. Как только там появляется версия новее
 * установленной, приходит уведомление. «Обновить» → скачивание с Google Диска → системное окно «Установить».
 */
object Updater {
    data class Info(val code: Int, val name: String, val url: String, val notes: String)

    private const val CHANNEL = "update"
    private const val NOTIF_ID = 7


    fun parseApp(a: DataSnapshot): Info? {
        if (!a.exists()) return null
        return Info(a.child("code").getValue(Int::class.java) ?: return null,
            a.child("name").getValue(String::class.java) ?: "",
            a.child("url").getValue(String::class.java) ?: return null,
            a.child("notes").getValue(String::class.java) ?: "")
    }

    /** Новая версия, если есть (сохраняется, чтобы экран настроек тоже её видел). */
    fun pending(c: Context): Info? {
        val p = Cfg.p(c); val code = p.getInt("upCode", 0)
        if (code <= BuildConfig.VERSION_CODE) return null
        return Info(code, p.getString("upName", "") ?: "", p.getString("upUrl", "") ?: "", p.getString("upNotes", "") ?: "")
    }

    fun onInfo(c: Context, i: Info?) {
        if (i == null || i.code <= BuildConfig.VERSION_CODE) return
        val p = Cfg.p(c)
        p.edit().putInt("upCode", i.code).putString("upName", i.name).putString("upUrl", i.url).putString("upNotes", i.notes).apply()
        if (p.getInt("upNotified", 0) == i.code) return
        p.edit().putInt("upNotified", i.code).apply()
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Обновления", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java).setAction(ACTION_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(NOTIF_ID, Notification.Builder(c, CHANNEL)
            .setSmallIcon(com.example.gauges.shared.R.drawable.ic_g_phone)
            .setContentTitle("Доступна версия ${i.name}")
            .setContentText(i.notes.ifBlank { "Нажмите, чтобы обновить «Батареи»" })
            .setContentIntent(open).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Обновить", open).build())
            .build())
    }

    /**
     * Проверить обновление прямо сейчас (кнопка «Проверить обновления» и открытие приложения):
     * не зависит от онлайн-сервиса и от того, смахнули ли уведомление. Возвращает текст для экрана.
     */
    suspend fun checkNow(c: Context): String = try {
        if (!Cloud.configured) "Firebase не настроен"
        else {
            val i = parseApp(Cloud.app().get().await())
            onInfo(c, i)
            if (i != null && i.code > BuildConfig.VERSION_CODE) "Доступна версия ${i.name}" else "Установлена последняя версия ${BuildConfig.VERSION_NAME}"
        }
    } catch (e: Exception) { "Не удалось проверить: ${e.message ?: "нет связи"}" }

    /** Разрешено ли приложению ставить APK. Если нет — открыть системную настройку (один раз). */
    fun ensurePermission(c: Context): Boolean {
        if (c.packageManager.canRequestPackageInstalls()) return true
        c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return false
    }

    /** Скачать и передать системе на установку. Возвращает текст ошибки или null. */
    suspend fun install(c: Context, i: Info, progress: (Int) -> Unit): String? = withContext(Dispatchers.IO) {
        try {
            val h = URL(i.url).openConnection() as HttpURLConnection
            h.instanceFollowRedirects = true; h.connectTimeout = 20000; h.readTimeout = 60000
            if (h.responseCode != 200) return@withContext "Сервер ответил ${h.responseCode}"
            if (h.contentType?.startsWith("text/html") == true) return@withContext "Google Диск отдал страницу вместо файла"
            val total = h.contentLengthLong
            val pi = c.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = pi.createSession(params)
            pi.openSession(id).use { s ->
                s.openWrite("batarei.apk", 0, if (total > 0) total else -1).use { out ->
                    h.inputStream.use { inp ->
                        val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                        while (inp.read(buf).also { n = it } > 0) {
                            out.write(buf, 0, n); done += n
                            if (total > 0) progress((done * 100 / total).toInt())
                        }
                    }
                    s.fsync(out)
                }
                val cb = PendingIntent.getBroadcast(c, 2, Intent(c, InstallReceiver::class.java),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                s.commit(cb.intentSender)
            }
            null
        } catch (e: Exception) { e.message ?: e.toString() }
    }

    const val ACTION_UPDATE = "com.example.gauges.UPDATE"
}

/** Ответ системного установщика: показать окно подтверждения «Установить». */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33)
                    i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { c.startActivity(it) }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit   // после установки сервис перезапустится сам (MY_PACKAGE_REPLACED)
            else -> android.widget.Toast.makeText(c, "Обновление не установлено: " +
                (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "ошибка"), android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
