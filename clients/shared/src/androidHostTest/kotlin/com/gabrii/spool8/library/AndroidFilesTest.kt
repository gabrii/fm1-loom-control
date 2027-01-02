package com.gabrii.spool8.library

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking

class AndroidFilesTest {
    private val folder: File = Files.createTempDirectory("library").toFile()

    @AfterTest
    fun clean() {
        folder.setWritable(true)
        folder.deleteRecursively()
    }

    @Test
    fun store() = runBlocking { checkFileStore { AndroidFileStore(File(folder, "library")) } }

    @Test
    fun whatWasNotFinishedIsNeverSeenAndGoes() = runBlocking {
        File(folder, "one.json.7.part").writeText("{")
        File(folder, "one.json").writeText("{}")
        assertEquals(listOf("one.json"), AndroidFileStore(folder).names())
        assertEquals(listOf("one.json"), folder.list()!!.toList())
    }

    @Test
    fun aWriteThatFailsLeavesWhatWasThere() = runBlocking {
        val store = AndroidFileStore(folder)
        store.write("one.json", byteArrayOf(1))
        folder.setWritable(false)
        assertEquals(cannotSave().message, assertFailsWith<LibraryException> { store.write("one.json", byteArrayOf(2)) }.message)
        folder.setWritable(true)
        assertArrayEquals(byteArrayOf(1), store.read("one.json")!!)
        assertEquals(listOf("one.json"), folder.list()!!.toList())
    }

    @Test
    fun aFullDiskIsSaid() {
        assertTrue(java.io.IOException("write failed: ENOSPC (No space left on device)").isNoRoom())
        assertTrue(java.io.IOException("/x.part", java.io.IOException("No space left on device")).isNoRoom())
        assertEquals(false, java.io.IOException("read-only file system").isNoRoom())
    }

    @Test
    fun androidsBackupHasProjectsAndThenTheNewestBackupsThatFit() {
        val mb = 1024L * 1024
        fun entry(stamp: Int, ending: String, size: Long) = mapOf("$stamp-00aa.json" to 300L, "$stamp-00aa$ending" to size)
        val all = entry(1, ".project.loom8", 9000) + entry(2, ".backup.loom8", mb) + entry(3, ".full.bin", mb) +
            entry(4, ".backup.loom8", 30 * mb) + entry(5, ".project.loom8", 9000) +
            mapOf("6-00aa.json" to 300L, "7-00aa.full.bin" to mb, "8-00aa.full.bin.1.part" to mb, "other.bin" to 5L)
        fun chosen(room: Long) = filesForBackup(all, room).filter { it.endsWith(".json") }.map { it.substringBefore('-').toInt() }
        assertEquals(listOf(5, 1, 3, 2), chosen(24 * mb))
        assertEquals(listOf(5, 1, 4, 3, 2), chosen(50 * mb))
        assertEquals(listOf(5, 1, 3), chosen(2 * mb))
        assertEquals(listOf(5), chosen(15_000))
        assertEquals(emptyList<Int>(), chosen(0))
        assertEquals(setOf("5-00aa.json", "5-00aa.project.loom8"), filesForBackup(all, 15_000).toSet())
    }

    @Test
    fun aChosenFileIsReadWholeWhateverSizeItSaysItHas() {
        val bytes = ByteArray(200_000) { it.toByte() }
        for (told in listOf(0L, -1L, 1L, 199_999L, 200_000L, 250_000L)) {
            assertArrayEquals(bytes, Slow(bytes).readAtMost(300_000, told))
        }
        assertArrayEquals(bytes, Slow(bytes).readAtMost(200_000, 0))
        assertArrayEquals(ByteArray(0), Slow(ByteArray(0)).readAtMost(200_000, 0))
        assertFailsWith<LibraryException> { Slow(bytes).readAtMost(199_999, 0) }
        assertFailsWith<LibraryException> { Slow(bytes).readAtMost(199_999, 200_000) }
    }

    /** Gives a little at a time, as a file from the cloud comes. */
    private class Slow(bytes: ByteArray) : InputStream() {
        private val all = ByteArrayInputStream(bytes)
        override fun read() = all.read()
        override fun read(b: ByteArray, off: Int, len: Int) = all.read(b, off, minOf(len, 7000))
    }
}
