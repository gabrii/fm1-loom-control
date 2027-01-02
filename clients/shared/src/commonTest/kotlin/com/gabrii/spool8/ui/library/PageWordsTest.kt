package com.gabrii.spool8.ui.library

import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.WallClock
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.ProjectSlot
import com.gabrii.spool8.projects.listed
import kotlin.test.Test
import kotlin.test.assertEquals

class PageWordsTest {
    @Test
    fun severalPlacesArePickedToSaveAndOneForAProject() {
        val several = Picks().tapPlace(0).tapPlace(2)
        assertEquals(setOf(0, 2), several.places)
        assertEquals(setOf(2), several.tapPlace(0).places)
        assertEquals(Picks(emptySet(), "a"), several.tapHere("a"))
        assertEquals(Picks(setOf(1), "a"), Picks().tapPlace(1).tapHere("a"))
        assertEquals(Picks(setOf(2), "a"), Picks(setOf(1), "a").tapPlace(2))
        assertEquals(Picks(setOf(1), null), Picks(setOf(1), "a").tapHere("a"))
    }

    @Test
    fun whatIsGoneIsNotPicked() {
        val entry = LibraryEntry("a", NewEntry(EntryKind.PROJECT, "A", "", null, null, emptyList()), 0, 1, "")
        val picks = Picks(setOf(0, 5), "a")
        assertEquals(Picks(setOf(0), "a"), picks.among(listOf(ProjectSlot(0, null)), listOf(entry)))
        assertEquals(Picks(), picks.among(null, emptyList()))
    }

    @Test
    fun wordsForPeople() {
        assertEquals("1 KB", sizeInWords(1))
        assertEquals("84 KB", sizeInWords(84 * 1024))
        assertEquals("1 MB", sizeInWords(1024 * 1024))
        assertEquals("1.5 MB", sizeInWords(1536 * 1024))
        assertEquals("a, b and c", listed(listOf("a", "b", "c")))
        assertEquals("a, b, c, d, e and 2 more", listed("abcdefg".map { it.toString() }))
        assertEquals("2 Jan 2027, 9:05", WallClock(2027, 1, 2, 9, 5).let { "${it.date}, ${it.time}" })
        assertEquals("SPOOL-8 SD 0.48", NewEntry(EntryKind.BACKUP, "", "SPOOL-8", "0.48", MirrorEdition.SD_CARD, emptyList()).madeWith)
        assertEquals(null, NewEntry(EntryKind.FULL_BACKUP, "", "", null, null, emptyList()).madeWith)
    }
}
