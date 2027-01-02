package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.UnitId
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.install.APP
import com.gabrii.spool8.update.install.FM1_KEY
import com.gabrii.spool8.update.install.LoomIdentity
import com.gabrii.spool8.update.install.appBytes
import com.gabrii.spool8.update.install.crc16
import com.gabrii.spool8.update.install.deciphered

/**
 * An FM-1's whole flash, [bytes], as M-Flasher saves it too: the file is these and nothing else. It's private (the devices it's
 * paired with are in it), and so is [unitId]: never in a log. [sha256] and [contents] go over all of it, so not on the engine's
 * loop where there is another thread.
 */
class FullBackupFile(
    val bytes: ByteArray,
    /** Of the FM-1 it was copied from, in hex, as M-Flasher writes it: it isn't in [bytes]. Null for a file without it. */
    val unitId: String? = null,
    private val chipKey: Int = FM1_KEY,
) {
    val sha256: String by lazy { sha256Hex(bytes) }
    val contents: FlashContents by lazy { contentsOf(bytes, chipKey) }

    /** For the library. */
    fun entry(name: String): NewEntry = NewEntry(
        kind = EntryKind.FULL_BACKUP,
        name = name,
        firmware = contents.firmware ?: "Unknown firmware",
        version = contents.version,
        edition = contents.edition,
        contents = listOfNotNull("1 MB", contents.bootloader),
        bootloader = contents.bootloader,
        unitId = unitId?.let(::UnitId),
    )

    /** What M-Flasher would call it: "fm1-20270102-113200-SPOOL-8-0.48.bin". [savedAt] is the "20270102-113200" of it. */
    fun fileName(savedAt: String): String {
        val label = listOfNotNull(contents.firmware, contents.version).joinToString(" ")
            .replace(Regex("[^A-Za-z0-9.+_]+"), "-").trim('.', '-')
        return listOf("fm1", savedAt, label).filter { it.isNotEmpty() }.joinToString("-") + ".bin"
    }
}

/** What the library says of [file], called [name], or null when it isn't the whole flash of an FM-1: nothing in it starts one. */
fun fullBackupOf(name: String, file: ByteArray): NewEntry? =
    if (file.size != FLASH_SIZE) null else FullBackupFile(file).takeIf { it.contents.bootloader != null }?.entry(name)

/** What a flash has in it, as far as its bytes say. */
data class FlashContents(
    /** As it calls itself, "SLOOP", or as an installer knows it, "FM-1_918". Null for none, or one that says nothing. */
    val firmware: String?,
    val version: String?,
    val edition: MirrorEdition?,
    /** False for one whose own sums are wrong: an install was cut off half way. */
    val isFirmwareWhole: Boolean,
    /** What starts the firmware, or null when it isn't known. */
    val bootloader: String?,
)

// How a flash is laid out: after M-Flasher's web/lib/formats.js and unit.js (MIT, Copyright (c) 2026 Julius Vitkauskas:
// files/M-Flasher-MIT.txt). The bootloader's own list and program come first, then the app's list, enciphered with the chip's key
// line by line, then the app.

private const val LINE = 32
private const val BOOT_AT = 0xA0
private const val APP_FILE = 0x82

private class FlashEntry(val sum: Int, val at: Long, val size: Long, val attribute: Int, val name: String) {
    /** In the clear, or null when it isn't all in the flash. */
    fun bytesIn(flash: ByteArray, chipKey: Int): ByteArray? =
        if (size > flash.size) null else appBytes(flash, at, size.toInt(), chipKey)
}

internal fun contentsOf(flash: ByteArray, chipKey: Int): FlashContents {
    val entries = appEntries(flash, chipKey)
    val files = entries.filter { it.attribute == APP_FILE }.map { it to it.bytesIn(flash, chipKey) }
    val app = files.firstOrNull { it.first.name == "app.bin" }?.second
    val label = app?.let { firmwareLabel(it, entries.firstOrNull { e -> e.name == "VM" }?.at) }
    val loom = label?.identity?.let(LoomIdentity::of)
    return FlashContents(
        firmware = if (label?.isStock == true) "M-VAVE's firmware" else label?.name,
        // ("V15" as it's known elsewhere)
        version = if (label?.isStock == true) "V" + label.version?.trimStart('0') else loom?.version ?: label?.version,
        edition = loom?.edition,
        isFirmwareWhole = files.isNotEmpty() && files.all { (file, bytes) -> bytes != null && crc16(bytes) == file.sum },
        bootloader = bootloaderIn(flash),
    )
}

private fun entryIn(line: ByteArray): FlashEntry? {
    if (crc16(line, 2) != line.u16(0)) return null
    return FlashEntry(line.u16(2), line.u32(4), line.u32(8), line.u8(12), line.text(16, LINE))
}

/** The files of the app's list, their places from [APP], and its areas ("VM", where a firmware saves), from the start. */
private fun appEntries(flash: ByteArray, chipKey: Int): List<FlashEntry> =
    (0 until 16).asSequence().map { i -> appBytes(flash, i * LINE.toLong(), LINE, chipKey)?.let(::entryIn) }
        .takeWhile { it != null }.filterNotNull().toList()

private fun bootloaderIn(flash: ByteArray): String? {
    if (flash.size < APP || deciphered(flash, 0, LINE).let { crc16(it, 2) != it.u16(0) }) return null
    val entry = entryIn(deciphered(flash, LINE, LINE)) ?: return null
    val size = entry.size.coerceAtMost(flash.size.toLong()).toInt()
    if (entry.name != "uboot.boot" || entry.at != BOOT_AT.toLong() || size !in 16..flash.size - BOOT_AT) return null
    val boot = deciphered(flash, BOOT_AT, 16) + deciphered(flash, BOOT_AT + 16, size - 16)
    if (crc16(boot) != entry.sum) return null

    // m-bootloader says who it is in its own program
    val at = boot.u32(8)
    val length = boot.u16(2)
    val isKnown = boot.u16(0) == 1 && crc16(boot, 0, 14) == boot.u16(14) && at + length <= boot.size && length >= 0x70
    val program = if (isKnown) boot.copyOfRange(at.toInt(), at.toInt() + length) else return MVAVES_BOOTLOADER
    if (crc16(program) != boot.u16(12) || program.text(0x40, 0x48) != "AC79BLID") return MVAVES_BOOTLOADER
    val version = program.text(0x50, 0x70)
    return if (version.firstOrNull()?.isDigit() == true && '.' in version) "m-bootloader $version" else "An earlier m-bootloader"
}

private const val MVAVES_BOOTLOADER = "M-VAVE's bootloader"

private fun ByteArray.text(from: Int, to: Int): String =
    (from until to).takeWhile { this[it].toInt() != 0 }.map { u8(it).toChar() }.joinToString("")
