package com.gabrii.spool8.library

import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.web.bytesOf
import kotlin.js.Promise

/** The browser's own, which has a thread for it: the page has only the one that plays. */
internal actual suspend fun fileSum(bytes: ByteArray): String {
    if (!hasDigest()) return sha256Hex(bytes) // (a page without https)
    return bytesOf(digest(bytes.toJsInPieces()).result()).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}

private fun hasDigest(): Boolean = js("!!(globalThis.crypto && crypto.subtle)")

private fun digest(bytes: JsAny): Promise<JsAny> = js("crypto.subtle.digest('SHA-256', bytes).then(sum => new Uint8Array(sum))")
