package com.gabrii.spool8.library

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.link.sha256Hex
import kotlin.js.Promise
import kotlin.random.Random
import kotlin.test.Test
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.promise
import kotlinx.coroutines.yield

@OptIn(DelicateCoroutinesApi::class)
class BrowserFilesTest {
    private val name = "test${Random.nextInt(1_000_000)}"

    private fun test(block: suspend () -> Unit): Promise<JsAny?> = GlobalScope.promise {
        try {
            block()
        } finally {
            deleteDb(name)
        }
        null
    }

    @Test
    fun store() = test { checkFileStore { BrowserFileStore(name) } }

    @Test
    fun aLargeFileLeavesThePageTimeForOthers() = test {
        val file = ByteArray(30 * 1024 * 1024)
        var turns = 0
        val others = GlobalScope.launch {
            while (true) {
                turns++
                yield()
            }
        }
        val js = file.toJsInPieces()
        val there = turns
        assertEquals(file.size, bytesInPiecesOf(js).size)
        others.cancel()
        assertTrue("$there and $turns turns", there >= 60 && turns >= 120)
    }

    @Test
    fun theBrowsersSumIsTheAppsOwn() = test {
        for (size in listOf(0, 1, 55, 64, 100_000)) {
            val bytes = ByteArray(size) { (it * 3).toByte() }
            assertEquals(sha256Hex(bytes), fileSum(bytes))
        }
    }

    @Test
    fun storageTakenAwayMeanwhileIsOpenedAgain() = test {
        val store = BrowserFileStore(name)
        store.write("one.json", byteArrayOf(1))
        deleteDb(name).result()
        assertEquals(emptyList<String>(), store.names())
        store.write("two.json", byteArrayOf(2))
        assertEquals(listOf("two.json"), store.names())
    }
}

private fun deleteDb(name: String): Promise<JsAny?> = js(
    """new Promise((done, failed) => {
        const asked = indexedDB.deleteDatabase(name);
        asked.onsuccess = () => done(null);
        asked.onerror = () => failed(asked.error);
    })""",
)
