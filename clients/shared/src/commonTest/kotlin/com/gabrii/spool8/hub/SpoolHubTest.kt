package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.BackupWork
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.projects.CopyWork
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpoolHubTest {
    private val restore = BackupWork(
        isRestore = true, progress = 0f, isAsking = true,
        entry = LibraryEntry("a", NewEntry(EntryKind.BACKUP, "Before the gig", "SPOOL-8"), 0, 1, ""),
    )

    @Test
    fun thePagesKnowWhatTheFm1AsksItself() {
        assertEquals(
            "The FM-1 asks whether to put \"Before the gig\" back. Press SEL on it for yes, or HOME for no.", whatItAsks(null, restore),
        )
        val write = CopyWork(isToFm1 = true, slot = 2, progress = 0f, isAsking = true)
        assertEquals("The FM-1 asks whether to replace project 3. Press SEL on it for yes, or HOME for no.", whatItAsks(write, null))
    }

    @Test
    fun workThatGoesOnIsNoQuestion() {
        assertNull(whatItAsks(null, null))
        assertNull(whatItAsks(CopyWork(isToFm1 = true, slot = 2, progress = 0.5f), restore.copy(progress = 0.5f, isAsking = false)))
    }
}
