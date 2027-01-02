package com.gabrii.spool8.net

/** Files from the site, by the platform's own HTTP ([HttpFetcher]). */
fun interface Fetcher {
    /**
     * The whole file at [url], with [onPart] told how many bytes came so far, where the caller runs. What [onPart] throws ends
     * the download and comes out here. Throws [FetchException].
     */
    suspend fun get(url: String, onPart: (Long) -> Unit): ByteArray
}

suspend fun Fetcher.get(url: String): ByteArray = get(url) {}

/** [status] is the server's answer, or null when none came: no network, or it broke off. [message] is for people. */
class FetchException(val status: Int?, message: String, cause: Throwable? = null) : Exception(message, cause)
