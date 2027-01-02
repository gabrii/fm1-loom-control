@file:OptIn(ExperimentalForeignApi::class)

package com.gabrii.spool8.library

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.posix.ENOSPC
import platform.posix.chmod

class IosFilesTest {
    private val folder = NSTemporaryDirectory() + "library${Random.nextInt(1_000_000)}"

    @AfterTest
    fun clean() {
        NSFileManager.defaultManager.removeItemAtPath(folder, null)
    }

    @Test
    fun store() = runBlocking { checkFileStore { IosFileStore(folder) } }

    @Test
    fun whatWasNotFinishedIsNeverSeenAndGoes() = runBlocking {
        makeFolder(folder)
        writeFile("$folder/one.json.part", byteArrayOf(1))
        writeFile("$folder/one.json", byteArrayOf(2))
        assertEquals(listOf("one.json"), IosFileStore(folder).names())
        assertEquals(null, readFile("$folder/one.json.part"))
    }

    @Test
    fun theFolderStaysOutOfTheIPhonesBackupsAlsoWhenItIsMadeAnew() = runBlocking {
        makeFolder(folder)
        assertEquals(false, isLeftOut())
        for (start in 1..2) {
            IosFileStore(folder).write("one.json", byteArrayOf(1))
            assertEquals(true, isLeftOut())
            NSFileManager.defaultManager.removeItemAtPath(folder, null)
            makeFolder(folder)
            assertEquals(false, isLeftOut())
        }
    }

    private fun isLeftOut() =
        NSURL.fileURLWithPath(folder).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)?.get(NSURLIsExcludedFromBackupKey)

    @Test
    fun aWriteThatFailsLeavesWhatWasThere() = runBlocking {
        val store = IosFileStore(folder)
        store.write("one.json", byteArrayOf(1))
        chmod(folder, 0x140u) // (r-x------)
        assertEquals(cannotSave().message, assertFailsWith<LibraryException> { store.write("one.json", byteArrayOf(2)) }.message)
        chmod(folder, 0x1C0u) // (rwx------)
        assertArrayEquals(byteArrayOf(1), store.read("one.json")!!)
        assertEquals(listOf("one.json"), store.names())
    }

    @Test
    fun aFullDiskIsSaid() {
        assertEquals(noRoom().message, FileError("can't write", ENOSPC).told(::cannotSave).message)
    }

    @Test
    fun aFileChosenByMistakeIsNotRead() {
        makeFolder(folder)
        writeFile("$folder/film.mov", ByteArray(1001))
        assertFailsWith<LibraryException> { readFile("$folder/film.mov", most = 1000) }
        assertEquals(1001, readFile("$folder/film.mov", most = 1001)?.size)
    }
}
