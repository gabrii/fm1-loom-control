package com.gabrii.spool8.link

import kotlin.math.max
import kotlin.math.min

/** What a piece's answer holds when the FM-1 says no to it. */
internal val REFUSED = ByteArray(0)

/**
 * Reads [count] pieces over Bluetooth with the next one asked for before the last one is there ([Fm1Line.asksAhead]). Each waits for
 * some four of the link's turns, and so two wait half as long. Says how many came, from the first one on: the rest is for whoever
 * calls this to ask for one by one, and to find out what is wrong with it.
 *
 * The FM-1 keeps one message while it works on another, and drops one that begins before it has taken that (base/device/ble_sysex.h).
 * So two never go in the same turn.
 *
 * [answer]: what a message holds if it says that it answers that piece, [REFUSED], or null. [keep] gets the pieces in their order, and
 * says false to stop.
 */
internal suspend fun Fm1Line.readAhead(
    count: Int,
    request: (Int) -> ByteArray,
    answer: (ByteArray, Int) -> ByteArray?,
    keep: (Int, ByteArray) -> Boolean,
): Int {
    if (!asksAhead) return 0
    forget()
    val sentAt = LongArray(count)
    val early = HashMap<Int, ByteArray>()
    // (more than one of the link's turns, and not known before the first answer, which is waited for alone)
    var apartMs: Long? = null
    var isOut = true
    var asked = 0
    var came = 0
    while (came < count) {
        val now = nowMs()
        // (it may have waited for others: the time counts from when it goes)
        if (!isOut && isSent) {
            isOut = true
            sentAt[asked - 1] = now
        }
        val nextAt = when {
            asked == count || asked - came == MOST -> NEVER
            asked == 0 -> now
            !isOut -> now + LOOK_MS
            else -> apartMs?.let { sentAt[asked - 1] + it } ?: NEVER
        }
        if (isOut && now >= nextAt) {
            send(request(asked))
            sentAt[asked++] = now
            isOut = false
            continue
        }
        val lostAt = if (asked > came) sentAt[came] + LOST_MS else NEVER
        if (now >= lostAt) {
            asksAhead = false
            return came
        }
        val message = next(min(if (isOut) nextAt else now + LOOK_MS, lostAt) - now) ?: continue
        val which = (came until asked).firstOrNull { it !in early && answer(message, it)?.also { bytes -> early[it] = bytes } != null }
        if (which == 0) apartMs = max(LEAST_APART_MS, (nowMs() - sentAt[0]) * 2 / 5)
        while (true) {
            val bytes = early.remove(came) ?: break
            if (bytes.isEmpty() || !keep(came, bytes)) return came
            came++
        }
    }
    return came
}

private const val MOST = 2
private const val LOST_MS = 1_000L
private const val LOOK_MS = 5L
private const val NEVER = Long.MAX_VALUE

/** A Mac's turns are 30 ms apart. */
private const val LEAST_APART_MS = 40L
