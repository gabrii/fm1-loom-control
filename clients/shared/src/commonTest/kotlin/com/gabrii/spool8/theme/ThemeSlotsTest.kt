package com.gabrii.spool8.theme

import com.gabrii.spool8.ALL_CAPS
import com.gabrii.spool8.FakeStore
import com.gabrii.spool8.FakeTransport
import com.gabrii.spool8.engine.ApcKeys
import com.gabrii.spool8.engine.LinkStatus
import com.gabrii.spool8.engine.SpoolConfig
import com.gabrii.spool8.engine.SpoolConfigStore
import com.gabrii.spool8.engine.SpoolEngine
import com.gabrii.spool8.lcpFrame
import com.gabrii.spool8.protocol.LcpConstants
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CAPS = ALL_CAPS or LcpConstants.CAP_THEME

private val POUNAMU = Themes.POUNAMU.theme
private val BW = Themes.BW.theme

/** The FM-1's MSG_THEME for [slot]. */
private fun said(slot: Int, theme: FmTheme): ByteArray =
    lcpFrame(LcpConstants.MSG_THEME, slot, *theme.words.flatMap { listOf(it and 0x7F, (it shr 7) and 0x7F, it shr 14) }.toIntArray())

/** The app colored by what is in the FM-1's slots, as the engine has it. */
class ThemeSlotsTest {
    private val transport = FakeTransport()
    private val engine = SpoolEngine(transport)
    private val shown get() = engine.buildUiState().theme

    /** The slots that were asked for since. */
    private fun asked(): List<Int> =
        transport.drainLcpCommands().filter { it[5].toInt() == LcpConstants.CMD_THEME }.map { it[7] - LcpConstants.THEME_READ }.filter { it >= 0 }

