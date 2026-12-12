package com.example.gauges

import android.content.Context
import android.net.Uri
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Автообновление часов. Свежая версия приложения часов лежит внутри приложения телефона (assets/watch.apk,
 * версия — BuildConfig.WEAR_CODE). Часы сообщают свою версию вместе с зарядом; если она старее —
 * телефон передаёт файл на часы по каналу Data Layer. Повтор не чаще раза в 6 часов на одни часы.
 */
object WearPush {
    const val PATH = "/gauges/apk"
    private val sendLock = Mutex()
    private const val RETRY_MS = 6 * 60 * 60 * 1000L

    fun remember(c: Context, node: String, ver: Int) = Cfg.p(c).edit().putInt("wearVer_$node", ver).apply()

    /** Проверить все подключённые часы (после обновления телефона). */
    suspend fun checkAll(c: Context) = try {
        Wearable.getNodeClient(c).connectedNodes.await().forEach { n ->
            val ver = Cfg.p(c).getInt("wearVer_${n.id}", -1)
            if (ver >= 0) maybeSend(c, n.id, ver)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) { }

    /** Кнопка «Отправить на часы» в разделе «Устройства»: без ожидания 6 часов. */
    suspend fun sendNow(c: Context, node: String, ver: Int): String {
        if (ver >= BuildConfig.WEAR_CODE) return "На часах установлена актуальная версия"
        return if (send(c, node, ver, force = true)) "Отправлено. На часах нажмите «Установить»."
        else "Не удалось отправить обновление на часы"
    }

    suspend fun maybeSend(c: Context, node: String, ver: Int) {
        send(c, node, ver, force = false)
    }

    private suspend fun send(c: Context, node: String, ver: Int, force: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            sendLock.withLock {
                val p = Cfg.p(c)
                if (maxOf(ver, p.getInt("wearVer_$node", 0)) >= BuildConfig.WEAR_CODE) return@withLock false
                val key = "wearSent_$node"
                val now = System.currentTimeMillis()
                val sent = p.getLong("${key}_ts", 0)
                if (!force && p.getInt("${key}_code", 0) == BuildConfig.WEAR_CODE && now - sent in 0L until RETRY_MS)
                    return@withLock false

                fun status(state: String) = Cloud.diag("push", mapOf("to" to BuildConfig.WEAR_CODE, "from" to ver,
                    "state" to state, "phone" to Cfg.name(c), "ts" to com.google.firebase.database.ServerValue.TIMESTAMP))
                status("отправляю")
                var file: File? = null
                try {
                    val apk = File.createTempFile("watch-", ".apk", c.cacheDir).also { file = it }
                    c.assets.open("watch.apk").use { input -> apk.outputStream().use { input.copyTo(it) } }
                    val client = Wearable.getChannelClient(c)
                    val channel = client.openChannel(node, PATH).await()
                    try {
                        client.sendFile(channel, Uri.fromFile(apk)).await()
                    } catch (e: Exception) {
                        client.close(channel)
                        throw e
                    }
                    p.edit().putInt("${key}_code", BuildConfig.WEAR_CODE)
                        .putLong("${key}_ts", System.currentTimeMillis()).apply()
                    status("передано на часы")
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    status("ошибка передачи")
                    false
                } finally {
                    file?.delete()
                }
            }
        }
}
