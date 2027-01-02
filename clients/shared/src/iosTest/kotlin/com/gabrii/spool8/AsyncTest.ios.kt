package com.gabrii.spool8

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking

actual typealias AsyncTest = Unit

internal actual fun asyncTest(work: suspend CoroutineScope.() -> Unit): AsyncTest = runBlocking(block = work)
