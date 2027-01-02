package com.gabrii.spool8.library

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.MirrorEdition
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

class FileLibraryTest {
    private val store = MemoryStore()
    private var clock = 1_767_371_234_567L

    private fun library(files: FileStore = store) = FileLibrary(files, now = { clock }, sum = { sha256Hex(it) })

    private fun project(name: String) = NewEntry(EntryKind.PROJECT, name, "SPOOL-8", "0.19.0", MirrorEdition.STANDARD, listOf("124 BPM"))
    private fun backup(name: String) = NewEntry(EntryKind.BACKUP, name, "SPOOL-8", savedBefore = "SPOOL-8 0.20.0")
    private fun bytes(seed: Int, size: Int = 300) = ByteArray(size) { (it * 7 + seed).toByte() }

    private val FileLibrary.names get() = entries.value.map { it.what.name }

    @Test
    fun whatIsSavedIsThereTheNextTimeAndTheNewestIsFirst() = inTurns {
        val library = library()
        val first = library.add(project("One"), bytes(1))
        clock += 1000
        val second = library.add(backup("Two"), bytes(2))
        clock += 1000
        val third = library.add(NewEntry(EntryKind.FULL_BACKUP, "Three", "M-VAVE"), bytes(3))
        assertEquals(listOf(third, second, first), library.entries.value)
        assertEquals(LibraryEntry(first.id, project("One"), clock - 2000, 300, sha256Hex(bytes(1))), first)

        val again = library()
        again.open()
        assertEquals(listOf(third, second, first), again.entries.value)
        assertArrayEquals(bytes(2), again.read(second.id))
    }

    @Test
    fun anyNameStaysAsItIs() = inTurns {
        val names = listOf("Live / set: \"2\" \\ <3>", "  two  spaces ", "😀 água 曲", "a\nb", "", "../../x.loom8", "n".repeat(5000))
        val library = library()
        val ids = names.map { library.add(project(it), bytes(1)).id }
        library.rename(ids[0], names[2])
        library.rename(ids[2], names[0])
        val again = library()
        again.open()
        assertEquals(names.toSet(), again.names.toSet())
        assertEquals(names[2], again.entries.value.single { it.id == ids[0] }.what.name)
        assertTrue(store.files.keys.all { Regex("""[0-9a-z.\-]+""").matches(it) })
    }

    @Test
    fun theListsNeedOnlySmallFiles() = inTurns {
        val library = library()
        repeat(20) { library.add(backup("Backup $it"), bytes(it, 1 shl 20)) }
        store.bytesRead = 0
        library().open()
        assertTrue("${store.bytesRead} bytes read", store.bytesRead in 1..20_000)
    }

    @Test
    fun aFileWithoutAnEntryIsListedAndGetsOne() = inTurns {
        for (kind in EntryKind.entries) {
            val store = MemoryStore()
            val saved = library(store).add(NewEntry(kind, "Mine", "SPOOL-8"), bytes(1))
            store.files.remove(saved.id + ENTRY_ENDING)
            val found = library(store).also { it.open() }
            val entry = found.entries.value.single()
            assertEquals(listOf(saved.id, kind, saved.savedAt, saved.size, saved.sha256), listOf(entry.id, entry.what.kind, entry.savedAt, entry.size, entry.sha256))
            assertArrayEquals(bytes(1), found.read(entry.id))
            found.rename(entry.id, "Mine again")
            val again = library(store).also { it.open() }
            assertEquals(listOf("Mine again"), again.names)
        }
    }

    @Test
    fun anEntryWithoutItsFileIsNotListedAndStays() = inTurns {
        val saved = library().add(project("One"), bytes(1))
        val file = store.files.keys.single { it.endsWith(".loom8") }
        val there = store.files.remove(file)!!
        val library = library().also { it.open() }
        assertEquals(emptyList<String>(), library.names)
        assertFailsWith<LibraryException> { library.read(saved.id) }
        store.files[file] = there
        library.open()
        assertEquals(listOf(saved), library.entries.value)
    }

