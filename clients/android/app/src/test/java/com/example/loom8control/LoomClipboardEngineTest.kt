package com.example.loom8control

import com.example.loom8control.engine.LoomConfig
import com.example.loom8control.engine.LoomControlEngine
import com.example.loom8control.engine.MenuRowKind
import com.example.loom8control.protocol.LcpConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Copying, the bar row, undo and the mirrored SEL list, from APC presses to the LCP sent and the pads lit. */
class LoomClipboardEngineTest {
    private val tx = FakeTransport()
    private val engine = LoomControlEngine(tx, LoomConfig())
    private var now = 1000L

    private fun boot(caps: Int = ALL_CAPS) {
        bootLinkedSession(engine, tx, now, caps)
        now = 2000L
        tx.drainLcpCommands()
    }

    private fun fm1(type: Int, vararg p: Int) = engine.onFm1MidiMessage(lcpFrame(type, *p), now)
    private fun down(note: Int) { now += 300; engine.onApcControlMessage(byteArrayOf(0x90.toByte(), note.toByte(), 127), now) }
    private fun up(note: Int) { now += 20; engine.onApcControlMessage(byteArrayOf(0x80.toByte(), note.toByte(), 0), now) }
    private fun tap(note: Int) { down(note); up(note) }
    private fun pad(i: Int) = LoomControlEngine.indexToPad(i)
    private fun led(i: Int) = tx.apcPads[pad(i)]
    private fun sent() = tx.drainLcpCommands().map { m -> m.drop(5).dropLast(1).map { it.toInt() and 0xFF }.let { listOf(it[0]) + it.drop(2) } }
    private fun footer() = engine.buildUiState().footerText

    private val white = LcpConstants.PAD_WHITE
    private val green = LcpConstants.PAD_GREEN

    /** pats: each track's; used: each track's pattern bits; cued: 0x7F none. */
    private fun patterns(pats: List<Int> = List(8) { 0 }, used: List<Int> = List(8) { 1 }, cued: List<Int> = List(8) { 0x7F }) {
        val bits = IntArray(10)
        for (t in 0 until 8) for (p in 0 until 8) if ((used[t] shr p) and 1 == 1) (t * 8 + p).let { bits[it / 7] = bits[it / 7] or (1 shl (it % 7)) }
        fm1(LcpConstants.MSG_PATTERN_STATE, 1, *pats.toIntArray(), *cued.toIntArray(), *bits)
    }

    private fun selected(trk: Int, page: Int = 2) = fm1(LcpConstants.MSG_TRACK_SELECTED, 1, trk, if (trk < 8) trk else 0, 0, page)
    private fun steps(trk: Int, page: Int, len: Int, held: Int = 0, mask: Int = 0) = fm1(
        LcpConstants.MSG_TRACK_STEPS, 1, trk, page, len and 0x7F, len shr 7,
        mask and 0x7F, (mask shr 7) and 0x7F, mask shr 14, 0, 0, 0, held and 0x7F, (held shr 7) and 0x7F, held shr 14,
    )

    private fun playing(on: Boolean) = fm1(LcpConstants.MSG_TRANSPORT_STATE, 1, if (on) 1 else 0, 0, 0, 0, 0, 0, 1200 and 0x7F, 1200 shr 7)
    private fun playhead(trk: Int, step: Int) = fm1(LcpConstants.MSG_PLAYHEAD, trk, step and 0x7F, step shr 7, 0)
    private fun ack(cmd: Int, st: Int, req: Int = 1) = fm1(LcpConstants.MSG_ACK, req, cmd, st, 1)

    private fun openSeq(len: Int) {
        tap(81)
        steps(0, 0, len)
        sent()
    }

