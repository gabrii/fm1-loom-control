package com.gabrii.spool8.mirror

/** How the mirror's core does on this device, for a line that helps to find a fault ([ScreenMirror.facts]). */
data class MirrorFacts(
    /** The pages are a release's, from the site or kept from it; else the app's own. */
    val isHosted: Boolean,
    /** Frames of the last minute, and how long the core took for them. */
    val frames: Int,
    val meanUs: Int,
    val p95Us: Int,
    /** Cores that failed since the app was opened. */
    val failed: Int,
)

/** How long each frame of the last minute took. */
internal class FrameTimes {
    private val atMs = LongArray(MOST)
    private val tookUs = IntArray(MOST)
    private var next = 0
    private var size = 0

    fun clear() {
        size = 0
    }

    fun add(nowMs: Long, us: Int) {
        atMs[next] = nowMs
        tookUs[next] = us
        next = (next + 1) % MOST
        if (size < MOST) size++
    }

    /** From the shortest to the longest. */
    fun ofLastMinute(nowMs: Long): IntArray {
        val from = next - size + MOST
        val its = (from until from + size).map { it % MOST }.filter { nowMs - atMs[it] < MINUTE_MS }
        return IntArray(its.size) { tookUs[its[it]] }.apply { sort() }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val MOST = 4096 // (a minute of the engine's ticks, 16 ms each, is 3750)
    }
}
