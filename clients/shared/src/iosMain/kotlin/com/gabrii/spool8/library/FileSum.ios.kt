package com.gabrii.spool8.library

import com.gabrii.spool8.link.sha256Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal actual suspend fun fileSum(bytes: ByteArray): String = withContext(Dispatchers.Default) { sha256Hex(bytes) }
