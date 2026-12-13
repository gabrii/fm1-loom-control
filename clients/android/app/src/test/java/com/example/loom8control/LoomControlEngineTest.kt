package com.example.loom8control

import com.example.loom8control.engine.LinkStatus
import com.example.loom8control.engine.LoomConfig
import com.example.loom8control.engine.LoomControlEngine
import com.example.loom8control.engine.MidiTransportSink
import com.example.loom8control.protocol.LcpConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoomControlEngineTest {

    private class FakeTransport : MidiTransportSink {
        var fm1Ready: Boolean = true
        val txFm1 = mutableListOf<ByteArray>()
        val txApc = mutableListOf<ByteArray>()
        val apcPads = mutableMapOf<Int, Pair<Int, Int>>() // padNote -> (mode, color)
        val apcBtns = mutableMapOf<Int, Int>() // btnNote -> velocity

        override fun sendToApcControl(message: ByteArray) {
            txApc.add(message.copyOf())
            if (message.size == 3 && (message[0].toInt() and 0xF0) == 0x90) {
                val mode = message[0].toInt() and 0x0F
                val note = message[1].toInt() and 0x7F
                val vel = message[2].toInt() and 0x7F
                if (note < 40) {
                    apcPads[note] = mode to vel
                } else {
                    apcBtns[note] = vel
                }
            }
        }

        override fun sendToApcControlBatch(messages: ByteArray) {
            var i = 0
            while (i + 3 <= messages.size) {
                sendToApcControl(byteArrayOf(messages[i], messages[i + 1], messages[i + 2]))
                i += 3
            }
        }

        override fun sendToFm1(message: ByteArray) {
            txFm1.add(message.copyOf())
        }

        override fun isFm1TransportReady(): Boolean = fm1Ready

        fun drainLcpCommands(): List<ByteArray> {
            val cmds = txFm1.filter { it.isNotEmpty() && (it[0].toInt() and 0xFF) == 0xF0 }
            txFm1.removeAll { it.isNotEmpty() && (it[0].toInt() and 0xFF) == 0xF0 }
            return cmds
        }

        fun drainMidiNotes(): List<ByteArray> {
            val notes = txFm1.filter { it.isNotEmpty() && (it[0].toInt() and 0xFF) != 0xF0 }
            txFm1.removeAll { it.isNotEmpty() && (it[0].toInt() and 0xFF) != 0xF0 }
            return notes
        }
    }

    private fun lcpFrame(mtype: Int, vararg payload: Int): ByteArray {
        val out = ByteArray(7 + payload.size)
        out[0] = 0xF0.toByte()
        out[1] = LcpConstants.H0.toByte()
        out[2] = LcpConstants.H1.toByte()
        out[3] = LcpConstants.H2.toByte()
        out[4] = LcpConstants.VER.toByte()
        out[5] = mtype.toByte()
        for (i in payload.indices) out[6 + i] = (payload[i] and 0x7F).toByte()
        out[out.lastIndex] = 0xF7.toByte()
        return out
    }

    private fun bootLinkedSession(engine: LoomControlEngine, transport: FakeTransport, t0: Long = 1000L) {
        engine.onFm1TransportConnected(t0)
        val hellos = transport.drainLcpCommands()
        assertEquals(1, hellos.size)
        assertEquals(LcpConstants.CMD_HELLO, hellos[0][5].toInt() and 0xFF)

        val caps = LcpConstants.CAP_STATE or LcpConstants.CAP_METERS or
            LcpConstants.CAP_DRUM_HITS or LcpConstants.CAP_AUTO_SNAP or
            LcpConstants.CAP_PATSONG or LcpConstants.CAP_SHIFT_PRM
        // HELLO_REPLY: req, ver, fw_maj, fw_min, caps_lo, caps_hi, ntrk, nscene, kit0, gen, slot, rev
        engine.onFm1MidiMessage(
            lcpFrame(
                LcpConstants.MSG_HELLO_REPLY,
                1, 1, 0, 34, caps and 0x7F, (caps ushr 7) and 0x7F, 8, 32, 36, 1, 0, 1,
            ),
            t0 + 10,
        )
        // STATE_BOUNDARY begin
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 0, 1, 1, 0, 1), t0 + 20)
        // SCENE_MASK: S1 exists (bit 0)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_MASK, 1, 1, 0, 0, 0, 0), t0 + 25)
        // SCENE_STATE: active=0, cued=0x7F, policy=0, page=0, theme=2 (b/w)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_SCENE_STATE, 1, 0, 0x7F, 0, 0, 2), t0 + 30)
        // TRANSPORT_STATE: stop, rec=0, bpm=120.0 (1200)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 1, 0, 0, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
            t0 + 35,
        )
        // TRACK_SELECTED: ui=0, inst=0, dsound=0, r2Page=10 (Envelope)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 1, 0, 0, 0, 10), t0 + 40)
        // STATE_BOUNDARY end
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 1, 1, 1, 0, 1), t0 + 50)
    }

    @Test
    fun bootHandshakeLightsExactBwTrackColorsAndScenesMode() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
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
            val pad = LoomControlEngine.indexToPad(32 + col)
            assertEquals(expectedApc[col], transport.apcPads[pad]?.second)
            assertEquals(if (col == 0) 6 else 2, transport.apcPads[pad]?.first)
        }

        // CLIP_STOP (82) lit white; S1 active bright white; S2 empty dim10 white
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[82])
        assertEquals(6 to LcpConstants.PAD_WHITE, transport.apcPads[LoomControlEngine.indexToPad(0)])
        assertEquals(0 to LcpConstants.PAD_WHITE, transport.apcPads[LoomControlEngine.indexToPad(1)])
    }

    @Test
    fun scenesGreenCreateAndThreeSecondRedDeleteGuardsWorkExactly() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        val padS2 = LoomControlEngine.indexToPad(1)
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

        // Hold filled S2 for 3000 ms -> arms solid RED delete guard
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padS2.toByte(), 127), 3000L)
        engine.tick(6050L)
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
    fun bpmUnisonBlinkDrivesStopAllClipsWhiteAndRecArmRedTogether() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)

        // Firmware reports playing + live recording at 120.0 BPM (beat = 500ms, onMs = 140ms)
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 2, 1, 3, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
            2000L,
        )
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[81])
        assertEquals(LcpConstants.BTN_RED, transport.apcBtns[85])

        // Halfway through beat (200ms later) -> both OFF together
        engine.tick(2200L)
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[81])
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[85])

        // Next beat (500ms after start) -> both ON together
        engine.tick(2500L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[81])
        assertEquals(LcpConstants.BTN_RED, transport.apcBtns[85])
    }

    @Test
    fun oneClickLatchingSustainHoldsAndReleasesPianoNotes() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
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
    fun discreteEnumEncoderQuantizesFiveTicksPerStepAndReversesCleanly() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport, LoomConfig(sensitivity = 1))
        bootLinkedSession(engine, transport, t0 = 1000L)
        // Describe PID 0 (K1) as a 5-option enum (lo=0, hi=4 -> span=4 -> 5 ticks per step)
        val nameBytes = "mode".toByteArray()
        val txtBytes = "sine".toByteArray()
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

        // 4 positive ticks should not send yet
        repeat(4) {
            engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 1200L + it)
        }
        assertTrue(transport.drainLcpCommands().isEmpty())

        // 5th positive tick sends PARAM_DELTA +1
        engine.onApcControlMessage(byteArrayOf(0xB0.toByte(), 48, 1), 1210L)
        val cmds = transport.drainLcpCommands()
        assertEquals(1, cmds.size)
        assertEquals(LcpConstants.CMD_PARAM_DELTA, cmds[0][5].toInt() and 0xFF)
        assertEquals(1, cmds[0][9].toInt() and 0xFF)
    }

    @Test
    fun soloUsesBuiltInNoteMuteUpdatesLedsImmediatelyAndModesStayExclusive() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Hold SOLO (83) + tap T2 pad -> mutes all other 7 tracks via built-in note mute (k=0)
        // and lights Row 3/4 red LEDs immediately WHILE Solo is still held.
        val padT2 = LoomControlEngine.indexToPad(33)
        val padT5 = LoomControlEngine.indexToPad(36)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 2000L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT2.toByte(), 127), 2020L)

        // Check immediate red LEDs BEFORE releasing SOLO
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[LoomControlEngine.indexToPad(16)]) // T1 Row 3 red
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[LoomControlEngine.indexToPad(24)]) // T1 Row 4 red
        assertEquals(0 to 0, transport.apcPads[LoomControlEngine.indexToPad(17)]) // T2 unmuted
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[LoomControlEngine.indexToPad(20)]) // T5 Row 3 red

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
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[LoomControlEngine.indexToPad(17)]) // T2 now red
        assertEquals(0 to 0, transport.apcPads[LoomControlEngine.indexToPad(20)]) // T5 now unmuted

        // Release SOLO -> stays in Scenes mode with T5 soloed
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 2060L)
        assertEquals("SCNS 1", engine.buildUiState().modePill.text)

        // Hold MUTE (84) + tap T2 -> unmutes T2 right back in alongside T5 using same note mute
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 84, 127), 2100L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT2.toByte(), 127), 2120L)
        assertEquals(0 to 0, transport.apcPads[LoomControlEngine.indexToPad(17)]) // T2 red cleared while MUTE still held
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
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        engine.tick(2000L)

        // Peak 100 rises immediately
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 100, 0, 0, 0, 0, 0, 0, 0), 2000L)
        assertTrue(engine.buildUiState().tracks[0].meterNormalized > 0.75f)

        // Drop to 0 falls IMMEDIATELY with zero artificial drag/decay
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 2, 0, 0, 0, 0, 0, 0, 0, 0), 2010L)
        assertEquals(0f, engine.buildUiState().tracks[0].meterNormalized, 0.0001f)
        assertEquals(0 to 0, transport.apcPads[LoomControlEngine.indexToPad(16)])
        assertEquals(0 to 0, transport.apcPads[LoomControlEngine.indexToPad(24)])
    }

    @Test
    fun patternSelectorShowsTrackColorAndGuardsCreateAndDelete() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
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
        assertTrue((transport.apcPads[LoomControlEngine.indexToPad(16)]?.second ?: 0) != 0)

        // Tap SELECT (86) -> Exclusive PATTERNS view: Row 3 is cleanly OFF, Row 4 shows P1–P8
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 86, 127), 1200L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 86, 0), 1220L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[86])
        assertEquals("PAT", engine.buildUiState().modePill.text)
        for (c in 0 until 8) {
            assertEquals(0 to 0, transport.apcPads[LoomControlEngine.indexToPad(16 + c)])
        }
        assertEquals(6 to 36, transport.apcPads[LoomControlEngine.indexToPad(24)]) // P1 active cyan
        assertEquals(0 to LcpConstants.PAD_WHITE, transport.apcPads[LoomControlEngine.indexToPad(25)]) // P2 empty

        // Subsequent meter packets must NOT overwrite Row 3 or Row 4 while in PATTERNS view
        engine.onFm1MidiMessage(
            lcpFrame(LcpConstants.MSG_TRACK_METERS, 2, 125, 125, 125, 125, 125, 125, 125, 125),
            1250L,
        )
        for (c in 0 until 8) {
            assertEquals(0 to 0, transport.apcPads[LoomControlEngine.indexToPad(16 + c)])
        }
        assertEquals(6 to 36, transport.apcPads[LoomControlEngine.indexToPad(24)])

        // Single tap empty P2 -> green create confirm; second tap -> PATTERN_SELECT(trk=1, pat=1)
        val padP2 = LoomControlEngine.indexToPad(25)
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
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Enter DRUMS mode via short tap SOLO (83)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 83, 127), 1100L)
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 83, 0), 1120L)

        // Hold Kick pad (index 0 -> padNote 32) -> sends Note On + DRUM_STEPS_GET(all)
        val kickPad = LoomControlEngine.indexToPad(0)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), kickPad.toByte(), 127), 1200L)
        val lcpAfterHold = transport.drainLcpCommands()
        assertTrue(lcpAfterHold.any { (it[5].toInt() and 0xFF) == LcpConstants.CMD_DRUM_STEPS_GET })
        assertEquals("Drum: Kick", engine.buildUiState().headerPageText)

        // Toggle step 0 (index 16 -> padNote 16) while holding Kick -> DRUM_STEP_TOGGLE
        val step0Pad = LoomControlEngine.indexToPad(16)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), step0Pad.toByte(), 127), 1250L)
        val toggles = transport.drainLcpCommands()
        assertEquals(1, toggles.size)
        assertEquals(LcpConstants.CMD_DRUM_STEP_TOGGLE, toggles[0][5].toInt() and 0xFF)

        // Release Kick -> sequencer remains open showing ALL DRUMS
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), kickPad.toByte(), 0), 1300L)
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
    fun shiftLayerSwitchesKnobsToLfoAndFilterAndShiftStopTriggersPanic() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Hold SHIFT (98)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 98, 127), 1200L)
        val uiShift = engine.buildUiState()
        assertEquals("LFO", uiShift.row1Title)
        assertEquals("Kit Filter", uiShift.row2Title)
        assertEquals("SHIFT · K1–K4", uiShift.row1Crumb)

        // Shift + STOP ALL CLIPS (81) -> sends PANIC
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 81, 127), 1250L)
        val cmds = transport.drainLcpCommands()
        assertEquals(1, cmds.size)
        assertEquals(LcpConstants.CMD_PANIC, cmds[0][5].toInt() and 0xFF)
        assertEquals("Panic", engine.buildUiState().footerText)
    }

    @Test
    fun holdMuteTogglesStandardNoteMuteImmediatelyAndClearsStuckMixMute() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Hold MUTE (84) + tap Track 4 pad (index 35 -> padNote 3)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 84, 127), 1100L)
        val padT4 = LoomControlEngine.indexToPad(35)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT4.toByte(), 127), 1150L)

        // Red mute LEDs must apply IMMEDIATELY while MUTE is still held
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[LoomControlEngine.indexToPad(19)])
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[LoomControlEngine.indexToPad(27)])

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
        val padT1 = LoomControlEngine.indexToPad(32)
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
        val engine = LoomControlEngine(transport)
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
        assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[LoomControlEngine.indexToPad(16)])
    }

    @Test
    fun lcpWireHeaderUsesUnifiedLpPrefixAndIgnoresLegacyLcFrames() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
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
    fun staleUsbQueueFramesBeforeMatchingHelloReplyAreDiscarded() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport, initialReqId = 41)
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
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)

        // Register continuous parameter (span 0..127 -> 1 tick per step) on K1 (pid 0)
        val nameBytes = "Cut".toByteArray()
        val txtBytes = "64".toByteArray()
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
        val padT2 = LoomControlEngine.indexToPad(33)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), padT2.toByte(), 127), 2025L)
        transport.drainLcpCommands() // drain CMD_SELECT_TRACK
        engine.tick(2050L)
        assertTrue(transport.drainLcpCommands().isEmpty())
    }

    @Test
    fun holdFilledPatternAndTapEmptyClonesPatternWithoutTriggeringSelect() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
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
        val padP1 = LoomControlEngine.indexToPad(24)
        val padP5 = LoomControlEngine.indexToPad(28)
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
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)

        // Register available params on K1 (pid 0) and K6 (pid 5)
        for (pid in listOf(0, 5)) {
            val nm = "P$pid".toByteArray()
            val tx = "50".toByteArray()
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
    fun homeModeShowsFourRowMetersAndArrowsOnlyPaginateViews() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // Toggle Scenes off via CLIP STOP (82) -> enters HOME (PadMode.FREE)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 82, 127), 1100L)
        assertEquals("HOME", engine.buildUiState().modePill.text)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[66])
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[67])

        // Left (66) -> CMD_UI_NAV(2 = prev page); Right (67) -> CMD_UI_NAV(1 = next page); NEVER 0 (B_SEL menu)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 66, 127), 1150L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 67, 127), 1200L)
        val navCmds = transport.drainLcpCommands()
        assertEquals(2, navCmds.size)
        assertEquals(LcpConstants.CMD_UI_NAV, navCmds[0][5].toInt() and 0xFF)
        assertEquals(2, navCmds[0][7].toInt() and 0xFF) // prev page
        assertEquals(LcpConstants.CMD_UI_NAV, navCmds[1][5].toInt() and 0xFF)
        assertEquals(1, navCmds[1][7].toInt() and 0xFF) // next page

        // High meter peak on T1 fills ALL 4 rows above Row 5 (Rows 1..4)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_METERS, 1, 120, 0, 0, 0, 0, 0, 0, 0), 1250L)
        for (row in 0 until 4) {
            assertTrue("Row ${row + 1} should be lit", (transport.apcPads[LoomControlEngine.indexToPad(row * 8)]?.second ?: 0) != 0)
        }

        // Muting T1 in Home view lights ALL 4 rows dim red
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 84, 127), 1300L)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), LoomControlEngine.indexToPad(32).toByte(), 127), 1320L)
        for (row in 0 until 4) {
            assertEquals(2 to LcpConstants.PAD_RED, transport.apcPads[LoomControlEngine.indexToPad(row * 8)])
        }
        engine.onApcControlMessage(byteArrayOf(0x80.toByte(), 84, 0), 1340L)

        // Opening Pattern Select in Home view cleanly clears ALL 3 upper rows (0..23)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 86, 127), 1400L)
        for (i in 0 until 24) {
            assertEquals(0 to 0, transport.apcPads[LoomControlEngine.indexToPad(i)])
        }
    }

    @Test
    fun volumeButtonTogglesFixedKeyVelocityToFm1BuiltIn127() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 1, 1, 0, 10), 1100L)
        transport.drainMidiNotes()

        // Default: preserves live key velocity (42)
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 60, 42), 1200L)
        engine.onApcKeysMessage(byteArrayOf(0x80.toByte(), 60, 0), 1220L)
        val liveNotes = transport.drainMidiNotes()
        assertEquals(42, liveNotes[0][2].toInt() and 0x7F)

        // Tap VOLUME (68) -> enables fixed velocity (127), lights button 68 white, sets fixedVelocity UI flag
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 68, 127), 1300L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[68])
        assertTrue(engine.buildUiState().fixedVelocity)

        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 64, 31), 1350L)
        engine.onApcKeysMessage(byteArrayOf(0x80.toByte(), 64, 0), 1370L)
        val fixedNotes = transport.drainMidiNotes()
        assertEquals(LcpConstants.FM1_DEFAULT_KEY_VEL, fixedNotes[0][2].toInt() and 0x7F)

        // Tap VOLUME (68) again -> disables fixed velocity
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 68, 127), 1400L)
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[68])
        assertTrue(!engine.buildUiState().fixedVelocity)
        engine.onApcKeysMessage(byteArrayOf(0x90.toByte(), 64, 31), 1450L)
        assertEquals(31, transport.drainMidiNotes()[0][2].toInt() and 0x7F)
    }

    @Test
    fun sendAndDeviceButtonsJumpToGlobalAndArpAndReflectActivePageLeds() {
        val transport = FakeTransport()
        val engine = LoomControlEngine(transport)
        bootLinkedSession(engine, transport, t0 = 1000L)
        transport.drainLcpCommands()

        // SEND (70, under T7) -> CMD_UI_NAV(UI_NAV_GLOBAL = 4)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 70, 127), 1100L)
        // DEVICE (71, under T8) -> CMD_UI_NAV(UI_NAV_ARP = 5)
        engine.onApcControlMessage(byteArrayOf(0x90.toByte(), 71, 127), 1150L)
        val cmds = transport.drainLcpCommands()
        assertEquals(2, cmds.size)
        assertEquals(LcpConstants.CMD_UI_NAV, cmds[0][5].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_GLOBAL, cmds[0][7].toInt() and 0xFF)
        assertEquals(LcpConstants.CMD_UI_NAV, cmds[1][5].toInt() and 0xFF)
        assertEquals(LcpConstants.UI_NAV_ARP, cmds[1][7].toInt() and 0xFF)

        // When FM-1 reports a Global page (28 = Mix), SEND (70) lights white and DEVICE (71) is off
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 2, 0, 0, 0, 28), 1200L)
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[70])
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[71])

        // When FM-1 reports an Arp page (24 = Players), DEVICE (71) lights white and SEND (70) is off
        engine.onFm1MidiMessage(lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 3, 0, 0, 0, 24), 1250L)
        assertEquals(LcpConstants.BTN_OFF, transport.apcBtns[70])
        assertEquals(LcpConstants.BTN_WHITE, transport.apcBtns[71])
    }
}
