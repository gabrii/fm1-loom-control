package com.gabrii.spool8.theme

import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryException
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.inTurns
import com.gabrii.spool8.link.sha256Hex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ThemeLibraryTest {
    private val store = MemoryStore()
    private var now = 1_798_900_000_000L
    private fun library() = ThemeLibrary(store) { now }
    private val dusk = Themes.BLUEPRINT.theme.named("dusk")
    private val dawn = Themes.POUNAMU.theme.named("dawn")

    private fun ThemeLibrary.names() = themes.value?.map { it.theme.name }

    @Test
    fun withNothingSavedThereIsWhatComesWithTheApp() = inTurns {
        val library = library()
        assertEquals(null, library.themes.value)
        library.open()
        assertEquals(listOf(Themes.POUNAMU) + Themes.originals, library.themes.value)
    }

    @Test
    fun whatIsSavedIsThereTheNextTimeAndTheNewestFirst() = inTurns {
        val library = library()
        val first = library.add(dusk)
        library.add(dawn) // (the clock stands still)
        assertEquals(listOf("dawn", "dusk", "pounamu", "tape deck", "blueprint", "b/w"), library.names())
        assertEquals(first, library.add(dusk), "once is enough")
        assertEquals(Themes.BW, library.add(Themes.BW.theme))
        library.replace(first.id, dusk.named("dusk 2"))
        val later = library()
        later.open()
        assertEquals(library.themes.value, later.themes.value)
        assertEquals(listOf("dawn", "dusk 2"), later.names()?.take(2))
        later.remove(first.id)
        later.remove(first.id)
        assertEquals(listOf("dawn"), library().also { it.open() }.names()?.dropLast(4))
        assertEquals(1, store.files.size)
    }

    /** It comes with the app, and is the person's to change and to remove. */
    @Test
    fun pounamuCanBeEditedAndRemoved() = inTurns {
        val library = library()
        library.open()
        library.replace("pounamu", dawn)
        assertEquals(AppTheme("pounamu", dawn, by = "samfleury"), library().also { it.open() }.themes.value?.first())
        library.remove("pounamu")
        assertEquals(Themes.originals, library.themes.value)
        assertEquals(Themes.originals, library().also { it.open() }.themes.value)
    }

    @Test
    fun theOriginalsStay() = inTurns {
        val library = library()
        library.open()
        for (its in Themes.originals) {
            assertFailsWith<LibraryException> { library.replace(its.id, dusk) }
            library.remove(its.id)
        }
        assertEquals(listOf(Themes.POUNAMU) + Themes.originals, library.themes.value)
        assertEquals(0, store.files.size)
    }

    @Test
    fun aFileThatIsNoneTakesNoOtherDown() = inTurns {
        library().add(dusk)
        store.files["1798900000001-0001.theme.json"] = "{".encodeToByteArray()
        store.files["1798900000002-0002.theme.json"] = """{"code":"spool8-theme2-abc"}""".encodeToByteArray()
        store.files["bw.theme.json"] = """{"code":null}""".encodeToByteArray()
        store.files["pounamu.theme.json"] = "nothing".encodeToByteArray()
        assertEquals(listOf("dusk", "pounamu", "tape deck", "blueprint", "b/w"), library().also { it.open() }.names())
        assertEquals(5, store.files.size, "and none is removed: a newer app may have written it")
    }

    @Test
    fun noRoomIsSaidAndNothingIsShownThatIsntThere() = inTurns {
        val library = library()
        library.open()
        store.failsAfter = 0
        val why = assertFailsWith<LibraryException> { library.add(dusk) }
        assertTrue(why.message!!.isNotEmpty())
        assertEquals(listOf(Themes.POUNAMU) + Themes.originals, library.themes.value)
    }

    /** They share the device's files with the backups and projects, whose list must not have them. */
    @Test
    fun theyAreNoBackups() = inTurns {
        library().add(dusk)
        val backups = FileLibrary(store, { now }, { sha256Hex(it) })
        backups.open()
        assertEquals(emptyList(), backups.entries.value)
        assertEquals(1, store.files.size)
    }
}