    @Test
    fun heldPatternGoesToAnotherTrackAfterItsPadIsReleased() {
        boot(); patterns(used = listOf(1, 0b11, 1, 1, 1, 1, 1, 1)); selected(1)
        tap(86)
        down(pad(25)); down(pad(34)); up(pad(34)); up(pad(25))
        assertEquals(listOf(listOf(LcpConstants.CMD_SELECT_TRACK, 2)), sent())
        selected(2)
        assertEquals("COPY", engine.buildUiState().modePill.text)
        assertTrue(footer(), footer().startsWith("Copying T2 P2"))
        assertEquals("an empty place takes it", 1 to green, led(26))
        tap(pad(26))
        assertEquals(listOf(listOf(LcpConstants.CMD_CLIP_PASTE, 0, 1, 1, 1, 2, 2, 2, 1)), sent())
        assertEquals("Copied T2 P2 → T3 P3", footer())
        assertEquals("PAT", engine.buildUiState().modePill.text)
    }

    @Test
    fun aFilledPlaceTurnsOrangeAndIsReplacedOnTheSecondPress() {
        boot(); patterns(used = List(8) { 0b11 })
        tap(86)
        down(pad(24)); down(pad(25))
        assertEquals(6 to LcpConstants.PAD_ORANGE, led(25))
        assertEquals(LcpConstants.PAD_BLINK, led(24)?.first)
        assertTrue(sent().isEmpty())
        up(pad(25)); up(pad(24))
        assertTrue("the held pad's release selects nothing", sent().isEmpty())
        tap(pad(25))
        assertEquals(listOf(listOf(LcpConstants.CMD_CLIP_PASTE, 0, 0, 0, 0, 0, 1, 1, 3)), sent())
    }

    @Test
    fun kitsAndSynthsDontMix() {
        boot(); patterns()
        fm1(LcpConstants.MSG_TRACK_INFO, 1, 0, 0, 0, LcpConstants.EG_KIT, 0, 127, 0, 0, 0, 0, 0, 3, 'k'.code, 'i'.code, 't'.code, 36)
        tap(86)
        down(pad(24)); down(pad(33)); up(pad(24)); selected(1); sent()
        tap(pad(27))
        assertTrue(sent().isEmpty())
        assertTrue(footer(), footer().contains("kits only go to kits"))
        assertEquals("COPY", engine.buildUiState().modePill.text)
    }

    @Test
    fun shortShiftTapCancelsACopyInsteadOfChangingPage() {
        boot(); patterns(); tap(86)
        down(pad(24)); down(pad(33)); up(pad(24)); sent()
        tap(98)
        assertTrue(sent().isEmpty())
        assertEquals("Copy cancelled", footer())
        tap(98)
        assertEquals(listOf(listOf(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_VIEW_NEXT)), sent())
    }

    @Test
    fun scenesCopyAcrossPagesByTheSameRules() {
        boot()
        fm1(LcpConstants.MSG_SCENE_MASK, 1, 0b11, 0, 0, 0, 0)
        down(pad(1)); down(67); up(67); up(pad(1))
        assertEquals(listOf(listOf(LcpConstants.CMD_SCENE_PAGE, 1)), sent())
        tap(pad(2))
        assertEquals(listOf(listOf(LcpConstants.CMD_CLIP_PASTE, 2, 0, 0, 1, 0, 0, 18, 1)), sent())
        assertEquals("Copied S2 → S19", footer())
    }

    @Test
    fun barsShowLengthAndPageAndGiveTheScenesBackOnExit() {
        boot(); patterns(); openSeq(40)
        assertEquals(6 to white, led(0))
        assertEquals(2 to white, led(1))
        assertEquals("bar 3 is there though only half of it plays", 2 to white, led(2))
        assertEquals(0 to white, led(3))
        assertEquals("the row between stays empty", 0 to 0, led(8))
        tap(pad(1))
        assertEquals(listOf(listOf(LcpConstants.CMD_TRACK_STEPS_GET, 0, 1)), sent())
        steps(0, 1, 40)
        assertEquals(6 to white, led(1))
        tap(81)
        assertEquals("SCNS 1", engine.buildUiState().modePill.text)
        assertEquals(6 to white, led(0))
        assertEquals("the scenes again", 0 to white, led(8))
    }

