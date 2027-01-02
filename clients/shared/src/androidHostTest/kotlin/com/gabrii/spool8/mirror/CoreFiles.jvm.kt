package com.gabrii.spool8.mirror

import java.io.File

internal actual suspend fun releaseCore(edition: MirrorEdition): ByteArray =
    File(System.getProperty("mirror.cores"), coreFile(edition)).readBytes()

internal actual suspend fun recording(name: String): ByteArray? =
    System.getenv("MIRROR_RECORDINGS")?.let { File(it, name).readBytes() }
