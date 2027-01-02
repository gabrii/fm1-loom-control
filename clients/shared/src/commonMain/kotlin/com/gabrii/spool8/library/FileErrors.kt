package com.gabrii.spool8.library

// What people are told when a file can't be kept, or can't come in, the same on every platform.

internal fun noRoom(cause: Throwable? = null) =
    LibraryException("There is no room left on this device. Free some space and try again. Nothing changed.", cause)

internal fun cannotSave(cause: Throwable? = null) = LibraryException("The file can't be saved on this device. Nothing changed.", cause)

internal fun cannotRead(cause: Throwable? = null) =
    LibraryException("What is saved on this device can't be read. Close SPOOL-8 and start it again.", cause)

internal fun cannotGive(cause: Throwable? = null) = LibraryException("The file couldn't be saved there. Try another place.", cause)

internal fun cannotTake(cause: Throwable? = null) =
    LibraryException("The file can't be read. If it's in the cloud, save it on this device first.", cause)

internal fun tooLarge() = LibraryException("The file is too large to be a backup of the FM-1. Choose another one.")

/** More than any backup has: a film chosen by mistake must not fill the memory. */
internal const val MOST_TAKEN = 128L * 1024 * 1024
