package com.gabrii.spool8.update.install

import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.inTurns
import com.gabrii.spool8.mirror.MirrorEdition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BegunInstallTest {
    private val store = MemoryStore()
    private val begun = BegunInstall("FM-1_16004800", MirrorEdition.SD_CARD, "0.48", 0xAD000, "ab".repeat(32))

    @Test
    fun itIsKeptWhenTheAppIsClosedUntilItIsDone() = inTurns {
        assertNull(BegunInstallFile(store).read())
        BegunInstallFile(store).write(begun)
        assertEquals(begun, BegunInstallFile(store).read())
        // (M-VAVE's own has no edition and no version)
        val mvaves = BegunInstall("FM-1_015", appEnd = 0x93000, sha256 = "cd".repeat(32))
        BegunInstallFile(store).write(mvaves)
        assertEquals(mvaves, BegunInstallFile(store).read())
        BegunInstallFile(store).write(null)
        assertNull(BegunInstallFile(store).read())
        assertEquals(emptySet(), store.files.keys)
    }

    @Test
    fun theLibraryDoesNotListIt() = inTurns {
        BegunInstallFile(store).write(begun)
        val library = FileLibrary(store, now = { 1_798_800_000_000 })
        library.open()
        assertEquals(emptyList(), library.entries.value)
        assertEquals(begun, BegunInstallFile(store).read())
    }

    @Test
    fun aDamagedOneIsNone() = inTurns {
        for (text in listOf("", "{", "{\"identity\":\"FM-1_10004800\"}", "[]")) {
            store.files["begun-install.json"] = text.encodeToByteArray()
            assertNull(BegunInstallFile(store).read(), text)
        }
    }
}