    @Test
    fun emptyBarLightsAllToBeAddedAndExtendsOnTheSecondPress() {
        boot(); patterns(); openSeq(16)
        tap(pad(3))
        assertEquals(listOf(6 to white, 6 to green, 6 to green, 6 to green, 0 to white), (0..4).map(::led))
        assertEquals("Tap bar 4 again to EXTEND to 64 steps", footer())
        assertTrue(sent().isEmpty())
        tap(pad(3))
        assertEquals(
            listOf(listOf(LcpConstants.CMD_PATTERN_LEN, 0, 64, 0), listOf(LcpConstants.CMD_TRACK_STEPS_GET, 0, 3)),
            sent(),
        )
        assertEquals(6 to white, led(3))
    }

    @Test
    fun longPatternsUseTheSecondRowAndWeaveStopsAtFour() {
        boot(); patterns(); openSeq(128)
        assertEquals(0 to white, led(8))
        tap(pad(15)); tap(pad(15))
        assertTrue(sent().contains(listOf(LcpConstants.CMD_PATTERN_LEN, 0, 0, 2)))   // 256
        selected(LcpConstants.AUX_WEAVE)
        steps(LcpConstants.AUX_WEAVE, 0, 16)
        assertEquals(0 to white, led(3))
        assertEquals(0 to 0, led(4))
    }

    @Test
    fun barHeldGoesToAnotherBarAndLongHoldDeletesNothing() {
        boot(); patterns(); openSeq(32)
        down(pad(0))
        now += 5000; engine.tick(now)
        assertFalse(led(0)?.second == LcpConstants.PAD_RED)
        down(pad(2)); up(pad(2)); up(pad(0))
        assertEquals(
            listOf(listOf(LcpConstants.CMD_CLIP_PASTE, 1, 0, 0, 0, 0, 0, 2, 1), listOf(LcpConstants.CMD_TRACK_STEPS_GET, 0, 2)),
            sent(),
        )
    }

    @Test
    fun barCarriedThroughPatternSelectLandsOnThatPatternsBars() {
        boot(); patterns(used = List(8) { 0b11 }); openSeq(32)
        down(pad(1)); tap(86); up(pad(1))
        assertEquals("COPY", engine.buildUiState().modePill.text)
        sent()
        tap(pad(25))
        val cmds = sent()
        assertEquals(listOf(LcpConstants.CMD_PATTERN_SELECT, 0, 1), cmds[0])
        assertTrue("straight to its bars", cmds.contains(listOf(LcpConstants.CMD_TRACK_STEPS_GET, 0, 0)))
        patterns(pats = listOf(1, 0, 0, 0, 0, 0, 0, 0), used = List(8) { 0b11 })
        steps(0, 0, 16)
        sent()
        tap(pad(1))
        assertEquals(listOf(LcpConstants.CMD_CLIP_PASTE, 1, 0, 0, 1, 0, 1, 1, 1), sent()[0])
    }

    @Test
    fun whilePlayingACarriedBarGoesToTheCuedPatternNotTheOnePlaying() {
        boot(); patterns(used = List(8) { 0b11 }); openSeq(32); playing(true)
        down(pad(1)); tap(86); up(pad(1)); tap(pad(25)); sent()
        tap(pad(0))
        assertEquals("its length isn't known: asks first", 6 to LcpConstants.PAD_ORANGE, led(0))
        tap(pad(0))
        assertEquals(listOf(listOf(LcpConstants.CMD_CLIP_PASTE, 1, 0, 0, 1, 0, 1, 0, 3)), sent())
    }

    @Test
    fun barRowFollowsThePlayheadAndPulsesWhenElsewhere() {
        boot(); patterns(); openSeq(64); playing(true)
        playhead(0, 17)
        assertEquals(listOf(listOf(LcpConstants.CMD_TRACK_STEPS_GET, 0, 1)), sent())
        assertEquals(6 to white, led(1))
        tap(pad(3))                     // looking elsewhere: no more following
        playhead(0, 33)
        assertEquals(6 to white, led(3))
        assertEquals(9 to white, led(2))
        tap(pad(2)); sent()             // back on the bar playing: follows again
        playhead(0, 48)
        assertEquals(6 to white, led(3))
    }

