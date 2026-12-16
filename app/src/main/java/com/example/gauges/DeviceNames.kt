package com.example.gauges

import com.example.gauges.shared.Gauge
import com.example.gauges.shared.Kind
import java.security.MessageDigest

/** A label is stored separately from telemetry, keyed by the device's existing record. */
internal object DeviceNames {
    const val PATH = "deviceNames"
    const val MAX_LENGTH = 60

    fun key(kind: String, sourceName: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceName.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString {
            append(kind).append('_')
            digest.forEach {
                val byte = it.toInt() and 255
                append(hex[byte shr 4]).append(hex[byte and 15])
            }
        }
    }

    fun valid(name: String) =
        name.isNotBlank() && name.length <= MAX_LENGTH && name.none(Char::isISOControl)

    fun supported(g: Gauge) =
        g.kind in listOf(Kind.PHONE, Kind.WATCH, Kind.CAR, Kind.FUEL) &&
            !FamilyShare.isForeignFamilyRow(g)

    fun label(kind: String, sourceName: String, names: Map<String, String>): String =
        if (names.isEmpty()) sourceName else names[key(kind, sourceName)] ?: sourceName

    fun apply(g: Gauge, names: Map<String, String>): Gauge {
        // Чужие семейные строки: не подменять имя локальными deviceNames и не светить uid
        if (!supported(g) || FamilyShare.isForeignFamilyRow(g)) return g
        val name = label(g.kind, g.stableName, names)
        return if (name == g.name) g else g.copy(name = name, sourceName = g.stableName)
    }
}
