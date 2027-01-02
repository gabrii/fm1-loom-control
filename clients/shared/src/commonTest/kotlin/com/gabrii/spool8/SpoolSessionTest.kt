package com.gabrii.spool8

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.BleConnectionState
import com.gabrii.spool8.engine.Fm1TransportPreference
import com.gabrii.spool8.engine.SpoolConfigStore
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.theme.Themes
import kotlin.test.Test

/** The session with fake devices: which link the FM-1 is on, and what each of them hears when that changes. */
class SpoolSessionTest {
    private val remembered = FakeStore().also { s ->
        SpoolConfigStore(s).run { save(load().copy(lastBleAddress = FakeBle.ADDRESS, lastBleName = "FM-1 01A1")) }
    }

    @Test
    fun theFm1sScreenIsShownUntilThePersonHidesIt() {
        assertTrue("a first start", SessionRig().session.config.value.showFm1Screen)
        // (an app from before this setting has all the others stored)
        remembered.values.remove("show_fm1_screen")
        val r = SessionRig(remembered).start()
        assertTrue("an update", r.session.config.value.showFm1Screen)

        r.session.updateConfig { it.copy(showFm1Screen = false) }
        r.loop.run()
        assertFalse("it stays off", SessionRig(remembered).session.config.value.showFm1Screen)
        r.session.updateConfig { it.copy(showFm1Screen = true) }
        r.loop.run()
        assertTrue("and on", SessionRig(remembered).session.config.value.showFm1Screen)
    }

    @Test
    fun theThemesPageHearsWhichThemeTheAppIsShownIn() {
        val r = SessionRig(remembered).start()
        val themes = r.session.themes
        assertEquals("as the FM-1", null, themes.display.value)
        themes.setDisplay(Themes.POUNAMU)
        r.loop.run()
        assertEquals(Themes.POUNAMU, themes.display.value)
        // (the settings' row changes the same thing, and it's there at the next start)
        r.session.updateConfig { it.copy(displayTheme = Themes.BLUEPRINT) }
        r.loop.run()
        assertEquals(Themes.BLUEPRINT, themes.display.value)
        assertEquals(Themes.BLUEPRINT, SessionRig(remembered).session.themes.display.value)
    }

    @Test
    fun theFm1OnACableIsGreetedAndShown() {
        val r = SessionRig().start()
        assertEquals(ActiveFm1Transport.NONE, r.connection.activeFm1Transport)
        r.usb.plug(FakeUsb.FM1)
        assertEquals(listOf(LcpConstants.CMD_HELLO), r.wire.lcp("usb").take(1))
        assertEquals(ActiveFm1Transport.USB, r.connection.activeFm1Transport)
        assertEquals("SPOOL-8 FM-1", r.connection.usbFm1DeviceName)
        assertEquals(true, r.linked)
    }

    @Test
    fun devicesPluggedInBeforeTheStartAreFound() {
        val r = SessionRig()
        r.usb.plug(FakeUsb.FM1)
        r.usb.plug(FakeUsb.APC)
        r.start()
        assertTrue(r.connection.usbFm1Connected)
        assertTrue(r.connection.apcConnected)
        assertEquals("Control (#1 OUT)", r.connection.apcControlPortLabel)
        assertEquals("Keys (#0 OUT)", r.connection.apcKeysPortLabel)
    }

    @Test
    fun anApcKeyPlaysOnTheFm1() {
        val r = SessionRig().start()
        r.usb.plug(FakeUsb.FM1)
        r.usb.plug(FakeUsb.APC)
        bootOverUsb(r)
        r.wire.log.clear()
        r.usb.says(FakeUsb.APC, 0, byteArrayOf(0x90.toByte(), 60, 100))
        val notes = r.wire.log.filter { (to, m) -> to == "usb" && m.isNotEmpty() && (m[0].toInt() and 0xF0) == 0x90 }
        assertEquals(1, notes.size)
        assertEquals(100, notes[0].second[2].toInt())
    }

    @Test
    fun theCableTakesOverFromBluetooth() {
        val r = SessionRig().start()
        r.linkBle()
        assertEquals(ActiveFm1Transport.BLUETOOTH, r.connection.activeFm1Transport)
        assertEquals(LcpConstants.CMD_HELLO, r.wire.lcp("ble").first())
        r.usb.plug(FakeUsb.FM1)
        assertEquals("the FM-1 is told on Bluetooth first", LcpConstants.CMD_BYE, r.wire.lcp("ble").last())
        assertEquals(ActiveFm1Transport.USB, r.connection.activeFm1Transport)
        assertEquals(BleConnectionState.DISCONNECTED, r.connection.bleState)
        assertEquals(LcpConstants.CMD_HELLO, r.wire.lcp("usb").first())
    }

