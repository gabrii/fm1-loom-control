package com.gabrii.spool8.mirror

import com.gabrii.spool8.AsyncTest
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.asyncTest
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.Themes
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertNotNull

/** The app's own core, whenever it comes. */
internal suspend fun ownCore(edition: MirrorEdition): MirrorCore =
    assertNotNull(suspendCoroutine { waiting -> loadMirrorCore(edition) { waiting.resume(it) } }, "$edition")

/** The same pages as a release's. */
internal suspend fun openedCore(edition: MirrorEdition): MirrorCore =
    assertNotNull(openMirrorCore(releaseCore(edition)), "$edition")

/** The real cores, as the platform that this runs on has them: built in, and a release's file opened. */
class MirrorCoreTest {
    private fun both(check: suspend (MirrorEdition, MirrorCore) -> Unit): AsyncTest = asyncTest {
        for (edition in MirrorEdition.entries) {
            check(edition, ownCore(edition))
            openedCore(edition).let {
                check(edition, it)
                it.close()
            }
        }
    }

    @Test
    fun theyDrawTheWholeScreen() = both(::checkCore)

    @Test
    fun theySayWhichFirmwareTheyAreOf() = asyncTest {
        for (edition in MirrorEdition.entries) {
            assertTrue("$edition", assertNotNull(ownCore(edition).build) >= 48)
            val opened = openedCore(edition)
            assertEquals(null, opened.build)
            opened.close()
        }
    }

    @Test
    fun theyDrawAThemeWithNoFm1() = asyncTest {
        for (edition in MirrorEdition.entries) {
            val core = ownCore(edition)
            fun drawn(page: Int, theme: FmTheme): List<Short> {
                assertTrue("$edition, page $page", core.sample(page, theme.toBytes()))
                val words = core.frame(0)
                assertTrue("$edition, page $page: $words words", words > 200)
                assertEquals("nothing to ask", null, core.ask())
                return core.list.take(words)
            }
            val pages = (0 until MirrorCore.SAMPLES).map { drawn(it, Themes.BW.theme) }
            assertEquals("$edition: each page is another", MirrorCore.SAMPLES, pages.toSet().size)
            for (page in pages.indices) {
                assertTrue("$edition: in its colors", drawn(page, Themes.POUNAMU.theme) != pages[page])
                assertEquals("$edition: and always the same", pages[page], drawn(page, Themes.BW.theme))
            }
            // an FM-1 linked after it has its own screen, all of it
            checkCore(edition, core)
        }
        val release = openedCore(MirrorEdition.STANDARD)
        assertEquals(false, release.sample(0, Themes.BW.theme.toBytes()))
        release.close()
    }

    @Test
    fun whatIsNoCoreIsntOpened() = asyncTest {
        val file = releaseCore(MirrorEdition.STANDARD)
        for (bad in listOf(
            ByteArray(0), ByteArray(100), "<!doctype html>".encodeToByteArray(), file.copyOf(8), file.copyOf(file.size / 2), file.copyOf(file.size - 1),
            // (a module all right, and empty)
            byteArrayOf(0, 'a'.code.toByte(), 's'.code.toByte(), 'm'.code.toByte(), 1, 0, 0, 0),
        )) {
            assertEquals("${bad.size} bytes", null, openMirrorCore(bad))
        }
    }

    @Test
    fun aClosedCoreDoesNothing() = asyncTest {
        val core = openedCore(MirrorEdition.STANDARD)
        core.close()
        core.close()
        core.reset()
        assertEquals(MirrorCore.Fed.FAILED, core.feed(LcpConstants.MSG_MIRROR_INFO, ByteArray(8)))
        assertEquals(-1, core.frame(0))
        assertEquals(null, core.ask())
        assertEquals(false, core.isWaiting())
    }
}

