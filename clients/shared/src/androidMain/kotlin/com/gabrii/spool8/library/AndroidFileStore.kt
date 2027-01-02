package com.gabrii.spool8.library

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.READ
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The app's files in a folder of their own, that no other app sees. Android's backup leaves it out, and so does its transfer to a new
 * phone: the app's backup_rules.xml and data_extraction_rules.xml name the folder.
 */
class AndroidFileStore internal constructor(private val folder: File) : FileStore {
    constructor(context: Context) : this(File(context.filesDir, "library"))

    /** What was being written when the app was ended goes before anything else is done here. */
    private val isReady by lazy {
        folder.mkdirs()
        folder.listFiles { file -> file.name.endsWith(UNFINISHED) }?.forEach { it.delete() }
        folder.isDirectory
    }

    private val written = AtomicInteger()

    override suspend fun names(): List<String> = onDisk(::cannotRead) {
        val names = folder.list() ?: throw IOException("$folder can't be listed")
        names.filterNot { it.endsWith(UNFINISHED) }
    }

    override suspend fun read(name: String): ByteArray? = onDisk(::cannotRead) {
        File(folder, name).takeIf { it.exists() }?.readBytes()
    }

    override suspend fun write(name: String, bytes: ByteArray) = onDisk(::cannotSave) {
        val unfinished = File(folder, "$name.${written.incrementAndGet()}$UNFINISHED")
        try {
            FileOutputStream(unfinished).use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(unfinished.toPath(), File(folder, name).toPath(), ATOMIC_MOVE)
        } catch (e: IOException) {
            unfinished.delete()
            throw e
        }
        syncFolder()
    }

    override suspend fun remove(name: String) = onDisk(::cannotSave) {
        Files.deleteIfExists(File(folder, name).toPath())
        syncFolder()
    }

    /** The new name too is on the disk before the FM-1 is written over, should the battery end then. */
    private fun syncFolder() {
        runCatching { FileChannel.open(folder.toPath(), READ).use { it.force(true) } }
    }

    private suspend fun <T> onDisk(otherwise: (Throwable) -> LibraryException, block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            if (!isReady) throw IOException("$folder can't be made")
            block()
        } catch (e: IOException) {
            throw if (e.isNoRoom()) noRoom(e) else otherwise(e)
        }
    }
}

private const val UNFINISHED = ".part"

/** (Java has no error of its own for it, and Android's ErrnoException isn't there on a computer) */
internal fun Throwable.isNoRoom(): Boolean =
    generateSequence(this) { it.cause }.any { "ENOSPC" in it.message.orEmpty() || "No space left" in it.message.orEmpty() }
