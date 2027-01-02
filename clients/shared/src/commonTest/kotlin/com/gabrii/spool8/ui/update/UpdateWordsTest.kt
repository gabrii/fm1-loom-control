package com.gabrii.spool8.ui.update

import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.EditionFiles
import com.gabrii.spool8.update.HostedFile
import com.gabrii.spool8.update.Release
import com.gabrii.spool8.update.UpdateStep
import com.gabrii.spool8.update.UpdateWork
import kotlin.test.Test
import kotlin.test.assertEquals

class UpdateWordsTest {
    private val backup = LibraryEntry("a", NewEntry(EntryKind.BACKUP, "SPOOL-8 0.47", "SPOOL-8"), 0, 1, "")
    private val saving = UpdateWork(
        UpdateStep.SAVING, RELEASE, MirrorEdition.STANDARD, progress = 0.4f, detail = "Copying the FM-1's memory", backups = listOf(backup),
    )

    @Test
    fun aScreenReaderHearsWhichStepItIs() {
        assertEquals("Done: Download SPOOL-8 0.48", saving.spoken(UpdateStep.DOWNLOADING))
        assertEquals("Now: Save what's on the FM-1. Copying the FM-1's memory", saving.spoken(UpdateStep.SAVING))
        assertEquals("Next: Install it", saving.spoken(UpdateStep.INSTALLING))
        assertEquals("Now: Add its sounds", saving.copy(step = UpdateStep.PUTTING_BACK, detail = null).spoken(UpdateStep.PUTTING_BACK))
    }

    @Test
    fun aBackupThatWasNotMadeIsNotSaidToBeDone() {
        val without = saving.copy(step = UpdateStep.INSTALLING, backups = emptyList())
        assertEquals("Left out: No backup", without.spoken(UpdateStep.SAVING))
        assertEquals("Done: Save what's on the FM-1", saving.copy(step = UpdateStep.INSTALLING).spoken(UpdateStep.SAVING))
    }

    /** A new percent would have a screen reader say the row again. */
    @Test
    fun thePercentsAreNotInIt() {
        assertEquals(saving.spoken(UpdateStep.SAVING), saving.copy(progress = 0.41f).spoken(UpdateStep.SAVING))
    }

    private companion object {
        val FILE = HostedFile("a", 1, "")
        val FILES = EditionFiles(FILE, FILE, FILE)
        val RELEASE = Release("0.48", 48, 1, "2027-01-31", standard = FILES, card = FILES)
    }
}
