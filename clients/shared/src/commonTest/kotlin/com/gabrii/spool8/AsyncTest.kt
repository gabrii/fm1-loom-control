package com.gabrii.spool8

import kotlinx.coroutines.CoroutineScope

/** What a test that waits gives back: a browser's goes on after its function has ended. */
expect class AsyncTest

/** A test that waits for the platform's own work, in real time: `@Test fun x() = asyncTest { ... }`. */
internal expect fun asyncTest(work: suspend CoroutineScope.() -> Unit): AsyncTest
