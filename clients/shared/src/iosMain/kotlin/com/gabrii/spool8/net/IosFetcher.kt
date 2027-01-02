package com.gabrii.spool8.net

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPCookieAcceptPolicy
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setHTTPShouldHandleCookies
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.posix.memcpy

/** The iPhone's own HTTP. */
class IosFetcher(limits: FetchLimits = FetchLimits(), fromThisComputer: Boolean = false) :
    HttpFetcher(UrlSessionHttp(limits), limits, fromThisComputer)

private class UrlSessionHttp(private val limits: FetchLimits) : Http {
    override suspend fun open(url: String, mayFetch: (String) -> Boolean): HttpAnswer {
        val address = NSURL.URLWithString(url) ?: throw IllegalArgumentException("not an address: $url")
        val request = NSMutableURLRequest(address)
        request.setHTTPShouldHandleCookies(false)
        request.setValue(USER_AGENT, forHTTPHeaderField = "User-Agent")
        // (it would say the person's own, and the body's length would be the packed one's)
        request.setValue("en", forHTTPHeaderField = "Accept-Language")
        request.setValue("identity", forHTTPHeaderField = "Accept-Encoding")
        val inMemory = NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
            HTTPCookieAcceptPolicy = NSHTTPCookieAcceptPolicy.NSHTTPCookieAcceptPolicyNever
            HTTPShouldSetCookies = false
            HTTPCookieStorage = null
            URLCache = null
            URLCredentialStorage = null
            requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
            timeoutIntervalForRequest = limits.platformWaitMs / 1000.0
        }
        val heard = Heard(mayFetch)
        val session = NSURLSession.sessionWithConfiguration(inMemory, heard, null)
        session.dataTaskWithRequest(request).resume()
        try {
            return UrlSessionAnswer(session, heard.answer.await(), heard.pieces)
        } catch (e: Throwable) {
            session.invalidateAndCancel()
            throw e
        }
    }
}

private class UrlSessionAnswer(
    private val session: NSURLSession,
    answer: NSHTTPURLResponse,
    private val pieces: Channel<ByteArray>,
) : HttpAnswer {
    override val status: Int = answer.statusCode.toInt()
    override val length: Long? = answer.expectedContentLength.takeIf { it >= 0 && answer.valueForHTTPHeaderField("Content-Encoding").isPlain() }

    override suspend fun next(): ByteArray? = pieces.receiveCatching().let { piece ->
        piece.exceptionOrNull()?.let { throw it }
        piece.getOrNull()
    }

    // (which also lets go of the delegate)
    override fun close() = session.invalidateAndCancel()

    private fun String?.isPlain() = this == null || this == "identity"
}

/** What the session says of its one task, on a queue of its own. */
private class Heard(private val mayFetch: (String) -> Boolean) : NSObject(), NSURLSessionDataDelegateProtocol {
    val answer = CompletableDeferred<NSHTTPURLResponse>()
    val pieces = Channel<ByteArray>(Channel.UNLIMITED)

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (NSURLSessionResponseDisposition) -> Unit,
    ) {
        answer.complete(didReceiveResponse as NSHTTPURLResponse)
        completionHandler(NSURLSessionResponseAllow)
    }

    override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
        pieces.trySend(didReceiveData.toByteArray())
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        val failed = didCompleteWithError?.let { Exception(it.localizedDescription) }
        answer.completeExceptionally(failed ?: Exception("no answer"))
        pieces.close(failed)
    }

    /** Null is not to go there: the answer is then the one that sends it on. */
    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: NSURLRequest,
        completionHandler: (NSURLRequest?) -> Unit,
    ) = completionHandler(newRequest.takeIf { mayFetch(it.URL?.absoluteString.orEmpty()) })
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray = ByteArray(length.toInt()).also { to ->
    if (to.isNotEmpty()) to.usePinned { memcpy(it.addressOf(0), bytes, length) }
}
