package com.gabrii.spool8

import com.gabrii.spool8.engine.UsbMidiDeviceSummary
import com.gabrii.spool8.midi.MidiConnection
import com.gabrii.spool8.midi.MidiDeviceDesc
import com.gabrii.spool8.midi.MidiPortDesc
import com.gabrii.spool8.midi.MidiSender
import com.gabrii.spool8.midi.MidiSystem
import com.gabrii.spool8.midi.UsbMidiBridge
import kotlin.test.Test

class UsbMidiBridgeTest {

    @Test
    fun detectsFm1ByVidPidOrUsbStrings() {
        // The firmware's VID/PID and USB strings (app/fm1.toml, usb.c), and those until 0.47-3, as upstream's LOOM-8 has them;
        // each by its name alone too
        for (name in listOf("SPOOL-8", "LOOM-8")) {
            assertTrue(
                UsbMidiBridge.matchesFm1Descriptor(
                    vendorId = 0x1209,
                    productId = 0x0001,
                    name = "$name FM-1",
                    product = "$name FM-1",
                    manufacturer = name,
                ),
            )
            assertTrue(UsbMidiBridge.matchesFm1Descriptor(vendorId = null, productId = null, name = name, product = null, manufacturer = null))
        }
        // Generic Felucca dev build fallback strings
        assertTrue(
            UsbMidiBridge.matchesFm1Descriptor(
                vendorId = null,
                productId = null,
                name = "Felucca",
                product = null,
                manufacturer = "Hügelton Instruments",
            ),
        )
    }

    @Test
    fun detectsApcKey25AndNeverConfusesWithFm1() {
        assertTrue(
            UsbMidiBridge.matchesApcDescriptor(
                vendorId = 0x09E8,
                productId = 0x004E,
                name = "APC Key 25 mk2",
                product = "APC Key 25 mk2",
                manufacturer = "AKAI PROFESSIONAL,LP",
            ),
        )
        assertFalse(
            UsbMidiBridge.matchesFm1Descriptor(
                vendorId = 0x09E8,
                productId = 0x004E,
                name = "APC Key 25 mk2",
                product = "APC Key 25 mk2",
                manufacturer = "AKAI PROFESSIONAL,LP",
            ),
        )
    }

    @Test
    fun ignoresUnrelatedUsbMidiDevices() {
        assertFalse(
            UsbMidiBridge.matchesFm1Descriptor(
                vendorId = 0x1234,
                productId = 0x5678,
                name = "Generic USB MIDI Interface",
                product = "MIDI 1x1",
                manufacturer = "Acme",
            ),
        )
        assertFalse(
            UsbMidiBridge.matchesApcDescriptor(
                vendorId = 0x1234,
                productId = 0x5678,
                name = "Generic USB MIDI Interface",
                product = "MIDI 1x1",
                manufacturer = "Acme",
            ),
        )
    }

    @Test
    fun knowsTheFm1WithOtherFirmwaresAndInItsUpdateMode() {
        fun isFm1(name: String?, vendorId: Int? = null, productId: Int? = null) =
            UsbMidiBridge.matchesFm1Descriptor(vendorId, productId, name, product = null, manufacturer = null)
        assertTrue("fm1-base's update loader, by its number", isFm1(null, 0x1209, 0x0002))
        for (name in listOf("Felucca Update", "ota", "FM-1 OTA", "FM1 Community", "Optimist 1.2", "sloop", "Melodee", "SINCO")) assertTrue(name, isFm1(name))
        for (name in listOf("Minnesota", "Rotary", "USB MIDI Interface", "Composite Device")) assertFalse(name, isFm1(name))
    }

    /** What is plugged in, and which of it can't be opened. */
    private class Plugs : MidiSystem {
        val there = mutableListOf<MidiDeviceDesc>()
        var isBusy = false
        var listener: MidiSystem.Listener? = null

        override fun start(listener: MidiSystem.Listener) {
            this.listener = listener
        }

