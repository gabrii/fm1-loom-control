package com.gabrii.spool8.net

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.asyncTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What every platform's fetcher does the same, on HTTP that is only here. */
class HttpFetcherTest {
    private class Said(
        override val status: Int = 200,
        override val length: Long? = null,
        private val then: suspend () -> ByteArray? = { null },
        vararg pieces: Int,
    ) : HttpAnswer {
        private val left = ArrayDeque(pieces.toList())
        var closed = 0
        override suspend fun next(): ByteArray? = left.removeFirstOrNull()?.let { n -> ByteArray(n) { n.toByte() } } ?: then()
        override fun close() {
            closed++
        }
    }

    private fun fetcher(said: HttpAnswer, limits: FetchLimits = FetchLimits(), here: Boolean = false) =
        HttpFetcher({ _, _ -> said }, limits, here)

    private suspend fun refusal(said: HttpAnswer, limits: FetchLimits = FetchLimits()): FetchException =
        assertFailsWith<FetchException> { fetcher(said, limits).get(URL) }

    @Test
    fun aFileComesWholeAndItsPartsAreTold() = asyncTest {
        val said = Said(length = 6, pieces = intArrayOf(1, 2, 3))
        val told = ArrayList<Long>()
        assertEquals(listOf(1, 2, 2, 3, 3, 3), fetcher(said).get(URL) { told += it }.map { it.toInt() })
        assertEquals(listOf(1L, 3L, 6L), told)
        assertEquals(1, said.closed)
        assertEquals("nothing in it", 0, fetcher(Said(length = 0)).get(URL).size)
    }

    @Test
    fun onlyHttpsIsAsked() = asyncTest {
        for (url in listOf("http://gabrii.com/a", "http://localhost/a", "file:///etc/passwd", "HTTP://x/", "//gabrii.com/a", "a", "")) {
            val e = assertFailsWith<FetchException>(url) { HttpFetcher({ _, _ -> error("asked") }, FetchLimits(), false).get(url) }
            assertEquals(url, "The app only fetches files over https.", e.message)
        }
        for (url in listOf("http://localhost:8018/a", "http://127.0.0.1/a")) assertEquals(1, fetcher(Said(pieces = intArrayOf(1)), here = true).get(url).size)
        for (url in listOf("http://localhost.example.com/a", "http://127.0.0.1@example.com/a", "http://192.168.1.2/a")) {
            assertFailsWith<FetchException>(url) { fetcher(Said(), here = true).get(url) }
        }
    }

    @Test
    fun whatTheServerDoesntGiveIsSaidInWords() = asyncTest {
        for ((status, said) in listOf(
            404 to "The site doesn't have this file (404).", 503 to "The site has a problem just now (503). Try again later.",
            301 to "The site didn't give this file (301).", 204 to "The site didn't give this file (204).",
        )) {
            val answer = Said(status, pieces = intArrayOf(5))
            val e = refusal(answer)
            assertEquals(status, e.status)
            assertEquals(said, e.message)
            assertEquals(1, answer.closed)
        }
        val offline = assertFailsWith<FetchException> { HttpFetcher({ _, _ -> error("no route") }, FetchLimits(), false).get(URL) }
        assertEquals("The site can't be reached. Check that this device is online.", offline.message)
        assertEquals(null, offline.status)
    }

    @Test
    fun aFileThatIsTooLongOrCutOffIsRefused() = asyncTest {
        val small = FetchLimits(bytes = 10)
        assertEquals("The site sent more than this file can be.", refusal(Said(length = 11), small).message)
        val endless = Said(then = { ByteArray(4) })
        assertEquals("The site sent more than this file can be.", refusal(endless, small).message)
        assertEquals(1, endless.closed)
        assertEquals("The download broke off. Try again.", refusal(Said(length = 7, pieces = intArrayOf(1, 2, 3))).message)
        assertEquals("The download broke off. Try again.", refusal(Said(pieces = intArrayOf(3), then = { error("reset") })).message)
    }

    @Test
    fun aServerThatWaitsTooLongIsLeft() = asyncTest {
        val slow = "The site took too long to answer. Try again."
        val stuck = Said(pieces = intArrayOf(1), then = { awaitCancellation() })
        assertEquals(slow, refusal(stuck, FetchLimits(waitMs = 30)).message)
        assertEquals(1, stuck.closed)
        val never = HttpFetcher({ _, _ -> awaitCancellation() }, FetchLimits(waitMs = 30), false)
        assertEquals(slow, assertFailsWith<FetchException> { never.get(URL) }.message)
        val drips = Said(then = { delay(10.milliseconds); ByteArray(1) })
        assertEquals(slow, refusal(drips, FetchLimits(waitMs = 1_000, wholeMs = 80)).message)
        assertEquals(1, drips.closed)
    }

    @Test
    fun aDownloadThatIsCancelledIsClosedAndNoError() = asyncTest {
        val reading = CompletableDeferred<Unit>()
        val said = Said(then = { reading.complete(Unit); awaitCancellation() })
        var ended: Throwable? = null
        val job = launch { runCatching { fetcher(said).get(URL) }.onFailure { ended = it } }
        reading.await()
        job.cancelAndJoin()
        assertEquals(1, said.closed)
        assertTrue("$ended", ended is kotlinx.coroutines.CancellationException)
        // (the caller's own time limit is the caller's)
        val other = Said(then = { awaitCancellation() })
        assertEquals(null, withTimeoutOrNull(30.milliseconds) { fetcher(other).get(URL) })
        assertEquals(1, other.closed)
    }

    @Test
    fun whatTheCallerThrowsEndsTheDownload() = asyncTest {
        val said = Said(then = { ByteArray(1) })
        assertEquals("enough", assertFailsWith<IllegalStateException> { fetcher(said).get(URL) { if (it > 3) error("enough") } }.message)
        assertEquals(1, said.closed)
    }

    private companion object {
        const val URL = "https://site.test/a"
    }
}
