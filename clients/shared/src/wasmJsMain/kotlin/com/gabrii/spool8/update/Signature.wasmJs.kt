package com.gabrii.spool8.update

import com.gabrii.spool8.web.toJs
import kotlin.js.Promise
import kotlinx.coroutines.await

internal actual suspend fun fits(key: ByteArray, signature: RawSignature, bytes: ByteArray): Boolean =
    verify(key.toJs(), signature.numbers.toJs(), bytes.toJs()).await<JsBoolean>().toBoolean()

/** (a browser wants the signature's two numbers as they are. What isn't a key is no error here either) */
private fun verify(key: JsAny, signature: JsAny, bytes: JsAny): Promise<JsBoolean> = js(
    """crypto.subtle.importKey("spki", key, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"])
        .then(k => crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, k, signature, bytes), () => false)""",
)
