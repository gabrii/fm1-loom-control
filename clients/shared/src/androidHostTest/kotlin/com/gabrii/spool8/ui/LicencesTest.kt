package com.gabrii.spool8.ui

import com.gabrii.spool8.ui.licences.NOTICES
import com.gabrii.spool8.ui.licences.paragraphsOf
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Whoever's work is in the app is on its licences page. */
class LicencesTest {
    private val resources = File("src/commonMain/composeResources")

    /** What build.gradle.kts finds in the three apps' builds. */
    private val libraries = System.getProperty("app.libraries").split(",")

    @Test
    fun everyLibraryOfTheBuildsIsSpokenFor() {
        assertTrue(libraries.any { it.startsWith("org.jetbrains.skiko") } && libraries.any { it.startsWith("androidx.compose") }, "$libraries")
        val known = NOTICES.flatMap { it.groups }
        assertEquals(emptyList(), libraries.filter { library -> known.none { library.startsWith(it) } }, "on no notice: see Notices.kt")
    }

    @Test
    fun everyTextIsThereAndOnThePage() {
        val there = resources.resolve("files").listFiles()!!.filter { it.extension == "txt" }.map { "files/${it.name}" }
        assertEquals(there.sorted(), NOTICES.map { it.file }.sorted())
    }

    @Test
    fun nothingIsUnderTheGpl() {
        val gpl = Regex("GNU (Lesser |Affero )?General Public|\\bL?GPL", RegexOption.IGNORE_CASE)
        assertEquals(emptyList(), NOTICES.filter { gpl.containsMatchIn(resources.resolve(it.file).readText()) }.map { it.name })
    }

    /** Laid out anew, with every word in its place. */
    @Test
    fun noWordIsLost() {
        fun wordsOf(text: String) = text.split(Regex("\\s+")).filterNot { word -> word.all { it in "-=_*#" } }
        NOTICES.forEach {
            val text = resources.resolve(it.file).readText()
            assertEquals(wordsOf(text), paragraphsOf(text).flatMap(::wordsOf), it.name)
        }
    }

    @Test
    fun linesAreJoinedButNotTitlesAndLists() {
        val text = """
            The Title
            =========
            Permission is hereby granted, free of charge, to any person who
            obtains a copy of it:
             * that the notice above stays where it is, in all of its copies, and
             * nothing else
            # Copyright (c) 2026 somebody with quite a long name, somewhere far away
            # Copyright (c) 2027 somebody else
            The  name  of  the work  may  not be  used  without the
            Copyright Holder's permission.
        """.trimIndent()
        assertEquals(
            listOf(
                "The Title",
                "Permission is hereby granted, free of charge, to any person who obtains a copy of it:",
                "* that the notice above stays where it is, in all of its copies, and",
                "* nothing else",
                "Copyright (c) 2026 somebody with quite a long name, somewhere far away",
                "Copyright (c) 2027 somebody else",
                "The name of the work may not be used without the Copyright Holder's permission.",
            ),
            paragraphsOf(text),
        )
    }
}