    @Test
    fun shiftRecordUndoesOnPressAndNeverRecords() {
        boot()
        for (btn in listOf(85, 93)) {
            down(98); down(btn)
            val req = tx.txFm1.last()[6].toInt()
            up(btn); up(98)
            assertEquals(listOf(listOf(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_UNDO)), sent())
            ack(LcpConstants.CMD_UI_NAV, if (btn == 85) 0 else 4, req)
            assertEquals(if (btn == 85) "Undone" else "Nothing left to undo", footer())
        }
        now += 3000; engine.tick(now)
        assertFalse("said for a moment only", footer().contains("undo"))
    }

    @Test
    fun olderFirmwareIsToldApart() {
        boot(OLD_CAPS); patterns(used = List(8) { 0b1 }); tap(86)
        down(pad(24)); tap(pad(25)); up(pad(24))
        assertEquals(listOf(listOf(LcpConstants.CMD_PATTERN_CLONE, 0, 0, 1, 1)), sent())
        down(98); down(93); up(93); up(98)
        assertTrue(sent().isEmpty())
        assertTrue(footer(), footer().contains("newer"))
    }

    // --- The SEL list ---

    private fun str(s: String) = intArrayOf(s.length, *s.map { it.code }.toIntArray())
    private fun menu(flags: Int, gen: Int, depth: Int, n: Int, title: String, first: Int = 0, total: Int = n) =
        fm1(LcpConstants.MSG_MENU, flags, gen, depth, n, 0, first, 0, total and 0x7F, total shr 7, *str(title))
    private fun row(gen: Int, i: Int, type: Int, name: String, value: String = "") =
        fm1(LcpConstants.MSG_MENU_ROW, gen, i, type, *str(name), *str(value))

    @Test
    fun listIsMirroredAndItsRowsDoWhatTheirKindAllows() {
        boot()
        menu(1, 5, 0, 4, "Steps")
        assertEquals(listOf(null, null, null, null), engine.buildUiState().menu?.rows)
        row(5, 0, 2, "COPY"); row(5, 1, 3, "MORE"); row(5, 2, 4, "SWING", "12 %"); row(5, 3, 2 or LcpConstants.MR_OFF, "PASTE")
        val m = engine.buildUiState().menu!!
        assertEquals("Steps", m.title)
        assertEquals(MenuRowKind.VALUE, m.rows[2]?.kind)
        assertEquals("12 %", m.rows[2]?.value)
        engine.menuTap(0); engine.menuTap(2); engine.menuTap(3); engine.menuTurn(2, -1); engine.menuTurn(3, 1)
        assertEquals("a value is never SELed (it would close the list), an unusable row does nothing",
            listOf(listOf(LcpConstants.CMD_MENU_ROW, 5, 0, 0), listOf(LcpConstants.CMD_MENU_ROW, 5, 2, 127)), sent())
        row(4, 0, 2, "STALE")
        assertEquals("COPY", engine.buildUiState().menu?.rows?.get(0)?.name)
        menu(1, 6, 1, 2, "More")
        assertEquals("another list: its rows are on their way", listOf(null, null), engine.buildUiState().menu?.rows)
        menu(0, 7, 0, 0, "")
        assertNull(engine.buildUiState().menu)
    }

