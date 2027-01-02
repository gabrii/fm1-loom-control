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
 * Asks the update loader that waits on the FM-1 where it stops writing, without a write: it reads a package's header and gives up
 * at once when the firmware in it is shorter than its own, or else asks for the first bytes of the app. Those are given wrong,
 * and there it gives up too. It erases nothing before it has read and checked all of a package, and it's never given more of one
 * than that.
 *
 * That it goes on is certain, since it asks for more. That it gave up is only what it looks like when a message got lost: an end
 * counts once that was made sure of too.
 *
 * @param canSendLong without it the loader isn't told the word for a fast install, which it may act on later.
 */
internal class LoaderProbe(private val line: Fm1Line, private val canSendLong: Boolean) {
    /** It had written all of an install, and only waited to hear so: now it has, and restarts into that. */
    var hasFinished = false
        private set

    /**
     * It answers, but asks for a package in another way, or gives up whatever it's given: none of the loaders that there were
     * until now does that.
     */
    val isStrange: Boolean get() = isOdd || givesUpAlways

    /** One that knows the word for a fast install answers it only between installs: the sign that it gave up. */
    private var isFast = false

    private var isOdd = false
    private var givesUpAlways = false

    /** Null when it can't be told: another maker's. */
    suspend fun end(): Int? = ask {
        var tooShort = APP / SECTOR
        var longEnough = MOST_SECTORS
        while (longEnough - tooShort > 1) {
            val sectors = (tooShort + longEnough) / 2
            if (takes(sectors * SECTOR) ?: return@ask null) longEnough = sectors else tooShort = sectors
        }
        (longEnough * SECTOR).takeIf { isEnd(it) == true }
    }

    /** Whether that is at [end], or null when it can't be told. */
    suspend fun endsAt(end: Int): Boolean? = ask { isEnd(end) }

    private suspend fun <T : Any> ask(work: suspend () -> T?): T? {
        repeat(TRIES) {
            isFast = isFastNow()
            work()?.let { return it }
            if (hasFinished || isOdd) return null
        }
        return null
    }

    private suspend fun isEnd(end: Int): Boolean? {
        givesUpAlways = false
        // (last one that it takes: it forgets the word for a fast install as it begins)
        if (takes(end - SECTOR) ?: return null) return false
        if (!isBetweenInstalls()) return null
        if (takes(end) ?: return null) return true
        if (!isBetweenInstalls()) return null
        if (takes(MOST_SECTORS * SECTOR) ?: return null) return false
        givesUpAlways = isBetweenInstalls()
        return null
    }

    private suspend fun isFastNow() = canSendLong && (line.agreeOnFast() || line.agreeOnFast())

    /** An older one says who it is in the middle of an install too. But there it repeats what it asks for, every 5 s. */
    private suspend fun isBetweenInstalls(): Boolean = isFast || isFastNow() || line.answer(REPEATS_IN, ReadRequest::of) == null

    /** Whether the loader goes on with a firmware that ends at [end]. Null when it can't be told. */
    private suspend fun takes(end: Int): Boolean? {
        val header = headerOf(end)
        // (only what it does with this header counts: it may still be at the last one's, and begin with this one after that)
        var isBegun = false
        var isHeaderRead = false
        isOdd = false
        fun askIfItGaveUp() = if (isFast) line.sendFastWord() else line.send(HS_QUERY)

        line.forget()
        line.send(UPGRADE)
        // (an install that was cut off just now still asks for its own bytes, for 15 s)
        val until = line.nowMs() + 20_000
        var heardAt = line.nowMs()
        while (line.nowMs() < until) {
            val message = line.next(500)
            if (message == null) {
                if (isHeaderRead) {
                    askIfItGaveUp()
                } else if (line.nowMs() - heardAt > 6_000) {
                    // (one that had begun would have asked again by now)
                    heardAt = line.nowMs()
                    line.send(UPGRADE)
                }
                continue
            }
            heardAt = line.nowMs()
            val request = ReadRequest.of(message)
            when {
                request == null -> if (isHeaderRead && (if (isFast) isFastWord(message) else FirmwareIdentity.of(message) != null)) return false
                request.at == WRITTEN -> {
                    line.answerTheEnd(request)
                    hasFinished = true
                    return null
                }
                request.at == FLASH_AT + APP && request.size == WRONG.size -> {
                    line.pause(10)
                    line.send(request.answer(WRONG))
                    // (it takes one message at a time)
                    line.pause(20)
                    if (isHeaderRead) return true
                }
                request.at + request.size <= header.size -> {
                    line.pause(10)
                    line.send(request.answer(header.copyOfRange(request.at.toInt(), request.at.toInt() + request.size)))
                    if (request.at == 0L) {
                        isBegun = true
                        isOdd = false
                    }
                    if (isBegun && request.at + request.size == header.size.toLong()) {
                        isHeaderRead = true
                        line.pause(10)
                        askIfItGaveUp()
                    }
                }
                // (or an install's that was cut off just now)
                else -> isOdd = true
            }
        }
        return null
    }

    private companion object {
        const val TRIES = 3
        const val REPEATS_IN = 5_500L
    }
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