    @Test
    fun withTheCableOutTheRememberedBluetoothIsTried() {
        val r = SessionRig(remembered)
        r.usb.plug(FakeUsb.FM1)
        r.start()
        assertNull("(not while there is a cable)", r.ble.target)
        r.usb.unplug(FakeUsb.FM1)
        assertEquals(FakeBle.ADDRESS, r.ble.target)
        assertEquals(ActiveFm1Transport.NONE, r.connection.activeFm1Transport)
    }

    @Test
    fun onUsbOnlyBluetoothIsLeftAlone() {
        val r = SessionRig(remembered).start()
        assertEquals(FakeBle.ADDRESS, r.ble.target)
        r.session.setFm1TransportPreference(Fm1TransportPreference.USB)
        r.loop.run()
        assertNull(r.ble.target)
        assertFalse(r.ble.reconnects)
        r.usb.plug(FakeUsb.FM1)
        r.usb.unplug(FakeUsb.FM1)
        assertNull(r.ble.target)
    }

    @Test
    fun onBluetoothOnlyTheCableIsLetGo() {
        val r = SessionRig(remembered).start()
        r.usb.plug(FakeUsb.FM1)
        r.session.setFm1TransportPreference(Fm1TransportPreference.BLUETOOTH)
        r.loop.run()
        assertEquals(LcpConstants.CMD_BYE, r.wire.lcp("usb").last())
        assertFalse(r.connection.usbFm1Connected)
        assertEquals(FakeBle.ADDRESS, r.ble.target)
    }

    @Test
    fun aBluetoothFm1IsRememberedForTheNextTime() {
        val r = SessionRig().start()
        r.linkBle()
        val next = SessionRig(r.store).start()
        assertEquals(FakeBle.ADDRESS, next.ble.target)
    }

    @Test
    fun aStoppedBridgeIsSilentAndStartsAgain() {
        val r = SessionRig().start()
        r.usb.plug(FakeUsb.FM1)
        r.usb.plug(FakeUsb.APC)
        r.session.stopBridge()
        r.loop.run()
        assertTrue(r.connection.bridgeStopped)
        assertEquals(ActiveFm1Transport.NONE, r.connection.activeFm1Transport)
        r.wire.log.clear()
        r.loop.run(2_000L)
        assertEquals(0, r.wire.log.size)
        r.session.startOrRestartBridge()
        r.loop.run()
        assertEquals(LcpConstants.CMD_HELLO, r.wire.lcp("usb").first())
        assertTrue(r.connection.apcConnected)
    }

    @Test
    fun stoppingSaysGoodbyeLetsGoOfTheKeysAndDarkensTheApc() = saysGoodbye { it.stopBridge() }

    @Test
    fun theEndSaysGoodbyeLetsGoOfTheKeysAndDarkensTheApc() = saysGoodbye { it.destroy() }

    private fun saysGoodbye(stop: (com.gabrii.spool8.session.SpoolSession) -> Unit) {
        val r = SessionRig().start()
        r.usb.plug(FakeUsb.FM1)
        r.usb.plug(FakeUsb.APC)
        bootOverUsb(r)
        r.usb.says(FakeUsb.APC, 0, byteArrayOf(0x90.toByte(), 60, 100))
        val on = r.wire.log.last { (to, m) -> to == "usb" && m.isNotEmpty() && (m[0].toInt() and 0xF0) == 0x90 }.second
        r.wire.log.clear()
        stop(r.session)
        r.loop.run()
        val sent = r.wire.log.take(r.wire.indexOfNote("usb closed").let { if (it < 0) r.wire.log.size else it })
        assertTrue(
            "the held key is let go",
            sent.any { (to, m) -> to == "usb" && m.size == 3 && m[1] == on[1] && ((m[0].toInt() and 0xF0) == 0x80 || m[2].toInt() == 0) },
        )
        assertEquals(listOf(LcpConstants.CMD_BYE), r.wire.lcp("usb"))
        val dark = r.wire.log.take(r.wire.indexOfNote("apc closed")).filter { (to, m) -> to == "apc" && m.size == 3 && m[2].toInt() == 0 }
        assertTrue("every pad and button goes dark (${dark.size})", dark.size >= 56)
    }

    private fun SessionRig.openDevices(open: Boolean = true) {
        session.setDevicesOpen(open)
        loop.run()
    }

    private fun onScreen(store: FakeStore = FakeStore()) = SessionRig(store).start().also {
        it.session.setUiVisible(true)
        it.loop.run()
    }

