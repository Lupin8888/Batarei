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
import com.google.firebase.database.DataSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.net.MalformedURLException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Firebase публикует /app = {code, name, url, notes}. Установку подтверждает пользователь. */
object Updater {
    data class Info(val code: Int, val name: String, val url: String, val notes: String)

    const val ACTION_UPDATE = "com.example.gauges.UPDATE"
    private const val CHANNEL = "update"
    private const val NOTIF_ID = 7
    private const val CONFIRM_ID = 8
    private const val MAX_APK_BYTES = 64L * 1024 * 1024

    internal fun parseMetadata(code: Any?, name: Any?, url: Any?, notes: Any?): Info? {
        val version = when (code) {
            is Long -> code
            is Int -> code.toLong()
            else -> return null
        }
        if (version !in 1..Int.MAX_VALUE.toLong()) return null
        val link = url as? String ?: return null
        val parsed = try { URL(link) } catch (_: MalformedURLException) { return null }
        if (parsed.protocol != "https" || parsed.host.isBlank() || parsed.userInfo != null) return null
        return Info(version.toInt(), (name as? String).orEmpty().ifBlank { version.toString() },
            link, (notes as? String).orEmpty())
    }

    fun parseApp(a: DataSnapshot): Info? =
        parseMetadata(a.child("code").value, a.child("name").value, a.child("url").value, a.child("notes").value)

    fun pending(c: Context): Info? {
        val p = Cfg.p(c)
        val code = p.getInt("upCode", 0)
        if (code <= BuildConfig.VERSION_CODE) return null
        return parseMetadata(code, p.getString("upName", null), p.getString("upUrl", null), p.getString("upNotes", null))
    }

    fun onInfo(c: Context, i: Info?) {
        if (i == null) return
        val p = Cfg.p(c)
        val nm = c.getSystemService(NotificationManager::class.java)
        if (i.code <= BuildConfig.VERSION_CODE) {
            p.edit().remove("upCode").remove("upName").remove("upUrl").remove("upNotes").remove("upNotified").apply()
            nm.cancel(NOTIF_ID)
            return
        }
        p.edit().putInt("upCode", i.code).putString("upName", i.name).putString("upUrl", i.url)
            .putString("upNotes", i.notes).apply()
        if (p.getInt("upNotified", 0) == i.code || !nm.areNotificationsEnabled()) return
        createChannel(nm)
        if (nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return

        val open = PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java).setAction(ACTION_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(NOTIF_ID, Notification.Builder(c, CHANNEL)
            .setSmallIcon(com.example.gauges.shared.R.drawable.ic_g_phone)
            .setContentTitle("Доступна версия ${i.name}")
            .setContentText(i.notes.ifBlank { "Нажмите, чтобы обновить «Батареи»" })
            .setContentIntent(open).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Обновить", open).build())
            .build())
        p.edit().putInt("upNotified", i.code).apply()
    }

    /** Ручная проверка работает и при остановленном онлайн-сервисе. */
    suspend fun checkNow(c: Context): String = try {
        if (!Cloud.configured) "Firebase не настроен"
        else {
            val i = parseApp(Cloud.app().get().await())
            if (i == null) "Некорректные данные обновления"
            else {
                onInfo(c, i)
                if (i.code > BuildConfig.VERSION_CODE) "Доступна версия ${i.name}"
                else "Установлена последняя версия ${BuildConfig.VERSION_NAME}"
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        "Не удалось проверить обновления"
    }

    fun ensurePermission(c: Context): Boolean {
        if (c.packageManager.canRequestPackageInstalls()) return true
        c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return false
    }

    suspend fun install(c: Context, i: Info, progress: (Int) -> Unit): String? = withContext(Dispatchers.IO) {
        var apk: File? = null
        try {
            val link = parseMetadata(i.code, i.name, i.url, i.notes)?.url
            if (link == null || i.code <= BuildConfig.VERSION_CODE) return@withContext "Некорректная версия обновления"
            val file = File.createTempFile("batarei-update-", ".apk", c.cacheDir).also { apk = it }
            val h = URL(link).openConnection() as HttpsURLConnection
            try {
                h.connectTimeout = 20_000
                h.readTimeout = 60_000
                if (h.responseCode != 200) return@withContext "Сервер ответил ${h.responseCode}"
                if (h.contentType?.startsWith("text/html", ignoreCase = true) == true)
                    return@withContext "Сервер вернул страницу вместо APK"
                val total = h.contentLengthLong
                if (total > MAX_APK_BYTES) return@withContext "APK слишком большой"
                var done = 0L
                var percent = -1
                h.inputStream.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count == -1) break
                            done += count
                            if (done > MAX_APK_BYTES) return@withContext "APK слишком большой"
                            output.write(buffer, 0, count)
                            if (total > 0) {
                                val next = (done * 100 / total).toInt().coerceAtMost(100)
                                if (next != percent) {
                                    percent = next
                                    withContext(Dispatchers.Main) { progress(next) }
                                }
                            }
                        }
                    }
                }
                if (done == 0L || (total > 0 && done != total)) return@withContext "APK скачан не полностью"
            } finally {
                h.disconnect()
            }
            validateArchive(c, file, i.code)?.let { return@withContext it }

            val installer = c.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(c.packageName)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            val id = installer.createSession(params)
            var committed = false
            try {
                installer.openSession(id).use { session ->
                    session.openWrite("batarei.apk", 0, file.length()).use { output ->
                        file.inputStream().use { it.copyTo(output) }
                        session.fsync(output)
                    }
                    ensureActive()
                    val callback = PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java),
                        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    session.commit(callback.intentSender)
                    committed = true
                }
            } finally {
                if (!committed) runCatching { installer.abandonSession(id) }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "Не удалось скачать или подготовить APK"
        } finally {
            apk?.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun validateArchive(c: Context, file: File, code: Int): String? {
        val pm = c.packageManager
        val apk = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "Скачанный файл не является подписанным APK"
        if (apk.packageName != c.packageName || apk.longVersionCode != code.toLong())
            return "Пакет или версия в APK не совпадают с объявлением"
        val installed = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val expected = installed.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val actual = apk.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        return if (expected.isEmpty() || expected != actual) "Подпись APK отличается от установленной" else null
    }

    private fun createChannel(nm: NotificationManager) {
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Обновления", NotificationManager.IMPORTANCE_DEFAULT))
    }

    internal fun showConfirmation(c: Context, confirm: Intent, sessionId: Int) {
        val nm = c.getSystemService(NotificationManager::class.java)
        createChannel(nm)
        val tap = PendingIntent.getActivity(c, sessionId, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(CONFIRM_ID, Notification.Builder(c, CHANNEL)
            .setSmallIcon(com.example.gauges.shared.R.drawable.ic_g_phone)
            .setContentTitle("Подтвердите установку «Батарей»")
            .setContentIntent(tap).setAutoCancel(true).build())
    }

    internal fun clearConfirmation(c: Context) =
        c.getSystemService(NotificationManager::class.java).cancel(CONFIRM_ID)
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33)
                    i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let {
                    Updater.showConfirmation(c, it, i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0))
                    runCatching { c.startActivity(it) }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.clearConfirmation(c)
            else -> {
                Updater.clearConfirmation(c)
                android.widget.Toast.makeText(c, "Обновление не установлено: " +
                    (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "ошибка"), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
