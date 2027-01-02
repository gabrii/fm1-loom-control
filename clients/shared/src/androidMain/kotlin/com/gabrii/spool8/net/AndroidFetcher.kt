package com.gabrii.spool8.net

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine

/** Android's own HTTP. */
class AndroidFetcher(limits: FetchLimits = FetchLimits(), fromThisComputer: Boolean = false) :
    HttpFetcher(UrlConnectionHttp(limits.platformWaitMs.toInt()), limits, fromThisComputer)

private class UrlConnectionHttp(private val waitMs: Int) : Http {
    override suspend fun open(url: String, mayFetch: (String) -> Boolean): HttpAnswer {
        var at = URL(url)
        repeat(MOST_MOVES) {
            val answer = ask(at)
            // (not left to the connection, which would ask nobody where it may go)
            at = answer.movedTo?.takeIf { mayFetch(it.toString()) } ?: return answer
            answer.close()
        }
        return ask(at)
    }

    private suspend fun ask(at: URL): UrlConnectionAnswer {
        val connection = at.openConnection() as HttpURLConnection
        connection.connectTimeout = waitMs
        connection.readTimeout = waitMs
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", USER_AGENT)
        // (as it is, or its length would be the packed one's)
        connection.setRequestProperty("Accept-Encoding", "identity")
        return connection.blocking {
            val status = connection.responseCode
            if (status < 0) throw IOException("no HTTP")
            UrlConnectionAnswer(connection, status, if (status == 200) connection.inputStream else null)
        }
    }
}

private class UrlConnectionAnswer(
    private val connection: HttpURLConnection,
    override val status: Int,
    private val body: InputStream?,
) : HttpAnswer {
    val movedTo: URL? = connection.getHeaderField("Location")?.takeIf { status in MOVED }?.let { URL(connection.url, it) }
    override val length: Long? = connection.contentLengthLong.takeIf { it >= 0 && connection.contentEncoding.isPlain() }

    override suspend fun next(): ByteArray? = connection.blocking {
        val piece = ByteArray(PIECE)
        val n = body?.read(piece) ?: -1
        if (n < 0) null else piece.copyOf(n)
    }

    override fun close() = THREADS.execute { connection.disconnect() }

    private fun String?.isPlain() = this == null || this == "identity"
}

private const val PIECE = 32 * 1024
private const val MOST_MOVES = 5
private val MOVED = setOf(301, 302, 303, 307, 308)
private val THREADS = Dispatchers.IO.asExecutor()

/** [work] on a thread that may wait. A cancelled one is closed under it: nothing else wakes a thread that reads. */
private suspend fun <T> HttpURLConnection.blocking(work: () -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { THREADS.execute { disconnect() } }
    THREADS.execute {
        try {
            waiting.resume(work()) { _, _, _ -> THREADS.execute { disconnect() } }
        } catch (e: Exception) {
            waiting.resumeWithException(e)
        }
    }
}
