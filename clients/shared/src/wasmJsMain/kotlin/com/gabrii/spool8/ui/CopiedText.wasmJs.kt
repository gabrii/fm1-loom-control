package com.gabrii.spool8.ui

import androidx.compose.ui.platform.Clipboard
import com.gabrii.spool8.library.result
import kotlin.js.Promise

internal actual suspend fun Clipboard.putText(text: String) {
    write(text).result()
}

/** Null also when the person doesn't let the page read it. */
internal actual suspend fun Clipboard.takeText(): String? = runCatching { read().result()?.toString() }.getOrNull()

private fun write(text: String): Promise<JsAny?> = js("navigator.clipboard.writeText(text)")
private fun read(): Promise<JsString?> = js("navigator.clipboard.readText()")
