package com.gabrii.spool8.library

import com.gabrii.spool8.web.bytesOf
import com.gabrii.spool8.web.toJs
import kotlinx.coroutines.yield

// Between the app and the browser every byte is copied, a card's backup for as long as 150 ms, and the page that does it plays on
// the same thread. So it goes in pieces, with what else there is to do between them.

/** As [toJs]. */
internal suspend fun ByteArray.toJsInPieces(): JsAny {
    val all = newBytes(size)
    for (at in indices step PIECE) {
        put(all, copyOfRange(at, minOf(at + PIECE, size)).toJs(), at)
        yield()
    }
    return all
}

/** As [bytesOf]. */
internal suspend fun bytesInPiecesOf(view: JsAny): ByteArray {
    val all = ByteArray(lengthOf(view))
    for (at in all.indices step PIECE) {
        bytesOf(piece(view, at, minOf(at + PIECE, all.size))).copyInto(all, at)
        yield()
    }
    return all
}

private const val PIECE = 512 * 1024

private fun newBytes(size: Int): JsAny = js("new Uint8Array(size)")

private fun put(all: JsAny, piece: JsAny, at: Int): Unit = js("all.set(piece, at)")

private fun lengthOf(view: JsAny): Int = js("view.length")

private fun piece(view: JsAny, from: Int, to: Int): JsAny = js("view.subarray(from, to)")
