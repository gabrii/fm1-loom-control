package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The FM-1's side of CMD_THEME: what is on its screen and in its slots. Its answers wait until they are fetched. */
private class SlotsOfAnFm1 {
    val slots = Themes.originals.map { it.theme }.toMutableList()
    var shown = 2
    var edit: List<Int>? = null
    val screen: FmTheme get() = edit?.let { FmTheme.of(it) } ?: slots[shown]

    val sent = mutableListOf<IntArray>()
    private var number = 0
    private val answers = ArrayDeque<(ThemeWriter, Long) -> Unit>()

    /** This many of the next messages get lost. */
    var loses = 0
    var refuses = false

    /** It says that it kept it, and didn't. */
    var forgets = false

    fun take(args: IntArray): Int {
        val its = ++number
        sent += args
        if (loses > 0) {
            loses--
            return its
        }
        val op = args[0]
        val isRefused = refuses && op < LcpConstants.THEME_DROP
        when {
            isRefused -> Unit
            op < FmTheme.WORDS -> edit = screen.words.toMutableList().also { all ->
                for (i in 0 until (args.size - 1) / 3) all[op + i] = args[1 + 3 * i] or (args[2 + 3 * i] shl 7) or (args[3 + 3 * i] shl 14)
            }
            op == LcpConstants.THEME_DROP -> edit = null
            op < LcpConstants.THEME_DROP -> {
                if (!forgets) slots[op - LcpConstants.THEME_KEEP] = screen
                edit = null
            }
            else -> (op - LcpConstants.THEME_READ).let { slot -> answers += { writer, _ -> writer.onRead(slot, slots[slot]) } }
        }
        answers += { writer, now -> writer.onAck(its, if (isRefused) LcpConstants.ERR_EMPTY else LcpConstants.ERR_OK, now) }
        return its
    }

    fun answer(writer: ThemeWriter, now: Long) {
        repeat(answers.size) { answers.removeFirst()(writer, now) }
    }
}

class ThemeWriterTest {
    private val fm1 = SlotsOfAnFm1()
    private val writer = ThemeWriter(send = fm1::take)
    private var now = 1000L
    private val pounamu = Themes.POUNAMU.theme

    init {
        writer.onLinked(canWrite = true)
        fm1.sent.clear()
    }

    private fun run(ms: Long) {
        val until = now + ms
        while (now < until) {
            writer.tick(now)
            fm1.answer(writer, now)
            now += 16
        }
    }

    /** What keeping it came to, or null when it hasn't ended after [ms]. */
    private fun keep(theme: FmTheme, slot: Int, ms: Long = 20_000L): Boolean? {
        var ended: Boolean? = null
        writer.keep(theme, slot) { ended = it }
        run(ms)
        return ended
    }

    @Test
    fun aDraftIsOnTheScreenAndNowhereElse() {
        writer.show(pounamu)
        run(500)
        assertEquals(pounamu, fm1.screen)
        assertEquals(8, fm1.sent.size)
        assertEquals(Themes.originals.map { it.theme }, fm1.slots)
        run(5000)
        assertEquals(8, fm1.sent.size, "it's there: nothing more to say")
        writer.show(null)
        run(500)
        assertEquals(Themes.BW.theme, fm1.screen)
    }

    /** As a finger does: each change before the last one is answered. Only the newest counts, and only what it changed. */
    @Test
    fun aDraggedColorNeverQueuesUp() {
        writer.show(pounamu)
        run(500)
        fm1.sent.clear()
        var last = pounamu
        for (green in 0 until 200) {
            last = last.with(FmTheme.BG, LcpConstants.Rgb8(40, green, 40))
            writer.show(last)
            writer.tick(now)
            now += 5
            if (green % 20 == 19) fm1.answer(writer, now)
        }
        assertTrue(fm1.sent.all { it[0] == 0 }, "only the part that the background is in")
        assertTrue(fm1.sent.size in 10..12, "${fm1.sent.size} messages")
        run(200)
        assertEquals(last, fm1.screen)
    }

