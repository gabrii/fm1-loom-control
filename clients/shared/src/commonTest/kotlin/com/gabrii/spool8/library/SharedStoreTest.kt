package com.gabrii.spool8.library

import com.gabrii.spool8.AsyncTest
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.asyncTest
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.KeptCores
import com.gabrii.spool8.update.CutOffInstalls
import com.gabrii.spool8.update.HostedFile
import com.gabrii.spool8.update.ReleaseFeed
import kotlin.test.Test

/** The app has one [FileStore] for all that it keeps: each finds its own files in it, and leaves the others'. */
class SharedStoreTest {
    private val store = MemoryStore()
    private val library = FileLibrary(store, now = { 1_767_371_234_567 }, sum = { sha256Hex(it) })
    private val cores = KeptCores(store)

    private fun core(n: Int) = ByteArray(40) { (n + it).toByte() }
    private fun hosted(n: Int) = HostedFile("0.$n/spool-8-$n-pages.wasm", 40, sha256Hex(core(n)))

    @Test
    fun eachLeavesWhatTheOthersKeep(): AsyncTest = asyncTest {
        store.files[ReleaseFeed.KEPT_FILE] = byteArrayOf(1)
        store.files[CutOffInstalls.FILE] = byteArrayOf(2)
        cores.write(hosted(40), core(40))
        val others = store.files.keys.toSet()

        library.open()
        assertEquals(emptyList<LibraryEntry>(), library.entries.value)
        val entry = library.add(NewEntry(EntryKind.PROJECT, "Song", "SPOOL-8", "0.49"), ByteArray(100))
        assertTrue(store.files.keys.containsAll(others))

        for (n in 41..50) cores.write(hosted(n), core(n))
        assertEquals("the last ones of its own", KeptCores.MOST, store.files.keys.count { it.startsWith("mirror-core-") })
        assertTrue(store.files.keys.containsAll(setOf(ReleaseFeed.KEPT_FILE, CutOffInstalls.FILE)))
        assertEquals(100, library.read(entry.id).size)
        library.remove(entry.id)
        assertEquals(KeptCores.MOST + 2, store.files.size)
        assertTrue(cores.read(hosted(50)).contentEquals(core(50)))
    }
}