    @Test
    fun closingGoesUpLevelByLevelAndAQuestionIsAnswered() {
        boot()
        val home = listOf(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_HOME)
        menu(1, 5, 2, 1, "Deep")
        engine.menuClose()
        assertEquals(listOf(home), sent())
        menu(1, 6, 1, 1, "Sub"); assertEquals(listOf(home), sent())
        menu(1, 7, 0, 1, "Top"); assertEquals(listOf(home), sent())
        menu(0, 8, 0, 0, ""); assertTrue(sent().isEmpty())
        menu(1, 9, 1, 1, "Again"); menu(1, 10, 0, 1, "Top")
        assertTrue("a later list isn't closed by itself", sent().isEmpty())
        menu(3, 10, 0, 1, "Clear pattern?")
        assertTrue(engine.buildUiState().menu!!.isQuestion)
        engine.menuConfirm(); engine.menuBack()
        assertEquals(listOf(listOf(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_SEL), home), sent())
    }

    @Test
    fun valuesAreAskedForAndPicked() {
        boot()
        menu(1, 5, 0, 2, "Steps")
        row(5, 0, 4 or LcpConstants.MR_LIST, "CLOCK", "send"); row(5, 1, 4, "SWING", "12 %")
        engine.menuAskOptions(1); engine.menuPick(1, 0); assertTrue("an amount has none", sent().isEmpty())
        engine.menuAskOptions(0)
        assertEquals(listOf(listOf(LcpConstants.CMD_MENU_ROW, 5, 0, 0, LcpConstants.MENU_OPTS_ASK)), sent())
        fm1(LcpConstants.MSG_MENU_OPTS, 5, 0, 3, 2, 0, 2, *str("internal"), *str("receive"))
        assertEquals(listOf("internal", "receive", null), engine.buildUiState().menu?.options?.names)
        fm1(LcpConstants.MSG_MENU_OPTS, 5, 0, 3, 2, 2, 1, *str("send"))
        val o = engine.buildUiState().menu?.options!!
        assertEquals(listOf("internal", "receive", "send"), o.names); assertEquals(2, o.current)
        engine.menuPick(0, 1)
        assertEquals(listOf(listOf(LcpConstants.CMD_MENU_ROW, 5, 0, 0, 1)), sent())
        menu(1, 6, 1, 1, "Other"); assertNull(engine.buildUiState().menu?.options)
    }

    @Test
    fun pathNamesTheListsAbove() {
        boot()
        menu(1, 5, 0, 1, "Mix"); menu(1, 6, 1, 1, "Settings"); menu(1, 7, 2, 1, "MIDI")
        assertEquals(listOf("Mix", "Settings"), engine.buildUiState().menu?.path)
        menu(3, 7, 2, 1, "Really?"); menu(1, 7, 2, 1, "MIDI")
        assertEquals(listOf("Mix", "Settings"), engine.buildUiState().menu?.path)
        menu(1, 8, 1, 1, "Settings"); assertEquals(listOf("Mix"), engine.buildUiState().menu?.path)
        menu(0, 9, 0, 0, ""); menu(1, 10, 0, 1, "Notes")
        assertEquals(emptyList<String>(), engine.buildUiState().menu?.path)
    }

    @Test
    fun keepaliveDoesNotBlankTheListOfOlderFirmware() {
        boot()
        menu(1, 5, 0, 1, "Mix"); row(5, 0, 2, "COPY")
        now += 7000; engine.tick(now) // (silence: a HELLO goes out)
        assertTrue(sent().any { it.first() == LcpConstants.CMD_HELLO })
        menu(1, 6, 0, 1, "Mix")
        assertEquals("COPY", engine.buildUiState().menu?.rows?.get(0)?.name)
        now += 2000; menu(1, 7, 0, 1, "Mix")
        assertNull("not after a HELLO: another list", engine.buildUiState().menu?.rows?.get(0))
    }

    @Test
    fun fileWindowScrolls() {
        boot()
        menu(5, 5, 1, 2, "Samples", first = 3, total = 200)
        val m = engine.buildUiState().menu!!
        assertTrue(m.isFiles); assertEquals(3, m.first); assertEquals(200, m.total)
        engine.menuTurn(0, 5)
        assertEquals(listOf(listOf(LcpConstants.CMD_MENU_ROW, 5, 0, 5)), sent())
    }
}
