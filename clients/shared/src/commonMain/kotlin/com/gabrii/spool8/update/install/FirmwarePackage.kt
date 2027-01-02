package com.gabrii.spool8.update.install

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.mirror.MirrorEdition

/**
 * A firmware as it's published (.fwsc), whole and undamaged: [of] gives no other. After base/web/fm1pkg.js, whose file it
 * is: one byte after each of the first 20 blocks has the identity, and the FM-1 reads the file without those ([image]), a
 * header and a list of parts first.
 */
class FirmwarePackage private constructor(
    /** What the FM-1 says it runs afterwards, "FM-1_10004800". */
    val identity: String,
    val sha256: String,
    internal val image: ByteArray,
    private val parts: List<Part>,
) {
    private class Part(val type: Int, val at: Int, val size: Int)

    /** M-VAVE's own FM-1 firmware, any version ("FM-1_016"). FM-1_099 is m-bootloader's installer. */
    val isMvaves: Boolean = IS_MVAVES.matches(identity) && identity != "FM-1_099"

    /** Null when it's neither LOOM-8 nor SPOOL-8, which have the same identities. */
    val edition: MirrorEdition? = LoomIdentity.of(identity)?.edition

    /** "0.48". Null for a development build, and for what [edition] is null for. */
    val version: String? = LoomIdentity.of(identity)?.version

    /**
     * Goes up with every release of SPOOL-8 (app/app.h's SPOOL_BUILD), as the FM-1 says it too. Null before 0.48, and for any
     * other firmware.
     */
    val build: Int? by lazy {
        val app = part(FLASH)?.takeIf { it.size > APP }?.let { appBytes(image, 0, it.size - APP, flashAt = it.at) }
        val digits = (app?.placeOf(BUILD) ?: return@lazy null) + BUILD.size
        var end = digits
        while (end < app.size && app[end] in DIGITS) end++
        app.decodeToString(digits, end).toIntOrNull()
    }

    /** It brings felucca-bsp's update loader: only that one is asked for a fast install. */
    internal val hasOurLoader: Boolean = image.placeOf(LOADER_MARK) != null

    /**
     * Where the app's part of the flash ends for this firmware and its update loader: 0x97000 for the standard edition, 0xAD000
     * for the card's. An older LOOM-8 and M-VAVE's own have others.
     */
    val appEnd: Int = part(FLASH)?.size ?: 0
    internal val appSectors: Int get() = (appEnd - APP) / SECTOR

    /**
     * The bytes that the running firmware reads (the header, the loader's head twice, its body), and then the loader (the
     * header, all of the firmware, and the app's part again as it's written).
     */
    internal val bytesToStage: Int = 0x800 + (part(LOADER)?.size ?: 0)
    internal val bytesToWrite: Int = 0x420 + (part(FLASH)?.let { 2 * it.size - APP } ?: image.size)

    /**
     * Throws [InstallException] unless it's SPOOL-8 [version] for [edition], the release's "0.48" or "0.48-2" (the same
     * firmware with newer apps), of the release's [build], and [resources] are the ones it was built with.
     */
    fun requireToBe(edition: MirrorEdition, version: String, resources: FirmwareResources? = null, build: Int? = null) {
        if (identity != LoomIdentity.of(edition, version)) {
            throw InstallException(InstallProblem.WRONG_PACKAGE, "$identity isn't SPOOL-8 $version for $edition")
        }
        if (build != null && build != this.build) {
            throw InstallException(InstallProblem.WRONG_PACKAGE, "$identity is build ${this.build}, not $build")
        }
        requireToMatch(resources)
    }

    /** The package has the resources too, in whole sectors, and the FM-1 refuses others than its own build's. */
    internal fun requireToMatch(resources: FirmwareResources?) {
        val own = part(RESOURCES) ?: return
        val file = resources?.file ?: return
        if (file.size > own.size || file.indices.any { file[it] != image[own.at + it] }) {
            throw InstallException(InstallProblem.WRONG_PACKAGE, "the resources are another build's")
        }
    }

    private fun part(type: Int) = parts.lastOrNull { it.type == type }

    companion object {
        private const val BLOCKS = 20
        private const val BLOCK = 0x30
        private const val KEPT = BLOCK - 1
        private const val NO_LETTER = 0x7D
        private const val HEADER = 0x40
        private const val ENTRY = 0x50

        private const val FLASH = 0
        private const val LOADER = 100
        private const val RESOURCES = 101

        /**
         * The parts whose sum is a CRC-16 of their bytes: the firmware, the loader, and of M-VAVE's also the empty log and the
         * tail. How it sums its others isn't known, and the FM-1 reads only the first two: those have to lie inside the file.
         */
        private val SUMMED = setOf(FLASH, 2, LOADER, 255)

        private val LOADER_MARK = "FELUCCA-LOADER-1".encodeToByteArray()
        private val BUILD = "SPOOL-8 build ".encodeToByteArray()
        private val DIGITS = '0'.code.toByte()..'9'.code.toByte()
        private val IS_MVAVES = Regex("FM-1_0\\d\\d")

        /** M-VAVE's files as downloaded, V15 and V16: a file that says it's one of these must be that very one. */
        private val MVAVES_FILES = mapOf(
            "FM-1_015" to (699956 to "db1642b2b6fa5c2cccb11ffd13878068bb28601678d3644049f99dc40e7edb8a"),
            "FM-1_016" to (718196 to "d017fb65e70aca97ee29d944470c3515a74581df5c0576bf70de917c7b2b61d5"),
        )

        /**
         * Reads and checks [file]: its sums, and that an FM-1 can be given it. Throws [InstallException] for anything else.
         * It goes over the whole file a few times, so not on the engine's loop where there is another thread.
         */
        fun of(file: ByteArray): FirmwarePackage {
            if (file.size < BLOCKS * BLOCK + HEADER) damaged("too short")
            val letters = (0 until BLOCKS).map { it to file.u8(it * BLOCK + KEPT) }.filter { it.second != NO_LETTER }
            val identity = letters.map { (i, letter) -> ((letter - i - 1) and 0xFF).toChar() }.joinToString("")
            val image = imageIn(file)
            val firmware = FirmwarePackage(identity, sha256Hex(file), image, partsOf(image))
            val mvaves = MVAVES_FILES[identity]
            if (mvaves != null && mvaves != (file.size to firmware.sha256)) damaged("it isn't M-VAVE's $identity")
            // (an FM-1 whose next loader isn't one of these two could not be brought back with a cable: fm1_install.py)
            if (!firmware.hasOurLoader && !firmware.isMvaves) {
                throw InstallException(InstallProblem.WRONG_PACKAGE, "$identity has no update loader for the FM-1")
            }
            return firmware
        }

        /** [file] without the identity's letters: what an FM-1 reads. */
        internal fun imageIn(file: ByteArray): ByteArray {
            val image = ByteArray(file.size - BLOCKS)
            for (i in 0 until BLOCKS) file.copyInto(image, i * KEPT, i * BLOCK, i * BLOCK + KEPT)
            return file.copyInto(image, BLOCKS * KEPT, BLOCKS * BLOCK)
        }

        private fun partsOf(image: ByteArray): List<Part> {
            val header = deciphered(image, 0, HEADER)
            if (crc16(header, 2, HEADER) != header.u16(0)) damaged("header")
            val n = header.u16(8)
            val end = HEADER + n * ENTRY
            if (n == 0 || end > image.size || crc16(image, HEADER, end) != header.u16(2)) damaged("list of parts")
            return (0 until n).map { i ->
                val entry = deciphered(image, HEADER + i * ENTRY, ENTRY)
                val type = entry.u16(0)
                val at = entry.u32(8)
                val size = entry.u32(12)
                if (at + size > image.size) damaged("part $type is outside the file")
                if (type in SUMMED && crc16(image, at.toInt(), (at + size).toInt()) != entry.u16(4)) damaged("part $type")
                Part(type, at.toInt(), size.toInt())
            }
        }

        private fun damaged(what: String): Nothing = throw InstallException(InstallProblem.DAMAGED_PACKAGE, what)
    }
}

