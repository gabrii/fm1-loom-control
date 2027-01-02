package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants

/**
 * Puts themes on the FM-1: one that is being edited onto its screen only, as fast as the link takes it, and a finished one into a
 * slot. What the FM-1 hasn't confirmed is sent again. Everything here happens on the engine's thread.
 */
internal class ThemeWriter(
    /** Sends a CMD_THEME with these arguments, and gives its number: the FM-1's answer has it too. */
    private val send: (IntArray) -> Int,
) {
    /** What the app would have the FM-1's screen look like meanwhile, or null. */
    private var draft: FmTheme? = null
    private var keeping: Keeping? = null

    /** The parts of a theme (three words each: a message) that the FM-1's screen has now, as far as is known. */
    private val there = arrayOfNulls<List<Int>>(PARTS)
    private val onTheWay = HashMap<Int, OnTheWay>()
    private var isChanged = false
    private var isLinked = false

    private class OnTheWay(val part: Int, val words: List<Int>, val sinceMs: Long)
    private class Keeping(val theme: FmTheme, val slot: Int, val then: (Boolean) -> Unit) {
        /** The number of the message that keeps it, and when that, or the question after it, went out. */
        var keepReq: Int? = null
        var isKept = false
        var askedMs = Long.MIN_VALUE
        var refusals = 0
        var sinceMs = Long.MIN_VALUE
    }

    /** The FM-1 said hello, and has slots that can be written over ([canWrite]) or not. */
    fun onLinked(canWrite: Boolean) {
        isLinked = canWrite
        forget()
        // (an app that was closed in the middle of an edit may have left its colors there)
        if (canWrite) send(intArrayOf(LcpConstants.THEME_DROP))
    }

    fun onUnlinked() {
        isLinked = false
        forget()
        finish(false)
    }

    /** The FM-1 may have dropped its side of a link that was silent, and the changes with it. */
    fun onHelloAgain() = forget()

    /** The person picked another theme on the FM-1, which ends the changes to the one before. */
    fun onOtherShown() = forget()

    /** Shows [theme] on the FM-1's screen, without keeping it there. Null: the FM-1's own again. */
    fun show(theme: FmTheme?) {
        if (theme == draft) return
        draft = theme
        if (theme == null && keeping == null) dropChanges()
    }

    /** Writes [theme] over the one in [slot], and tells [then] whether the FM-1 has it now. */
    fun keep(theme: FmTheme, slot: Int, then: (Boolean) -> Unit) {
        if (!isLinked || keeping != null) return then(false)
        keeping = Keeping(theme, slot, then)
    }

    fun onAck(req: Int, status: Int, nowMs: Long) {
        val its = onTheWay.remove(req)
        val job = keeping
        if (its != null) {
            there[its.part] = its.words.takeIf { status == LcpConstants.ERR_OK }
            if (status != LcpConstants.ERR_OK) refused()
        } else if (job != null && req == job.keepReq) {
            job.keepReq = null
            if (status == LcpConstants.ERR_OK) {
                job.isKept = true
                job.askedMs = Long.MIN_VALUE
                // (the slot's own again, or the one that is shown)
                forget()
            } else {
                forget()
                refused()
            }
        }
        tick(nowMs)
    }

    /** What a slot has, as the FM-1 tells it: the proof. */
    fun onRead(slot: Int, theme: FmTheme) {
        val job = keeping?.takeIf { it.isKept && it.slot == slot } ?: return
        if (theme == job.theme) return finish(true)
        job.isKept = false
        refused()
    }

    fun tick(nowMs: Long) {
        if (!isLinked) return
        val job = keeping
        if (job != null) {
            if (job.sinceMs == Long.MIN_VALUE) job.sinceMs = nowMs
            if (nowMs - job.sinceMs > KEEP_LASTS_MS) return finish(false)
            if (job.isKept) {
                if (job.askedMs == Long.MIN_VALUE || nowMs - job.askedMs >= AGAIN_MS) {
                    job.askedMs = nowMs
                    send(intArrayOf(LcpConstants.THEME_READ + job.slot))
                }
                return
            }
            if (job.keepReq != null) {
                if (nowMs - job.askedMs < AGAIN_MS) return
                job.keepReq = null // (lost: the words may be, too)
                forget()
            }
        }
        val target = job?.theme ?: draft ?: return
        onTheWay.entries.removeAll { (_, its) -> nowMs - its.sinceMs >= AGAIN_MS }
        for (part in 0 until PARTS) {
            if (onTheWay.size >= MOST_ON_THE_WAY) return
            val words = target.words.subList(part * PART, part * PART + PART)
            if (there[part] == words || onTheWay.values.any { it.part == part }) continue
            there[part] = null
            isChanged = true
            onTheWay[send(intArrayOf(part * PART) + words.flatMap { listOf(it and 0x7F, (it shr 7) and 0x7F, it shr 14) })] = OnTheWay(part, words, nowMs)
        }
        if (job != null && onTheWay.isEmpty()) {
            job.askedMs = nowMs
            job.keepReq = send(intArrayOf(LcpConstants.THEME_KEEP + job.slot))
        }
    }

    /** It takes more than one no: what was on its way to another theme's screen is refused too. */
    private fun refused() {
        val job = keeping ?: return
        if (++job.refusals >= MOST_REFUSALS) finish(false)
    }

    private fun finish(isDone: Boolean) {
        val job = keeping ?: return
        keeping = null
        if (!isDone || draft == null) dropChanges()
        job.then(isDone)
    }

    private fun dropChanges() {
        if (isChanged && isLinked) send(intArrayOf(LcpConstants.THEME_DROP))
        isChanged = false
        forget()
    }

    private fun forget() {
        there.fill(null)
        onTheWay.clear()
    }

    private companion object {
        const val PART = 3
        const val PARTS = FmTheme.WORDS / PART
        const val MOST_ON_THE_WAY = 2
        const val AGAIN_MS = 500L
        const val KEEP_LASTS_MS = 8000L
        const val MOST_REFUSALS = 4
    }
}
