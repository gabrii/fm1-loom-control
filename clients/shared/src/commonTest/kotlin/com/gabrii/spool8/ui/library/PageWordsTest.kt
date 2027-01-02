package com.gabrii.spool8.ui.library

import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.WallClock
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.ProjectSlot
import com.gabrii.spool8.projects.ProjectSummary
import com.gabrii.spool8.projects.ProjectsState
import com.gabrii.spool8.projects.listed
import com.gabrii.spool8.ui.projects.Ways
import kotlin.test.Test
import kotlin.test.assertContains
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
    fun whatCanBeDoneWithThePicks() {
        fun project(slot: Int) = ProjectSummary(slot, bpm = 120f, checksum = slot + 1L)
        val entry = LibraryEntry("a", NewEntry(EntryKind.PROJECT, "Live set", "", null, null, emptyList(), checksum = 9), 0, 1, "")
        val state = ProjectsState(
            onFm1 = listOf(ProjectSlot(0, project(0), isOpen = true), ProjectSlot(1, project(1)), ProjectSlot(2, null), ProjectSlot(3, project(3))),
            here = listOf(entry),
        )
        fun ways(vararg places: Int, here: String? = null, of: ProjectsState = state) = Ways(of, Picks(places.toSet(), here), "this phone")
        fun Ways.can() = listOf(canCopy, canMove, canPut)

        assertEquals(listOf(false, false, false), ways().can())
        assertEquals(listOf(true, true, false), ways(1).can())
        assertEquals("Move project 2 to this phone", ways(1).moveSays)
        assertEquals("Copy it here, or move it: that empties its place on the FM-1.", ways(1).hint)
        assertEquals("Copy projects 2 and 4 to this phone", ways(3, 1).copySays)
        assertEquals("Copy the 2 projects here, or move them: that empties their places on the FM-1.", ways(3, 1).hint)
        assertEquals(listOf(true, false, false), ways(0, 1).can())
        assertEquals("You can copy it, but not move it. Project 1 is open. Open another one on the FM-1 first. Then press Look again.", ways(0).hint)
        assertEquals(listOf(false, false, false), ways(1, 2).can())
        assertEquals("One of them is empty: pick only projects to copy or move them.", ways(1, 2).hint)

        val replace = ways(1, here = "a")
        assertEquals(listOf(true, true, true) to true, replace.can() to replace.isReplace)
        assertEquals("Replace project 2 with \"Live set\"", replace.putSays)
        assertEquals("Replace puts it in the place of project 2, which is saved here first.", replace.hint)
        val copy = ways(2, here = "a")
        assertEquals(listOf(false, false, true) to false, copy.can() to copy.isReplace)
        assertEquals("Copy \"Live set\" to place 3 on the FM-1", copy.putSays)
        assertEquals("Copy puts it in place 3, which is empty.", copy.hint)

        val empty = state.copy(onFm1 = List(3) { ProjectSlot(it, null) })
        assertEquals("Pick a project to copy it to the other side.", ways().hint)
        assertEquals("Pick a project here and a place on the FM-1 to copy it there.", ways(of = empty).hint)
        assertEquals("Pick a project to download, rename or delete it.", ways(of = state.copy(onFm1 = null)).hint)
        assertContains(ways(of = empty.copy(here = emptyList())).hint, "\"Add a file\"")

        val older = state.copy(cannotMove = "It's too old.")
        assertEquals(listOf(true, false, false), ways(1, of = older).can())
        assertEquals("You can copy it, but not move it. It's too old.", ways(1, of = older).hint)
        assertEquals(listOf(false, false, false), ways(1, here = "a", of = state.copy(isLooking = true)).can())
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
