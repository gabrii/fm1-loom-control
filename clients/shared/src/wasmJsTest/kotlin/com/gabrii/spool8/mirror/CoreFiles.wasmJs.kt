package com.gabrii.spool8.mirror

import com.gabrii.spool8.net.FetchException
import com.gabrii.spool8.net.FetchLimits
import com.gabrii.spool8.net.BrowserFetcher
import com.gabrii.spool8.net.get
import kotlinx.browser.window

// (beside the tests: karma.config.d/mirror.js)
internal actual suspend fun releaseCore(edition: MirrorEdition): ByteArray = BrowserFetcher().get("${window.location.origin}/${coreFile(edition)}")

internal actual suspend fun recording(name: String): ByteArray? = try {
    BrowserFetcher(FetchLimits(bytes = 100_000_000)).get("${window.location.origin}/recordings/$name")
} catch (e: FetchException) {
    if (e.status == 404) null else throw e
}
