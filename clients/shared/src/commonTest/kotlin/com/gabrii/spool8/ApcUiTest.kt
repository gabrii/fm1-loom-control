package com.gabrii.spool8

import com.gabrii.spool8.engine.ApcKeys
import com.gabrii.spool8.engine.ApcUi
import com.gabrii.spool8.engine.SpoolEngine
import com.gabrii.spool8.engine.PadMotion
import com.gabrii.spool8.engine.SustainState
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.ui.bottomKeys
import com.gabrii.spool8.ui.sideKeys
import kotlin.test.Test

/** The APC on a large screen: lit as the one on the desk would be, and pressed the same. */
class ApcUiTest {
    private val transport = FakeTransport()
    private val engine = SpoolEngine(transport)

    private fun linked(caps: Int = OLD_CAPS) = bootLinkedSession(engine, transport, caps = caps).also { transport.drainLcpCommands() }
    private fun sent() = transport.drainLcpCommands().map { it[5].toInt() and 0x7F }
    private fun tap(note: Int, at: Long) {
        engine.pressApc(note, true, at)
        engine.pressApc(note, false, at + 40)
    }

    @Test
    fun itIsDarkWithoutAnFm1() {
        val apc = engine.buildApcUi()
        assertFalse(apc.isLinked)
        assertTrue(apc.pads.all { it.rgb == null && it.label.isEmpty() && it.level == 0f })
    }

    @Test
    fun padsSayWhatTheyAreInTheTracksOwnColors() {
        linked()
        val pads = engine.buildApcUi().pads
        assertEquals(listOf("S1", "S2", "S16"), listOf(0, 1, 15).map { pads[it].label })
        assertEquals(1f, pads[0].level) // (the scene that plays)
        assertTrue(pads[1].level < 0.3f) // (an empty one)
        assertEquals("T1", pads[32].label)
        // The color of the theme, not the nearest of the APC's own
        assertEquals(Themes.BW.theme.ink[0], pads[32].rgb)
        assertEquals(Themes.BW.theme.ink[7], pads[39].rgb)
    }

    @Test
    fun aPressIsTheApcsOwn() {
        linked()
        tap(ApcKeys.SELECT, 2000L)
        assertTrue(ApcKeys.SELECT in engine.buildApcUi().lit)
        assertEquals("P1", engine.buildApcUi().pads[24].label)

        // An empty pattern: green first, made by the second tap
        tap(ApcKeys.pad(25), 2200L)
        assertEquals(LcpConstants.PAD_GREEN, transport.apcPads[ApcKeys.pad(25)]?.second)
        assertTrue(sent().isEmpty())
        tap(ApcKeys.pad(25), 2400L)
        assertTrue(sent().isNotEmpty())
    }

    @Test
    fun itIsLitAgainWhenTheOneOnTheDeskIsUnplugged() {
        linked()
        val before = engine.buildApcUi()
        engine.onApcDisconnected()
        engine.tick(3000L)
        assertEquals(before, engine.buildApcUi())
    }

    @Test
    fun lightsAreToldOnce() {
        linked()
        assertTrue(engine.consumeApcDirty())
        assertFalse(engine.consumeApcDirty())
        tap(ApcKeys.STOP_ALL, 2000L)
        assertTrue(engine.consumeApcDirty())
    }

    @Test
    fun aButtonWithShiftLetsGoOfIt() {
        linked(ALL_CAPS)
        assertFalse(engine.buildApcUi().isFixedVelocity)
        engine.tapApcWithShift(ApcKeys.VOLUME, 2000L)
        assertTrue(engine.buildApcUi().isFixedVelocity)
        assertFalse(engine.buildApcUi().isShiftHeld)

        // ...unless a finger is on it
        engine.pressApc(ApcKeys.SHIFT, true, 3000L)
        engine.tapApcWithShift(ApcKeys.VOLUME, 3100L)
        assertTrue(engine.buildApcUi().isShiftHeld)
        engine.pressApc(ApcKeys.SHIFT, false, 3200L)
        assertFalse(engine.buildApcUi().isShiftHeld)
    }

    @Test
    fun sustainIsArmedByATap() {
        linked()
        engine.tapSustain(2000L)
        assertEquals(SustainState.ARMED, engine.buildApcUi().sustain)
    }

    @Test
    fun soloMutesTheOthersAndBack() {
        linked()
        engine.toggleTrackSolo(3, 2000L)
        assertEquals(listOf(2), engine.buildUiState().tracks.indices.filter { !engine.buildUiState().tracks[it].isEffectivelyMuted })
        engine.toggleTrackSolo(3, 2500L)
        assertTrue(engine.buildUiState().tracks.none { it.isEffectivelyMuted })
    }

    @Test
    fun aKnobThatIsNotThereTurnsNothing() {
        linked()
        engine.turnKnob(0, 1, 2000L)
        engine.turnKnob(9, 1, 2000L)
        assertTrue(sent().isEmpty())
    }

    @Test
    fun buttonsSayWhichOfTheirTwoPagesIsOpenAndWhatShiftMakesOfThem() {
        fun pan(apc: ApcUi) = bottomKeys(apc).first { it.note == ApcKeys.PAN }.label
        assertEquals("ARP\nLFO", pan(ApcUi()))
        assertEquals("ARP", pan(ApcUi(lit = setOf(ApcKeys.PAN))))
        assertEquals("LFO", pan(ApcUi(blinking = setOf(ApcKeys.PAN))))
        assertEquals(listOf("UNDO", "SEL", "HOME"), sideKeys(ApcUi(isShiftHeld = true)).takeLast(3).map { it.label })
        // As many as there are, each once
        val notes = (bottomKeys(ApcUi()) + sideKeys(ApcUi())).map { it.note }
        assertEquals(14, notes.toSet().size)
    }

    @Test
    fun aCuedScenePulses() {
        linked()
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_MASK, 2, 0b11, 0, 0, 0, 0), 2000L)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_STATE, 3, 0, 1, 0, 0, 2), 2010L)
        engine.tick(2100L)
        assertEquals(PadMotion.PULSE, engine.buildApcUi().pads[1].motion)
        assertEquals(PadMotion.STEADY, engine.buildApcUi().pads[0].motion)
    }

    @Test
    fun theSessionTellsOfItOnlyWhileItIsShown() {
        val rig = SessionRig().start()
        val session = rig.session
        val dark = session.apcState.value
        session.pressApc(ApcKeys.STOP_ALL, true)
        rig.loop.run()
        assertEquals(dark, session.apcState.value)
        session.setApcShown(true)
        rig.loop.run()
        session.pressApc(ApcKeys.SHIFT, true)
        rig.loop.run()
        assertTrue(session.apcState.value.isShiftHeld)
        session.setApcShown(false)
        session.pressApc(ApcKeys.SHIFT, false)
        rig.loop.run()
        assertTrue(session.apcState.value.isShiftHeld)
    }
}
