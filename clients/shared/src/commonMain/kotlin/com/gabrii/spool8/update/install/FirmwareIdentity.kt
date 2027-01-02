package com.gabrii.spool8.update.install

import com.gabrii.spool8.link.unpack7
import com.gabrii.spool8.mirror.MirrorEdition

/**
 * What an FM-1 answers an installer that asks what it runs: the identity of the package it came from, "FM-1_10004800", or its
 * update loader's own, "ota-FM-1_900".
 */
internal class FirmwareIdentity private constructor(val text: String, val model: String, val isOpen: Boolean) {
    /** An update was cut off, and its loader waits for the rest. */
    val isLoader: Boolean get() = model.startsWith("ota-", ignoreCase = true)

    /**
     * The loader of M-VAVE's own firmware, stock or Open. It may lay the image out differently, so it's given only M-VAVE's
     * packages.
     */
    val isMvavesLoader: Boolean get() = MVAVES_LOADER.matches(text) || OPEN_LOADER.matches(text)

    /** What device the firmware is for, or the loader: "FM-1". */
    val device: String get() = if (isOpen) "FM-1" else model.drop(if (isLoader) "ota-".length else 0)

    val isMvaves: Boolean get() = isOpen || isMvavesLoader || MVAVES.matches(text)

    /** The name and three digits, which is all that the plain question gets: the rest is asked for with [HS_FULL]. */
    val isShort: Boolean get() = SHORT.matches(text)

    /** It may be the start of [whole]. */
    fun begins(whole: String): Boolean = whole.startsWith(text)

    companion object {
        // M-VAVE's Open firmware has three kinds of names: its first ones, its later ones with "80000" and the version, and
        // its loader's, with a build in hex
        private val OPEN = Regex("FM1_(OFFICIAL_OPEN|COMMUNITY_\\d+)")
        private val OPEN_LATER = Regex("FM-1_80000\\d\\d")
        private val OPEN_LOADER = Regex("ota-FM1C_[0-9a-f]+")
        private val MVAVES = Regex("FM-1_0\\d\\d")
        private val MVAVES_LOADER = Regex("ota-FM-1_0\\d\\d", RegexOption.IGNORE_CASE)
        private val SHORT = Regex("[^_]+_\\d{3}")
        private val NAMED = Regex("([^_]+)_\\d+")

        /** The command, and where the name is in the message. */
        private const val CMD = 0x11
        private const val SIZE = 34
        private const val FROM = 6
        private const val TO = 33

        /** Null for any other message. (Its length and its sum aren't looked at: M-VAVE's may not have them right.) */
        fun of(message: ByteArray): FirmwareIdentity? {
            if (message.size < 2) return null
            val d = unpack7(message, 1, message.size - 1)
            if (d.size != SIZE || d[0].toInt() != 0 || d[1].toInt() != 0x59 || d[2].toInt() != CMD) return null
            // (up to its first zero: what comes after may be the flash's own number)
            return named(d.slice(FROM until TO).takeWhile { it.toInt() != 0 }.map { (it.toInt() and 0xFF).toChar() }.joinToString(""))
        }

        fun named(text: String): FirmwareIdentity? = when {
            OPEN.matches(text) -> FirmwareIdentity(text, "FM-1", isOpen = true)
            OPEN_LOADER.matches(text) -> FirmwareIdentity(text, "ota-FM1C", isOpen = true)
            else -> NAMED.matchEntire(text)?.let { FirmwareIdentity(text, it.groupValues[1], OPEN_LATER.matches(text)) }
        }
    }
}

/** LOOM-8's identities, which SPOOL-8 has too: "FM-1_10" or the card's "FM-1_16", then two digits each of 0.48.0. */
internal class LoomIdentity private constructor(val edition: MirrorEdition, val version: String?) {
    companion object {
        private val LOOM = Regex("FM-1_1([06])(\\d*)")
        private val RELEASE = Regex("(\\d+)\\.(\\d+)(?:\\.(\\d+))?(?:-.*)?")

        /** Null for another firmware's. The version is null for a development build, and one too old to tell. */
        fun of(identity: String): LoomIdentity? {
            val (build, digits) = LOOM.matchEntire(identity)?.destructured ?: return null
            val edition = if (build == "0") MirrorEdition.STANDARD else MirrorEdition.SD_CARD
            if (digits.length != 6) return LoomIdentity(edition, null)
            val (major, minor, patch) = digits.chunked(2).map { it.toInt() }
            return LoomIdentity(edition, "$major.$minor" + if (patch != 0) ".$patch" else "")
        }

        /** What release [version] has: what comes after a dash ("0.48-2", "0.48-rc1") isn't in it. Null when it's no version. */
        fun of(edition: MirrorEdition, version: String): String? {
            val numbers = numbersOf(version) ?: return null
            val build = if (edition == MirrorEdition.SD_CARD) "FM-1_16" else "FM-1_10"
            return build + numbers.joinToString("") { it.toString().padStart(2, '0') }
        }

        /** Above 0 when [a] is the newer one, null when one of them is no version. */
        fun compare(a: String, b: String): Int? {
            val left = numbersOf(a) ?: return null
            val right = numbersOf(b) ?: return null
            return left.zip(right) { x, y -> x.compareTo(y) }.firstOrNull { it != 0 } ?: 0
        }

        private fun numbersOf(version: String): List<Int>? =
            RELEASE.matchEntire(version)?.groupValues?.drop(1)?.map { it.ifEmpty { "0" }.toIntOrNull() ?: return null }
    }
}