    /** [ms] of ticks from [from] on, on a link that stays up, and what was asked for. */
    private fun run(from: Long, ms: Long): List<Int> {
        for (t in from until from + ms step 16) {
            engine.tick(t)
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 0, 0, 0, 0, 0, 0, 0, 0), t)
        }
        return asked()
    }

    private fun sceneState(theme: Int, at: Long) =
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_STATE, 1, 0, 0x7F, 0, 0, theme), at)

    /** TRACK_INFO for T1 to T8 in [theme]'s inks. */
    private fun trackInfos(theme: FmTheme, at: Long) = theme.ink.forEachIndexed { t, c ->
        engine.onFm1MidiMessage(
            lcpFrame(
                LcpConstants.MSG_TRACK_INFO, 1, t, t, 0, 1, 127, c.r * 127 / 255, c.g * 127 / 255, c.b * 127 / 255, 0, 0, 0, 1, 'a'.code, 127,
            ),
            at,
        )
    }

    /** The APC's colors for the tracks. */
    private fun trackPads() = (0..7).map { transport.apcPads[ApcKeys.pad(32 + it)]?.second }

    /** The FM-1 on the cable, its reply to the app's hello, and what it sends with it. */
    private fun link(caps: Int, at: Long) {
        transport.drainLcpCommands()
        engine.onFm1TransportConnected(at)
        val req = transport.drainLcpCommands().last()[6].toInt()
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_HELLO_REPLY, req, 1, 0, 48, caps and 0x7F, caps ushr 7, 8, 32, 36, 1, 0, 1), at + 10,
        )
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 0, 1, 1, 0, 1), at + 20)
        sceneState(2, at + 30)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 1, 1, 1, 0, 1), at + 40)
    }

    @Test
    fun theHelloSaysThatTheAppKnowsOfThem() {
        engine.onFm1TransportConnected(1000L)
        val hello = transport.drainLcpCommands().single()
        assertTrue(((hello[8].toInt() shl 7) and LcpConstants.CAP_THEME) != 0)
    }

    @Test
    fun theFirmwaresOwnAnswersAreTheOriginals() {
        val slots = ThemeSlots(ask = {})
        slots.onLinked(CAPS)
        SLOTS_SENT.forEachIndexed { i, sent ->
            assertEquals(false, slots.onTheme(ByteArray(sent.size) { sent[it].toByte() }), "slot $i: nothing new")
            assertEquals(Themes.originals[i].theme, slots.at(i))
        }
    }

    /** One after another, the one on screen first; and not before all else is there. */
    @Test
    fun theyAreReadOnceLinked() {
        engine.onFm1TransportConnected(1000L)
        transport.drainLcpCommands()
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_HELLO_REPLY, 1, 1, 0, 48, CAPS and 0x7F, CAPS ushr 7, 8, 32, 36, 1, 0, 1), 1010L,
        )
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 0, 1, 1, 0, 1), 1020L)
        sceneState(1, 1030L)
        assertEquals(emptyList(), run(1040L, 300L), "the snapshot is still on its way")
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 1, 1, 1, 0, 1), 1350L)
        assertEquals(listOf(1), run(1360L, 100L))
        engine.onFm1MidiMessage(said(1, POUNAMU), 1470L)
        assertEquals(POUNAMU, shown)
        assertEquals(listOf(0), run(1480L, 100L))
        engine.onFm1MidiMessage(said(0, Themes.TAPE_DECK.theme), 1590L)
        assertEquals(listOf(2), run(1600L, 100L))
        engine.onFm1MidiMessage(said(2, BW), 1710L)
        assertEquals(emptyList(), run(1720L, 5000L), "and not again")
    }

    @Test
    fun aLostAnswerIsAskedForAgain() {
        link(CAPS, 1000L)
        assertEquals(listOf(2, 2, 2), run(1100L, 1400L))
        engine.onFm1MidiMessage(said(2, POUNAMU).let { it.copyOf(it.size - 4) + 0xF7.toByte() }, 2500L)
        assertEquals(BW, shown, "a cut one is none")
        assertEquals(listOf(2), run(2500L, 200L))
        engine.onFm1MidiMessage(said(2, POUNAMU), 2710L)
        assertEquals(POUNAMU, shown)
        assertEquals(0, run(2720L, 100L).single())
    }

    @Test
    fun itEndsWithoutAnyAnswer() {
        link(CAPS, 1000L)
        val all = run(1100L, 60_000L)
        assertEquals(listOf(2, 0, 1), all.distinct())
        assertTrue(all.size in 30..60, "${all.size} times")
        assertEquals(emptyList(), run(61_100L, 5000L))
        assertEquals(BW, shown)
    }

    /** The slot's number stays as it was: what the app draws by has to be the theme itself. */
    @Test
    fun aSlotWrittenOverColorsTheAppAndThePads() {
        link(CAPS, 1000L)
        trackInfos(POUNAMU, 1100L)
        engine.tick(1110L)
        val before = engine.buildUiState()
        engine.onFm1MidiMessage(said(2, POUNAMU), 1120L)
        engine.tick(1130L)
        val after = engine.buildUiState()
        assertNotEquals(before.theme, after.theme)
        assertEquals(POUNAMU, after.theme)
        assertEquals(POUNAMU.panel, after.recPill.bgRgb)
        assertEquals(POUNAMU.faint, after.recPill.fgRgb)
        assertEquals(POUNAMU.pads, trackPads())
        // Another one picked on the FM-1
        sceneState(1, 1200L)
        assertEquals(Themes.BLUEPRINT.theme, shown)
        sceneState(2, 1210L)
        assertEquals(POUNAMU, shown)
    }

    /** An FM-1 from before the slots: nothing is asked, and the three are the three. */
    @Test
    fun anEarlierFirmwareHasTheOriginals() {
        link(ALL_CAPS, 1000L)
        assertEquals(emptyList(), run(1100L, 3000L))
        Themes.originals.forEachIndexed { i, its ->
            sceneState(i, 5000L + i)
            trackInfos(its.theme, 5000L + i)
            assertEquals(its.theme, shown)
        }
        assertEquals(BW.pads, trackPads())
    }

    /** The same FM-1 back again has its colors meanwhile; with an earlier firmware on it, it has none of them. */
    @Test
    fun everyLinkReadsThemAgain() {
        link(CAPS, 1000L)
        engine.onFm1MidiMessage(said(2, POUNAMU), 1100L)
        engine.onFm1TransportDisconnected()
        assertEquals(POUNAMU, shown)
        assertEquals(emptyList(), run(1200L, 1000L))
        link(CAPS, 3000L)
        assertEquals(POUNAMU, shown)
        assertEquals(listOf(2), run(3100L, 200L))
        engine.onFm1MidiMessage(said(2, Themes.TAPE_DECK.theme), 3310L)
        assertEquals(Themes.TAPE_DECK.theme, shown)
        engine.onFm1TransportDisconnected()
        link(ALL_CAPS, 5000L)
        assertEquals(BW, shown)
        assertEquals(emptyList(), run(5100L, 1000L))
    }

    /** It's the FM-1's answer to anybody: an app that it has dropped must not take it for a sign of life. */
    @Test
    fun aThemeIsNoSignOfLife() {
        link(CAPS, 1000L)
        var t = 1100L
        while (engine.buildUiState().linkStatus != LinkStatus.OFFLINE && t < 60_000L) {
            engine.tick(t)
            engine.onFm1MidiMessage(said(2, BW), t)
            t += 100L
        }
        assertEquals(LinkStatus.OFFLINE, engine.buildUiState().linkStatus)
    }

    @Test
    fun theSettingsCanNameAnotherTheme() {
        link(CAPS, 1000L)
        engine.onFm1MidiMessage(said(2, Themes.TAPE_DECK.theme), 1100L)
        trackInfos(Themes.BLUEPRINT.theme, 1110L)
        engine.updateConfig(SpoolConfig(displayTheme = Themes.BLUEPRINT), 1120L)
        assertEquals(Themes.BLUEPRINT.theme, shown)
        assertEquals(Themes.BLUEPRINT.theme.pads, trackPads())
        // (its tracks too, which the FM-1 has in its own theme's inks)
        engine.updateConfig(SpoolConfig(displayTheme = Themes.POUNAMU), 1130L)
        assertEquals(POUNAMU, shown)
        assertEquals(POUNAMU.pads, trackPads())
        assertEquals(POUNAMU.ink, engine.buildUiState().tracks.map { it.inkRgb })
        engine.updateConfig(SpoolConfig(displayTheme = null), 1150L)
        assertEquals(Themes.TAPE_DECK.theme, shown)
    }
}

