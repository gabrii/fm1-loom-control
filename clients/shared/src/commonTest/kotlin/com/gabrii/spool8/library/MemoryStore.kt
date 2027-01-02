package com.gabrii.spool8.library

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Files in memory, where each call lets others go first, and one can go wrong. */
internal class MemoryStore(val files: MutableMap<String, ByteArray> = LinkedHashMap()) : FileStore {
    /** How many changes are made until one fails, or null for none. */
    var failsAfter: Int? = null

    /** Nothing works any more once one failed: the app was ended there. */
    var endsThere = false

    /** Files that are there and can't be read. */
    val unreadable = HashSet<String>()
    var bytesRead = 0L

    private var changes = 0
    private var hasEnded = false

    override suspend fun names(): List<String> {
        yield()
        return files.keys.toList()
    }

    override suspend fun read(name: String): ByteArray? {
        yield()
        if (hasEnded || name in unreadable) error("can't read $name")
        return files[name]?.also { bytesRead += it.size }
    }

    override suspend fun write(name: String, bytes: ByteArray) {
        change()
        files[name] = bytes.copyOf()
    }

    override suspend fun remove(name: String) {
        change()
        files.remove(name)
    }

    private suspend fun change() {
        yield()
        if (hasEnded || changes++ == failsAfter) {
            hasEnded = endsThere
            throw noRoom()
        }
    }
}

/** Runs [block], and what it starts, on this one thread: each turn ends where something waits. */
internal fun <T> inTurns(block: suspend CoroutineScope.() -> T): T {
    val queue = ArrayDeque<Runnable>()
    val turns = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = queue.addLast(block)
    }
    var result: Result<T>? = null
    CoroutineScope(turns).launch { result = runCatching { block() } }
    while (queue.isNotEmpty()) queue.removeFirst().run()
    return (result ?: error("it still waits")).getOrThrow()
}