    @Test
    fun anEntryCutOffAnywhereLosesNoFile() = inTurns {
        val saved = library().add(project("One"), bytes(1))
        library().add(project("Two"), bytes(2))
        val name = saved.id + ENTRY_ENDING
        val whole = store.files.getValue(name)
        for (length in 0 until whole.size) {
            store.files[name] = whole.copyOf(length)
            val library = library().also { it.open() }
            assertEquals(2, library.entries.value.size)
            assertArrayEquals(bytes(1), library.read(saved.id))
            assertTrue("Two" in library.names)
        }
        store.files[name] = ByteArray(whole.size) // (what a disk may have of a file that it lost)
        assertEquals(2, library().also { it.open() }.entries.value.size)
    }

    @Test
    fun anEntryThatCannotBeReadNowIsNotWrittenOver() = inTurns {
        val saved = library().add(project("One"), bytes(1))
        store.unreadable += saved.id + ENTRY_ENDING
        assertEquals(listOf("Recovered project"), library().also { it.open() }.names)
        store.unreadable += store.files.keys
        val library = library().also { it.open() }
        assertEquals(emptyList<String>(), library.names)
        store.unreadable.clear()
        library.open()
        assertEquals(listOf(saved), library.entries.value)
    }

    @Test
    fun anEntryOfANewerAppIsRead() = inTurns {
        val saved = library().add(project("One"), bytes(1))
        val name = saved.id + ENTRY_ENDING
        store.files[name] = store.files.getValue(name).decodeToString()
            .replace("\"STANDARD\"", "\"POCKET\",\"color\":{\"r\":1}").encodeToByteArray()
        assertEquals(saved.copy(what = saved.what.copy(edition = null)), library().also { it.open() }.entries.value.single())
    }

    @Test
    fun filesThatAreNotTheLibrarysAreLeftAlone() = inTurns {
        val others = listOf("firmware.bin", "a.full.bin", "notes.json", "1-00.project.loom8", ".hidden", "123-00aa.txt", "99999999999999999999-00aa.full.bin")
        for (name in others) store.files[name] = bytes(9)
        val library = library().also { it.open() }
        assertEquals(emptyList<LibraryEntry>(), library.entries.value)
        library.remove(library.add(project("One"), bytes(1)).id)
        assertEquals(others, store.files.keys.toList())
    }

    @Test
    fun aDamagedFileIsSaidAndStaysInTheList() = inTurns {
        val library = library()
        val saved = library.add(backup("One"), bytes(1))
        val name = store.files.keys.single { it.endsWith(".loom8") }
        for (damaged in listOf(bytes(1).also { it[200] = 0 }, bytes(1).copyOf(299), ByteArray(0))) {
            store.files[name] = damaged
            val error = assertFailsWith<LibraryException> { library.read(saved.id) }
            assertEquals("\"One\" is damaged and can't be used.", error.message)
        }
        assertEquals(listOf("One"), library.names)
    }

    @Test
    fun aFileThatIsGoneLeavesTheList() = inTurns {
        val library = library()
        val saved = library.add(backup("One"), bytes(1))
        store.files.clear()
        assertEquals("\"One\" isn't on this device any more.", assertFailsWith<LibraryException> { library.read(saved.id) }.message)
        assertEquals(emptyList<String>(), library.names)
        assertFailsWith<LibraryException> { library.rename(saved.id, "Two") }
        library.remove(saved.id)
    }

    /** What was there stays whole and listed, and what was asked for is done or it isn't. */
    @Test
    fun aFailureAtAnyChangeLosesNothing() = inTurns {
        val asked: List<Pair<String, suspend (FileLibrary, String) -> Unit>> = listOf(
            "add" to { library, _ -> library.add(project("New"), bytes(9)) },
            "rename" to { library, id -> library.rename(id, "New") },
            "remove" to { library, id -> library.remove(id) },
        )
        for ((what, ask) in asked) for (at in 0..3) for (ends in listOf(false, true)) {
            val store = MemoryStore()
            val before = library(store)
            val old = before.add(project("Old"), bytes(1))
            clock++
            val other = before.add(backup("Other"), bytes(2))
            clock++

            val broken = MemoryStore(store.files)
            broken.failsAfter = at
            broken.endsThere = ends
            val library = library(broken)
            library.open()
            val result = runCatching { ask(library, old.id) }
            val case = "$what, change $at fails, ends: $ends"
            result.exceptionOrNull()?.let { assertEquals(case, noRoom().message, it.message) }
            val shown = library.entries.value

            val after = library(store).also { it.open() }
            if (!ends) assertEquals("$case: what is listed is what is there", shown, after.entries.value)
            assertArrayEquals(bytes(2), after.read(other.id))
            val isDone = when (what) {
                "add" -> "New" in after.names
                "rename" -> "New" in after.names && "Old" !in after.names
                else -> "Old" !in after.names
            }
            if (what != "remove") assertArrayEquals(bytes(1), after.read(old.id))
            if (!isDone) assertEquals(case, listOf(other, old), after.entries.value)
            assertEquals("$case: it says so", isDone, result.isSuccess)
            for (entry in after.entries.value) after.read(entry.id)
        }
    }

