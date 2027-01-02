package com.gabrii.spool8.update.install

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.LinkedFirmware
import com.gabrii.spool8.update.fullbackup.HELPER_IDENTITY
import com.gabrii.spool8.update.fullbackup.askHelper

/**
 * As [identify] below, with what the session was [told] over its own link (SpoolSession.firmware, looked at before the line took the
 * FM-1). Without that, the line asks the same itself, which takes one that has the FM-1 [LineUse.ALONE][com.gabrii.spool8.link.LineUse.ALONE].
 */
suspend fun identify(line: Fm1Line, told: Fm1Firmware?, usbName: String? = null): Fm1Firmware? {
    val sure = told ?: if (line.transport == ActiveFm1Transport.USB) line.askVersion() else null
    val found = identify(line, speaksLcp = if (sure != null) true else null, usbName = usbName)
    if (sure == null || found == null || found.isUpdating) return found
    return found.copy(
        name = sure.name,
        version = sure.version ?: found.version,
        build = sure.build,
        interfaceNumber = sure.interfaceNumber,
        edition = sure.edition ?: found.edition,
    )
}

/** What SPOOL-8 says of itself over LCP. Null from any other firmware, which says nothing there. */
internal suspend fun Fm1Line.askVersion(): Fm1Firmware? {
    forget()
    repeat(2) {
        send(ASK_VERSION)
        answer(500, LinkedFirmware::firmwareOfMessage)?.let { return it }
    }
    return null
}

private val ASK_VERSION = byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x50, 1, LcpConstants.CMD_VERSION.toByte(), 1, 0xF7.toByte())

/**
 * What the FM-1 at the other end of [line] runs, or null when nothing there answers. It's asked beside everything else, and
 * plays on.
 *
 * SPOOL-8 and LOOM-8 answer all of it alike: the same identities, and the same name for a screen reader. What tells them apart
 * is known outside: [speaksLcp], whether the session's own messages are answered, which only SPOOL-8's are (null: not known
 * yet), and until that is known [usbName], the FM-1's name on USB, "SPOOL-8 FM-1" since 0.47-3. A browser on a Mac may show
 * the name it had before.
 */
suspend fun identify(line: Fm1Line, speaksLcp: Boolean? = null, usbName: String? = null): Fm1Firmware? {
    val isSpool8 = speaksLcp ?: usbName.orEmpty().contains("SPOOL-8", ignoreCase = true)
    // (nobody answers an installer over Bluetooth)
    val isFar = line.transport == ActiveFm1Transport.BLUETOOTH
    if (isFar) line.askLoom(isSpool8)?.let { return it }
    val who = if (isFar) null else line.askIdentity(tries = 2)
    if (who == null && speaksLcp != true && !isFar) return null
    // (it's no install that was cut off, but a full backup, and it leaves by itself)
    if (who?.text == HELPER_IDENTITY && line.askHelper() != null) {
        return Fm1Firmware(FirmwareMaker.OTHER, "M-Flasher's helper", identity = who.text)
    }
    val loom = who?.let { LoomIdentity.of(it.text) }
    val isSilent = who != null && (who.isLoader || who.isMvaves) // (to a screen reader)
    val calledItself = if (isSilent || loom?.version != null) null else line.askReaderName()
    return firmwareOf(who, calledItself, isSpool8)
}

