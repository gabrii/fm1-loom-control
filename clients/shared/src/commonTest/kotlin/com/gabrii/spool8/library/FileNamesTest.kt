package com.gabrii.spool8.library

import com.gabrii.spool8.assertEquals
import kotlin.test.Test

class FileNamesTest {
    private fun named(name: String, kind: EntryKind = EntryKind.PROJECT) =
        LibraryEntry("1-0000", NewEntry(kind, name, "SPOOL-8"), 1, 1, "").fileName()

    @Test
    fun aFileIsCalledWhatItWasCalledInTheApp() {
        assertEquals("Live set.loom8", named("Live set"))
        assertEquals("Live set.loom8", named("Live set.loom8"))
        assertEquals("v1.2 final.loom8", named("v1.2 final"))
        assertEquals("FM-1.bin", named("FM-1", EntryKind.FULL_BACKUP))
        assertEquals("SPOOL-8 backup.loom8", named(" SPOOL-8 backup ", EntryKind.BACKUP))
    }

    @Test
    fun everySystemTakesItsName() {
        assertEquals("A-B- -C- -D-.loom8", named("A/B: \"C\" <D>"))
        assertEquals("-..-etc.loom8", named("../../etc".replace("../..", "/..")))
        assertEquals("SPOOL-8.loom8", named(""))
        assertEquals("SPOOL-8.loom8", named(" ... "))
        assertEquals("a-b.loom8", named("a\nb"))
        assertEquals("曲 😀.loom8", named("曲 😀"))
        assertEquals("n".repeat(60) + ".loom8", named("n".repeat(500)))
        assertEquals("n".repeat(59) + ".loom8", named("n".repeat(59) + "😀"))
    }
}
