package com.gabrii.spool8

import com.gabrii.spool8.midi.UsbMidiBridge
import com.gabrii.spool8.midi.WebMidiDevice
import com.gabrii.spool8.midi.WebMidiPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WebMidiPortsTest {
    private fun ports(vararg names: String, isOutput: Boolean) = names.mapIndexed { i, n -> WebMidiPort("$isOutput$i", n, "", isOutput) }

    /** The name of the port that is taken for the APC's pads, and of the one for its keys. */
    private fun apcPorts(ports: List<WebMidiPort>): Pair<String?, String?> {
        val apc = WebMidiDevice.of(ports).single { UsbMidiBridge.isApcDevice(it.describe(1)) }
        val (control, keys) = UsbMidiBridge.resolveApcOutputPorts(apc.describe(1).ports.filter { it.isOutput }, swapPorts = false)
        return control?.name to keys?.name
    }

    @Test
    fun aMacsPortsAreOneApcWhicheverComesFirst() {
        val names = listOf("APC Key 25 mk2 Control", "APC Key 25 mk2 Keys")
        for (order in listOf(names, names.reversed())) {
            assertEquals(names[0] to names[1], apcPorts(ports(*order.toTypedArray(), isOutput = true)))
        }
    }

    @Test
    fun windowsNumbersTheSecondPort() {
        val names = arrayOf("MIDIIN2 (APC Key 25 mk2)", "APC Key 25 mk2")
        assertEquals("MIDIIN2 (APC Key 25 mk2)" to "APC Key 25 mk2", apcPorts(ports(*names, isOutput = true)))
        val device = WebMidiDevice.of(ports(*names, isOutput = true) + ports("MIDIOUT2 (APC Key 25 mk2)", "APC Key 25 mk2", isOutput = false)).single()
        assertEquals("APC Key 25 mk2", device.name)
        assertEquals(listOf("APC Key 25 mk2", "MIDIOUT2 (APC Key 25 mk2)"), device.inputs.map { it.name })
    }

    @Test
    fun linuxNumbersBoth() {
        assertEquals(
            "APC Key 25 mk2 MIDI 2" to "APC Key 25 mk2 MIDI 1",
            apcPorts(ports("APC Key 25 mk2 MIDI 2", "APC Key 25 mk2 MIDI 1", isOutput = true)),
        )
    }

    @Test
    fun theFm1AndOthersAreDevicesOfTheirOwn() {
        val names = arrayOf("SPOOL-8 FM-1 MIDI 1", "APC Key 25 mk2 MIDI 1", "APC Key 25 mk2 MIDI 2", "Launchpad X LPX DAW", "Midi Through Port-0")
        val all = WebMidiDevice.of(ports(*names, isOutput = true) + ports(*names, isOutput = false)).map { it.describe(0) }
        assertEquals(listOf("SPOOL-8 FM-1", "APC Key 25 mk2", "Launchpad X LPX DAW", "Midi Through Port-0"), all.map { it.name })
        assertEquals(listOf("SPOOL-8 FM-1"), all.filter(UsbMidiBridge::isFm1Device).map { it.name })
        assertTrue(all.first { it.name == "SPOOL-8 FM-1" }.ports.map { it.isOutput } == listOf(false, true))
    }

    @Test
    fun aFullSizeApcIsNotSplit() {
        assertEquals(1, WebMidiDevice.of(ports("APC40 mkII", isOutput = true) + ports("APC40 mkII", isOutput = false)).size)
    }

    @Test
    fun anFm1OnTheComputersBluetoothIsNotTheOneOnTheCable() {
        // (a Mac lists the paired one first)
        val names = arrayOf("FM1-112D Bluetooth", "SPOOL-8 FM-1")
        val all = WebMidiDevice.of(ports(*names, isOutput = true) + ports(*names, isOutput = false)).map { it.describe(0) }
        assertEquals(names.toList(), all.map { it.name })
        assertEquals(listOf("SPOOL-8 FM-1"), all.filter(UsbMidiBridge::isFm1Device).map { it.name })
    }

    /** One device for the app, and how many there are: an install with a second one plugged in could go to either. */
    @Test
    fun fm1sAreCountedByTheirFirstPorts() {
        fun count(vararg names: String) =
            WebMidiDevice.of(ports(*names, isOutput = true) + ports(*names, isOutput = false)).single { it.key == "fm1" }.describe(0).count
        assertEquals(1, count("SPOOL-8 FM-1", "Launchpad X LPX DAW"))
        assertEquals(1, count("SPOOL-8 FM-1", "FM1-112D Bluetooth"))
        assertEquals(1, count("FM-1", "MIDIIN2 (FM-1)"))
        assertEquals(1, count("FM-1 MIDI 1", "FM-1 MIDI 2"))
        assertEquals(1, count("FM-1 Port 1", "FM-1 Port 2"))
        assertEquals(2, count("SPOOL-8 FM-1", "SPOOL-8 FM-1"))
        assertEquals(2, count("SPOOL-8 FM-1", "2- SPOOL-8 FM-1"))
        assertEquals(2, count("SPOOL-8 FM-1 MIDI 1", "SPOOL-8 FM-1 MIDI 1"))
        assertEquals(2, count("SPOOL-8 SD FM-1", "Felucca Update"))
    }
}
