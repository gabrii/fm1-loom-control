package com.gabrii.spool8.update.install

import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.mirror.MirrorEdition

// An update loader writes up to where its own firmware ends, whatever package it's given (felucca-bsp's loader/ldr_core.c).
// A longer firmware is cut short and doesn't start, with no loader left to put it right; a shorter one is refused without a
// word. Both editions' loaders call themselves "ota-FM-1_900", so a waiting one is asked where it ends.

/** The edition whose app's part ends at [appEnd], or null for another firmware's. */
internal fun editionEndingAt(appEnd: Int): MirrorEdition? = when (appEnd) {
    0x97000 -> MirrorEdition.STANDARD
    0xAD000 -> MirrorEdition.SD_CARD
    else -> null
}

/**
 * Where the update loader that waits on the FM-1 stops writing, found without a write: it reads a package's header and gives up
 * at once when the firmware in it is shorter than its own, or else asks for the first bytes of the app. Those are given wrong,
 * and there it gives up too. It erases nothing before it has read and checked all of a package, and it's never given more of one
 * than that. Null when it does neither: another maker's.
 */
internal suspend fun Fm1Line.loadersEnd(): Int? {
    // (one that knows the word for a fast install answers it only between installs: the sign that it gave up. An older one
    // would have asked for the bytes before it answers who it is)
    val isFast = agreeOnFast()
    repeat(3) {
        var tooShort = APP / SECTOR
        var longEnough = MOST_SECTORS
        while (longEnough - tooShort > 1) {
            val sectors = (tooShort + longEnough) / 2
            if (takes(sectors * SECTOR, isFast) ?: return null) longEnough = sectors else tooShort = sectors
        }
        // Once more at the end itself: an answer that came late may have been taken for the next one's. (And last one that it
        // takes: it forgets the word for a fast install as it begins)
        if (takes(tooShort * SECTOR, isFast) == false && takes(longEnough * SECTOR, isFast) == true) return longEnough * SECTOR
    }
    return null
}

/** Whether the loader goes on with a firmware that ends at [end]. Null when it can't be told. */
private suspend fun Fm1Line.takes(end: Int, isFast: Boolean): Boolean? {
    val header = headerOf(end)
    // (only what it does with this header counts: it may still be at the last one's, and begin with this one after that)
    var isBegun = false
    var isHeaderRead = false
    fun askIfItGaveUp() = if (isFast) sendFastWord() else send(HS_QUERY)

    forget()
    send(UPGRADE)
    // (an install that was cut off just now still asks for its own bytes, for 15 s)
    val until = nowMs() + 20_000
    var heardAt = nowMs()
    while (nowMs() < until) {
        val message = next(500)
        if (message == null) {
            if (isHeaderRead) {
                askIfItGaveUp()
            } else if (nowMs() - heardAt > 6_000) {
                // (one that had begun would have asked again by now)
                heardAt = nowMs()
                send(UPGRADE)
            }
            continue
        }
        heardAt = nowMs()
        val request = ReadRequest.of(message)
        when {
            request == null -> if (isHeaderRead && (if (isFast) isFastWord(message) else FirmwareIdentity.of(message) != null)) return false
            request.at == FLASH_AT + APP && request.size == WRONG.size -> {
                pause(10)
                send(request.answer(WRONG))
                // (it takes one message at a time)
                pause(20)
                if (isHeaderRead) return true
            }
            request.at + request.size <= header.size -> {
                pause(10)
                send(request.answer(header.copyOfRange(request.at.toInt(), request.at.toInt() + request.size)))
                if (request.at == 0L) isBegun = true
                if (isBegun && request.at + request.size == header.size.toLong()) {
                    isHeaderRead = true
                    pause(10)
                    askIfItGaveUp()
                }
            }
        }
    }
    return null
}

private const val MOST_SECTORS = 0x100
private const val FLASH_AT = 0x400L

/** No head of an app, whatever key it's read with. (If it were, the loader would go on to read all of the package.) */
private val WRONG = ByteArray(32) { 0x55 }

/** The header of a package with nothing in it but a firmware that ends at [end]. */
private fun headerOf(end: Int): ByteArray {
    val entry = ByteArray(0x50)
    le32(FLASH_AT).copyInto(entry, 8)
    le32(end.toLong()).copyInto(entry, 12)
    val list = deciphered(entry)
    val header = ByteArray(0x40)
    le16(crc16(list)).copyInto(header, 2)
    le32(FLASH_AT + end).copyInto(header, 4)
    le16(1).copyInto(header, 8)
    le16(crc16(header, 2)).copyInto(header)
    return (deciphered(header) + list).copyOf(0x400)
}