/** What the settings keep of the theme to show. */
class DisplayThemeTest {
    private val store = FakeStore()
    private val config = SpoolConfigStore(store)

    @Test
    fun anEarlierAppsNumberIsRead() {
        assertNull(config.load().displayTheme)
        for ((number, its) in listOf(-1 to null, 0 to Themes.TAPE_DECK, 1 to Themes.BLUEPRINT, 2 to Themes.BW, 3 to null, 99 to null)) {
            store.values["theme_override"] = number
            assertEquals(its, config.load().displayTheme, "$number")
        }
    }

    /** Also over the number: to follow the FM-1 again is a choice of its own. */
    @Test
    fun aThemeOfAnyIdIsKept() {
        store.values["theme_override"] = 1
        for (its in listOf(AppTheme("pounamu", POUNAMU), AppTheme("a theme of the library's", Themes.BW.theme), null, Themes.BW, null)) {
            config.save(config.load().copy(displayTheme = its))
            assertEquals(its, config.load().displayTheme)
        }
    }

    /** As of an app that kept no colors: then it follows the FM-1. */
    @Test
    fun aThemeWithoutItsColorsIsNone() {
        store.values["display_theme"] = "a theme of the library's"
        assertNull(config.load().displayTheme)
        store.values["display_theme_colors"] = "no colors"
        assertNull(config.load().displayTheme)
    }
}