/** The number of its version: the one that this core takes. */
private fun idOf(core: MirrorCore): Int = (0 until (1 shl 14)).first {
    core.reset()
    core.feed(LcpConstants.MSG_MIRROR_INFO, byteArrayOf((it and 0x7F).toByte(), (it shr 7).toByte(), 96, 0, 0, 0, 0, 0)) ==
        MirrorCore.Fed.RUNNING
}

internal suspend fun idOf(edition: MirrorEdition): Int = ownCore(edition).let(::idOf)

/** What an FM-1 whose values are all 0 answers to a CMD_WATCH with [args]. */
internal fun zeros(mirror: ScreenMirror, args: IntArray, id: Int, edition: MirrorEdition, nowMs: Long) {
    if (args.size == 1) {
        val card = if (edition == MirrorEdition.SD_CARD) 0x10 else 0
        val body = intArrayOf(id and 0x7F, id shr 7, 96, 1, 2, 3, 0, card)
        mirror.onMessage(LcpConstants.MSG_MIRROR_INFO, ByteArray(8) { body[it].toByte() }, nowMs)
    }
    // slot, then runs of: how many, the first one's number
    for (run in 1 until args.size - 2 step 3) {
        repeat(args[run]) {
            val chunk = args[run + 1] + (args[run + 2] shl 7) + it
            mirror.onMessage(LcpConstants.MSG_CHUNK, byteArrayOf((chunk and 0x7F).toByte(), (chunk shr 7).toByte(), 0), nowMs)
        }
    }
}

/**
 * A core linked to an FM-1 whose values are all 0: it asks, is answered, and draws the whole screen. (That what it draws is the
 * FM-1's screen: tests/mirror/run.py.)
 */
private suspend fun checkCore(edition: MirrorEdition, loaded: MirrorCore) {
    val asked = mutableListOf<IntArray>()
    val mirror = ScreenMirror(send = { _, args -> asked.add(args) }, load = { _, then -> then(loaded) })
    var now = 5_000L
    var id = 0
    fun answer() {
        for (args in asked.toList().also { asked.clear() }) zeros(mirror, args, id, edition, now)
    }

    mirror.show(true)
    mirror.onLinked(LcpConstants.CAP_MIRROR)
    mirror.tick(now)
    answer()
    id = idOf(loaded)
    repeat(60) {
        now += 16
        mirror.tick(now)
        answer()
    }
    assertEquals("$edition", MirrorStatus.RUNNING, mirror.status.value)
    assertEquals(false, loaded.isWaiting())
    val facts = mirror.facts()
    // (how long they took isn't compared: one slow frame on a busy computer moves the mean past the rest)
    assertTrue("$facts", facts.frames in 55..60 && facts.meanUs > 0 && facts.failed == 0 && !facts.isHosted)
    // the screen cleared, its header's place, then its page and its hints: each once, and not the
    // knobs, which are the app's
    assertEquals(
        listOf(
            listOf(0, 0, MirrorPicture.SIDE, MirrorPicture.SIDE), listOf(0, 0, MirrorPicture.SIDE, MirrorPicture.PAGE_TOP),
            listOf(0, 20, MirrorPicture.SIDE, 124), listOf(0, 144, MirrorPicture.SIDE, 14),
            listOf(0, MirrorPicture.HINTS_TOP, MirrorPicture.HINTS_WIDTH, 16),
        ),
        mirror.picture.value.regions.map { listOf(it.x, it.y, it.w, it.h) }.sortedWith(compareBy({ it[1] }, { -it[3] })),
    )
    // (values that are all 0: a Bluetooth pairing's code, 000000, which it shows there)
    assertNotNull(mirror.picture.value.message)

    // the page's values change: it's drawn again, once
    val before = mirror.picture.value
    repeat(20) {
        now += 16
        mirror.tick(now)
    }
    mirror.onMessage(LcpConstants.MSG_CHUNK, byteArrayOf(0, 0, 1, 1, 1), now)
    repeat(20) {
        now += 16
        mirror.tick(now)
        answer()
    }
    assertTrue("drawn again", before !== mirror.picture.value)
}
