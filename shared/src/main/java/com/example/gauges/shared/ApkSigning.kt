package com.example.gauges.shared

import android.content.pm.SigningInfo

object ApkSigning {
    fun isUpdateFrom(installed: SigningInfo?, candidate: SigningInfo?): Boolean {
        if (installed == null || candidate == null) return false
        val existing = installed.apkContentsSigners?.toList().orEmpty()
        val next = candidate.apkContentsSigners?.toList().orEmpty()
        if (existing.isEmpty() || next.isEmpty()) return false
        if (existing.size != 1 || next.size != 1) return existing.toSet() == next.toSet()
        return isForwardLineage(
            existing.single(), next.single(),
            installed.signingCertificateHistory?.toList().orEmpty(),
            candidate.signingCertificateHistory?.toList().orEmpty()
        )
    }

    internal fun <T> isForwardLineage(installed: T, candidate: T, oldHistory: List<T>, newHistory: List<T>): Boolean {
        val previous = oldHistory.ifEmpty { listOf(installed) }
        val next = newHistory.ifEmpty { listOf(candidate) }
        return previous.last() == installed && next.last() == candidate &&
            next.distinct().size == next.size && next.take(previous.size) == previous
    }
}
