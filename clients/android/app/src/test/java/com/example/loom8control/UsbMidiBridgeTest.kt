package com.example.loom8control

import com.example.loom8control.midi.UsbMidiBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbMidiBridgeTest {

    @Test
    fun detectsLoom8Fm1ByVidPidOrUsbStrings() {
        // Exact LOOM-8 firmware VID/PID and USB strings from app/fm1.toml & usb.c
        assertTrue(
            UsbMidiBridge.matchesFm1Descriptor(
                vendorId = 0x1209,
                productId = 0x0001,
                name = "LOOM-8 FM-1",
                product = "LOOM-8 FM-1",
                manufacturer = "LOOM-8",
            ),
        )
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
}
