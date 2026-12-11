package com.example.gauges

import android.content.Context
import android.net.Uri
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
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
    private const val RETRY_MS = 6 * 60 * 60 * 1000L

    fun remember(c: Context, node: String, ver: Int) = Cfg.p(c).edit().putInt("wearVer_$node", ver).apply()

    /** Проверить все подключённые часы (после обновления телефона). */
    suspend fun checkAll(c: Context) = try {
        Wearable.getNodeClient(c).connectedNodes.await().forEach { n ->
            val ver = Cfg.p(c).getInt("wearVer_${n.id}", -1)
            if (ver >= 0) maybeSend(c, n.id, ver)
        }
    } catch (e: Exception) { }

    /** Кнопка «Отправить на часы» в разделе «Устройства»: без ожидания 6 часов. */
    suspend fun sendNow(c: Context, node: String, ver: Int): String {
        Cfg.p(c).edit().remove("wearSent_${node}_ts").remove("wearSent_${node}_code").apply()
        maybeSend(c, node, ver)
        return if (Cfg.p(c).contains("wearSent_${node}_ts")) "Отправлено. На часах нажмите «Установить»."
            else "Не удалось отправить: часы не на связи"
    }

    suspend fun maybeSend(c: Context, node: String, ver: Int) = withContext(Dispatchers.IO) {
        if (ver >= BuildConfig.WEAR_CODE) return@withContext
        val p = Cfg.p(c); val k = "wearSent_$node"
        val now = System.currentTimeMillis()
        if (p.getInt("${k}_code", 0) == BuildConfig.WEAR_CODE && now - p.getLong("${k}_ts", 0) < RETRY_MS) return@withContext
        p.edit().putInt("${k}_code", BuildConfig.WEAR_CODE).putLong("${k}_ts", now).apply()
        val st = { s: String -> Cloud.diag("push", mapOf("to" to BuildConfig.WEAR_CODE, "from" to ver, "state" to s,
            "phone" to Cfg.name(c), "ts" to com.google.firebase.database.ServerValue.TIMESTAMP)) }
        st("отправляю")
        try {
            val f = File(c.cacheDir, "watch.apk")
            c.assets.open("watch.apk").use { inp -> f.outputStream().use { inp.copyTo(it) } }
            val cc = Wearable.getChannelClient(c)
            val ch = cc.openChannel(node, PATH).await()
            cc.sendFile(ch, Uri.fromFile(f)).await()
            st("передано на часы")
        } catch (e: Exception) {
            st("ошибка: ${e.message}")
            p.edit().remove("${k}_ts").apply()   // не вышло — попробовать при следующем сигнале от часов
        }
    }
}
