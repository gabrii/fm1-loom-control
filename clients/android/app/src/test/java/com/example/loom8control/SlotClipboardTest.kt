package com.example.loom8control

import com.example.loom8control.engine.Slot
import com.example.loom8control.engine.SlotAskKind
import com.example.loom8control.engine.SlotClipboard
import com.example.loom8control.engine.SlotEvent
import com.example.loom8control.engine.SlotFill.BLANK
import com.example.loom8control.engine.SlotFill.EMPTY
import com.example.loom8control.engine.SlotFill.FILLED
import com.example.loom8control.engine.SlotFill
import com.example.loom8control.engine.SlotKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules themselves, the same for all three kinds; what they do over LCP is LoomClipboardEngineTest's. */
class SlotClipboardTest {
    private val c = SlotClipboard()
    private val hold = 2000L

    private fun pat(i: Int, trk: Int = 0) = Slot(SlotKind.PATTERN, i, trk, i)
    private fun bar(i: Int, trk: Int = 0, pat: Int = 0) = Slot(SlotKind.BAR, i, trk, pat)
    private fun press(s: Slot, fill: SlotFill, t: Long, ok: Boolean = true) =
        c.press(s.trk0 * 100 + s.idx + s.kind.ordinal * 1000, s, fill, t) { _, _ -> ok }
    private fun release(s: Slot) = c.release(s.trk0 * 100 + s.idx + s.kind.ordinal * 1000)

    @Test
    fun tapSelectsAndEmptyAsksOnce() {
        for (kind in SlotKind.entries) {
            val a = Slot(kind, 0)
            val b = Slot(kind, 1)
            assertEquals(SlotEvent.None, press(a, FILLED, 0))
            assertEquals(SlotEvent.Select(a), release(a))
            press(b, EMPTY, 100)
            assertEquals(SlotAskKind.CREATE, c.ask?.kind)
            assertEquals(SlotEvent.None, release(b))
            assertEquals(SlotEvent.Create(b), press(b, EMPTY, 200))
            assertNull(c.ask)
        }
    }

    @Test
    fun holdTurnsRedAtTheTimeAndAnotherControlTakesItBack() {
        press(pat(0), FILLED, 0)
        assertFalse(c.tick(hold - 1, hold))
        assertTrue(c.tick(hold, hold))
        assertEquals(SlotAskKind.DELETE, c.ask?.kind)
        assertEquals(SlotEvent.None, release(pat(0)))   // (not a select)
        assertTrue(c.disarm())
        assertEquals(SlotEvent.None, press(pat(0), FILLED, 3000))
        c.tick(3000 + hold, hold)
        release(pat(0))
        assertEquals(SlotEvent.Delete(pat(0)), press(pat(0), FILLED, 6000))
    }

    @Test
    fun barsAndTheBlankSlotAreNeverDeleted() {
        press(bar(0), FILLED, 0)
        assertFalse(c.tick(9000, hold))
        assertEquals(SlotEvent.Select(bar(0)), release(bar(0)))
        press(pat(2), BLANK, 10_000)
        assertFalse(c.tick(19_000, hold))
        assertEquals(SlotEvent.Select(pat(2)), release(pat(2)))
    }

    @Test
    fun holdAndPressCopiesAtOnceToEmptyAndAsksOnFilled() {
        press(pat(0), FILLED, 0)
        assertEquals(SlotEvent.Copy(pat(0), pat(1), false), press(pat(1), EMPTY, 20))
        // Still held: on to a filled one, which asks first
        assertEquals(SlotEvent.None, press(pat(2), FILLED, 400))
        assertEquals(SlotAskKind.OVERWRITE, c.ask?.kind)
        assertEquals(pat(0), c.source)
        release(pat(2))
        assertEquals(SlotEvent.Copy(pat(0), pat(2), true), press(pat(2), FILLED, 700))
        assertFalse("a hold used to copy never turns into a delete", c.tick(9000, hold))
        assertEquals(SlotEvent.None, release(pat(0)))
        assertNull(c.source)
    }

    @Test
    fun overwriteQuestionOutlivesTheHeldPad() {
        press(pat(0), FILLED, 0)
        press(pat(2), FILLED, 500)
        release(pat(2)); release(pat(0))
        assertEquals(SlotEvent.Copy(pat(0), pat(2), true), press(pat(2), FILLED, 900))
    }

    @Test
    fun fastPlayingOverFilledPadsSelects() {
        press(pat(0), FILLED, 0)
        press(pat(1), FILLED, SlotClipboard.ROLL_MS - 1)
        assertNull(c.ask)
        assertEquals(SlotEvent.None, release(pat(0)))
        assertEquals(SlotEvent.Select(pat(1)), release(pat(1)))
        // and a pad brushed on the way to another track isn't picked up
        press(pat(0), FILLED, 1000)
        c.leave(1050)
        assertNull(c.carried)
    }

    @Test
    fun leavingCarriesWhatIsHeldAndTheReleaseIsIgnored() {
        press(pat(0), FILLED, 0)
        c.leave(500)
        assertEquals(pat(0), c.carried)
        assertEquals(SlotEvent.None, release(pat(0)))
        assertEquals(SlotEvent.Copy(pat(0), pat(3, 4), false), press(pat(3, 4), EMPTY, 900))
        assertNull("one paste ends it", c.carried)
    }

    @Test
    fun carriedOntoFilledAsksAndLeavingAgainKeepsIt() {
        press(bar(1), FILLED, 0)
        c.leave(500)
        press(bar(0, 0, 3), FILLED, 900)
        assertEquals(SlotAskKind.OVERWRITE, c.ask?.kind)
        c.leave(1000)
        assertNull(c.ask)
        assertEquals(bar(1), c.carried)
        press(bar(0, 0, 4), FILLED, 1100)
        assertEquals(SlotEvent.Copy(bar(1), bar(0, 0, 4), true), press(bar(0, 0, 4), FILLED, 1300))
    }

    @Test
    fun carryingABarStillPicksAndCreatesPatterns() {
        press(bar(1), FILLED, 0)
        c.leave(500)
        press(pat(4), FILLED, 900)
        assertEquals(SlotEvent.Select(pat(4)), release(pat(4)))
        press(pat(5), EMPTY, 1000)
        assertEquals(SlotEvent.Create(pat(5)), press(pat(5), EMPTY, 1100))
        assertEquals(bar(1), c.carried)
    }

    @Test
    fun aCopyInHandIsPutDownByItsOwnPadTheClockOrDrop() {
        fun carry(t: Long) { press(pat(0), FILLED, t); c.leave(t + 500); c.release(0) }
        carry(0)
        assertEquals(SlotEvent.Dropped, press(pat(0), FILLED, 900))
        assertEquals(SlotEvent.None, release(pat(0)))
        carry(2000)
        assertFalse(c.tick(2500 + SlotClipboard.CARRY_MS - 1, hold))
        assertTrue(c.tick(2500 + SlotClipboard.CARRY_MS, hold))
        assertNull(c.carried)
        carry(50_000)
        assertFalse(c.disarm())
        assertEquals("another control leaves it in hand", pat(0), c.carried)
        assertTrue(c.drop())
        assertFalse(c.drop())
    }

    @Test
    fun whatCannotGoThereIsRefusedAndStaysInHand() {
        press(pat(0), FILLED, 0)
        c.leave(500)
        assertEquals(SlotEvent.Blocked(pat(0), pat(1, 2)), press(pat(1, 2), EMPTY, 900, ok = false))
        assertEquals(pat(0), c.carried)
    }
}
