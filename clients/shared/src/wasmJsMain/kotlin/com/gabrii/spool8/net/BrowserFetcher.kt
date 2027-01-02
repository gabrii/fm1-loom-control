package com.gabrii.spool8.net

import com.gabrii.spool8.web.bytesOf
import kotlin.js.Promise
import kotlinx.browser.window
import kotlinx.coroutines.await

/** The browser's own HTTP. The page's security policy holds it to the page's own site (index.html). */
class BrowserFetcher(limits: FetchLimits = FetchLimits(), fromThisComputer: Boolean = isOnThisComputer()) :
    HttpFetcher(FetchHttp, limits, fromThisComputer)

/** The app opened from this same computer, as clients/web/build.sh serve does. */
private fun isOnThisComputer(): Boolean = window.location.hostname.let { it == "localhost" || it == "127.0.0.1" }

private object FetchHttp : Http {
    // (a browser says itself who it is, and lets nothing go from https to http)
    override suspend fun open(url: String, mayFetch: (String) -> Boolean): HttpAnswer {
        val stop = stopper()
        try {
            return FetchAnswer(ask(url, stop).await(), stop)
        } catch (e: Throwable) {
            stop.abort()
            throw e
        }
    }
}

private class FetchAnswer(answer: Answer, private val stop: Stopper) : HttpAnswer {
    override val status: Int = answer.status
    override val length: Long? = lengthOf(answer).toLong().takeIf { it >= 0 }
    private val reader = readerOf(answer)

    override suspend fun next(): ByteArray? = reader?.read()?.await()?.value?.let(::bytesOf)

    override fun close() = stop.abort()
}

private external interface Answer : JsAny {
    val status: Int
}

private external interface Reader : JsAny {
    fun read(): Promise<Piece>
}

private external interface Piece : JsAny {
    val value: JsAny?
}

private external interface Stopper : JsAny {
    fun abort()
}

private fun stopper(): Stopper = js("new AbortController()")

private fun ask(url: String, stop: Stopper): Promise<Answer> = js(
    """fetch(url, { signal: stop.signal, credentials: "omit", referrerPolicy: "no-referrer", cache: "no-store" })""",
)

private fun readerOf(answer: Answer): Reader? = js("answer.body && answer.body.getReader()")

/**
 * -1 when it isn't said, or is the packed body's: the browser itself finds out when one of those is cut off. Another site's
 * answer doesn't tell whether it was packed.
 */
private fun lengthOf(answer: Answer): Double = js(
    """{
        const n = answer.headers.get("content-length"), packed = answer.headers.get("content-encoding");
        return n && answer.type !== "cors" && (!packed || packed === "identity") ? Number(n) : -1;
    }""",
)
