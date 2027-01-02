package com.gabrii.spool8.library

/** [bytes]' SHA-256 as [com.gabrii.spool8.link.sha256Hex] has it, worked out beside the engine's loop: a card's backup is tens of MB. */
internal expect suspend fun fileSum(bytes: ByteArray): String