        override fun stop() = Unit
        override fun devices() = there.toList()
        override fun open(deviceId: Int, onOpened: (MidiConnection?) -> Unit) = onOpened(if (isBusy) null else Opened)

        private object Opened : MidiConnection {
            override fun openSender(portNumber: Int) = MidiSender { }
            override fun openReceiver(portNumber: Int, onBytes: (ByteArray) -> Unit) = true
            override fun close() = Unit
        }

        fun plug(id: Int, name: String) {
            val device = MidiDeviceDesc(id, name, ports = listOf(MidiPortDesc(0, isOutput = false), MidiPortDesc(0, isOutput = true)))
            there.add(device)
            listener?.onDeviceAdded(device)
        }

        fun unplug(id: Int) {
            there.removeAll { it.id == id }
            listener?.onDeviceRemoved(id)
        }
    }

    private class Heard : UsbMidiBridge.Listener {
        var fm1: String? = null
        override fun onApcControlReceived(message: ByteArray) = Unit
        override fun onApcKeysReceived(message: ByteArray) = Unit
        override fun onApcConnectionChanged(connected: Boolean, deviceId: Int?, deviceName: String?, controlPortLabel: String?, keysPortLabel: String?) = Unit
        override fun onUsbFm1Received(message: ByteArray) = Unit
        override fun onUsbFm1ConnectionChanged(connected: Boolean, deviceId: Int?, deviceName: String?, error: String?) {
            fm1 = deviceName
        }

        override fun onUsbDevicesListChanged(devices: List<UsbMidiDeviceSummary>) = Unit
    }

    private val plugs = Plugs()
    private val heard = Heard()
    private val bridge = UsbMidiBridge(plugs, heard).also { it.start(swapPorts = false, autoConnectFm1 = true) }

    @Test
    fun anFm1ThatWasChosenIsKnownWhenItComesBackFromAnInstall() {
        plugs.plug(1, "USB Composite Device")
        assertNull(heard.fm1)
        bridge.connectUsbFm1ById(1)
        assertEquals("USB Composite Device", heard.fm1)
        plugs.unplug(1)
        plugs.plug(2, "Felucca Update")
        assertEquals("Felucca Update", heard.fm1)
        plugs.unplug(2)
        // (a browser on a Mac may go on showing the name it had before)
        plugs.plug(3, "USB Composite Device")
        assertEquals("USB Composite Device", heard.fm1)
        bridge.disconnectUsbFm1()
        plugs.unplug(3)
        plugs.plug(4, "USB Composite Device")
        assertNull("and not once it was let go", heard.fm1)
    }

    @Test
    fun anFm1ThatCouldNotBeOpenedIsWhenLookedForAgain() {
        plugs.isBusy = true
        plugs.plug(1, "Felucca Update")
        assertFalse(bridge.isUsbFm1Connected())
        plugs.isBusy = false
        bridge.refreshDevices()
        assertTrue(bridge.isUsbFm1Connected())
        // and one that went is gone, its notice come or not
        plugs.there.clear()
        bridge.refreshDevices()
        assertFalse(bridge.isUsbFm1Connected())
        assertNull(heard.fm1)
    }

    @Test
    fun withMoreThanOneFm1NoneIsTakenForTheOneThatRestarted() {
        plugs.plug(1, "SPOOL-8 FM-1")
        plugs.plug(2, "LOOM-8 FM-1")
        plugs.plug(3, "APC Key 25 mk2")
        plugs.plug(4, "Launchpad X")
        assertEquals(2, bridge.countFm1s())
        plugs.unplug(1)
        plugs.plug(5, "SPOOL-8 FM-1")
        assertEquals("the one that came", "SPOOL-8 FM-1", heard.fm1)
        plugs.unplug(5)
        plugs.isBusy = true
        plugs.plug(6, "Felucca Update")
        plugs.isBusy = false
        bridge.findRestarted()
        assertNull(heard.fm1)
        plugs.unplug(2)
        bridge.findRestarted()
        assertEquals("Felucca Update", heard.fm1)
        assertEquals(1, bridge.countFm1s())
    }
}