/** [who] it says it is to an installer, and what it's [called] in its own words, "X0X 1.1": null for no answer. */
internal fun firmwareOf(who: FirmwareIdentity?, called: String?, isSpool8: Boolean): Fm1Firmware? {
    val loom = who?.let { LoomIdentity.of(it.text) }
    val inTwo = called?.let(NAME_AND_VERSION::matchEntire)
    val name = inTwo?.groupValues?.get(1) ?: called
    val version = inTwo?.groupValues?.get(2)
    val isLooms = loom != null || name == LOOM || (who == null && isSpool8)
    return when {
        who == null && called == null && !isSpool8 -> null
        who != null && who.isLoader && who.device == "FM-1" -> Fm1Firmware(
            maker = if (who.isMvavesLoader) FirmwareMaker.MVAVE else FirmwareMaker.FM1_BASE,
            name = who.text,
            identity = who.text,
            isUpdating = true,
            isOpen = who.isOpen,
        )
        who != null && who.isMvaves -> Fm1Firmware(
            maker = FirmwareMaker.MVAVE,
            name = if (who.isOpen) "M-VAVE's Open firmware" else "M-VAVE's firmware",
            version = MVAVES_VERSION.matchEntire(who.text)?.let { "V" + it.groupValues[1].toInt() },
            identity = who.text,
            isOpen = who.isOpen,
        )
        isLooms -> Fm1Firmware(
            maker = if (isSpool8) FirmwareMaker.SPOOL8 else FirmwareMaker.FM1_BASE,
            name = if (isSpool8) "SPOOL-8" else LOOM,
            version = loom?.version ?: version,
            edition = loom?.edition,
            identity = who?.text,
        )
        // (every firmware on fm1-base has the screen reader)
        name != null -> Fm1Firmware(FirmwareMaker.FM1_BASE, name, version, identity = who?.text)
        else -> Fm1Firmware(FirmwareMaker.OTHER, who!!.text, identity = who.text)
    }
}

private const val LOOM = "LOOM-8"
private val NAME_AND_VERSION = Regex("(.*\\S)\\s+v?(\\d\\S*)")
private val MVAVES_VERSION = Regex("FM-1_(?:0|80000)(\\d\\d)")

/**
 * What SPOOL-8 and LOOM-8 call themselves to the page for samples, "LOOM-8 SD 0.48": over Bluetooth too since they know the messages
 * for projects. Null for no answer.
 */
private suspend fun Fm1Line.askLoom(isSpool8: Boolean): Fm1Firmware? {
    forget()
    repeat(2) {
        send(ASK_LOOM)
        answer(500, ::loomIn)?.let { (isSd, version) ->
            return Fm1Firmware(
                maker = if (isSpool8) FirmwareMaker.SPOOL8 else FirmwareMaker.FM1_BASE,
                name = if (isSpool8) "SPOOL-8" else LOOM,
                version = version,
                edition = if (isSd) MirrorEdition.SD_CARD else MirrorEdition.STANDARD,
            )
        }
    }
    return null
}

private val ASK_LOOM = byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C, 1, 0xF7.toByte())
private val LOOMS_NAME = Regex("$LOOM (SD )?(\\S+)")

/** Whether it's the SD edition, and its version, which a build of one's own doesn't have. */
private fun loomIn(message: ByteArray): Pair<Boolean, String?>? {
    if (message.size < 7 || (0..4).any { message[it] != ASK_LOOM[it] }) return null
    val name = message.slice(5 until message.size - 1).takeWhile { it.toInt() != 0 }.toByteArray().decodeToString()
    return LOOMS_NAME.matchEntire(name)?.let { it.groupValues[1].isNotEmpty() to it.groupValues[2].takeIf { v -> v[0].isDigit() } }
}

/**
 * The name and version a firmware gives a screen reader (fm1-reader's PROTOCOL.md: F0 7D 53 52, HELLO, its version, F7; the
 * answer has the name, a zero and the address of its words). Null for no answer. Its lines come for 5 s after: no BYE, which
 * would silence somebody's reader too.
 */
internal suspend fun Fm1Line.askReaderName(): String? {
    forget()
    repeat(3) {
        send(READER_HELLO)
        answer(500, ::readerNameIn)?.let { return it }
    }
    return null
}

private val READER_HELLO = byteArrayOf(0xF0.toByte(), 0x7D, 0x53, 0x52, 1, 1, 0xF7.toByte())

private fun readerNameIn(message: ByteArray): String? {
    if (message.size < 8 || (0..4).any { message[it] != READER_HELLO[it] } || message.last() != 0xF7.toByte()) return null
    return message.slice(6 until message.size - 1).takeWhile { it.toInt() != 0 }.toByteArray().decodeToString().ifEmpty { null }
}
