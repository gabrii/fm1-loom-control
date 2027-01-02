package com.gabrii.spool8.ui

import com.gabrii.spool8.backup.BackupsState
import com.gabrii.spool8.backup.UnfinishedRestore
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class FirstTabTest {
    @Test
    fun theBackupsOpenFirstOnlyWhileAnFm1WaitsForTheRestOfIts() {
        assertEquals(ControlCenterTab.DEVICES, firstTab(null))
        val entry = LibraryEntry("a", NewEntry(EntryKind.FULL_BACKUP, "All", "SPOOL-8"), 0, 1, "")
        val works = BackupsState(entries = listOf(entry))
        assertEquals(ControlCenterTab.DEVICES, firstTab(works))
        val waits = UnfinishedRestore(entry, canGoOn = true, isOver = false)
        assertEquals(ControlCenterTab.BACKUPS, firstTab(works.copy(unfinished = listOf(waits))))
    }
}
