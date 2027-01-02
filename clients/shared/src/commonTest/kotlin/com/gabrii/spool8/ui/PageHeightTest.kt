package com.gabrii.spool8.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PageHeightTest {
    @Test
    fun noWindowIsTooLowForIt() {
        for (rest in listOf(300, 110, 76, 40, 0, -20)) {
            for (width in listOf(1200, 400, 130, 60)) {
                val height = pageHeight(width.dp, rest.dp)
                assertTrue(height >= 0.dp && height <= maxOf(rest, 0).dp, "$width x $rest: $height")
            }
        }
    }

    @Test
    fun theKnobsKeepTheirPart() {
        assertEquals(210.dp, pageHeight(2000.dp, 300.dp))
        assertEquals(44.dp, pageHeight(2000.dp, 120.dp))
    }
}
