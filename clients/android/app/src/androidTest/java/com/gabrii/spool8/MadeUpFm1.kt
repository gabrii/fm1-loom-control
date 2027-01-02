package com.gabrii.spool8

import android.os.Handler
import android.os.HandlerThread
import com.gabrii.spool8.engine.HandlerLoop
import com.gabrii.spool8.engine.KeyValueStore
import com.gabrii.spool8.engine.SpoolConfigStore
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.midi.BleMidiLink
import com.gabrii.spool8.midi.MidiConnection
import com.gabrii.spool8.midi.MidiDeviceDesc
import com.gabrii.spool8.midi.MidiPortDesc
import com.gabrii.spool8.midi.MidiSender
import com.gabrii.spool8.midi.MidiSystem
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.session.SpoolSession
import java.util.concurrent.CopyOnWriteArrayList

/** An FM-1 on a cable that there is none of, and the app's own [session] with it: it knows one engine list and one SEL list. */
class MadeUpFm1 : MidiSystem {
    private val thread = HandlerThread("MadeUpFm1").apply { start() }
    private val handler = Handler(thread.looper)
    private var hears: (ByteArray) -> Unit = {}

    /** The SEL list's own way back (the FM-1's HOME) that the app sent, how often. */
    val homes: Int get() = sent.count { it == listOf(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_HOME) }
    private val sent = CopyOnWriteArrayList<List<Int>>()

    val session = SpoolSession(
        loop = HandlerLoop(handler),
        configStore = SpoolConfigStore(NothingKept),
        usb = this,
        ble = { NoBluetooth },
        host = object : SpoolSession.Host {
            override fun keepRunning() = Unit
            override fun onLinksChanged(anyLinked: Boolean) = Unit
            override fun onDashboardChanged(dashboard: SpoolDashboardState) = Unit
        },
    ).apply {
        start()
        setUiVisible(true)
    }

    fun unplug() {
        session.stopBridge()
        thread.quitSafely()
    }

    /** As SEL on the FM-1: a list with one value in it. */
    fun opensList() {
        handler.post {
            says(LcpConstants.MSG_MENU, LcpConstants.MF_OPEN, 1, 1, 1, 0, 0, 0, 1, 0, *text("Steps"))
            val type = LcpConstants.MR_LIST or VALUE
            says(LcpConstants.MSG_MENU_ROW, 1, 0, type, *text("DIRECTION"), *text("forward"))
        }
    }

    private fun onMessage(message: ByteArray) {
        if (message.size < 8 || message[0] != 0xF0.toByte() || message[3].toInt() != LcpConstants.H2) return
        val command = message[5].toInt()
        val asks = message.drop(7).dropLast(1).map { it.toInt() } // (without the number of the request)
        sent += listOf(command) + asks
        when {
            command == LcpConstants.CMD_HELLO -> {
                val caps = LcpConstants.CAP_STATE or LcpConstants.CAP_MENU
                says(LcpConstants.MSG_HELLO_REPLY, message[6].toInt(), 1, 0, 48, caps and 0x7F, caps shr 7, 8, 32, 36, 1, 0, 1)
                says(LcpConstants.MSG_STATE_BOUNDARY, 0, 1, 1, 0, 1)
                says(LcpConstants.MSG_TRACK_INFO, 1, 0, 0, 0, RAYON, 0, 127, 46, 85, 1, 0, 0, *text("round sub"), LcpConstants.NONE7)
                says(LcpConstants.MSG_TRACK_SELECTED, 1, 0, 0, 0, 10)
                says(LcpConstants.MSG_STATE_BOUNDARY, 1, 1, 1, 0, 1)
            }
            command == LcpConstants.CMD_MENU_ROW && asks.last() == LcpConstants.MENU_OPTS_ASK -> {
                val names = if (asks[1] == LcpConstants.ROW_ENGINE) listOf("knit", "rayon", "jacquard") else listOf("forward", "reverse", "random")
                says(LcpConstants.MSG_MENU_OPTS, asks[0], asks[1], 3, 0, 0, 3, *names.flatMap { text(it).asList() }.toIntArray())
            }
            command == LcpConstants.CMD_UI_NAV && asks == listOf(LcpConstants.UI_NAV_HOME) ->
                says(LcpConstants.MSG_MENU, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0)
        }
    }

    private fun says(type: Int, vararg rest: Int) = hears(
        intArrayOf(0xF0, LcpConstants.H0, LcpConstants.H1, LcpConstants.H2, LcpConstants.VER, type, *rest, 0xF7).map { it.toByte() }.toByteArray(),
    )

    private fun text(it: String): IntArray = intArrayOf(it.length, *it.map { c -> c.code }.toIntArray())

    override fun start(listener: MidiSystem.Listener) = Unit
    override fun stop() = Unit
    override fun devices(): List<MidiDeviceDesc> = listOf(
        MidiDeviceDesc(
            id = 1, name = "SPOOL-8 FM-1", vendorId = 0x1209, productId = 1,
            ports = listOf(MidiPortDesc(0, isOutput = false), MidiPortDesc(0, isOutput = true)),
        ),
    )

    override fun open(deviceId: Int, onOpened: (MidiConnection?) -> Unit) {
        handler.post {
            onOpened(object : MidiConnection {
                override fun openSender(portNumber: Int) = MidiSender { bytes ->
                    val message = bytes.copyOf()
                    handler.post { onMessage(message) }
                }

                override fun openReceiver(portNumber: Int, onBytes: (ByteArray) -> Unit): Boolean {
                    hears = onBytes
                    return true
                }

                override fun close() = Unit
            })
        }
    }

    private companion object {
        const val RAYON = 1
        const val VALUE = 4 // (LCP_MR_VALUE)
    }
}

private object NothingKept : KeyValueStore {
    override fun getString(key: String, default: String?): String? = default
    override fun getInt(key: String, default: Int): Int = default
    override fun getLong(key: String, default: Long): Long = default
    override fun getBoolean(key: String, default: Boolean): Boolean = default
    override fun putAll(values: Map<String, Any?>) = Unit
}

private object NoBluetooth : BleMidiLink {
    override val isSent = true
    override fun isConnectedAndReady() = false
    override fun setAutoReconnect(enabled: Boolean) = Unit
    override fun startScan() = Unit
    override fun stopScan() = Unit
    override fun connect(address: String, displayName: String?, isAutoReconnect: Boolean) = Unit
    override fun disconnect(clearTarget: Boolean) = Unit
    override fun sendMidi(message: ByteArray) = Unit
    override fun destroy() = Unit
}
