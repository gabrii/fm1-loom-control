package com.gabrii.spool8.update

import com.gabrii.spool8.FakeUsb
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.midi.MidiDeviceDesc
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.install.FakeFm1
import com.gabrii.spool8.update.install.InstallProblem
import com.gabrii.spool8.update.install.LoomIdentity
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/** From the offer to the end with nothing made up but the site, the disk and the FM-1: the session's own line, and the real installer. */
class InstallFromOfferTest {
    private val rig = SessionRig().start()
    private val fm1 = FakeFm1(rig.loop, runs = "FM-1_10004800")
    private val site = ReleaseSite()
    private val store = MemoryStore()
    private val library = FileLibrary(store, now = { 0 }, sum = { sha256Hex(it) })
    private val backup = FakeBackup()
    private val scope = CoroutineScope(SupervisorJob() + LoopDispatcher(rig.loop))
    private val updater = Updater(
        scope, rig.session.fm1, rig.session.says(scope), ReleaseFeed(site, store, ReleaseSite.AT, emptyList()), library, store,
        FakeExchange(), backup, FakeSounds(), null, InstallTools(), EmptyCoroutineContext, { rig.loop.sleep(it) },
    )
    private var plugged: MidiDeviceDesc? = null
    private var id = 10

    init {
        rig.usb.onSent = { device, message ->
            if (device == plugged && message.getOrNull(5)?.toInt() == LcpConstants.CMD_VERSION && fm1.loader == null) {
                rig.usb.says(device, 0, version())
            } else if (device == plugged) {
                fm1.hear(message)
            }
        }
        fm1.onSaid = { message -> plugged?.let { rig.usb.says(it, 0, message) } }
        fm1.onLinkChanged = ::follow
        follow()
    }

    /** MSG_VERSION, from the identity: its build is its version's second number. */
    private fun version(): ByteArray {
        val loom = LoomIdentity.of(fm1.runs)!!
        val version = loom.version!!
        val head = byteArrayOf(0xF0.toByte(), 0x7D, 0x4C, 0x50, 1, LcpConstants.MSG_VERSION.toByte(), 1)
        return head + version.substringAfter('.').toByte() + 0 + 1 + loom.edition.ordinal.toByte() +
            7 + "SPOOL-8".encodeToByteArray() + version.length.toByte() + version.encodeToByteArray() + 0xF7.toByte()
    }

    private fun follow() {
        plugged?.let(rig.usb::unplug)
        plugged = null
        if (fm1.transport != ActiveFm1Transport.USB) return
        val own = FakeUsb.FM1.copy(id = ++id)
        plugged = if (fm1.loader == null) own else own.copy(name = "Felucca Update", productId = 2)
        plugged?.let(rig.usb::plug)
    }

    private fun install(ms: Long) {
        rig.loop.post { updater.install(MirrorEdition.STANDARD) }
        rig.loop.run(ms)
    }

    @Test
    fun fromTheOfferToTheEnd() {
        rig.loop.run(10_000)
        assertEquals("SPOOL-8" to "0.48", updater.state.value.fm1?.let { it.name to it.version })
        assertEquals("0.49", updater.state.value.offer?.version)
        install(300_000)
        val work = updater.state.value.work!!
        assertEquals("${work.error}", UpdateStep.DONE, work.step)
        assertNull(work.error)
        assertEquals("FM-1_10004900", fm1.runs)
        assertNull(fm1.loader)
        assertEquals("SPOOL-8 0.49", library.entries.value.single().what.savedBefore)
        assertEquals("0.49", updater.state.value.fm1?.version)
        assertNull("it has the newest", updater.state.value.offer)
        assertFalse(rig.session.fm1.isTaken.value)
    }

    @Test
    fun andWhenTheCableIsPulledWhileItWrites() {
        fm1.isLoaderFast = false
        rig.loop.run(10_000)
        rig.loop.post { updater.install(MirrorEdition.STANDARD) }
        val before = fm1.flash.copyOf()
        while (fm1.flash.contentEquals(before)) rig.loop.run(10)
        assertEquals("Writing", updater.state.value.work?.detail)
        fm1.unplug()
        rig.loop.run(5_000)
        val work = updater.state.value.work!!
        assertEquals(InstallProblem.LOST.text, work.error)
        assertEquals(Updater.WAITS, work.leaves)
        assertFalse(rig.session.fm1.isTaken.value)

        fm1.plug()
        rig.loop.run(10_000)
        assertEquals(UpdateSign.CUT_OFF, updater.state.value.sign)
        assertEquals(listOf(MirrorEdition.STANDARD), updater.state.value.editions)
        install(300_000)
        assertEquals(UpdateStep.DONE, updater.state.value.work?.step)
        assertEquals("FM-1_10004900", fm1.runs)
    }
}
