package com.gabrii.spool8.hub

import com.gabrii.spool8.FakeUsb
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.midi.MidiDeviceDesc
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.install.FakeFm1
import com.gabrii.spool8.update.install.LoomIdentity
import com.gabrii.spool8.update.install.TestPackage

/** An FM-1 that can be installed on, on the cable of [rig]'s session: what it says and when it goes, the session hears and sees. */
internal class Fm1OnCable(private val rig: SessionRig, runs: String) {
    val fm1 = FakeFm1(rig.loop, runs)

    /** What of its firmware answers a message, when that isn't [FakeFm1]'s: true for one that it took. */
    var firmware: (ByteArray) -> Boolean = { false }
    private var plugged: MidiDeviceDesc? = null
    private var id = 10

    init {
        rig.usb.onSent = { device, message ->
            if (device == plugged && !(fm1.loader == null && firmware(message))) fm1.hear(message)
        }
        fm1.ownWords = {
            val loom = LoomIdentity.of(fm1.runs)!!
            FakeFm1.versionMessage(loom.version!!, loom.version.substringAfter('.').toInt(), loom.edition == MirrorEdition.SD_CARD)
        }
        fm1.onSaid = ::say
        fm1.onLinkChanged = ::follow
        follow()
    }

    fun say(message: ByteArray) {
        plugged?.let { rig.usb.says(it, 0, message) }
    }

    fun follow() {
        plugged?.let(rig.usb::unplug)
        plugged = null
        if (fm1.transport != ActiveFm1Transport.USB) return
        val own = FakeUsb.FM1.copy(id = ++id, name = if (fm1.ownWords != null) FakeUsb.FM1.name else "LOOM-8 FM-1")
        plugged = if (fm1.loader == null) own else own.copy(name = "Felucca Update", productId = 2)
        plugged?.let(rig.usb::plug)
    }

    /** Another one in its place, which doesn't have SPOOL-8. */
    fun plugInOneWith(runs: String) {
        fm1.unplug()
        fm1.ownWords = null
        fm1.flash = TestPackage.flashOf(runs)
        rig.loop.run(1_000)
        fm1.plug()
    }
}
