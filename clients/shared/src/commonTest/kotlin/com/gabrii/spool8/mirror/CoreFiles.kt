package com.gabrii.spool8.mirror

/** The .wasm file that a release has for [edition]: what tools/release_list.py takes, of the sources as they are here. */
internal expect suspend fun releaseCore(edition: MirrorEdition): ByteArray

/** A file of tests/mirror/record.py, or null when there are none for this run. */
internal expect suspend fun recording(name: String): ByteArray?

internal fun coreFile(edition: MirrorEdition): String = if (edition == MirrorEdition.SD_CARD) "mirror_card.wasm" else "mirror_std.wasm"
