@file:OptIn(ExperimentalForeignApi::class)

package com.gabrii.spool8.library

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.posix.ENOENT
import platform.posix.ENOSPC
import platform.posix.EDQUOT
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.errno
import platform.posix.fsync
import platform.posix.lseek
import platform.posix.open
import platform.posix.read
import platform.posix.write

// Files by their path. What fails is a FileError.

internal class FileError(what: String, val number: Int) : Exception("$what: error $number") {
    fun told(otherwise: (Throwable) -> LibraryException): LibraryException =
        if (number == ENOSPC || number == EDQUOT) noRoom(this) else otherwise(this)
}

internal fun makeFolder(path: String) {
    if (!NSFileManager.defaultManager.createDirectoryAtPath(path, true, null, null)) throw FileError("no folder at $path", 0)
}

/**
 * Asks iOS to leave the folder at [path] out of the iPhone's backups, in iCloud and on a computer. Apple doesn't promise that it
 * does. A folder that is made anew has to be marked again.
 */
internal fun keepOutOfBackups(path: String) {
    NSURL.fileURLWithPath(path, isDirectory = true).setResourceValue(NSNumber(bool = true), NSURLIsExcludedFromBackupKey, null)
}

/** On the disk when it returns. */
internal fun writeFile(path: String, bytes: ByteArray) {
    val file = open(path, O_WRONLY or O_CREAT or O_TRUNC, 0x180) // (rw-------)
    if (file < 0) throw FileError("can't open $path", errno)
    try {
        var at = 0
        while (at < bytes.size) {
            val n = bytes.usePinned { write(file, it.addressOf(at), (bytes.size - at).convert()) }
            if (n < 0) throw FileError("can't write $path", errno)
            at += n.toInt()
        }
        if (fsync(file) != 0) throw FileError("can't write $path", errno)
    } finally {
        close(file)
    }
}

/** Null when there is none. */
internal fun readFile(path: String, most: Long = Int.MAX_VALUE.toLong()): ByteArray? {
    val file = open(path, O_RDONLY)
    if (file < 0) return if (errno == ENOENT) null else throw FileError("can't open $path", errno)
    try {
        val size = lseek(file, 0, SEEK_END)
        if (size > most) throw tooLarge()
        lseek(file, 0, SEEK_SET)
        val bytes = ByteArray(size.toInt())
        var at = 0
        while (at < bytes.size) {
            val n = bytes.usePinned { read(file, it.addressOf(at), (bytes.size - at).convert()) }
            if (n <= 0) throw FileError("can't read $path", errno)
            at += n.toInt()
        }
        return bytes
    } finally {
        close(file)
    }
}
