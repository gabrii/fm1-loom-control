package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants

/**
 * The FM-1's three theme slots: each has one of the [Themes.originals] until an app writes another over it. Read once the app is
 * linked and has all else, and asked for again when an answer is lost. Everything here happens on the engine's thread.
 */
internal class ThemeSlots(
    /** Asks the FM-1 for a slot's theme. */
    private val ask: (slot: Int) -> Unit,
) {
    private val slots = Themes.originals.map { it.theme }.toMutableList()
    private val unread = mutableSetOf<Int>()
    private val isRead = mutableSetOf<Int>()
    private var canRead = false
    private var tries = 0
    private var askedMs = 0L

    fun at(slot: Int): FmTheme = slots[slot]

    /** All three, when each was read from the FM-1 that is linked. */
    fun all(): List<FmTheme>? = slots.toList().takeIf { isRead.size == slots.size }

    /** What was read may have changed: another app can write the slots too. Until they're read again, they stay as they are. */
    fun readAgain() {
        if (canRead) unread += slots.indices
    }

    /** The FM-1 said hello. What was read before stays till it is read again: most often it's the same FM-1. */
    fun onLinked(caps: Int) {
        unread.clear()
        isRead.clear()
        tries = 0
        canRead = caps and LcpConstants.CAP_THEME != 0
        if (canRead) {
            unread += slots.indices
        } else {
            Themes.originals.forEachIndexed { slot, its -> slots[slot] = its.theme }
        }
    }

    fun onUnlinked() {
        unread.clear()
        isRead.clear()
        canRead = false
    }

    /** An MSG_THEME. True when that slot's theme isn't what it was here. */
    fun onTheme(body: ByteArray): Boolean {
        if (body.size < 1 + FmTheme.WORDS * 3) return false
        val slot = body[0].toInt()
        if (slot !in slots.indices) return false
        val theme = FmTheme.of(List(FmTheme.WORDS) { i -> body[1 + 3 * i] + (body[2 + 3 * i].toInt() shl 7) + (body[3 + 3 * i].toInt() shl 14) })
            ?: return false
        unread -= slot
        isRead += slot
        tries = 0
        return slots.set(slot, theme) != theme
    }

    /** One at a time, [shown] first: that one colors the app. */
    fun tick(shown: Int, nowMs: Long) {
        if (unread.isEmpty() || (tries > 0 && nowMs - askedMs < ASK_AGAIN_MS)) return
        val slot = if (shown in unread) shown else unread.first()
        if (tries == MOST_TRIES) {
            unread -= slot
            tries = 0
            return
        }
        tries++
        askedMs = nowMs
        ask(slot)
    }

    private companion object {
        const val ASK_AGAIN_MS = 500L // (an answer is 80 bytes: over Bluetooth it's lost when much else is on its way)
        const val MOST_TRIES = 20
    }
}
