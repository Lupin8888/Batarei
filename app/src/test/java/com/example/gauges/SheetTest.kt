package com.example.gauges

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

class SheetTest {
    @Test fun keepsUserLabelsAsText() {
        assertEquals("Galaxy Fold", Sheet.literalLabel("Galaxy Fold"))
        assertEquals("", Sheet.literalLabel(""))
        assertEquals("'=1+1", Sheet.literalLabel("=1+1"))
        assertEquals("'  +1", Sheet.literalLabel("  +1"))
    }

    @Test fun escapesSummaryRowLabelsAndPreservesHonestMissingValues() {
        val report = BatteryAnalytics.buildReport(
            period = ReportPeriod.WEEK,
            nowMs = 1_797_000_000_000L,
            allSamples = emptyList(),
            allCharges = emptyList(),
            timeZone = TimeZone.getTimeZone("UTC"),
        )
        val row = Sheet.summaryValues("=Fold", "@Ник", report, nowMs = 1_797_000_000_000L)
        assertEquals(21, row.size)
        assertEquals("'=Fold", row[1])
        assertEquals("'@Ник", row[2])
        assertEquals("Неделя", row[3])
        assertEquals("нет данных", row[16])
        assertEquals("", row[17])
        assertEquals(Confidence.INSUFFICIENT.label, row[19])
    }
}
