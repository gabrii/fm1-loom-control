package com.gabrii.spool8

import com.gabrii.spool8.engine.BATTERY_USB
import com.gabrii.spool8.engine.LinkStatus
import com.gabrii.spool8.engine.SpoolConfig
import com.gabrii.spool8.engine.HeaderPillUi
import com.gabrii.spool8.engine.SpoolEngine
import com.gabrii.spool8.engine.TrackStatusKind
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.theme.Themes
import kotlin.test.Test

class SpoolEngineTest {

    @Test
    fun bootHandshakeLightsExactBwTrackColorsAndScenesMode() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport)

        val ui = engine.buildUiState()
        assertEquals(LinkStatus.LINKED, ui.linkStatus)
        assertEquals("T1", ui.headerTrackText)
        assertEquals("S1", ui.sceneText)
        assertEquals("SCNS 1", ui.modePill.text)
        assertEquals("120.0", ui.bpmText)

        // APC Row 5 (T1..T8 -> pad notes 0..7): exact b/w palette
        val expectedApc = intArrayOf(56, 36, 13, 41, 9, 21, 48, 8)
        for (col in 0 until 8) {
            val pad = SpoolEngine.indexToPad(32 + col)
            assertEquals(expectedApc[col], transport.apcPads[pad]?.second)
            assertEquals(if (col == 0) 6 else 2, transport.apcPads[pad]?.first)
        }

        // CLIP_STOP (82) lit white; S1 active bright white; S2 empty dim10 white
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[82])
        assertEquals(6 to LcpConstants.PAD_WHITE, transport.apcPads[SpoolEngine.indexToPad(0)])
        assertEquals(0 to LcpConstants.PAD_WHITE, transport.apcPads[SpoolEngine.indexToPad(1)])
    }

    @Test
    fun scenesGreenCreateAndTwoSecondRedDeleteGuardsWorkExactly() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        val padS2 = SpoolEngine.indexToPad(1)
        // First tap on empty S2 arms green create confirmation without sending SCENE_CREATE
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padS2.toByte(), 127), 2000L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), padS2.toByte(), 0), 2020L)
        assertEquals(6 to LcpConstants.PAD_GREEN, transport.apcPads[padS2])
        assertTrue(transport.drainLcpCommands().isEmpty())

        // Second tap on same S2 sends SCENE_CREATE
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padS2.toByte(), 127), 2100L)
        val createCmds = transport.drainLcpCommands()
        assertEquals(1, createCmds.size)
        assertEquals(LcpConstants.CMD_SCENE_CREATE, createCmds[0][5].toInt() and 0xFF)
        assertEquals(1, createCmds[0][7].toInt() and 0xFF) // scene index 1 (S2)

        // Simulate firmware reporting S2 exists now
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_MASK, 2, 0b11, 0, 0, 0, 0), 2150L)

        // Hold filled S2 for 2000 ms -> arms solid RED delete guard
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padS2.toByte(), 127), 3000L)
        engine.tick(4950L)
        assertEquals(LcpConstants.PAD_WHITE, transport.apcPads[padS2]?.second)
        engine.tick(5000L)
        assertEquals(6 to LcpConstants.PAD_RED, transport.apcPads[padS2])
        assertTrue(transport.drainLcpCommands().isEmpty())

        // Release stays armed RED; next tap sends SCENE_CLEAR
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), padS2.toByte(), 0), 6100L)
        assertEquals(6 to LcpConstants.PAD_RED, transport.apcPads[padS2])
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padS2.toByte(), 127), 6200L)
        val clearCmds = transport.drainLcpCommands()
        assertEquals(1, clearCmds.size)
        assertEquals(LcpConstants.CMD_SCENE_CLEAR, clearCmds[0][5].toInt() and 0xFF)
        assertEquals(1, clearCmds[0][7].toInt() and 0xFF)
    }

    @Test
    fun bpmUnisonBlinkDrivesPlayWhiteAndRecArmRedTogetherWhileStopAllStaysSolidInSeq() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)

        // Firmware reports playing + live recording at 120.0 BPM (beat = 500ms, onMs = 140ms)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 2, 1, 3, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
            2000L,
        )
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[81]) // not in Sequencer -> STOP ALL off
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[91]) // PLAY pulses white
        assertEquals(LcpConstants.BTN_RED, transport.apcBtns[85]) // REC ARM pulses red

        // Halfway through beat (200ms later) -> PLAY and REC ARM OFF together
        engine.tick(2200L)
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[91])
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[85])

        // Enter Sequencer while playing -> STOP ALL lights solid white and stays solid across beat-off ticks!
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 2250L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[81])

        // Next beat (500ms after start) -> PLAY & REC ARM ON together, STOP ALL stays solid white
        engine.tick(2500L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[81])
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[91])
        assertEquals(LcpConstants.BTN_RED, transport.apcBtns[85])

        // Beat-off tick again -> STOP ALL STILL solid white while PLAY turns off
        engine.tick(2700L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[81])
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[91])
    }

    @Test
    fun oneClickLatchingSustainHoldsAndReleasesPianoNotes() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Select T2 (synth track ch 2)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 1, 1, 0, 10), 1100L)
        transport.drainMidiNotes()

        // 1 click Sustain (CC 64 = 127) with no keys held -> ARMED
        engine.onApcKeysMessage(byteArrayOf(0xB0.toByte(), 64, 127), 1200L)
        assertEquals("Sustain ARMED", engine.buildUiState().footerText)

        // Play & release C4 (60) -> switches to ON and suppresses Note Off
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 60, 100), 1250L)
        engine.onApcKeysMessage(byteArrayOf(0x80.toByte(), 60, 0), 1300L)
        val notesWhileSustained = transport.drainMidiNotes()
        assertEquals(1, notesWhileSustained.size)
        assertEquals(0x91, notesWhileSustained[0][0].toInt() and 0xFF) // ch 2 note on

        // 1 click Sustain again -> releases sustained C4 and disarms
        engine.onApcKeysMessage(byteArrayOf(0xB0.toByte(), 64, 127), 1400L)
        val released = transport.drainMidiNotes()
        assertEquals(1, released.size)
        assertEquals(0x81, released[0][0].toInt() and 0xFF) // ch 2 note off
        assertEquals(60, released[0][1].toInt() and 0xFF)
    }

    @Test
    fun discreteEnumEncoderTakesSevenTicksPerStep() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport, SpoolConfig(sensitivity = 1))
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Describe PID 0 (K1) as a 5-option enum (lo=0, hi=4 -> span=4 -> 7 ticks per step)
        val nameBytes = "mode".encodeToByteArray()
        val txtBytes = "sine".encodeToByteArray()
        val descPayload = mutableListOf(
            2, 0, 0, LcpConstants.PF_AVAIL,
            0, 0, 4, 0, 0, 0,
            nameBytes.size,
        )
        nameBytes.forEach { descPayload.add(it.toInt()) }
        descPayload.add(txtBytes.size)
        txtBytes.forEach { descPayload.add(it.toInt()) }
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_PARAM_DESC, *descPayload.toIntArray()), 1100L)
        transport.drainLcpCommands()

        // 6 positive ticks should not send yet
        repeat(6) {
            engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 1200L + it)
        }
        assertTrue(transport.drainLcpCommands().isEmpty())

        // 7th positive tick sends PARAM_DELTA +1
        engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 1210L)
        val cmds = transport.drainLcpCommands()
        assertEquals(1, cmds.size)
        assertEquals(LcpConstants.CMD_PARAM_DELTA, cmds[0][5].toInt() and 0xFF)
        assertEquals(1, cmds[0][9].toInt() and 0xFF)
    }

    @Test
    fun soloUsesBuiltInNoteMuteUpdatesLedsImmediatelyAndModesStayExclusive() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Hold SOLO (83) + tap T2 pad -> mutes all other 7 tracks via built-in note mute (k=0)
        // and lights Row 3/4 red LEDs immediately WHILE Solo is still held.
        val padT2 = SpoolEngine.indexToPad(33)
        val padT5 = SpoolEngine.indexToPad(36)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 2000L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT2.toByte(), 127), 2020L)

        // Check immediate red LEDs BEFORE releasing SOLO
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[SpoolEngine.indexToPad(16)]) // T1 Row 3 red
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[SpoolEngine.indexToPad(24)]) // T1 Row 4 red
        assertEquals(0 to 0, transport.apcPads[SpoolEngine.indexToPad(17)]) // T2 unmuted
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[SpoolEngine.indexToPad(20)]) // T5 Row 3 red

        val firstSoloCmds = transport.drainLcpCommands()
        assertEquals(7, firstSoloCmds.size)
        assertTrue(firstSoloCmds.all { (it[5].toInt() and 0xFF) == LcpConstants.CMD_MUTE_SET })
        assertTrue(firstSoloCmds.all { (it[7].toInt() and 0xFF) == 0 }) // kind=0 built-in note mute
        assertTrue(firstSoloCmds.all { (it[10].toInt() and 0xFF) == 1 }) // val=1 mute
        assertEquals(setOf(0, 2, 3, 4, 5, 6, 7), firstSoloCmds.map { it[8].toInt() and 0xFF }.toSet())

        // Still holding SOLO -> tap T5 switches solo exclusively to T5 (only 2 delta commands: mute T2, unmute T5)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT5.toByte(), 127), 2040L)
        val switchSoloCmds = transport.drainLcpCommands()
        assertEquals(2, switchSoloCmds.size)
        assertEquals(1, switchSoloCmds[0][8].toInt() and 0xFF) // T2 -> mute (1)
        assertEquals(1, switchSoloCmds[0][10].toInt() and 0xFF)
        assertEquals(4, switchSoloCmds[1][8].toInt() and 0xFF) // T5 -> unmute (0)
        assertEquals(0, switchSoloCmds[1][10].toInt() and 0xFF)
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[SpoolEngine.indexToPad(17)]) // T2 now red
        assertEquals(0 to 0, transport.apcPads[SpoolEngine.indexToPad(20)]) // T5 now unmuted

        // Release SOLO -> stays in Scenes mode with T5 soloed
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 2060L)
        assertEquals("SCNS 1", engine.buildUiState().modePill.text)

        // Hold MUTE (84) + tap T2 -> unmutes T2 right back in alongside T5 using same note mute
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 84, 127), 2100L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT2.toByte(), 127), 2120L)
        assertEquals(0 to 0, transport.apcPads[SpoolEngine.indexToPad(17)]) // T2 red cleared while MUTE still held
        val unmuteT2Cmds = transport.drainLcpCommands()
        assertEquals(1, unmuteT2Cmds.size)
        assertEquals(0, unmuteT2Cmds[0][7].toInt() and 0xFF) // kind=0 note mute
        assertEquals(1, unmuteT2Cmds[0][8].toInt() and 0xFF) // T2
        assertEquals(0, unmuteT2Cmds[0][10].toInt() and 0xFF) // unmute
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 84, 0), 2140L)

        // Hold SOLO + tap T5 twice: first re-solos T5 (mutes T2), second unmutes all 8 tracks
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 2200L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT5.toByte(), 127), 2220L)
        assertEquals(1, transport.drainLcpCommands().size) // only T2 muted
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT5.toByte(), 127), 2240L)
        val unmuteAllCmds = transport.drainLcpCommands()
        assertEquals(7, unmuteAllCmds.size)
        assertTrue(unmuteAllCmds.all { (it[10].toInt() and 0xFF) == 0 }) // all unmuted
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 2260L)

        // Short-tap SOLO toggles DRUMS <-> HOME; CLIP STOP toggles SCENES <-> HOME
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 2300L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 2320L)
        assertEquals("DRMS", engine.buildUiState().modePill.text)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 2340L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 2360L)
        assertEquals("HOME", engine.buildUiState().modePill.text)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 82, 127), 2380L)
        assertEquals("SCNS 1", engine.buildUiState().modePill.text)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 82, 127), 2400L)
        assertEquals("HOME", engine.buildUiState().modePill.text)
    }

    @Test
    fun rawLiveMetersReflectFm1LevelImmediatelyWithZeroArtificialDrag() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        engine.tick(2000L)

        // Peak 100 rises immediately
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 100, 0, 0, 0, 0, 0, 0, 0), 2000L)
        assertTrue(engine.buildUiState().tracks[0].meterNormalized > 0.75f)

        // Drop to 0 falls IMMEDIATELY with zero artificial drag/decay
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 2, 0, 0, 0, 0, 0, 0, 0, 0), 2010L)
        assertEquals(0f, engine.buildUiState().tracks[0].meterNormalized, 0.0001f)
        assertEquals(0 to 0, transport.apcPads[SpoolEngine.indexToPad(16)])
        assertEquals(0 to 0, transport.apcPads[SpoolEngine.indexToPad(24)])
    }

    @Test
    fun patternSelectorShowsTrackColorAndGuardsCreateAndDelete() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Select T2 (cyan = APC 36) and set P1 filled (bit 0 of track 2 -> bit index 8 -> u1 bit 1 = 0x02)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 1, 1, 0, 10), 1100L)
        val patPayload = IntArray(27)
        patPayload[0] = 3 // rev
        // p0..p7 = 0, c0..c7 = 0x7F
        for (i in 0 until 8) patPayload[9 + i] = 0x7F
        // u0..u9 (64-bit mask): track 2 P1 is bit 8 -> byte u1 (index 17+1=18), bit 1
        patPayload[18] = 1 shl 1
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_PATTERN_STATE, *patPayload), 1120L)
        transport.drainLcpCommands()

        // Light active meters on Rows 3–4 first so we prove Pattern Select clears Row 3 cleanly
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 120, 120, 120, 120, 120, 120, 120, 120),
            1150L,
        )
        assertTrue((transport.apcPads[SpoolEngine.indexToPad(16)]?.second ?: 0) != 0)

        // Tap SELECT (86) -> Exclusive PATTERNS view: Row 3 is cleanly OFF, Row 4 shows P1–P8
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 86, 127), 1200L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 86, 0), 1220L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[86])
        assertEquals("PAT", engine.buildUiState().modePill.text)
        for (c in 0 until 8) {
            assertEquals(0 to 0, transport.apcPads[SpoolEngine.indexToPad(16 + c)])
        }
        assertEquals(6 to 36, transport.apcPads[SpoolEngine.indexToPad(24)]) // P1 active cyan
        assertEquals(0 to LcpConstants.PAD_WHITE, transport.apcPads[SpoolEngine.indexToPad(25)]) // P2 empty

        // Subsequent meter packets must NOT overwrite Row 3 or Row 4 while in PATTERNS view
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_METERS, 2, 125, 125, 125, 125, 125, 125, 125, 125),
            1250L,
        )
        for (c in 0 until 8) {
            assertEquals(0 to 0, transport.apcPads[SpoolEngine.indexToPad(16 + c)])
        }
        assertEquals(6 to 36, transport.apcPads[SpoolEngine.indexToPad(24)])

        // Single tap empty P2 -> green create confirm; second tap -> PATTERN_SELECT(trk=1, pat=1)
        val padP2 = SpoolEngine.indexToPad(25)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padP2.toByte(), 127), 1300L)
        assertEquals(6 to LcpConstants.PAD_GREEN, transport.apcPads[padP2])
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padP2.toByte(), 127), 1350L)
        val cmds = transport.drainLcpCommands()
        assertEquals(1, cmds.size)
        assertEquals(LcpConstants.CMD_PATTERN_SELECT, cmds[0][5].toInt() and 0xFF)
        assertEquals(1, cmds[0][7].toInt() and 0xFF) // trk 1 (T2)
        assertEquals(1, cmds[0][8].toInt() and 0xFF) // pat 1 (P2)
    }

    @Test
    fun drumSequencerPersistsAfterReleaseAndFollowsPlayheadAcrossPages() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Enter DRUMS mode via short tap SOLO (83)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 1100L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 1120L)

        // Hold Kick pad (index 0 -> padNote 32) -> sends Note On + DRUM_STEPS_GET(all)
        val kickPad = SpoolEngine.indexToPad(0)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), kickPad.toByte(), 127), 1200L)
        val lcpAfterHold = transport.drainLcpCommands()
        assertTrue(lcpAfterHold.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_DRUM_STEPS_GET })
        assertEquals("Drum: Kick", engine.buildUiState().headerPageText)

        // Toggle step 0 (index 16 -> padNote 16) while holding Kick -> DRUM_STEP_TOGGLE
        val step0Pad = SpoolEngine.indexToPad(16)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), step0Pad.toByte(), 127), 1250L)
        val toggles = transport.drainLcpCommands()
        assertEquals(1, toggles.size)
        assertEquals(LcpConstants.CMD_DRUM_STEP_TOGGLE, toggles[0][5].toInt() and 0xFF)

        // Release Kick -> sequencer remains open showing ALL DRUMS
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), kickPad.toByte(), 0), 1300L)
        assertEquals("Drum Seq", engine.buildUiState().headerPageText)
        // With the FM-1's own screen under it, the header names that one's page
        engine.isFm1ScreenShown = true
        val page = engine.buildUiState().run { "$headerSectionText $headerPageText" }
        assertTrue(page, "Drum" !in page)
        engine.isFm1ScreenShown = false
        assertEquals("Drum Seq", engine.buildUiState().headerPageText)
        assertTrue(engine.buildUiState().footerText.contains("ALL DRUMS"))

        // Report 32-step drum pattern and playing state, then PLAYHEAD at step 18 (page 1)
        val dsPayload = IntArray(39)
        dsPayload[0] = 4 // rev
        dsPayload[1] = 0 // trk 0 (T1)
        dsPayload[2] = LcpConstants.NONE7 // all 11 sounds
        dsPayload[3] = 0 // page 0
        dsPayload[4] = 32 // len_lo
        dsPayload[5] = 0 // len_hi
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_DRUM_STEPS, *dsPayload), 1350L)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 5, 1, 0, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
            1360L,
        )
        transport.drainLcpCommands()

        // Playhead moves to step 18 -> auto-follows to page 1 and requests steps for page 1
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_PLAYHEAD, 0, 18, 0), 1400L)
        val pageReqs = transport.drainLcpCommands()
        assertEquals(1, pageReqs.size)
        assertEquals(LcpConstants.CMD_DRUM_STEPS_GET, pageReqs[0][5].toInt() and 0xFF)
        assertEquals(1, pageReqs[0][9].toInt() and 0xFF) // page 1
    }

    @Test
    fun shiftDoesNotSwapKnobLayoutAndShiftStopTriggersPanic() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Provide PID 0 (master) descriptor so K1 is active
        val nb = "master".encodeToByteArray()
        val tb = "100".encodeToByteArray()
        engine.onFm1MidiMessage(
            lcpFrame(
                LcpConstants.MSG_PARAM_DESC, 2, 0, 0, LcpConstants.PF_AVAIL,
                0, 0, 127, 0, 100, 0,
                nb.size, *nb.map { it.toInt() and 0x7F }.toIntArray(),
                tb.size, *tb.map { it.toInt() and 0x7F }.toIntArray(),
            ),
            1180L,
        )
        // Hold SHIFT (98): the knob rows stay the top four and the current FM-1 screen (never LFO/Filter)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), 1200L)
        val uiShift = engine.buildUiState()
        assertTrue(!uiShift.shiftActive)

        // Turning K1 while Shift is held still targets PID 0 (master), NOT PID 8
        engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 1220L)
        val encCmds = transport.drainLcpCommands()
        assertEquals(1, encCmds.size)
        assertEquals(LcpConstants.CMD_PARAM_DELTA, encCmds[0][5].toInt() and 0xFF)
        assertEquals(0, encCmds[0][8].toInt() and 0xFF)

        // Shift + SELECT (86) -> sends FM-1 SEL (UI_NAV_SEL = 0) without entering Patterns
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 86, 127), 1240L)
        val selCmds = transport.drainLcpCommands()
        assertEquals(1, selCmds.size)
        assertEquals(LcpConstants.CMD_UI_NAV, selCmds[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_SEL, selCmds[0][7].toInt() and 0xFF)
        assertEquals("SEL", engine.buildUiState().footerText)

        // Shift + STOP ALL CLIPS (81) -> sends FM-1 HOME (UI_NAV_HOME = 3)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 1250L)
        val cmds = transport.drainLcpCommands()
        assertEquals(1, cmds.size)
        assertEquals(LcpConstants.CMD_UI_NAV, cmds[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_HOME, cmds[0][7].toInt() and 0xFF)
        assertEquals("Home", engine.buildUiState().footerText)

        // Release Shift after Shift+Select/Stop All -> must NOT fire tap-to-cycle-view!
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 98, 0), 1280L)
        assertTrue(transport.drainLcpCommands().isEmpty())

        // Entering Scenes mode (CLIP STOP = 82) when not on Arrange (r2Page=10) sends UI_NAV_HOME;
        // when already on Arrange (r2Page=0), does NOT toggle to Song!
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 82, 127), 1300L) // SCENES -> FREE
        assertTrue(transport.drainLcpCommands().isEmpty())
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 82, 127), 1320L) // FREE -> SCENES (r2Page=10)
        val sceneHomeCmds = transport.drainLcpCommands()
        assertEquals(1, sceneHomeCmds.size)
        assertEquals(LcpConstants.UI_NAV_HOME, sceneHomeCmds[0][7].toInt() and 0xFF)

        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 3, 0, 0, 0, 0), 1340L) // now on Arrange (0)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 82, 127), 1360L) // SCENES -> FREE
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 82, 127), 1380L) // FREE -> SCENES (r2Page=0)
        assertTrue(transport.drainLcpCommands().isEmpty())
    }

    @Test
    fun patternSelectKeepsTheMutedColumnsRedAboveThePatterns() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        var now = 1100L
        var rev = 2
        fun press(note: Int) {
            now += 50
            engine.onApcControlMessage(byteArrayOf(0x90.toByte(), note.toByte(), 127), now)
            engine.onApcControlMessage(byteArrayOf(0x80.toByte(), note.toByte(), 0), now + 10)
        }
        fun noteMutes(mask: Int) {
            now += 600
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_MUTE_STATE, rev++, mask, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), now)
        }
        fun pad(row: Int, trk: Int) = transport.apcPads[SpoolEngine.indexToPad((row - 1) * 8 + trk - 1)]
        val red = 2 to LcpConstants.PAD_RED
        val off = 0 to 0

        // Pattern select, first with the scene pads on (as at the start): T4 muted is red on Row 3 only
        noteMutes(1 shl 3)
        press(86)
        val pattern4 = pad(4, 4)
        val scene4 = pad(1, 4)
        val scene12 = pad(2, 4)
        assertEquals(red, pad(3, 4))
        assertEquals(off, pad(3, 5))
        assertTrue(red != pattern4 && red != scene4 && red != scene12)

        // No pad mode: all three rows above the patterns, the patterns as they were
        press(82)
        assertEquals(listOf(red, red, red, pattern4), (1..4).map { pad(it, 4) })
        assertEquals(listOf(off, off, off), (1..3).map { pad(it, 5) })

        // Mutes that change meanwhile
        noteMutes(1 shl 4)
        assertEquals(listOf(off, off, off), (1..3).map { pad(it, 4) })
        assertEquals(listOf(red, red, red), (1..3).map { pad(it, 5) })
        noteMutes(1 shl 3)

        // Drum pads: Row 3 again, the drums' own colors above
        press(83)
        assertEquals(red, pad(3, 4))
        assertTrue(red != pad(1, 4) && red != pad(2, 4))
    }

    @Test
    fun holdMuteTogglesStandardNoteMuteImmediatelyAndClearsStuckMixMute() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Hold MUTE (84) + tap Track 4 pad (index 35 -> padNote 3)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 84, 127), 1100L)
        val padT4 = SpoolEngine.indexToPad(35)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT4.toByte(), 127), 1150L)

        // Red mute LEDs must apply IMMEDIATELY while MUTE is still held
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[SpoolEngine.indexToPad(19)])
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[SpoolEngine.indexToPad(27)])

        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), padT4.toByte(), 0), 1180L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 84, 0), 1200L)

        val cmds = transport.drainLcpCommands()
        assertEquals(1, cmds.size)
        assertEquals(LcpConstants.CMD_MUTE_SET, cmds[0][5].toInt() and 0xFF)
        assertEquals(0, cmds[0][7].toInt() and 0xFF) // kind 0 = standard note mute
        assertEquals(3, cmds[0][8].toInt() and 0xFF) // track 4 (0-based 3)
        assertEquals(1, cmds[0][10].toInt() and 0xFF) // explicit mute = 1

        // Simulate FM-1 MUTE_STATE reporting T4 note-muted (bit 3 = 8)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_MUTE_STATE, 2, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            1250L,
        )
        val t4Row = engine.buildUiState().tracks[3]
        assertEquals("mute", t4Row.statusText)
        assertTrue(t4Row.isEffectivelyMuted)

        // Simulate leftover stuck Mix-page audio mute on T1 (mx0 bits 0..1 = 1) with no note mute
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_MUTE_STATE, 3, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0),
            1700L,
        )
        assertTrue(engine.buildUiState().tracks[0].isEffectivelyMuted)
        // Unmuting T1 via Hold Mute clears BOTH the stuck mix audio mute (k=1, v=0) AND note mute (k=0, v=0)
        val padT1 = SpoolEngine.indexToPad(32)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 84, 127), 1800L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT1.toByte(), 127), 1820L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 84, 0), 1840L)
        val rescueCmds = transport.drainLcpCommands()
        assertTrue(rescueCmds.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_MUTE_SET && (it[7].toInt() and 0xFF) == 1 && (it[8].toInt() and 0xFF) == 0 && (it[10].toInt() and 0xFF) == 0 })
        assertTrue(rescueCmds.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_MUTE_SET && (it[7].toInt() and 0xFF) == 0 && (it[8].toInt() and 0xFF) == 0 && (it[10].toInt() and 0xFF) == 0 })
    }

    @Test
    fun droppedStateBoundaryEndAutoRecoversSoMuteAndPatternUpdatesNeverFreeze() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Begin snapshot without ever delivering STATE_BOUNDARY(end)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 0, 2, 1, 0, 2), 2000L)

        // Keep sending 15 Hz track meters (must NOT reset the snapshot/sync watchdog)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 80, 0, 0, 0, 0, 0, 0, 0), 3000L)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 2, 80, 0, 0, 0, 0, 0, 0, 0), 4000L)

        // At 2500ms after snapStartMs, tick() auto-recovers inSnap and requests state again
        engine.tick(4600L)
        val recoveryCmds = transport.drainLcpCommands()
        assertTrue(recoveryCmds.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_GET_STATE })

        // Subsequent MUTE_STATE immediately updates UI and APC LEDs again
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_MUTE_STATE, 4, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            4650L,
        )
        assertTrue(engine.consumeUiDirty())
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[SpoolEngine.indexToPad(16)])
    }

    @Test
    fun lcpWireHeaderUsesUnifiedLpPrefixAndIgnoresLegacyLcFrames() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        engine.onFm1TransportConnected(1000L)

        val hellos = transport.drainLcpCommands()
        assertEquals(1, hellos.size)
        assertEquals(0xF0, hellos[0][0].toInt() and 0xFF)
        assertEquals(0x7D, hellos[0][1].toInt() and 0xFF)
        assertEquals(0x4C, hellos[0][2].toInt() and 0xFF) // 'L'
        assertEquals(0x50, hellos[0][3].toInt() and 0xFF) // 'P'
        assertEquals(0x01, hellos[0][4].toInt() and 0xFF)
        assertEquals(LcpConstants.CMD_HELLO, hellos[0][5].toInt() and 0xFF)

        // Legacy 7D 4C 43 ("LC") HELLO_REPLY must be ignored
        val legacyReply = lcpFrame(
            LcpConstants.MSG_HELLO_REPLY,
            1, 1, 0, 34, 0x3F, 0, 8, 32, 36, 1, 0, 1,
        )
        legacyReply[3] = 0x43 // deprecated 'C'
        engine.onFm1MidiMessage(legacyReply, 1010L)
        assertEquals(LinkStatus.LINKING, engine.buildUiState().linkStatus)
    }

    @Test
    fun anFm1ThatHasDroppedTheAppIsAskedAgainThoughItAnswersTheMirror() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        engine.tick(2000L)
        transport.drainLcpCommands()

        // It has started again: nothing of its own accord, but the mirror's request every 5 s is still answered
        for (t in 3000L..12_000L step 250L) {
            if (t % 5000L == 0L) engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_MIRROR_INFO, 1, 2, 0, 0, 0, 0, 0), t)
            engine.tick(t)
        }
        val asked = transport.drainLcpCommands().count { (it[5].toInt() and 0xFF) == LcpConstants.CMD_HELLO }
        assertTrue("asked who is there: $asked", asked > 0)
    }

    @Test
    fun staleUsbQueueFramesBeforeMatchingHelloReplyAreDiscarded() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport, initialReqId = 41)
        engine.onFm1TransportConnected(1000L)

        val hellos = transport.drainLcpCommands()
        assertEquals(1, hellos.size)
        val sentReq = hellos[0][6].toInt() and 0xFF
        assertEquals(42, sentReq)

        // Stale frames draining from FM-1's 192 B USB sx_out_q before matching HELLO_REPLY(42)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_MUTE_STATE, 9, 0x7F, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            1005L,
        )
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_METERS, 9, 120, 120, 0, 0, 0, 0, 0, 0),
            1006L,
        )
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 1, 99, 1, 0, 9),
            1007L,
        )
        // Even a stale HELLO_REPLY from an older session with a different req ID must be discarded
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_HELLO_REPLY, 1, 1, 0, 34, 0x3F, 0, 8, 32, 36, 1, 0, 1),
            1008L,
        )
        assertEquals(LinkStatus.LINKING, engine.buildUiState().linkStatus)
        assertTrue(engine.buildUiState().tracks.none { it.isEffectivelyMuted })

        // Deferred matching HELLO_REPLY(42) followed by STATE_BOUNDARY(begin/end) links cleanly
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_HELLO_REPLY, sentReq, 1, 0, 34, 0x3F, 0, 8, 32, 36, 1, 0, 1),
            1020L,
        )
        assertEquals(LinkStatus.SYNCING, engine.buildUiState().linkStatus)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 0, sentReq, 1, 0, 1), 1025L)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 1, sentReq, 1, 0, 1), 1030L)
        assertEquals(LinkStatus.LINKED, engine.buildUiState().linkStatus)
    }

    @Test
    fun continuousKnobDeltasCoalesceToRespectUsbRxPacingWithoutDroppingTicks() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)

        // Register continuous parameter (span 0..127 -> 1 tick per step) on K1 (pid 0)
        val nameBytes = "Cut".encodeToByteArray()
        val txtBytes = "64".encodeToByteArray()
        val descPayload = mutableListOf(
            2, 0, 0, LcpConstants.PF_AVAIL,
            0, 0, 127, 0, 64, 0,
            nameBytes.size,
        )
        nameBytes.forEach { descPayload.add(it.toInt()) }
        descPayload.add(txtBytes.size)
        txtBytes.forEach { descPayload.add(it.toInt()) }
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_PARAM_DESC, *descPayload.toIntArray()), 1100L)
        transport.drainLcpCommands()

        // First tick sends immediately (0 ms latency)
        engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 2000L)
        val first = transport.drainLcpCommands()
        assertEquals(1, first.size)
        assertEquals(LcpConstants.CMD_PARAM_DELTA, first[0][5].toInt() and 0xFF)
        assertEquals(1, first[0][9].toInt() and 0xFF)

        // Rapid burst of 5 ticks within 10 ms -> coalesced (not spammed onto USB RX ring)
        for (i in 1..5) {
            engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 2000L + i * 2L)
        }
        assertTrue(transport.drainLcpCommands().isEmpty())
        assertTrue(engine.isActivelyAnimating())

        // Once 18 ms elapses, tick() flushes ONE coalesced CMD_PARAM_DELTA carrying +5
        engine.tick(2018L)
        val coalesced = transport.drainLcpCommands()
        assertEquals(1, coalesced.size)
        assertEquals(LcpConstants.CMD_PARAM_DELTA, coalesced[0][5].toInt() and 0xFF)
        assertEquals(5, coalesced[0][9].toInt() and 0xFF)

        // Queued delta on Track 1 is cleared cleanly if user switches track before flush
        engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 2022L)
        val padT2 = SpoolEngine.indexToPad(33)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT2.toByte(), 127), 2025L)
        transport.drainLcpCommands() // drain CMD_SELECT_TRACK
        engine.tick(2050L)
        assertTrue(transport.drainLcpCommands().isEmpty())
    }

    @Test
    fun holdFilledPatternAndTapEmptyClonesPatternWithoutTriggeringSelect() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Select T2 and mark P1 filled (track 2 bit 0 -> bit 8 -> byte u1 bit 1)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 1, 1, 0, 10), 1100L)
        val patPayload = IntArray(27)
        patPayload[0] = 3
        for (i in 0 until 8) patPayload[9 + i] = 0x7F
        patPayload[18] = 1 shl 1 // T2 P1 filled
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_PATTERN_STATE, *patPayload), 1120L)
        transport.drainLcpCommands()

        // Open Pattern Select
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 86, 127), 1200L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 86, 0), 1220L)

        // Hold filled P1 (index 24) and tap empty P5 (index 28)
        val padP1 = SpoolEngine.indexToPad(24)
        val padP5 = SpoolEngine.indexToPad(28)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padP1.toByte(), 127), 1300L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padP5.toByte(), 127), 1400L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), padP5.toByte(), 0), 1450L)
        // Releasing P1 afterwards must NOT fire CMD_PATTERN_SELECT(P1)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), padP1.toByte(), 0), 1500L)

        val cmds = transport.drainLcpCommands()
        assertEquals(1, cmds.size)
        assertEquals(LcpConstants.CMD_PATTERN_CLONE, cmds[0][5].toInt() and 0xFF)
        assertEquals(1, cmds[0][7].toInt() and 0xFF) // trk 1 (T2)
        assertEquals(0, cmds[0][8].toInt() and 0xFF) // src P1 (0)
        assertEquals(4, cmds[0][9].toInt() and 0xFF) // dst P5 (4)
        assertEquals(1, cmds[0][10].toInt() and 0xFF) // flags=1 (switch to dst)

        // Older firmware returning LCP_ERR_UNSUP (2) displays a friendly footer message
        val cloneReq = cmds[0][6].toInt() and 0xFF
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_ACK, cloneReq, LcpConstants.CMD_PATTERN_CLONE, 2, 4),
            1550L,
        )
        assertTrue(engine.buildUiState().footerText.contains("firmware"))
    }

    @Test
    fun tweakingKnobsMarksThemTouchedFor900MsThenExpires() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)

        // Register available params on K1 (pid 0) and K6 (pid 5)
        for (pid in listOf(0, 5)) {
            val nm = "P$pid".encodeToByteArray()
            val tx = "50".encodeToByteArray()
            val p = mutableListOf(2, 0, pid, LcpConstants.PF_AVAIL, 0, 0, 127, 0, 50, 0, nm.size)
            nm.forEach { p.add(it.toInt()) }
            p.add(tx.size)
            tx.forEach { p.add(it.toInt()) }
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_PARAM_DESC, *p.toIntArray()), 1100L)
        }

        // Twist K1 (CC 48) and K6 (CC 53) simultaneously
        engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 2000L)
        engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 53, 1), 2050L)
        val uiHot = engine.buildUiState()
        assertTrue(uiHot.row1Knobs[0].isTouched)
        assertTrue(!uiHot.row1Knobs[1].isTouched)
        assertTrue(uiHot.row2Knobs[1].isTouched)

        // After 900 ms for K1 (t=2920), K1 expires while K6 stays highlighted until 2950
        engine.tick(2920L)
        val uiMid = engine.buildUiState()
        assertTrue(!uiMid.row1Knobs[0].isTouched)
        assertTrue(uiMid.row2Knobs[1].isTouched)

        engine.tick(3000L)
        assertTrue(!engine.buildUiState().row2Knobs[1].isTouched)
    }

    @Test
    fun homeModeShowsFourRowMetersAndShiftTapCyclesViews() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Toggle Scenes off via CLIP STOP (82) -> enters HOME (PadMode.FREE); arrows stay OFF when nothing to paginate
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 82, 127), 1100L)
        assertEquals("HOME", engine.buildUiState().modePill.text)
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[66])
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[67])

        // Quick tap SHIFT (98) < 350 ms -> CMD_UI_NAV(1 = next page)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), 1150L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 98, 0), 1250L)
        val tapCmds = transport.drainLcpCommands()
        assertEquals(1, tapCmds.size)
        assertEquals(LcpConstants.CMD_UI_NAV, tapCmds[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_VIEW_NEXT, tapCmds[0][7].toInt() and 0xFF)

        // Holding SHIFT >= 350 ms just to peek at LFO/Filter knobs does NOT cycle page on release
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), 1300L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 98, 0), 1700L)
        assertTrue(transport.drainLcpCommands().isEmpty())

        // High meter peak on T1 fills ALL 4 rows above Row 5 (Rows 1..4)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 120, 0, 0, 0, 0, 0, 0, 0), 1750L)
        for (row in 0 until 4) {
            assertTrue("Row ${row + 1} should be lit", (transport.apcPads[SpoolEngine.indexToPad(row * 8)]?.second ?: 0) != 0)
        }

        // Muting T1 in Home view lights ALL 4 rows dim red
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 84, 127), 1800L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), SpoolEngine.indexToPad(32).toByte(), 127), 1820L)
        for (row in 0 until 4) {
            assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[SpoolEngine.indexToPad(row * 8)])
        }
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 84, 0), 1840L)

        // Opening Pattern Select in Home view clears ALL 3 upper rows (0..23) but for the muted T1's red
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 86, 127), 1900L)
        for (i in 0 until 24) {
            val expected = if (i % 8 == 0) 2 to LcpConstants.PAD_RED else 0 to 0
            assertEquals(expected, transport.apcPads[SpoolEngine.indexToPad(i)])
        }
    }

    @Test
    fun shiftVolumeTogglesFixedKeyVelocityToFm1BuiltIn127() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 1, 1, 0, 10), 1100L)
        transport.drainMidiNotes()

        // Default: preserves live key velocity (42)
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 60, 42), 1200L)
        engine.onApcKeysMessage(byteArrayOf(0x80.toByte(), 60, 0), 1220L)
        val liveNotes = transport.drainMidiNotes()
        assertEquals(42, liveNotes[0][2].toInt() and 0x7F)

        // SHIFT + VOLUME (68) -> fixed velocity (127), told on the screen only
        val shiftVolume = { ms: Long ->
            engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), ms)
            engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 68, 127), ms + 10)
            engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 98, 0), ms + 20)
        }
        shiftVolume(1300L)
        assertTrue(transport.apcBtns[68] != LcpConstants.BTN_WHITE)
        assertTrue(engine.buildUiState().fixedVelocity)

        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 64, 31), 1350L)
        engine.onApcKeysMessage(byteArrayOf(0x80.toByte(), 64, 0), 1370L)
        val fixedNotes = transport.drainMidiNotes()
        assertEquals(LcpConstants.FM1_DEFAULT_KEY_VEL, fixedNotes[0][2].toInt() and 0x7F)

        // Once more -> as played again
        shiftVolume(1400L)
        assertTrue(!engine.buildUiState().fixedVelocity)
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 64, 31), 1450L)
        assertEquals(31, transport.drainMidiNotes()[0][2].toInt() and 0x7F)
    }

    @Test
    fun panSendAndDeviceButtonsDualDestinationAndSolidBlinkLeds() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Start on Home/Arrange (page 0)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 1, 0, 0, 0, 0), 1050L)
        transport.drainLcpCommands()

        // 1st presses: VOLUME -> GLO_MIX (14), PAN -> ARP (5), SEND -> FX_SENDS (15), DEVICE -> EDIT (6)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 68, 127), 1090L)
        assertEquals(LcpConstants.UI_NAV_GLO_MIX, transport.drainLcpCommands().single()[7].toInt() and 0xFF)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 69, 127), 1100L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 70, 127), 1120L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 71, 127), 1150L)
        val firstCmds = transport.drainLcpCommands()
        assertEquals(3, firstCmds.size)
        assertEquals(LcpConstants.UI_NAV_ARP, firstCmds[0][7].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_FX_SENDS, firstCmds[1][7].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_EDIT, firstCmds[2][7].toInt() and 0xFF)

        // GLO Mix (page 28) lights VOLUME, FX Sends (page 18) SEND; pressing SEND again stays there
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 0, 0, 0, 28), 1200L)
        assertEquals(listOf(LcpConstants.BTN_WHITE, LcpConstants.BTN_OFF, LcpConstants.BTN_OFF, LcpConstants.BTN_OFF), (68..71).map { transport.apcBtns[it] })
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 3, 0, 0, 0, 18), 1220L)
        assertEquals(listOf(LcpConstants.BTN_OFF, LcpConstants.BTN_OFF, LcpConstants.BTN_WHITE, LcpConstants.BTN_OFF), (68..71).map { transport.apcBtns[it] })
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 70, 127), 1230L)
        assertEquals(LcpConstants.UI_NAV_FX_SENDS, transport.drainLcpCommands()[0][7].toInt() and 0xFF)

        // ARP Players (page 24) -> PAN (69) solid white; 2nd press on PAN -> LFO (17)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 4, 0, 0, 0, 24), 1250L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[69])
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 69, 127), 1260L)
        assertEquals(LcpConstants.UI_NAV_LFO, transport.drainLcpCommands()[0][7].toInt() and 0xFF)

        // LFO (page 22) -> PAN (69) blinking; pressing PAN again returns to ARP (5)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 5, 0, 0, 0, 22), 1270L)
        assertEquals(LcpConstants.BTN_BLINK, transport.apcBtns[69])
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 69, 127), 1280L)
        assertEquals(LcpConstants.UI_NAV_ARP, transport.drainLcpCommands()[0][7].toInt() and 0xFF)

        // EDIT Engine (page 4) -> DEVICE (71) solid white; 2nd press on DEVICE -> ENV (16)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 6, 0, 0, 0, 4), 1300L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[71])
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 71, 127), 1310L)
        assertEquals(LcpConstants.UI_NAV_ENV, transport.drainLcpCommands()[0][7].toInt() and 0xFF)

        // ENV Amp Env (page 10) -> DEVICE (71) blinking; pressing DEVICE again returns to EDIT (6)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 7, 0, 0, 0, 10), 1320L)
        assertEquals(LcpConstants.BTN_BLINK, transport.apcBtns[71])
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 71, 127), 1330L)
        assertEquals(LcpConstants.UI_NAV_EDIT, transport.drainLcpCommands()[0][7].toInt() and 0xFF)
    }

    @Test
    fun theHeaderNamesTheKitSoundEditedAndTheTrackListWritesNamesSmall() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        var rev = 1
        fun info(trk0: Int, eng: Int, name: String) = engine.onFm1MidiMessage(
            lcpFrame(
                LcpConstants.MSG_TRACK_INFO, rev++, trk0, trk0, 0, eng, 0, 127, 0, 0, 0, 0, 0, name.length,
                *name.map { it.code }.toIntArray(),
            ),
            1040L,
        )
        fun shows(trk0: Int, inst0: Int, sound0: Int, page: Int): HeaderPillUi? {
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, rev++, trk0, inst0, sound0, page), 1050L)
            return engine.buildUiState().headerDrum
        }
        info(0, LcpConstants.EG_KIT, "Loom")
        info(1, 0, "finger bass")

        // The track list in small letters; the header keeps the FM-1's own
        assertEquals("loom", engine.buildUiState().tracks[0].name)
        assertEquals("finger bass", engine.buildUiState().tracks[1].name)
        assertEquals("T2", SpoolEngine(FakeTransport()).buildUiState().tracks[1].name) // (nothing heard yet)
        shows(0, 0, 0, 4)
        assertEquals("Loom", engine.buildUiState().headerSoundText)

        // Each sound's own tag, no two the same, in its pad's color
        val tags = (0..10).map { shows(0, 0, it, 5)!! }
        assertEquals("CGA", tags[7].text)
        assertEquals(11, tags.map { it.text }.toSet().size)
        assertEquals(LcpConstants.DRUM_RGB.toList(), tags.map { it.bgRgb })
        assertEquals(LcpConstants.Rgb8(0, 0, 0), tags[2].fgRgb)       // on yellow
        assertEquals(LcpConstants.Rgb8(255, 255, 255), tags[6].fgRgb) // on blue

        // The kit's envelope and its steps too; not the whole kit's pages, Mix, a synth or COND
        assertEquals("SNR", shows(0, 0, 1, 10)?.text)
        assertEquals("SNR", shows(0, 0, 1, 2)?.text)
        for (page in listOf(0, 13, 16, 28)) assertNull(shows(0, 0, 1, page))
        assertNull(shows(1, 1, 1, 4))
        assertNull(shows(LcpConstants.AUX_BRAIN, 0, 1, 4))
    }

    @Test
    fun viewButtonsStayOnASpecialTrackWithoutThatPage() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        var now = 1050L
        var rev = 1
        fun shows(trk0: Int, page: Int, inst0: Int = 6) {
            now += 20
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, rev++, trk0, inst0, 0, page), now)
            transport.drainLcpCommands()
        }
        fun press(note: Int): List<Pair<Int, Int>> {
            now += 20
            engine.onApcControlMessage(byteArrayOf(0x90.toByte(), note.toByte(), 127), now)
            return transport.drainLcpCommands().map { (it[5].toInt() and 0xFF) to (it[7].toInt() and 0xFF) }
        }
        fun nav(op: Int) = listOf(LcpConstants.CMD_UI_NAV to op)
        fun footer() = engine.buildUiState().footerText
        val none = emptyList<Pair<Int, Int>>()
        val pan = 69
        val send = 70
        val device = 71

        // A track's envelope stays the view on the next track; on COND it is the engine page, solid
        shows(5, 10, inst0 = 5)
        shows(6, 10)
        assertEquals(LcpConstants.BTN_BLINK, transport.apcBtns[device])
        shows(LcpConstants.AUX_BRAIN, 4)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[device])

        // DEVICE's 2nd press: no envelope on any of them, so nothing is sent and the light stays
        val editPage = mapOf(LcpConstants.AUX_BRAIN to 4, LcpConstants.AUX_PUNCH to 21, LcpConstants.AUX_WEAVE to 4)
        for ((trk0, page) in editPage) {
            shows(trk0, page)
            assertEquals(none, press(device))
            assertEquals("${LcpConstants.AUX_NAMES[trk0]} has no envelope", footer())
            assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[device])
        }
        // From another page it still opens the track's own
        shows(LcpConstants.AUX_BRAIN, 28)
        assertEquals(nav(LcpConstants.UI_NAV_EDIT), press(device))

        // PAN: COND has the arp's Chords and Weave, THROW its Weave, neither an LFO; WEAVE and MOD have none of them
        for (trk0 in listOf(LcpConstants.AUX_BRAIN, LcpConstants.AUX_PUNCH)) {
            shows(trk0, editPage.getValue(trk0))
            assertEquals(nav(LcpConstants.UI_NAV_ARP), press(pan))
            shows(trk0, 27)
            assertEquals(none, press(pan))
            assertEquals("${LcpConstants.AUX_NAMES[trk0]} has no LFO", footer())
        }
        shows(LcpConstants.AUX_BRAIN, 42)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[pan])
        assertEquals(none, press(pan))
        assertEquals("COND has no LFO", footer())
        for ((trk0, page) in mapOf(LcpConstants.AUX_WEAVE to 4, LcpConstants.AUX_MOD to 37)) {
            shows(trk0, page)
            assertEquals(none, press(pan))
            assertEquals("${LcpConstants.AUX_NAMES[trk0]} has no arp", footer())
        }

        // SEND: only MOD has none; the FX strips go to the instrument, as on the FM-1
        assertEquals(none, press(send))
        assertEquals("MOD has no sends", footer())
        for ((trk0, page) in editPage + mapOf(LcpConstants.AUX_FX1 to 19)) {
            shows(trk0, page)
            assertEquals(nav(LcpConstants.UI_NAV_FX_SENDS), press(send))
        }

        // The pad and the button in quick succession, before the FM-1 has answered: the button is for the track tapped
        val pad7 = SpoolEngine.indexToPad(38)
        val pad8 = SpoolEngine.indexToPad(39)
        shows(LcpConstants.AUX_BRAIN, 4)
        shows(6, 4)
        assertEquals(listOf(LcpConstants.CMD_SELECT_TRACK to LcpConstants.AUX_BRAIN), press(pad8))
        assertEquals(none, press(device))
        shows(LcpConstants.AUX_BRAIN, 4)
        assertEquals(listOf(LcpConstants.CMD_SELECT_TRACK to 6), press(pad7))
        assertEquals(nav(LcpConstants.UI_NAV_ENV), press(device))
    }

    @Test
    fun trackSequencerStopAllEntryStepPadsLengthBarsAndPagination() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Select T2 (cyan = APC 36) and mark playing
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 1, 1, 0, 4), 1050L)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 3, 1, 0, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
            1060L,
        )
        transport.drainLcpCommands()

        // Tap STOP ALL CLIPS (81) while playing -> opens TRACK_SEQ WITHOUT stopping playback!
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 1100L)
        val openCmds = transport.drainLcpCommands()
        assertEquals(2, openCmds.size)
        assertTrue(openCmds.none { (it[5].toInt() and 0xFF) == LcpConstants.CMD_TRANSPORT_SET })
        assertEquals(LcpConstants.CMD_UI_NAV, openCmds[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_SEQ, openCmds[0][7].toInt() and 0xFF)
        assertEquals(LcpConstants.CMD_TRACK_STEPS_GET, openCmds[1][5].toInt() and 0xFF)
        assertEquals("SEQ", engine.buildUiState().modePill.text)

        // Firmware reports stopped + 32-step pattern with step 0 active (bit 0) and steps 1..3 length tail (0x0E)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 4, 0, 0, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
            1120L,
        )
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_STEPS, 5, 1, 0, 32, 0, 0x01, 0, 0, 0x0E, 0, 0, 0, 0, 0),
            1130L,
        )
        assertEquals(6 to 36, transport.apcPads[SpoolEngine.indexToPad(16)]) // step 1 onset bright cyan
        assertEquals(1 to 36, transport.apcPads[SpoolEngine.indexToPad(17)]) // step 2 tail dim cyan
        assertEquals(1 to 36, transport.apcPads[SpoolEngine.indexToPad(19)]) // step 4 tail dim cyan
        assertEquals(0 to LcpConstants.PAD_WHITE, transport.apcPads[SpoolEngine.indexToPad(20)]) // step 5 empty dim white
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[66]) // page 0 -> ◀ off
        assertEquals(LcpConstants.BTN_BLINK, transport.apcBtns[67]) // 32 steps -> ▶ blinking
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[81]) // STOP ALL lit white in stopped SEQ

        // Press & release step pad 5 (index 20) -> sends CMD_STEP_PAD down=1 then down=0
        val padS5 = SpoolEngine.indexToPad(20)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padS5.toByte(), 127), 1200L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), padS5.toByte(), 0), 1260L)
        val stepCmds = transport.drainLcpCommands()
        assertEquals(2, stepCmds.size)
        assertEquals(LcpConstants.CMD_STEP_PAD, stepCmds[0][5].toInt() and 0xFF)
        assertEquals(4, stepCmds[0][9].toInt() and 0xFF) // stepOfs 4
        assertEquals(1, stepCmds[0][10].toInt() and 0xFF) // down=1
        assertEquals(0, stepCmds[1][10].toInt() and 0xFF) // down=0

        // Tap ▶ (67) -> paginates to page 1 (Steps 17–32)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 67, 127), 1300L)
        val pageCmds = transport.drainLcpCommands()
        assertEquals(1, pageCmds.size)
        assertEquals(LcpConstants.CMD_TRACK_STEPS_GET, pageCmds[0][5].toInt() and 0xFF)
        assertEquals(1, pageCmds[0][8].toInt() and 0xFF) // page 1
        assertEquals(LcpConstants.BTN_BLINK, transport.apcBtns[66]) // page 1 -> ◀ blinks
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[67]) // last page -> ▶ off

        // Tap STOP ALL CLIPS (81) again while stopped -> exits SEQ back to METERS and unwatches (0x7E)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 1400L)
        val exitCmds = transport.drainLcpCommands()
        assertEquals(1, exitCmds.size)
        assertEquals(LcpConstants.CMD_TRACK_STEPS_GET, exitCmds[0][5].toInt() and 0xFF)
        assertEquals(0x7E, exitCmds[0][8].toInt() and 0xFF)
    }

    @Test
    fun sharedSequencerShowsAKitsStepsInItsDrumsColor() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        fun engineOf(eng: Int) = engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_INFO, 1, 0, 0, 0, eng, 0, 127, 0, 0, 0, 0, 0, 1, 'x'.code, 36), 1040L,
        )
        fun colorOfStep1(drum: Int): Int {
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 0, 0, drum - 1, 2), 1200L)
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_STEPS, 5, 0, 0, 16, 0, 0x01, 0, 0, 0, 0, 0, 0, 0, 0), 1210L)
            return transport.apcPads[SpoolEngine.indexToPad(16)]!!.second
        }
        engineOf(LcpConstants.EG_KIT)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 1100L)
        assertEquals("SEQ", engine.buildUiState().modePill.text)
        for (drum in 1..11) assertEquals("drum $drum", LcpConstants.DRUM_COLORS[drum - 1], colorOfStep1(drum))
        engineOf(LcpConstants.EG_KIT + 1)
        assertEquals("a synth: its track's", colorOfStep1(1), colorOfStep1(5))
    }

    @Test
    fun recAndRecArmHoldMirrorRecordSettingsWithoutRecordingAndTapOnRelease() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // 1. Hold REC (93) past 220 ms -> sends UI_NAV_REC_HOLD_ON; turning K5 tweaks settings; release sends OFF and NEVER records
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 93, 127), 2000L)
        assertTrue(transport.drainLcpCommands().isEmpty())
        engine.tick(2250L)
        val holdOnCmds = transport.drainLcpCommands()
        assertEquals(1, holdOnCmds.size)
        assertEquals(LcpConstants.CMD_UI_NAV, holdOnCmds[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_REC_HOLD_ON, holdOnCmds[0][7].toInt() and 0xFF)

        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 93, 0), 2500L)
        val holdOffCmds = transport.drainLcpCommands()
        assertEquals(1, holdOffCmds.size)
        assertEquals(LcpConstants.UI_NAV_REC_HOLD_OFF, holdOffCmds[0][7].toInt() and 0xFF)

        // 2. Quick tap REC (93) < 350 ms -> fires CMD_RECORD_SET(1 = REC + PLAY) on release
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 93, 127), 3000L)
        assertTrue(transport.drainLcpCommands().isEmpty())
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 93, 0), 3120L)
        val tapRecCmds = transport.drainLcpCommands()
        assertEquals(1, tapRecCmds.size)
        assertEquals(LcpConstants.CMD_RECORD_SET, tapRecCmds[0][5].toInt() and 0xFF)
        assertEquals(1, tapRecCmds[0][7].toInt() and 0xFF)

        // 3. Quick tap REC ARM (85) while stopped -> fires CMD_RECORD_SET(2 = step arm) on release
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 85, 127), 4000L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 85, 0), 4100L)
        val tapArmCmds = transport.drainLcpCommands()
        assertEquals(1, tapArmCmds.size)
        assertEquals(LcpConstants.CMD_RECORD_SET, tapArmCmds[0][5].toInt() and 0xFF)
        assertEquals(2, tapArmCmds[0][7].toInt() and 0xFF)

        // 4. Hold REC ARM (85) + immediate K5 twist (< 220 ms) -> enters REC_HOLD_ON and does NOT record on release
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 85, 127), 5000L)
        engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 52, 1), 5050L) // K5 turn
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 85, 0), 5150L)
        val twistCmds = transport.drainLcpCommands()
        assertTrue(twistCmds.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_UI_NAV && (it[7].toInt() and 0xFF) == LcpConstants.UI_NAV_REC_HOLD_ON })
        assertTrue(twistCmds.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_UI_NAV && (it[7].toInt() and 0xFF) == LcpConstants.UI_NAV_REC_HOLD_OFF })
        assertTrue(twistCmds.none { (it[5].toInt() and 0xFF) == LcpConstants.CMD_RECORD_SET })
    }

    @Test
    fun auxTracksBidirectionalSyncAndNativeConductorKeys() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()
        transport.drainMidiNotes()

        // 1. FM-1 scrolls ALGORITHM onto COND (ui_trk=8, inst_trk=0 T1 kit, page=4 Engine)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, LcpConstants.AUX_BRAIN, 0, 0, 4), 1100L)
        val condUi = engine.buildUiState()
        assertEquals("COND", condUi.headerTrackText)
        assertEquals("Conductor", condUi.headerSoundText)
        assertEquals("Engine", condUi.headerPageText)
        // None of T1..T8 should stay highlighted; only COND is selected in auxTracks
        assertTrue(condUi.tracks.none { it.isSelected })
        assertEquals(listOf(true, false, false, false), condUi.auxTracks.map { it.isSelected })
        // APC Row 5 pad for T1 (last inst track) is dim (mode 2), NOT bright-selected (mode 6)
        assertEquals(2, transport.apcPads[SpoolEngine.indexToPad(32)]?.first)

        // 2. Playing APC keys while on COND routes via CMD_BRAIN_KEY (0x1C) even though instTrack T1 is a kit
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 60, 100), 1200L)
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 64, 100), 1210L)
        engine.onApcKeysMessage(byteArrayOf(0x80.toByte(), 60, 0), 1250L)
        engine.onApcKeysMessage(byteArrayOf(0x80.toByte(), 64, 0), 1260L)
        val brainCmds = transport.drainLcpCommands()
        assertEquals(4, brainCmds.size)
        assertTrue(brainCmds.all { (it[5].toInt() and 0xFF) == LcpConstants.CMD_BRAIN_KEY })
        assertEquals(60 to 1, (brainCmds[0][7].toInt() and 0xFF) to (brainCmds[0][8].toInt() and 0xFF))
        assertEquals(64 to 1, (brainCmds[1][7].toInt() and 0xFF) to (brainCmds[1][8].toInt() and 0xFF))
        assertEquals(60 to 0, (brainCmds[2][7].toInt() and 0xFF) to (brainCmds[2][8].toInt() and 0xFF))
        assertEquals(64 to 0, (brainCmds[3][7].toInt() and 0xFF) to (brainCmds[3][8].toInt() and 0xFF))
        // Zero raw MIDI NoteOn/NoteOff leaked to T1's kit channel
        assertTrue(transport.drainMidiNotes().isEmpty())

        // 3. Sustain on COND survives track switch back to T2 and releases via CMD_BRAIN_KEY(note, 0)
        engine.onApcKeysMessage(byteArrayOf(0xB0.toByte(), 64, 127), 1300L) // arm sustain
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 67, 100), 1310L) // press G4 -> sustain ON
        engine.onApcKeysMessage(byteArrayOf(0x80.toByte(), 67, 0), 1320L)   // release G4 -> sustained
        transport.drainLcpCommands()
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 3, 1, 1, 0, 4), 1350L) // back to T2
        engine.onApcKeysMessage(byteArrayOf(0xB0.toByte(), 64, 127), 1400L) // disarm sustain -> releases G4 on COND
        val susOffCmds = transport.drainLcpCommands()
        assertEquals(1, susOffCmds.size)
        assertEquals(LcpConstants.CMD_BRAIN_KEY, susOffCmds[0][5].toInt() and 0xFF)
        assertEquals(67, susOffCmds[0][7].toInt() and 0xFF)
        assertEquals(0, susOffCmds[0][8].toInt() and 0xFF)

        // 4. Tapping COND / THROW / WEAVE / MOD buttons on the app sends CMD_SELECT_TRACK(8/9/12/13)
        for (auxId in listOf(LcpConstants.AUX_BRAIN, LcpConstants.AUX_PUNCH, LcpConstants.AUX_WEAVE, LcpConstants.AUX_MOD)) {
            engine.selectAuxTrack(auxId, 1500L)
        }
        val selCmds = transport.drainLcpCommands()
        assertEquals(
            listOf(LcpConstants.AUX_BRAIN, LcpConstants.AUX_PUNCH, LcpConstants.AUX_WEAVE, LcpConstants.AUX_MOD),
            selCmds.map { it[7].toInt() and 0xFF },
        )

        // 5. Opening Sequencer (STOP ALL CLIPS) while on COND watches trk=8 and renders steps in aux lime green (16)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 4, LcpConstants.AUX_BRAIN, 1, 0, 4), 1600L)
        transport.drainLcpCommands()
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 1650L)
        val seqCmds = transport.drainLcpCommands()
        assertTrue(seqCmds.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_TRACK_STEPS_GET && (it[7].toInt() and 0xFF) == LcpConstants.AUX_BRAIN })
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_STEPS, 5, LcpConstants.AUX_BRAIN, 0, 16, 0, 0x01, 0, 0, 0, 0, 0, 0, 0, 0),
            1660L,
        )
        val limeApc = LcpConstants.nearestApcColor(150.0, 250.0, 40.0)
        assertEquals(6 to limeApc, transport.apcPads[SpoolEngine.indexToPad(16)])
    }

    @Test
    fun stepMoveArrowsCrossPageReleaseAndShiftUpDownEngineStep() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 1, 1, 0, 2), 1050L)
        // Enter Track Seq with 32-step pattern and step 15 active on Page 0
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 1100L)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_STEPS, 3, 1, 0, 32, 0, 0x00, 0x00, 0x02, 0, 0, 0, 0, 0, 0),
            1120L,
        )
        transport.drainLcpCommands()

        // Hold step 15 (index 31) -> ◀/▶ blink (STEP_MOVE) and send UI_NAV 11 / 10
        val pad15 = SpoolEngine.indexToPad(31)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), pad15.toByte(), 127), 1200L)
        assertEquals(LcpConstants.BTN_BLINK, transport.apcBtns[66])
        assertEquals(LcpConstants.BTN_BLINK, transport.apcBtns[67])
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 67, 127), 1220L) // ▶ move right
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 66, 127), 1240L) // ◀ move left
        val mvCmds = transport.drainLcpCommands()
        assertTrue(mvCmds.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_UI_NAV && (it[7].toInt() and 0xFF) == LcpConstants.UI_NAV_STEP_MOVE_RIGHT })
        assertTrue(mvCmds.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_UI_NAV && (it[7].toInt() and 0xFF) == LcpConstants.UI_NAV_STEP_MOVE_LEFT })

        // Firmware reports step moved across boundary onto Page 1 (pg=1, steps=0x01, held=0x01)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_STEPS, 4, 1, 1, 32, 0, 0x01, 0, 0, 0, 0, 0, 0x01, 0, 0),
            1260L,
        )
        assertEquals(6 to LcpConstants.PAD_WHITE, transport.apcPads[SpoolEngine.indexToPad(16)])

        // Releasing original pad 15 clears trackHeldMask (pad 0 no longer stuck white!) and sends STEP_PAD down=0
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), pad15.toByte(), 0), 1300L)
        val relCmds = transport.drainLcpCommands()
        assertEquals(1, relCmds.size)
        assertEquals(LcpConstants.CMD_STEP_PAD, relCmds[0][5].toInt() and 0xFF)
        assertEquals(15, relCmds[0][9].toInt() and 0xFF)
        assertEquals(0, relCmds[0][10].toInt() and 0xFF)
        assertEquals(6 to 36, transport.apcPads[SpoolEngine.indexToPad(16)]) // bright cyan onset, not stuck white!

        // Hold Shift + tap ▲ (64, prev per presetUpDir=-1) & ▼ (65, next) -> engine prev/next;
        // releasing Shift (< 350 ms) must NOT emit VIEW_NEXT!
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), 2000L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 64, 127), 2050L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 65, 127), 2100L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 98, 0), 2150L)
        val engCmds = transport.drainLcpCommands()
        assertEquals(2, engCmds.size)
        assertEquals(LcpConstants.UI_NAV_ENGINE_PREV, engCmds[0][7].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_ENGINE_NEXT, engCmds[1][7].toInt() and 0xFF)
        assertTrue(engCmds.none { (it[7].toInt() and 0xFF) == LcpConstants.UI_NAV_VIEW_NEXT })

        // Long unused Shift hold (>= 350 ms) -> emits nothing on lift; quick unused tap (< 350 ms) -> VIEW_NEXT
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), 3000L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 98, 0), 3400L)
        assertTrue(transport.drainLcpCommands().isEmpty())
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), 4000L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 98, 0), 4120L)
        val tapCmds = transport.drainLcpCommands()
        assertEquals(1, tapCmds.size)
        assertEquals(LcpConstants.UI_NAV_VIEW_NEXT, tapCmds[0][7].toInt() and 0xFF)
    }

    @Test
    fun heldDrumUpDownStepsSingleDrumKitPresetAndAuditionsWhenStopped() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Enter Drums mode (tap SOLO 83 without holding any track pad)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 1100L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 1140L)
        transport.drainLcpCommands()
        transport.drainMidiNotes()

        // Hold Kick pad (index 0 -> drum 1)
        val kickPad = SpoolEngine.indexToPad(0)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), kickPad.toByte(), 127), 1200L)
        transport.drainLcpCommands()
        transport.drainMidiNotes()

        // Tap ▼ (65, dir +1 under default presetUpDir=-1) while stopped -> sends CMD_PRESET_STEP(trk=0, +1, snd=0) + audition noteOn
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 65, 127), 1250L)
        val cmds = transport.drainLcpCommands()
        assertEquals(1, cmds.size)
        assertEquals(LcpConstants.CMD_PRESET_STEP, cmds[0][5].toInt() and 0xFF)
        assertEquals(0, cmds[0][7].toInt() and 0xFF)  // kitTrack - 1
        assertEquals(1, cmds[0][8].toInt() and 0xFF)  // dir +1
        assertEquals(0, cmds[0][9].toInt() and 0xFF)  // snd 0 (Kick)
        val audNotes = transport.drainMidiNotes()
        assertEquals(1, audNotes.size)
        assertEquals(0x90, audNotes[0][0].toInt() and 0xF0)
        assertTrue(engine.buildUiState().footerText.contains("Kick"))
        assertTrue(engine.buildUiState().footerText.contains("▲▼ kit"))

        // While playing: tap ▲ (64, dir -1) -> sends CMD_PRESET_STEP(0, -1, 0) WITHOUT extra audition noteOn
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 2, 1, 0, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
            1300L,
        )
        transport.drainLcpCommands()
        transport.drainMidiNotes()
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 64, 127), 1350L)
        val playCmds = transport.drainLcpCommands()
        assertEquals(1, playCmds.size)
        assertEquals(LcpConstants.CMD_PRESET_STEP, playCmds[0][5].toInt() and 0xFF)
        assertEquals(0x7F, playCmds[0][8].toInt() and 0xFF) // s7(-1) = 0x7F
        assertEquals(0, playCmds[0][9].toInt() and 0xFF)    // snd 0
        assertTrue(transport.drainMidiNotes().isEmpty())

        // Release Kick pad -> tap ▼ (65) now sends normal 2-arg whole-kit CMD_PRESET_STEP (no 3rd snd byte)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), kickPad.toByte(), 0), 1400L)
        transport.drainLcpCommands()
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 65, 127), 1450L)
        val kitCmds = transport.drainLcpCommands()
        assertEquals(1, kitCmds.size)
        assertEquals(LcpConstants.CMD_PRESET_STEP, kitCmds[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.NONE7, kitCmds[0][7].toInt() and 0xFF)
        assertEquals(1, kitCmds[0][8].toInt() and 0xFF)
        assertEquals(0xF7, kitCmds[0][9].toInt() and 0xFF) // frame ends right after dir
    }

    @Test
    fun sidebarTrackClickMuteButtonAndFm1SectionHeader() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // 1. FM-1 header section tag mirrors FM-1 button boxes: T1 [SEQ] Steps, T2 [EDIT] Engine, etc.
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 0, 0, 0, 2), 1100L) // P_STEPS
        val seqUi = engine.buildUiState()
        assertEquals("T1", seqUi.headerTrackText)
        assertEquals("SEQ", seqUi.headerSectionText)
        assertEquals("Steps", seqUi.headerPageText)
        assertEquals("S1", seqUi.sceneText)

        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 3, 1, 1, 0, 4), 1110L) // P_ENGINE
        assertEquals("EDIT" to "Engine", engine.buildUiState().let { it.headerSectionText to it.headerPageText })

        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 4, 1, 1, 0, 39), 1120L) // REC-hold
        assertEquals("REC" to "Record Settings", engine.buildUiState().let { it.headerSectionText to it.headerPageText })

        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 5, 1, 1, 0, 34), 1130L) // P_SETUP
        assertEquals("GLO" to "Setup", engine.buildUiState().let { it.headerSectionText to it.headerPageText })

        // Cued scene displays clearly as "S1→4"
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_STATE, 6, 0, 3, 0, 0, 2), 1140L)
        assertEquals("S1→4", engine.buildUiState().sceneText)

        // The battery: unknown to an earlier firmware and before its first reading, then its bars, or USB
        assertEquals(null, engine.buildUiState().batteryBars)
        for ((sent, shown) in listOf(0 to null, 1 to 0, 4 to 3, 5 to BATTERY_USB, 6 to null)) {
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_STATE, 6, 0, 3, 0, 0, 2, sent), 1145L)
            assertEquals("$sent", shown, engine.buildUiState().batteryBars)
        }

        // The header's meter is the selected track's (-45 to -9 dB); an aux track makes no sound
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 127, 64, 0, 0, 0, 0, 0, 0), 1150L)
        assertEquals(67, (engine.buildUiState().headerMeter * 100).toInt())
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 6, 0, 0, 0, 2), 1155L)
        assertEquals(1f, engine.buildUiState().headerMeter)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 7, 8, 0, 0, 2), 1160L)
        assertEquals(0f, engine.buildUiState().headerMeter)

        // 2. Clicking a track row in the sidebar sends CMD_SELECT_TRACK(trk - 1)
        transport.drainLcpCommands()
        engine.selectTrack(5, 1200L)
        val selCmds = transport.drainLcpCommands()
        assertEquals(1, selCmds.size)
        assertEquals(LcpConstants.CMD_SELECT_TRACK, selCmds[0][5].toInt() and 0xFF)
        assertEquals(4, selCmds[0][7].toInt() and 0xFF) // T5 -> 0-based 4

        // 3. Clicking the sidebar MUTE button toggles mute via CMD_MUTE_SET and updates UI & APC red pads
        engine.toggleTrackMute(3, 1300L)
        val muteCmds = transport.drainLcpCommands()
        assertEquals(1, muteCmds.size)
        assertEquals(LcpConstants.CMD_MUTE_SET, muteCmds[0][5].toInt() and 0xFF)
        assertEquals(2, muteCmds[0][8].toInt() and 0xFF)  // T3 -> 0-based 2
        assertEquals(1, muteCmds[0][10].toInt() and 0xFF) // muted=1
        assertTrue(engine.buildUiState().tracks[2].isEffectivelyMuted)
        assertEquals(TrackStatusKind.MUTE, engine.buildUiState().tracks[2].statusKind)

        // Second tap unmutes cleanly
        engine.toggleTrackMute(3, 1400L)
        val unmuteCmds = transport.drainLcpCommands()
        assertEquals(1, unmuteCmds.size)
        assertEquals(0, unmuteCmds[0][10].toInt() and 0xFF) // muted=0
        assertFalse(engine.buildUiState().tracks[2].isEffectivelyMuted)
        assertEquals(TrackStatusKind.NONE, engine.buildUiState().tracks[2].statusKind)
    }

    @Test
    fun paramListFlagPropagatesToSwitchKnobUi() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)

        fun paramDescFrame(
            rev: Int,
            trk0: Int,
            pid: Int,
            flags: Int,
            lo: Int,
            hi: Int,
            value: Int,
            name: String,
            txt: String,
        ): ByteArray {
            val nm = name.encodeToByteArray()
            val tx = txt.encodeToByteArray()
            val p = mutableListOf(
                rev, trk0, pid, flags,
                lo and 0x7F, (lo ushr 7) and 0x7F,
                hi and 0x7F, (hi ushr 7) and 0x7F,
                value and 0x7F, (value ushr 7) and 0x7F,
                nm.size,
            )
            nm.forEach { p.add(it.toInt()) }
            p.add(tx.size)
            tx.forEach { p.add(it.toInt()) }
            return lcpFrame(LcpConstants.MSG_PARAM_DESC, *p.toIntArray())
        }

        // K5 (pid=4): PAT LEN amount (lo=0, hi=63, PF_AVAIL only)
        engine.onFm1MidiMessage(
            paramDescFrame(rev = 2, trk0 = 0, pid = 4, flags = LcpConstants.PF_AVAIL, lo = 0, hi = 63, value = 15, name = "PAT LEN", txt = "16"),
            1100L,
        )
        // K6 (pid=5): PLAY DIR 4-option list (lo=0, hi=3, PF_AVAIL | PF_LIST)
        engine.onFm1MidiMessage(
            paramDescFrame(rev = 3, trk0 = 0, pid = 5, flags = LcpConstants.PF_AVAIL or LcpConstants.PF_LIST, lo = 0, hi = 3, value = 2, name = "PLAY DIR", txt = "ping-pong"),
            1105L,
        )
        // K7 (pid=6): snap 2-option toggle (lo=0, hi=1, PF_AVAIL | PF_LIST)
        engine.onFm1MidiMessage(
            paramDescFrame(rev = 4, trk0 = 0, pid = 6, flags = LcpConstants.PF_AVAIL or LcpConstants.PF_LIST, lo = 0, hi = 1, value = 1, name = "snap", txt = "on"),
            1110L,
        )
        // K8 (pid=7): SCALE 9-option list (lo=0, hi=8, PF_AVAIL | PF_LIST)
        engine.onFm1MidiMessage(
            paramDescFrame(rev = 5, trk0 = 0, pid = 7, flags = LcpConstants.PF_AVAIL or LcpConstants.PF_LIST, lo = 0, hi = 8, value = 4, name = "SCALE", txt = "1/2"),
            1115L,
        )

        val ui = engine.buildUiState()
        assertFalse(ui.row2Knobs[0].isList)
        assertEquals(64, ui.row2Knobs[0].optionCount)

        assertTrue(ui.row2Knobs[1].isList)
        assertEquals(4, ui.row2Knobs[1].optionCount)
        assertEquals(2f / 3f, ui.row2Knobs[1].normalizedValue, 1e-4f)

        assertTrue(ui.row2Knobs[2].isList)
        assertEquals(2, ui.row2Knobs[2].optionCount)
        assertEquals(1f, ui.row2Knobs[2].normalizedValue, 1e-4f)

        assertTrue(ui.row2Knobs[3].isList)
        assertEquals(9, ui.row2Knobs[3].optionCount)
        assertEquals(0.5f, ui.row2Knobs[3].normalizedValue, 1e-4f)
    }

    @Test
    fun firmware0421ProjectWideAccentSectionsAndEnginePageNames() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        val th = Themes.BW.theme
        val t2Ink = th.ink[1]

        // 1. Project-wide Row 2 pages use theme.aux even when T2 is selected; Row 1's track stays T2's
        for (page in listOf(21, 19, 29)) { // Throws, FX 1, Master EQ
            engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2 + page, 1, 1, 0, page), 1100L + page)
            val ui = engine.buildUiState()
            assertEquals("Row 1 on page $page: the level white, the effect aux, the track in its ink", listOf(th.text, th.aux, th.aux, t2Ink), ui.row1Knobs.map { it.accentRgb })
            assertTrue("Row 2 should use theme.aux on project-wide page $page", ui.row2Knobs.all { it.accentRgb == th.aux })
        }

        // The header names the page shown
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 40, 1, 1, 0, 29), 1200L)
        assertEquals("GLO Master EQ", engine.buildUiState().run { "$headerSectionText $headerPageText" })
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 41, 1, 1, 0, 10), 1210L)
        assertEquals("ENV Amp Env", engine.buildUiState().run { "$headerSectionText $headerPageText" })
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 42, 1, 1, 0, 43), 1220L)
        assertEquals("SEQ Grid", engine.buildUiState().run { "$headerSectionText $headerPageText" })

        // 2. Throws section tag is EDIT on AUX_PUNCH and FX on instrument tracks
        assertEquals("EDIT", LcpConstants.sectionFor(21, uiTrack1 = LcpConstants.AUX_PUNCH + 1))
        assertEquals("FX", LcpConstants.sectionFor(21, uiTrack1 = 2))

        // 3. Engine-specific & aux page names mirror app/pages.c:1052
        assertEquals("Sound", LcpConstants.pageNameFor(5, uiTrack1 = 1, eng = LcpConstants.EG_KIT))
        assertEquals("Levels", LcpConstants.pageNameFor(7, uiTrack1 = 2, eng = 0)) // knit
        assertEquals("Envelope", LcpConstants.pageNameFor(10, uiTrack1 = 4, eng = 10)) // acid
        assertEquals("Amp Env", LcpConstants.pageNameFor(10, uiTrack1 = 2))
        assertEquals("Engine", LcpConstants.pageNameFor(4, uiTrack1 = LcpConstants.AUX_BRAIN + 1))
        assertEquals("Routing", LcpConstants.pageNameFor(5, uiTrack1 = LcpConstants.AUX_BRAIN + 1))
        assertEquals("Follow", LcpConstants.pageNameFor(7, uiTrack1 = LcpConstants.AUX_BRAIN + 1))

        // 4. A page of a later firmware has its number, and no section it may not be in
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 42, 1, 1, 0, 57), 1220L)
        assertEquals("|Page 57", engine.buildUiState().run { "$headerSectionText|$headerPageText" })
    }

    @Test
    fun liveTrackInfoKitNote0UpdatesDrumPadsAndApcKeysMidSession() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Track 1 is EG_KIT, initially kitNote0 = 36 from HELLO_REPLY
        val nm = "kit".encodeToByteArray()
        // Send MSG_TRACK_INFO with trailing kit0 = 48 (C3)
        val payload = intArrayOf(
            50, // rev
            0,  // trk 0 (T1)
            0, 1, LcpConstants.EG_KIT, 0, // ch, midiOut, eng, kslot
            100, 50, 20, // r7, g7, b7
            0, 127, 127, // pkind, pid lo/hi
            nm.size,
            *nm.map { it.toInt() and 0x7F }.toIntArray(),
            48, // trailing kit0
        )
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_INFO, *payload), 1100L)

        // Select T1 (kit) and press white key C3 (MIDI note 48 -> d = 0 -> kitNote0 + 0 = 48)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 51, 0, 0, 0, 4), 1120L)
        transport.drainMidiNotes()
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 48, 100), 1150L)
        val keyNotes = transport.drainMidiNotes()
        assertEquals(1, keyNotes.size)
        assertEquals(48, keyNotes[0][1].toInt() and 0x7F)

        // Enter Drums mode via short-tap SOLO (83) and tap Kick pad (index 0 -> sound 1 -> kitNote0 + 0 = 48)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 1200L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 1210L)
        transport.drainMidiNotes()
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), SpoolEngine.indexToPad(0).toByte(), 127), 1220L)
        val padNotes = transport.drainMidiNotes()
        assertEquals(1, padNotes.size)
        assertEquals(48, padNotes[0][1].toInt() and 0x7F)
    }

    @Test
    fun row1AlwaysTopEncodersAndRow2MirrorsGlobalAccent() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Put FM-1 on Home > Arrange (page 0) on T2 (idx 1)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 60, 1, 1, 0, 0), 1100L)
        fun desc(pid: Int, flags: Int, hi: Int, value: Int, name: String, txt: String) {
            val nb = name.encodeToByteArray()
            val tb = txt.encodeToByteArray()
            engine.onFm1MidiMessage(
                lcpFrame(
                    LcpConstants.MSG_PARAM_DESC,
                    61 + pid, 1, pid, flags,
                    0, 0, hi and 0x7F, hi ushr 7, value and 0x7F, value ushr 7,
                    nb.size, *nb.map { it.toInt() and 0x7F }.toIntArray(),
                    tb.size, *tb.map { it.toInt() and 0x7F }.toIntArray(),
                ),
                1110L + pid,
            )
        }
        desc(0, LcpConstants.PF_AVAIL, 127, 100, "master", "100")
        desc(1, LcpConstants.PF_AVAIL or LcpConstants.PF_REL_ONLY, 0, 0, "select", "1/2")
        desc(2, LcpConstants.PF_AVAIL or LcpConstants.PF_REL_ONLY, 0, 0, "presets", "S1")
        desc(3, LcpConstants.PF_AVAIL or LcpConstants.PF_REL_ONLY, 0, 0, "algorithm", "T2")
        desc(4, LcpConstants.PF_AVAIL or LcpConstants.PF_GLOBAL, 180, 80, "TEMPO", "120.0")
        desc(5, LcpConstants.PF_AVAIL or LcpConstants.PF_GLOBAL or LcpConstants.PF_LIST, 4, 0, "GROOVE", "straight")
        desc(6, LcpConstants.PF_AVAIL or LcpConstants.PF_BIPOLAR, 198, 99, "AMOUNT", "0")
        desc(7, LcpConstants.PF_AVAIL or LcpConstants.PF_LIST, 8, 1, "T2 PAT", "P1")

        // Hold SHIFT (98) -> Row 1 stays the top four; a bar where the firmware tells a range
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), 1150L)
        val ui = engine.buildUiState()
        val th = Themes.BW.theme
        assertEquals("HOME Arrange", "${ui.headerSectionText} ${ui.headerPageText}")
        assertEquals(listOf(true, false, false, false), ui.row1Knobs.map { it.showBar })
        assertEquals(listOf("master", "select", "presets", "algorithm"), ui.row1Knobs.map { it.name })
        // Row 2 mirrors Arrange: TEMPO/GROOVE use aux lime accent via PF_GLOBAL; AMOUNT/T2 PAT use T2 ink!
        assertEquals(th.aux, ui.row2Knobs[0].accentRgb)
        assertEquals(th.aux, ui.row2Knobs[1].accentRgb)
        assertEquals(th.ink[1], ui.row2Knobs[2].accentRgb)
        assertEquals(th.ink[1], ui.row2Knobs[3].accentRgb)
    }

    @Test
    fun limePad8AliasesSpecialTracksPreservesAcrossPadClicksAndRestoresOnlyViaAlgorithm() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        val padT1 = SpoolEngine.indexToPad(32)
        val padT3 = SpoolEngine.indexToPad(34)
        val pad8 = SpoolEngine.indexToPad(39)
        val limeApc = LcpConstants.nearestApcColor(150.0, 250.0, 40.0) // B/W aux lime = 16
        assertEquals(16, limeApc)

        // Initially on T1, Pad 8 is normal T8 tan (APC 8, dim mode 2)
        assertEquals(2 to 8, transport.apcPads[pad8])

        // 1. Scroll Algorithm up to T8 (7) -> COND (8) -> THROW (9) -> WEAVE (12) -> MOD (13)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 7, 7, 0, 4), 1050L)
        assertEquals(6 to 8, transport.apcPads[pad8]) // T8 bright tan
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 3, LcpConstants.AUX_BRAIN, 7, 0, 4), 1100L)
        assertEquals(6 to limeApc, transport.apcPads[pad8]) // Pad 8 turns bright lime!
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 4, LcpConstants.AUX_MOD, 7, 0, 37), 1150L)
        assertEquals(6 to limeApc, transport.apcPads[pad8]) // Pad 8 stays bright lime pointing to MOD

        // 2. Click Pad 1 (T1) while on MOD -> FM-1 selects T1, Pad 8 MUST KEEP pointing to MOD (dim lime)!
        transport.drainLcpCommands()
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT1.toByte(), 127), 1200L)
        val selT1 = transport.drainLcpCommands()
        assertEquals(LcpConstants.CMD_SELECT_TRACK, selT1[0][5].toInt() and 0xFF)
        assertEquals(0, selT1[0][7].toInt() and 0xFF)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 5, 0, 0, 0, 4), 1220L)
        assertEquals(2 to limeApc, transport.apcPads[pad8]) // Pad 8 is STILL lime (dim)!

        // 3. Click Pad 3 (T3) -> Pad 8 STILL lime!
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT3.toByte(), 127), 1250L)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 6, 2, 2, 0, 4), 1270L)
        assertEquals(2 to limeApc, transport.apcPads[pad8])

        // 4. Click Lime Pad 8 -> jumps straight back to MOD (13)!
        transport.drainLcpCommands()
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), pad8.toByte(), 127), 1300L)
        val selMod = transport.drainLcpCommands()
        assertEquals(1, selMod.size)
        assertEquals(LcpConstants.CMD_SELECT_TRACK, selMod[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.AUX_MOD, selMod[0][7].toInt() and 0xFF)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 7, LcpConstants.AUX_MOD, 2, 0, 37), 1320L)
        assertEquals(6 to limeApc, transport.apcPads[pad8])

        // 5. Hold MUTE (84) + tap Lime Pad 8 -> toggles MOD note mute (trk=13)
        transport.drainLcpCommands()
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 84, 127), 1340L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), pad8.toByte(), 127), 1350L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 84, 0), 1360L)
        val muteCmds = transport.drainLcpCommands()
        assertEquals(LcpConstants.CMD_MUTE_SET, muteCmds[0][5].toInt() and 0xFF)
        assertEquals(0, muteCmds[0][7].toInt() and 0xFF)
        assertEquals(LcpConstants.AUX_MOD, muteCmds[0][8].toInt() and 0xFF)

        // 6. Scroll Algorithm UP past MOD wrapping to T1 (NO pad click!) -> RESTORES Pad 8 back to T8 tan!
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 8, 0, 0, 0, 4), 1400L)
        assertEquals(2 to 8, transport.apcPads[pad8]) // Restored to T8 tan!

        // 7. Scroll Algorithm DOWN from T1 -> COND, then scroll DOWN from COND -> T8 -> restores Pad 8 to T8!
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 9, LcpConstants.AUX_BRAIN, 0, 0, 4), 1450L)
        assertEquals(6 to limeApc, transport.apcPads[pad8])
        // The FM-1's own ENV button on COND falls back to T1: MUST preserve lime Pad 8!
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 10, 0, 0, 0, 10), 1480L)
        assertEquals(2 to limeApc, transport.apcPads[pad8])
        // Scrolling Algorithm to T8 (7) restores Pad 8 to T8 tan!
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 11, 7, 7, 0, 10), 1500L)
        assertEquals(6 to 8, transport.apcPads[pad8])
    }

    @Test
    fun patternsAndSequencerWorkForAllFourAliasedAuxTracks() {
        val transport = FakeTransport()
        val engine = SpoolEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        val limeApc = LcpConstants.nearestApcColor(150.0, 250.0, 40.0)

        // Firmware reports AUX_PATTERN_STATE: COND=P1(used P1), THROW=P2(used P2), WEAVE=P1(used P1), MOD=none(0x7F, used=0)
        // Used 32-bit mask: COND bit0 (0x01), THROW bit9 (0x0200), WEAVE bit16 (0x10000), MOD none
        val used32 = (1 shl 0) or (1 shl 9) or (1 shl 16)
        engine.onFm1MidiMessage(
            lcpFrame(
                LcpConstants.MSG_AUX_PATTERN_STATE,
                2,
                0, 1, 0, 0x7F, // active patterns
                0x7F, 0x7F, 0x7F, 0x7F, // cued
                used32 and 0x7F, (used32 ushr 7) and 0x7F, (used32 ushr 14) and 0x7F,
                (used32 ushr 21) and 0x7F, (used32 ushr 28) and 0x0F,
            ),
            1050L,
        )

        // Scroll to WEAVE (12) and enter PATTERNS (SELECT = 86) -> Row 4 shows WEAVE P1 bright lime!
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 3, LcpConstants.AUX_WEAVE, 0, 0, 4), 1100L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 86, 127), 1120L)
        assertEquals(6 to limeApc, transport.apcPads[SpoolEngine.indexToPad(24)]) // WEAVE P1 bright lime
        assertEquals(0 to LcpConstants.PAD_WHITE, transport.apcPads[SpoolEngine.indexToPad(25)]) // P2 empty

        // Hold filled WEAVE P1 + tap empty P2 -> clones WEAVE P1 -> P2 (trk0 = 12)!
        transport.drainLcpCommands()
        val padP1 = SpoolEngine.indexToPad(24)
        val padP2 = SpoolEngine.indexToPad(25)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padP1.toByte(), 127), 1150L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padP2.toByte(), 127), 1170L)
        val cloneCmds = transport.drainLcpCommands()
        assertEquals(1, cloneCmds.size)
        assertEquals(LcpConstants.CMD_PATTERN_CLONE, cloneCmds[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.AUX_WEAVE, cloneCmds[0][7].toInt() and 0xFF)
        assertEquals(0, cloneCmds[0][8].toInt() and 0xFF)
        assertEquals(1, cloneCmds[0][9].toInt() and 0xFF)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), padP1.toByte(), 0), 1190L)

        // Open Sequencer (STOP ALL = 81) on WEAVE -> sends UI_NAV_SEQ + TRACK_STEPS_GET(12, 0), renders steps in lime!
        transport.drainLcpCommands()
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 1220L)
        val seqCmds = transport.drainLcpCommands()
        assertEquals(LcpConstants.UI_NAV_SEQ, seqCmds[0][7].toInt() and 0xFF)
        assertEquals(LcpConstants.CMD_TRACK_STEPS_GET, seqCmds[1][5].toInt() and 0xFF)
        assertEquals(LcpConstants.AUX_WEAVE, seqCmds[1][7].toInt() and 0xFF)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_STEPS, 4, LcpConstants.AUX_WEAVE, 0, 16, 0, 0x01, 0, 0, 0x0E, 0, 0, 0, 0, 0),
            1240L,
        )
        assertEquals(6 to limeApc, transport.apcPads[SpoolEngine.indexToPad(16)]) // onset bright lime
        assertEquals(1 to limeApc, transport.apcPads[SpoolEngine.indexToPad(17)]) // tail dim lime

        // Scroll to MOD (13) while in Sequencer -> stays in Sequencer and requests TRACK_STEPS_GET(13, 0)!
        transport.drainLcpCommands()
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 5, LcpConstants.AUX_MOD, 0, 0, 37), 1300L)
        val modStepsReq = transport.drainLcpCommands()
        assertEquals(1, modStepsReq.size)
        assertEquals(LcpConstants.CMD_TRACK_STEPS_GET, modStepsReq[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.AUX_MOD, modStepsReq[0][7].toInt() and 0xFF)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[81]) // still in Sequencer!
    }
}
