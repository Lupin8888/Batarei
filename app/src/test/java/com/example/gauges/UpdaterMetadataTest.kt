package com.example.gauges

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdaterMetadataTest {
    private val url = "https://drive.usercontent.google.com/download?id=test"

    @Test fun acceptsExistingFirebaseSchema() {
        assertEquals(Updater.Info(42, "0.42", url, "notes"), Updater.parseMetadata(42L, "0.42", url, "notes"))
        assertEquals(Updater.Info(44, "44", url, ""), Updater.parseMetadata(44, null, url, null))
    }

    @Test fun rejectsMalformedMetadata() {
        for (code in listOf(null, "44", 44.5, 0, -1, Int.MAX_VALUE.toLong() + 1)) {
            assertNull(Updater.parseMetadata(code, "0.44", url, ""))
        }
        for (link in listOf(null, "http://example.com/app.apk", "https:/app.apk", "https://user@example.com/app.apk", "file:///app.apk")) {
            assertNull(Updater.parseMetadata(44, "0.44", link, ""))
        }
    }
}