    @Test
    fun manyChangesAtOnceAreAllMade() = inTurns {
        val library = library()
        val kept = (0 until 30).map { library.add(project("$it"), bytes(it)) }
        (0 until 30).flatMap { i ->
            listOf(
                launch { library.add(backup("New $i"), bytes(100 + i)) },
                launch { library.rename(kept[i].id, "Renamed") },
                launch { library.rename(kept[i].id, "Renamed $i") },
                launch { if (i % 3 == 0) library.remove(kept[i].id) },
                launch { runCatching { library.read(kept[i].id) } },
            )
        }.joinAll()
        val names = (0 until 30).map { "New $it" } + (0 until 30).filter { it % 3 != 0 }.map { "Renamed $it" }
        assertEquals(names.toSet(), library.names.toSet())
        assertEquals(50, library.entries.value.size)
        assertEquals(50, library.entries.value.map { it.id }.toSet().size)
        assertEquals(100, store.files.size)
        val again = library().also { it.open() }
        assertEquals(library.entries.value, again.entries.value)
        for (entry in again.entries.value) again.read(entry.id)
    }

    @Test
    fun theFirstOnesAtOnceOpenItOnce() = inTurns {
        library().add(project("Old"), bytes(1))
        val library = library()
        (1..5).map { launch { library.add(project("$it"), bytes(it)) } }.joinAll()
        assertEquals(listOf("5", "4", "3", "2", "1", "Old"), library.names)
    }

    @Test
    fun whatHasBegunIsFinishedWithoutWhoeverAskedForIt() = inTurns {
        for (turns in 0..12) {
            val store = MemoryStore()
            val library = library(store).also { it.open() }
            val asking = launch { library.add(project("One"), bytes(1)) }
            repeat(turns) { yield() }
            asking.cancel()
            asking.join()
            assertEquals(library.entries.value, library(store).also { it.open() }.entries.value)
            assertEquals(library.names.size * 2, store.files.size)
        }
    }

    @Test
    fun twoWindowsOfABrowserWriteBesideEachOther() = inTurns {
        val one = library().also { it.open() }
        val two = library().also { it.open() }
        listOf(launch { one.add(project("One"), bytes(1)) }, launch { two.add(project("Two"), bytes(2)) }).joinAll()
        assertEquals(listOf("One"), one.names)
        one.open()
        assertEquals(setOf("One", "Two"), one.names.toSet())
        one.remove(one.entries.value.single { it.what.name == "Two" }.id)
        assertFailsWith<LibraryException> { two.read(two.entries.value.single().id) }
        assertEquals(emptyList<String>(), two.names)
    }

    @Test
    fun theDevicesClockSetBackDoesNotMixThemUp() = inTurns {
        val library = library()
        library.add(project("Today"), bytes(1))
        clock -= 86_400_000
        library.add(project("Yesterday 1"), bytes(2))
        library.add(project("Yesterday 2"), bytes(3))
        assertEquals(listOf("Today", "Yesterday 2", "Yesterday 1"), library.names)
        assertEquals(library.entries.value, library().also { it.open() }.entries.value)
    }

    @Test
    fun aStoreThatFailsInItsOwnWordsIsSaidInPlainOnes() = inTurns {
        val failing = object : FileStore {
            override suspend fun names(): List<String> = error("EIO 5")
            override suspend fun read(name: String): ByteArray? = null
            override suspend fun write(name: String, bytes: ByteArray) = Unit
            override suspend fun remove(name: String) = Unit
        }
        val library = library(failing)
        val error = assertFailsWith<LibraryException> { library.open() }
        assertEquals(cannotRead().message, error.message)
        assertEquals("EIO 5", generateSequence<Throwable>(error) { it.cause }.last().message)
        assertFailsWith<LibraryException> { library.add(project("One"), bytes(1)) }
        assertNull(library.entries.value.firstOrNull())
    }
}
