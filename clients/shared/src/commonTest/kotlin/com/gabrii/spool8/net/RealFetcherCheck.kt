package com.gabrii.spool8.net

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertTrue
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** What a server in a test sends for a request, all of it, and whether it then closes the line or only waits. */
internal class ServerAnswer(val bytes: ByteArray, val waits: Boolean = false)

internal fun answerTo(request: String): ServerAnswer {
    val path = request.substringAfter(' ').substringBefore(' ')
    fun answer(head: String, body: ByteArray = ByteArray(0), waits: Boolean = false) =
        ServerAnswer("HTTP/1.1 $head\r\nConnection: close\r\n\r\n".encodeToByteArray() + body, waits)
    return when (path) {
        "/file" -> answer("200 OK\r\nContent-Length: ${BIG.size}\r\nSet-Cookie: who=you; Max-Age=9999", BIG)
        "/unsaid" -> answer("200 OK", BIG)
        "/headers" -> answer("200 OK\r\nContent-Length: ${request.encodeToByteArray().size}", request.encodeToByteArray())
        "/cut" -> answer("200 OK\r\nContent-Length: ${BIG.size}", BIG.copyOf(BIG.size / 2))
        "/stuck" -> answer("200 OK\r\nContent-Length: ${BIG.size}", BIG.copyOf(50_000), waits = true)
        "/silent" -> ServerAnswer(ByteArray(0), waits = true)
        "/moved" -> answer("302 Found\r\nLocation: /file\r\nContent-Length: 0")
        "/away" -> answer("302 Found\r\nLocation: http://example.com/file\r\nContent-Length: 0")
        "/large" -> answer("200 OK\r\nContent-Length: 9000000000", BIG)
        else -> answer("404 Not Found\r\nContent-Length: 4", "gone".encodeToByteArray())
    }
}

private val BIG = ByteArray(300_000) { (it * 31 + it / 256).toByte() }

/** The platform's fetcher against a server on this computer that answers as [answerTo] says. [make] takes what http too may be asked. */
internal suspend fun CoroutineScope.checkRealFetcher(at: String, make: (FetchLimits, Boolean) -> Fetcher) {
    val fetcher = make(FetchLimits(waitMs = 5_000), true)
    val told = ArrayList<Long>()
    assertTrue("the whole file", BIG.contentEquals(fetcher.get("$at/file") { told += it }))
    assertTrue("$told", told.isNotEmpty() && told.last() == BIG.size.toLong() && told == told.sorted())
    assertTrue("of a length that isn't said", BIG.contentEquals(fetcher.get("$at/unsaid")))

    val sent = fetcher.get("$at/headers").decodeToString().lines()
    fun header(name: String) = sent.filter { it.startsWith("$name:", ignoreCase = true) }.map { it.substringAfter(": ") }
    assertEquals(listOf("SPOOL-8"), header("User-Agent"))
    assertFalse("$sent", sent.any { it.startsWith("Cookie", ignoreCase = true) || it.startsWith("Referer", ignoreCase = true) })
    assertTrue("$sent", header("Accept-Language").all { it == "en" })

    suspend fun refusal(path: String, with: Fetcher = fetcher): FetchException = assertFailsWith<FetchException>(path) { with.get(at + path) }
    assertEquals(404, refusal("/other").status)
    assertEquals("The download broke off. Try again.", refusal("/cut").message)
    assertEquals("The site sent more than this file can be.", refusal("/large").message)
    assertTrue("sent on to another place of it", BIG.contentEquals(fetcher.get("$at/moved")))
    assertEquals("never to http elsewhere", 302, refusal("/away").status)
    assertEquals("The app only fetches files over https.", refusal("/file", make(FetchLimits(), false)).message)

    val hasty = make(FetchLimits(waitMs = 300), true)
    for (path in listOf("/stuck", "/silent")) {
        val began = TimeSource.Monotonic.markNow()
        val said = refusal(path, hasty)
        assertEquals(path, "The site took too long to answer. Try again.", said.message)
        assertTrue("$path: ${began.elapsedNow()}", began.elapsedNow() < 3.seconds)
    }

    val some = CompletableDeferred<Unit>()
    val job = launch { fetcher.get("$at/stuck") { some.complete(Unit) } }
    withTimeout(5.seconds) { some.await() }
    val began = TimeSource.Monotonic.markNow()
    job.cancelAndJoin()
    assertTrue("cancelled in ${began.elapsedNow()}", began.elapsedNow() < 500.milliseconds)
    assertEquals("The site can't be reached. Check that this device is online.", assertFailsWith<FetchException> { fetcher.get("http://127.0.0.1:1/a") }.message)
}
