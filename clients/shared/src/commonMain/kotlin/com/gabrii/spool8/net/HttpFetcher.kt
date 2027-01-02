package com.gabrii.spool8.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** One answer of a server, its body a piece at a time. What either function throws is that the network failed. */
internal interface HttpAnswer {
    val status: Int

    /** The body's bytes, when the server says how many and they come as they are. */
    val length: Long?

    /** The next piece, or null at the end. */
    suspend fun next(): ByteArray?

    /** Ends it, whole or not. Called once, also when the coroutine was cancelled. */
    fun close()
}

/**
 * The platform's part of a download: asks for [url] with GET, with no cookies, nothing kept from before, and a User-Agent that
 * says only [USER_AGENT]. Where it is sent on to, it goes only if [mayFetch] says so.
 */
internal fun interface Http {
    suspend fun open(url: String, mayFetch: (String) -> Boolean): HttpAnswer
}

internal const val USER_AGENT = "SPOOL-8"

class FetchLimits(
    val bytes: Long = 8_000_000,
    /** Until the server answers, and between two pieces. */
    val waitMs: Long = 20_000,
    val wholeMs: Long = 300_000,
) {
    /** For a platform that keeps a time of its own: behind [waitMs], which says what happened. */
    internal val platformWaitMs: Long get() = waitMs + 5_000
}

/** A [Fetcher] on a platform's [Http]: https only, nothing longer or slower than [limits], and only whole files. */
open class HttpFetcher internal constructor(
    private val http: Http,
    private val limits: FetchLimits,
    /** http too, from this same computer: for a copy of the site that is tested there. */
    private val fromThisComputer: Boolean,
) : Fetcher {
    override suspend fun get(url: String, onPart: (Long) -> Unit): ByteArray {
        if (!mayFetch(url)) throw FetchException(null, "The app only fetches files over https.")
        // (a timeout outside this one is the caller's own, and goes on as it is)
        return withTimeoutOrNull(limits.wholeMs) { fetch(url, onPart) } ?: throw tooSlow()
    }

    private suspend fun fetch(url: String, onPart: (Long) -> Unit): ByteArray {
        val answer = inTime("The site can't be reached. Check that this device is online.") { http.open(url, ::mayFetch) }
        try {
            if (answer.status != 200) throw FetchException(answer.status, refusal(answer.status))
            val length = answer.length
            if (length != null && length > limits.bytes) throw tooBig()
            val parts = ArrayList<ByteArray>()
            var came = 0L
            while (true) {
                val part = inTime(BROKE_OFF) { answer.next() } ?: break
                came += part.size
                if (came > limits.bytes) throw tooBig()
                parts += part
                onPart(came)
            }
            if (length != null && came != length) throw FetchException(null, BROKE_OFF)
            val whole = ByteArray(came.toInt())
            parts.fold(0) { at, part -> part.copyInto(whole, at); at + part.size }
            return whole
        } finally {
            answer.close()
        }
    }

    private suspend fun <T> inTime(failed: String, step: suspend () -> T): T {
        val done = try {
            withTimeoutOrNull(limits.waitMs) { Done(step()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchException) {
            throw e
        } catch (e: Exception) {
            throw FetchException(null, failed, e)
        }
        return (done ?: throw tooSlow()).value
    }

    private class Done<T>(val value: T)

    private fun mayFetch(url: String): Boolean =
        url.startsWith("https://") || fromThisComputer && THIS_COMPUTER.containsMatchIn(url)

    private fun tooSlow() = FetchException(null, "The site took too long to answer. Try again.")

    private fun tooBig() = FetchException(null, "The site sent more than this file can be.")

    private fun refusal(status: Int): String = when (status) {
        404 -> "The site doesn't have this file (404)."
        in 500..599 -> "The site has a problem just now ($status). Try again later."
        else -> "The site didn't give this file ($status)."
    }

    companion object {
        internal const val BROKE_OFF = "The download broke off. Try again."
        private val THIS_COMPUTER = Regex("^http://(?:localhost|127\\.0\\.0\\.1)(?::\\d+)?/")
    }
}
