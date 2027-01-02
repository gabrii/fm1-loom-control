package com.gabrii.spool8.net

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.asyncTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.browser.window
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

/** The browser's fetch, from the server that the tests come from, and with its answers made here. */
class BrowserFetcherTest {
    private val here = window.location.origin
    private val fetcher = BrowserFetcher()

    @AfterTest
    fun back() = giveBack()

    @Test
    fun aFileOfThisServerAndOneItDoesntHave() = asyncTest {
        val told = ArrayList<Long>()
        val page = fetcher.get("$here/context.html") { told += it }
        assertTrue("<html" in page.decodeToString().lowercase())
        assertEquals(page.size.toLong(), told.last())
        assertEquals(404, assertFailsWith<FetchException> { fetcher.get("$here/nothing-here") }.status)
        assertEquals(
            "The site can't be reached. Check that this device is online.",
            assertFailsWith<FetchException> { fetcher.get("http://127.0.0.1:1/a") }.message,
        )
    }

    @Test
    fun nothingGoesWithTheQuestion() = asyncTest {
        answerWith("new Response('ab')")
        assertEquals("ab", fetcher.get("$here/a").decodeToString())
        assertEquals("omit no-referrer no-store", asked())
    }

    @Test
    fun aFileThatBreaksOffOrIsTooLong() = asyncTest {
        answerWith("new Response(new ReadableStream({ pull(c) { if (!this.n) { this.n = 1; c.enqueue(new Uint8Array(3)); } else c.error(new TypeError('network error')); } }))")
        assertEquals("The download broke off. Try again.", assertFailsWith<FetchException> { fetcher.get("$here/a") }.message)
        answerWith("new Response('abc', { headers: { 'content-length': '9' } })")
        assertEquals("The download broke off. Try again.", assertFailsWith<FetchException> { fetcher.get("$here/a") }.message)
        answerWith("new Response('abc', { headers: { 'content-length': '2', 'content-encoding': 'gzip' } })")
        assertEquals("(a packed one's length isn't its own)", 3, fetcher.get("$here/a").size)
        answerWith("Object.defineProperty(new Response('abc', { headers: { 'content-length': '2' } }), 'type', { value: 'cors' })")
        assertEquals("(nor, perhaps, is another site's)", 3, fetcher.get("$here/a").size)
        answerWith("new Response('abc', { headers: { 'content-length': '9000000000' } })")
        assertEquals("The site sent more than this file can be.", assertFailsWith<FetchException> { fetcher.get("$here/a") }.message)
    }

    @Test
    fun aServerThatOnlyWaitsIsLeftAndTheRequestEnds() = asyncTest {
        answerWith("new Response(new ReadableStream({ pull(c) { if (!this.n) { this.n = 1; c.enqueue(new Uint8Array(3)); } else return new Promise(() => {}); } }))")
        val hasty = BrowserFetcher(FetchLimits(waitMs = 60))
        assertEquals("The site took too long to answer. Try again.", assertFailsWith<FetchException> { hasty.get("$here/a") }.message)
        assertTrue(isStopped())
        val some = CompletableDeferred<Unit>()
        val job = launch { fetcher.get("$here/a") { some.complete(Unit) } }
        some.await()
        job.cancelAndJoin()
        assertTrue(isStopped())
    }
}

/** fetch gives back [response], a piece of JavaScript, until [giveBack], and keeps what it was asked with. */
private fun answerWith(response: String): Unit = js(
    """{
        window.realFetch = window.realFetch || window.fetch;
        window.fetch = (url, how) => { window.askedHow = how; return Promise.resolve(new Function("return " + response)()); };
    }""",
)

private fun giveBack(): Unit = js("{ if (window.realFetch) window.fetch = window.realFetch; }")

private fun asked(): String = js("window.askedHow.credentials + ' ' + window.askedHow.referrerPolicy + ' ' + window.askedHow.cache")

private fun isStopped(): Boolean = js("window.askedHow.signal.aborted")
