package com.example.gauges

import org.junit.Assert.assertEquals
import org.junit.Test

class SheetTest {
    @Test fun keepsUserLabelsAsText() {
        assertEquals("Galaxy Fold", Sheet.literalLabel("Galaxy Fold"))
        assertEquals("", Sheet.literalLabel(""))
        assertEquals("'=1+1", Sheet.literalLabel("=1+1"))
        assertEquals("'  +1", Sheet.literalLabel("  +1"))
    }
}
