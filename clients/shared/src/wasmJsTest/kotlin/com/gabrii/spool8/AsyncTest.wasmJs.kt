package com.gabrii.spool8

import kotlin.js.Promise
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.promise

/** (a Promise, whose own class has a type argument that the common one hasn't) */
@JsName("Promise")
external class TestPromise : JsAny

actual typealias AsyncTest = TestPromise

internal actual fun asyncTest(work: suspend CoroutineScope.() -> Unit): AsyncTest {
    val done: Promise<JsAny?> = MainScope().promise { work(); null }
    return done.unsafeCast<TestPromise>()
}
