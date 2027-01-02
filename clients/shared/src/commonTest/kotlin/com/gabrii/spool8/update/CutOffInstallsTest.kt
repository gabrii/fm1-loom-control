package com.gabrii.spool8.update

import com.gabrii.spool8.AsyncTest
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.asyncTest
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.mirror.MirrorEdition.SD_CARD
import com.gabrii.spool8.mirror.MirrorEdition.STANDARD
import com.gabrii.spool8.update.install.BegunInstall
import com.gabrii.spool8.update.install.BegunInstallFile
import kotlin.test.Test

class CutOffInstallsTest {
    private val release = ReleaseSite().offer("0.49" to 49).single()
    private val store = MemoryStore()
    private val installs = CutOffInstalls(store)
    private val note = BegunInstallFile(store)

    private suspend fun begin(edition: MirrorEdition) = installs.of(CutOffInstall(edition, release, SoundsPlan.NONE))
        .write(BegunInstall(if (edition == SD_CARD) "FM-1_16004900" else "FM-1_10004900", edition, "0.49", 0x97000, "0"))

    /** The FM-1 was seen to run it: the installer, which has a note of its own, doesn't hear of that. */
    @Test
    fun anInstallThatIsForgottenIsForgottenByTheInstallerToo(): AsyncTest = asyncTest {
        begin(STANDARD)
        assertEquals(STANDARD, note.read()?.edition)
        installs.remove(STANDARD)
        assertNull(note.read())
        assertEquals(emptySet<String>(), store.files.keys.toSet())
    }

    /** That one is of the FM-1 that was last given an install. */
    @Test
    fun butNotTheOtherEditions(): AsyncTest = asyncTest {
        begin(STANDARD)
        begin(SD_CARD)
        installs.remove(STANDARD)
        assertEquals(SD_CARD, note.read()?.edition)
        assertEquals(listOf(SD_CARD), CutOffInstalls(store).all().map { it.edition })
        installs.remove(SD_CARD)
        assertEquals(emptySet<String>(), store.files.keys.toSet())
    }
}