    @Test
    fun theDevicesScreenSearchesForAsLongAsItIsOpen() {
        val r = onScreen()
        assertFalse(r.ble.isScanning)
        r.openDevices()
        assertTrue(r.ble.isScanning)
        r.loop.run(60_000L)
        assertTrue(r.connection.bleScanning)
        assertEquals("the list isn't started over", 1, r.ble.scans)
        r.openDevices(false)
        assertFalse(r.ble.isScanning)
        r.loop.run(60_000L)
        assertEquals(1, r.ble.scans)
    }

    @Test
    fun theSearchStartsWhenTheCableIsOutAndEndsWhenItIsIn() {
        val r = onScreen()
        r.usb.plug(FakeUsb.FM1)
        r.openDevices()
        assertFalse(r.ble.isScanning)
        r.usb.unplug(FakeUsb.FM1)
        assertTrue(r.ble.isScanning)
        r.usb.plug(FakeUsb.FM1)
        assertFalse(r.ble.isScanning)
    }

    @Test
    fun theSearchGoesOnAfterAnotherApp() {
        val r = onScreen()
        r.openDevices()
        r.session.setUiVisible(false)
        r.session.stopBridge()
        r.loop.run(30_000L)
        assertFalse(r.ble.isScanning)
        r.session.setUiVisible(true)
        r.session.startOrRestartBridge()
        r.loop.run()
        assertTrue(r.ble.isScanning)
    }

    @Test
    fun theSearchStartsOnceBluetoothIsSwitchedOn() {
        val r = onScreen()
        r.ble.isOn = false
        r.openDevices()
        assertEquals("Bluetooth is turned off", r.connection.lastTransportError)
        r.ble.isOn = true
        r.loop.run(10_000L)
        assertTrue(r.ble.isScanning)
        assertNull(r.connection.lastTransportError)
    }

    @Test
    fun aStoppedSearchStaysSoUntilAskedFor() {
        val r = onScreen()
        r.openDevices()
        r.session.stopBleScan()
        r.loop.run(60_000L)
        assertFalse(r.ble.isScanning)
        r.session.startBleScan()
        r.loop.run(60_000L)
        assertTrue(r.ble.isScanning)
        r.session.stopBleScan()
        r.openDevices(false)
        r.openDevices()
        assertTrue("opened again", r.ble.isScanning)
    }

    @Test
    fun aPickedFm1IsLinkedWithoutAScanBesideIt() {
        val r = onScreen()
        r.openDevices()
        r.session.connectBle(FakeBle.ADDRESS, "FM-1 01A1")
        r.loop.run(10_000L)
        assertFalse(r.ble.isScanning)
        r.loop.post { r.ble.fail() }
        r.loop.run()
        assertTrue("it couldn't be: searches on", r.ble.isScanning)
        assertEquals("Couldn't connect", r.connection.lastTransportError)
        r.linkBle()
        assertFalse(r.ble.isScanning)
    }

    @Test
    fun theRememberedFm1HasAMomentBeforeTheSearch() {
        val r = onScreen(remembered)
        r.openDevices()
        r.loop.run(1_000L)
        assertFalse(r.ble.isScanning)
        r.loop.run(2_000L)
        assertTrue("it may be another one's turn", r.ble.isScanning)
    }

    @Test
    fun onUsbOnlyNothingIsSearchedForButByHand() {
        val r = onScreen()
        r.session.setFm1TransportPreference(Fm1TransportPreference.USB)
        r.openDevices()
        assertFalse(r.ble.isScanning)
        r.session.startBleScan()
        r.loop.run(5_000L)
        assertTrue(r.ble.isScanning)
        r.loop.run(10_000L)
        assertFalse("and not for ever", r.ble.isScanning)
    }

    /** As [bootLinkedSession], over the cable. */
    private fun bootOverUsb(r: SessionRig) {
        for (f in listOf(
            lcpFrame(LcpConstants.MSG_HELLO_REPLY, 1, 1, 0, 34, OLD_CAPS and 0x7F, (OLD_CAPS ushr 7) and 0x7F, 8, 32, 36, 1, 0, 1),
            lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 0, 1, 1, 0, 1),
            lcpFrame(LcpConstants.MSG_SCENE_MASK, 1, 1, 0, 0, 0, 0),
            lcpFrame(LcpConstants.MSG_SCENE_STATE, 1, 0, 0x7F, 0, 0, 2),
            lcpFrame(LcpConstants.MSG_TRANSPORT_STATE, 1, 0, 0, 0, 0, 0, 0, 1200 and 0x7F, (1200 ushr 7) and 0x7F),
            lcpFrame(LcpConstants.MSG_TRACK_SELECTED, 1, 0, 0, 0, 10),
            lcpFrame(LcpConstants.MSG_STATE_BOUNDARY, 1, 1, 1, 0, 1),
        )) r.usb.says(FakeUsb.FM1, 0, f)
    }
}
