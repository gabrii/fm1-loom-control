package com.gabrii.spool8.library

import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * The [Library] on a platform's [FileStore]. Everything in it is two files: itself, and a small one with its entry, which is all
 * that the lists need. No file lists them all: broken, it would take every other down with it, and two windows of a browser would
 * write over each other's.
 *
 * The entry is written first. So a file alone is one whose entry was lost, never one that wasn't finished: it's listed as what its
 * name tells, and gets a new entry. An entry alone isn't listed.
 */
class FileLibrary(
    private val files: FileStore,
    /** Milliseconds since 1970. */
    private val now: () -> Long,
    /** A file's SHA-256, as [com.gabrii.spool8.link.sha256Hex] has it. */
    private val sum: suspend (ByteArray) -> String = { fileSum(it) },
) : Library {
    private val list = MutableStateFlow<List<LibraryEntry>>(emptyList())
    override val entries: StateFlow<List<LibraryEntry>> = list.asStateFlow()

    /** One change after the other, in the order they were asked for. */
    private val changes = Mutex()
    private var isOpen = false
    private var lastStamp = 0L

    /** Reads what is there, for [entries]. Once more, and it finds what another window of the browser saved meanwhile. */
    suspend fun open() = change {
        isOpen = false
        load()
    }

    override suspend fun add(what: NewEntry, file: ByteArray): LibraryEntry {
        val sha256 = sum(file)
        return change {
            load()
            val savedAt = now()
            lastStamp = maxOf(savedAt, lastStamp + 1) // (two at once, or the device's clock set back)
            val id = "$lastStamp-${Random.nextInt(0x10000).toString(16).padStart(4, '0')}"
            val entry = LibraryEntry(id, what, savedAt, file.size.toLong(), sha256)
            files.write(entry.entryFile, entry.written())
            try {
                files.write(entry.dataFile, file)
            } catch (e: Throwable) {
                runCatching { files.remove(entry.entryFile) }
                throw e
            }
            show(list.value + entry)
            entry
        }
    }

    override suspend fun read(id: String): ByteArray {
        val entry = change {
            load()
            entry(id)
        }
        val file = plainly(::cannotRead) { files.read(entry.dataFile) }
        if (file == null) {
            change { show(list.value.filter { it.id != id }) }
            throw LibraryException("\"${entry.what.name}\" isn't on this device any more.")
        }
        if (file.size.toLong() != entry.size || sum(file) != entry.sha256) {
            throw LibraryException("\"${entry.what.name}\" is damaged and can't be used.")
        }
        return file
    }

    override suspend fun rename(id: String, name: String) = change {
        load()
        val old = entry(id)
        val new = old.copy(what = old.what.copy(name = name))
        files.write(new.entryFile, new.written())
        show(list.value - old + new)
    }

    /** Nothing when it's gone already. */
    override suspend fun remove(id: String): Unit = change {
        load()
        val entry = list.value.firstOrNull { it.id == id } ?: return@change
        // (the other way around, one broken off would be a file alone, and listed again)
        files.remove(entry.dataFile)
        show(list.value - entry)
        runCatching { files.remove(entry.entryFile) }
    }

    private fun entry(id: String): LibraryEntry =
        list.value.firstOrNull { it.id == id } ?: throw LibraryException("It isn't on this device any more.")

    private suspend fun load() {
        if (isOpen) return
        val names = plainly(::cannotRead) { files.names() }
        val found = names.mapNotNull { name ->
            val kind = EntryKind.entries.firstOrNull { name.endsWith(it.ending) }
            val id = libraryId(name)
            if (kind == null || id == null) null else entryOf(id, kind)
        }
        lastStamp = names.mapNotNull { name -> libraryId(name)?.let(::stampOf) }.maxOrNull() ?: 0L
        show(found)
        isOpen = true
    }

    /** The entry of a file that is there. Null when the file can't be read now: it stays where it is. */
    private suspend fun entryOf(id: String, kind: EntryKind): LibraryEntry? {
        val written = runCatching { files.read(id + ENTRY_ENDING) }
        written.getOrNull()?.let(::entryIn)?.takeIf { it.id == id && it.what.kind == kind }?.let { return it }
        return runCatching {
            val file = files.read(id + kind.ending) ?: return null
            val name = if (kind == EntryKind.PROJECT) "Recovered project" else "Recovered backup"
            val entry = LibraryEntry(id, NewEntry(kind, name, firmware = ""), stampOf(id), file.size.toLong(), sum(file))
            // (one that only can't be read now may be fine the next time)
            if (written.isSuccess) runCatching { files.write(entry.entryFile, entry.written()) }
            entry
        }.getOrNull()
    }

    private fun show(entries: List<LibraryEntry>) {
        list.value = entries.sortedWith(compareByDescending<LibraryEntry> { it.savedAt }.thenByDescending { stampOf(it.id) })
    }

    /** What has begun is finished, also when whoever asked for it is gone. */
    private suspend fun <T> change(block: suspend () -> T): T =
        changes.withLock { withContext(NonCancellable) { plainly(::cannotSave, block) } }

    private suspend fun <T> plainly(said: (Throwable) -> LibraryException, block: suspend () -> T): T = try {
        block()
    } catch (e: LibraryException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) { // (the browser's own errors are no Exceptions)
        throw said(e)
    }
}

private val JSON = Json {
    // (a newer app wrote it)
    ignoreUnknownKeys = true
    coerceInputValues = true
}

private fun LibraryEntry.written(): ByteArray = JSON.encodeToString(this).encodeToByteArray()

/** Null for one that was cut off, or isn't one. */
private fun entryIn(file: ByteArray): LibraryEntry? = try {
    JSON.decodeFromString<LibraryEntry>(file.decodeToString())
} catch (_: IllegalArgumentException) { // (a SerializationException is one)
    null
}

private val LibraryEntry.entryFile: String get() = id + ENTRY_ENDING
private val LibraryEntry.dataFile: String get() = id + what.kind.ending

// The names of an entry's two files: "1767371234567-04af.json", and "1767371234567-04af.project.loom8" for the project itself.
internal const val ENTRY_ENDING = ".json"
internal val EntryKind.ending: String
    get() = when (this) {
        EntryKind.BACKUP -> ".backup.loom8"
        EntryKind.FULL_BACKUP -> ".full.bin"
        EntryKind.PROJECT -> ".project.loom8"
    }

private val ID = Regex("""\d{1,18}-[0-9a-f]{4}""")

/** Null for a file that isn't the library's. */
internal fun libraryId(fileName: String): String? = fileName.substringBefore('.').takeIf(ID::matches)

/** When [id] was given, which is when it was saved, or right after the one before. */
internal fun stampOf(id: String): Long = id.substringBefore('-').toLong()