/** JieLi's cipher, the same both ways, with the key that every package's header and list have. */
internal fun deciphered(bytes: ByteArray, at: Int = 0, size: Int = bytes.size, key: Int = 0xFFFF): ByteArray {
    val out = bytes.copyOfRange(at, at + size)
    var k = key
    for (i in out.indices) {
        out[i] = (out[i].toInt() xor k).toByte()
        k = ((k shl 1) xor (if (k and 0x8000 != 0) CRC16_POLYNOMIAL else 0)) and 0xFFFF
    }
    return out
}

/** What every FM-1's chip has its firmware enciphered with. */
internal const val FM1_KEY = 0x980F

/**
 * [size] bytes of the app's part of a flash from [at], in the clear, or null when that isn't all there: each 32 bytes of it are
 * enciphered with the chip's key and their place. The flash begins at [flashAt] in [bytes].
 */
internal fun appBytes(bytes: ByteArray, at: Long, size: Int, chipKey: Int = FM1_KEY, flashAt: Int = 0): ByteArray? {
    val app = flashAt + APP
    if (size < 0 || app + at + size > bytes.size) return null
    val out = ByteArray(size)
    val first = at.toInt()
    for (line in first / LINE * LINE until first + size step LINE) {
        val whole = minOf(LINE, bytes.size - app - line)
        val plain = deciphered(bytes, app + line, whole, chipKey xor (line ushr 2 and 0xFFFF))
        val from = maxOf(line, first)
        plain.copyInto(out, from - first, from - line, minOf(line + whole, first + size) - line)
    }
    return out
}

