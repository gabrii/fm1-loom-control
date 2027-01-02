@file:OptIn(ExperimentalForeignApi::class)

package com.gabrii.spool8.library

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.posix.ENOENT
import platform.posix.errno
import platform.posix.rename
import platform.posix.unlink

/**
 * The app's files in Application Support: for what an app keeps for itself, as these are by numbers, two for each thing saved. The
 * Files app doesn't show it, so nothing in it is renamed or moved behind the app's back: what people want out of it goes through the
 * share sheet. It's meant to be on this iPhone only: see [keepOutOfBackups].
 */
internal class IosFileStore(private val folder: String = applicationSupport() + "/library") : FileStore {
    /** What was being written when the app was ended goes before anything else is done here. */
    private val isReady by lazy {
        makeFolder(folder)
        keepOutOfBackups(folder)
        list().filter { it.endsWith(UNFINISHED) }.forEach { unlink("$folder/$it") }
        true
    }

    override suspend fun names(): List<String> = onDisk(::cannotRead) { list().filterNot { it.endsWith(UNFINISHED) } }

    override suspend fun read(name: String): ByteArray? = onDisk(::cannotRead) { readFile("$folder/$name") }

    override suspend fun write(name: String, bytes: ByteArray) = onDisk(::cannotSave) {
        val unfinished = "$folder/$name$UNFINISHED"
        try {
            writeFile(unfinished, bytes)
            if (rename(unfinished, "$folder/$name") != 0) throw FileError("can't rename $unfinished", errno)
        } catch (e: FileError) {
            unlink(unfinished)
            throw e
        }
    }

    override suspend fun remove(name: String): Unit = onDisk(::cannotSave) {
        if (unlink("$folder/$name") != 0 && errno != ENOENT) throw FileError("can't remove $name", errno)
    }

    private fun list(): List<String> =
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(folder, null)?.map { it as String } ?: throw FileError("can't list $folder", 0)

    private suspend fun <T> onDisk(otherwise: (Throwable) -> LibraryException, block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            check(isReady)
            block()
        } catch (e: FileError) {
            throw e.told(otherwise)
        }
    }
}

private const val UNFINISHED = ".part"

private fun applicationSupport(): String =
    NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
