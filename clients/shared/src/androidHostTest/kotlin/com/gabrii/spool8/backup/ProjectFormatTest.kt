package com.gabrii.spool8.backup

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class ProjectFormatTest {
    @Test
    fun theAppKnowsWhatItsSpool8Reads() {
        val said = Regex("#define PROJ_FORMAT (\\d+)u").find(File("../../app/app.h").readText())!!.groupValues[1]
        assertEquals(said.toInt(), Loom8Project.NEWEST_FORMAT)
    }
}