private const val LINE = 32

/** The resource region's file (-res.bin: jacquard's wavetables, the 909's cymbals, the large letters), read and checked. */
class FirmwareResources private constructor(internal val file: ByteArray) {
    /** What the FM-1 reads, and its sum. */
    internal val payload: ByteArray = file.copyOfRange(HEAD, file.size)
    internal val crc: Long = file.u32(8)

    companion object {
        private const val MAGIC = 0x31534552L // "RES1"
        private const val HEAD = 32

        /** Throws [InstallException] for anything else. */
        fun of(file: ByteArray): FirmwareResources {
            val isWhole = file.size >= HEAD && file.u32(0) == MAGIC && file.u32(28) == crc32(file, 0, 28) &&
                file.size - HEAD >= file.u32(4) && crc32(file, HEAD, HEAD + file.u32(4).toInt()) == file.u32(8)
            if (!isWhole) throw InstallException(InstallProblem.DAMAGED_PACKAGE, "not a resource file, or a damaged one")
            return FirmwareResources(file.copyOf(HEAD + file.u32(4).toInt()))
        }
    }
}

private const val CRC16_POLYNOMIAL = 0x1021

private val CRC16_TABLE = IntArray(256) { n ->
    (0 until 8).fold(n shl 8) { c, _ -> (if (c and 0x8000 != 0) (c shl 1) xor CRC16_POLYNOMIAL else c shl 1) and 0xFFFF }
}

/** The package's own sum (XMODEM: nothing to begin with). */
internal fun crc16(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
    var c = 0
    for (i in from until to) c = ((c shl 8) and 0xFFFF) xor CRC16_TABLE[((c shr 8) xor bytes[i].toInt()) and 0xFF]
    return c
}

private fun ByteArray.placeOf(mark: ByteArray): Int? =
    (0..size - mark.size).firstOrNull { at -> this[at] == mark[0] && mark.indices.all { this[at + it] == mark[it] } }
