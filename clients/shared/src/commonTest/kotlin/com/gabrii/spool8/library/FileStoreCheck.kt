package com.gabrii.spool8.library

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** What every platform's [FileStore] has to do. [open] opens the same one again, which is empty at first. */
internal suspend fun checkFileStore(open: () -> FileStore) {
    val store = open()
    assertEquals(emptyList<String>(), store.names())
    assertNull(store.read("one.json"))
    store.remove("one.json")

    val one = ByteArray(1000) { it.toByte() }
    store.write("one.json", one)
    store.write("none.bin", ByteArray(0))
    assertArrayEquals(one, store.read("one.json")!!)
    assertArrayEquals(ByteArray(0), store.read("none.bin")!!)
    store.write("one.json", byteArrayOf(-1, 0, 127, -128))
    assertArrayEquals(byteArrayOf(-1, 0, 127, -128), store.read("one.json")!!)
    assertEquals(setOf("one.json", "none.bin"), store.names().toSet())
    assertArrayEquals(byteArrayOf(-1, 0, 127, -128), open().read("one.json")!!)
    store.remove("one.json")
    store.remove("none.bin")
    assertEquals(emptyList<String>(), open().names())

    coroutineScope {
        repeat(20) { i -> launch { store.write("$i.json", ByteArray(5000) { i.toByte() }) } }
    }
    assertEquals((0 until 20).map { "$it.json" }.toSet(), store.names().toSet())
    for (i in 0 until 20) {
        assertTrue(store.read("$i.json")!!.let { it.size == 5000 && it.all { b -> b == i.toByte() } })
        store.remove("$i.json")
    }

    // A card's backup, through the library
    val library = FileLibrary(store, now = { 1_767_371_234_567L })
    val card = ByteArray(30 * 1024 * 1024) { (it * 31 + (it shr 12)).toByte() }
    val saved = library.add(NewEntry(EntryKind.BACKUP, "The card's", "SPOOL-8"), card)
    val again = FileLibrary(open(), now = { 0L })
    again.open()
    assertEquals(listOf(saved), again.entries.value)
    assertTrue(card.contentEquals(again.read(saved.id)))
    again.remove(saved.id)
    assertEquals(emptyList<String>(), store.names())
}