    @Test
    fun whatGotLostIsSentAgain() {
        fm1.loses = 3
        writer.show(pounamu)
        run(3000)
        assertEquals(pounamu, fm1.screen)
    }

    @Test
    fun aThemeIsKeptInAnySlotAndReadBack() {
        for (slot in 0..2) {
            assertEquals(true, keep(pounamu, slot))
            assertEquals(pounamu, fm1.slots[slot])
            assertNull(fm1.edit)
        }
        fm1.slots[2] = Themes.BW.theme
        assertEquals(true, keep(pounamu, 0))
        assertEquals(Themes.BW.theme, fm1.screen, "the one that is shown stays")
    }

    @Test
    fun itIsKeptOverALinkThatLosesSome() {
        fm1.loses = 4
        assertEquals(true, keep(pounamu, 1))
        assertEquals(pounamu, fm1.slots[1])
    }

    /** What is being edited is on the screen again after another theme went into a slot. */
    @Test
    fun aDraftGoesOnAfterAnotherIsKept() {
        val tape = Themes.TAPE_DECK.theme
        writer.show(pounamu)
        run(500)
        assertEquals(true, keep(tape, 1))
        assertEquals(tape, fm1.slots[1])
        assertEquals(pounamu, fm1.screen)
    }

    @Test
    fun noIsTheAnswerWhenTheFm1DoesntTakeIt() {
        fm1.refuses = true
        assertEquals(false, keep(pounamu, 1))
        assertEquals(Themes.BLUEPRINT.theme, fm1.slots[1])
        fm1.refuses = false
        assertEquals(true, keep(pounamu, 1), "and it can be tried again")
    }

    @Test
    fun whatIsReadBackCountsNotWhatItSays() {
        fm1.forgets = true
        assertEquals(false, keep(pounamu, 1))
    }

    @Test
    fun aSilentFm1EndsIt() {
        fm1.loses = Int.MAX_VALUE
        assertNull(keep(pounamu, 1, ms = 5000))
        var second: Boolean? = null
        writer.keep(pounamu, 2) { second = it }
        assertEquals(false, second, "one at a time")
        run(5000)
        fm1.loses = 0
        assertEquals(true, keep(pounamu, 1))
    }

    @Test
    fun aLinkThatEndsEndsItToo() {
        var ended: Boolean? = null
        writer.keep(pounamu, 1) { ended = it }
        writer.tick(now)
        writer.onUnlinked()
        assertEquals(false, ended)
        assertEquals(false, keep(pounamu, 1), "nobody is there")
    }

    /** The colors of an app that was closed in the middle of it, and a draft that is made while no FM-1 is there. */
    @Test
    fun aNewLinkStartsClean() {
        writer.show(pounamu)
        run(500)
        writer.onUnlinked()
        writer.show(null)
        writer.onLinked(canWrite = true)
        assertEquals(Themes.BW.theme, fm1.screen)
        writer.onUnlinked()
        writer.show(pounamu)
        run(500)
        assertEquals(Themes.BW.theme, fm1.screen)
        writer.onLinked(canWrite = true)
        run(500)
        assertEquals(pounamu, fm1.screen)
    }

    @Test
    fun theDraftComesBackAfterAnotherIsPickedOnTheFm1() {
        writer.show(pounamu)
        run(500)
        fm1.shown = 0
        fm1.edit = null
        writer.onOtherShown()
        run(500)
        assertEquals(pounamu, fm1.screen)
    }

    @Test
    fun anEarlierFirmwareIsSentNothing() {
        writer.onUnlinked()
        writer.onLinked(canWrite = false)
        fm1.sent.clear()
        writer.show(pounamu)
        assertEquals(false, keep(pounamu, 1))
        assertEquals(0, fm1.sent.size)
    }
}
