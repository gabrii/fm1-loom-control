package com.gabrii.spool8.card

import com.gabrii.spool8.link.Fm1Line

/** The SD card's files over the line (commands 0x70 to 0x78). */
interface CardFiles {
    suspend fun list(line: Fm1Line, folder: String): List<CardEntry>
    suspend fun stat(line: Fm1Line, path: String): CardEntry?
    suspend fun read(line: Fm1Line, path: String, onProgress: (Float) -> Unit): ByteArray
    suspend fun write(line: Fm1Line, path: String, bytes: ByteArray, onProgress: (Float) -> Unit)
    suspend fun remove(line: Fm1Line, path: String)
    suspend fun makeFolder(line: Fm1Line, path: String)
    suspend fun rename(line: Fm1Line, from: String, to: String)
}

data class CardEntry(val name: String, val isFolder: Boolean, val size: Long, val date: Long)
