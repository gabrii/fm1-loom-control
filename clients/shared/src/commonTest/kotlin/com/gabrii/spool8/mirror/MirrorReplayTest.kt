package com.gabrii.spool8.mirror

import com.gabrii.spool8.AsyncTest
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.asyncTest
import com.gabrii.spool8.theme.Themes
import kotlin.test.Test
import kotlin.time.TimeSource

/**
 * Every scenario of the simulator's, given to the cores of this platform: each frame's list and each request has to be the native
 * core's on a computer, word for word. Only with the recordings of tests/mirror/record.py, which says how; else there is nothing to play.
 */
class MirrorReplayTest {
    @Test
    fun standard() = play(MirrorEdition.STANDARD)

    @Test
    fun sdCard() = play(MirrorEdition.SD_CARD)

    private fun play(edition: MirrorEdition): AsyncTest = asyncTest {
        for (said in replays(edition)) {
            println("REPLAY $said")
            assertTrue("$said", said.frames > 1000)
            assertEquals("$said", 0, said.otherLists + said.otherAsks)
        }
    }
}

/**
 * The recordings of [edition], if there are any, as over USB and then as over Bluetooth: through the app's own core, which goes from
 * each scenario to the next as from link to link, and through a release's, opened anew for each.
 */
internal suspend fun replays(edition: MirrorEdition): List<Replayed> {
    val name = if (edition == MirrorEdition.SD_CARD) "card" else "std"
    val speeds = listOf("usb", "ble")
    val own = ownCore(edition)
    return speeds.mapNotNull { speed -> recording("$name-$speed-one.rec")?.let { replay("$name-$speed, the app's own core", it) { own } } } +
        speeds.mapNotNull { speed ->
            recording("$name-$speed.rec")?.let { file ->
                var last: MirrorCore? = null
                replay("$name-$speed, a release's core", file) { last?.close(); openedCore(edition).also { last = it } }.also { last?.close() }
            }
        }
}

internal class Replayed(val what: String, val sessions: Int, val frames: Int, val otherLists: Int, val otherAsks: Int, val meanUs: Int, val p95Us: Int) {
    override fun toString() =
        "$what: $sessions sessions, $frames frames, $otherLists lists and $otherAsks requests differ; a frame takes $meanUs us, 95 of 100 up to $p95Us"
}

/** [file]'s sessions, each with the core that [next] gives. What a recording is made of: app/host_mirror.h. */
private suspend fun replay(what: String, file: ByteArray, next: suspend () -> MirrorCore): Replayed {
    var i = 0
    fun word(): Int {
        i += 4
        return (1..4).fold(0) { v, k -> v shl 8 or (file[i - k].toInt() and 0xFF) }
    }
    var sessions = 0
    var otherLists = 0
    var otherAsks = 0
    val took = ArrayList<Int>()
    while (i < file.size) {
        val end = word() + i
        val core = next()
        // (a theme's preview was drawn by it, before the FM-1 came back: nothing of it stays)
        core.sample(sessions % MirrorCore.SAMPLES, Themes.POUNAMU.theme.toBytes())
        sessions++
        while (i < end) {
            val isLink = word() == 1
            val ms = word().toLong()
            if (isLink) {
                core.reset()
                core.frame(ms)
                continue
            }
            val messages = word() + i
            while (i < messages) {
                var stop = i
                while (file[stop] != 0xF7.toByte()) stop++
                if (stop - i > 6 && file[i + 1].toInt() == 0x7D && file[i + 5].toInt() in SENT) {
                    core.feed(file[i + 5].toInt(), file.copyOfRange(i + 6, stop))
                }
                i = stop + 1
            }
            val since = TimeSource.Monotonic.markNow()
            val words = core.frame(ms)
            took += since.elapsedNow().inWholeMicroseconds.toInt()
            var hash = HASH
            for (k in 0 until words) {
                val v = core.list[k].toInt()
                hash = ((hash xor (v and 0xFF)) * PRIME xor (v shr 8 and 0xFF)) * PRIME
            }
            val itsWords = word()
            val itsHash = word()
            if (words != itsWords || hash != itsHash) otherLists++
            while (true) {
                val n = word()
                val asked = core.ask()
                if (n == 0) {
                    if (asked != null) otherAsks++
                    break
                }
                if (asked == null || !asked.contentEquals(file.copyOfRange(i, i + n))) otherAsks++
                i += n
            }
        }
    }
    val mean = took.sumOf { it.toLong() } / took.size.coerceAtLeast(1)
    took.sort()
    return Replayed(what, sessions, took.size, otherLists, otherAsks, mean.toInt(), took.getOrElse((took.size - 1) * 95 / 100) { 0 })
}

/** A snapshot's start, meters, drum hits, chunks, the mirror's info: what the app gives its core. */
private val SENT = setOf(0x42, 0x4B, 0x4C, 0x57, 0x58)
private const val HASH = -2128831035
private const val PRIME = 16777619
