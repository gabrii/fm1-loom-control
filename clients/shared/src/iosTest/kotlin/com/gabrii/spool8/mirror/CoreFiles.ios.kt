@file:OptIn(ExperimentalForeignApi::class)

package com.gabrii.spool8.mirror

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import platform.posix.getenv
import platform.posix.memcpy

// (a simulator sees this computer's files, where Gradle says that they are)
internal actual suspend fun releaseCore(edition: MirrorEdition): ByteArray = fileAt("${inEnvironment("MIRROR_CORES")}/${coreFile(edition)}")

internal actual suspend fun recording(name: String): ByteArray? = inEnvironment("MIRROR_RECORDINGS")?.let { fileAt("$it/$name") }

private fun inEnvironment(name: String): String? = getenv(name)?.toKString()

private fun fileAt(path: String): ByteArray {
    val data = NSData.dataWithContentsOfFile(path) ?: error("no $path")
    return ByteArray(data.length.toInt()).also { bytes -> bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) } }
}
