package com.gabrii.spool8

import com.gabrii.spool8.engine.BleConnectionState
import com.gabrii.spool8.engine.EngineLoop
import com.gabrii.spool8.engine.KeyValueStore
import com.gabrii.spool8.engine.SpoolConfigStore
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.midi.BleMidiLink
import com.gabrii.spool8.midi.MidiConnection
import com.gabrii.spool8.midi.MidiDeviceDesc
import com.gabrii.spool8.midi.MidiPortDesc
import com.gabrii.spool8.midi.MidiSender
import com.gabrii.spool8.midi.MidiSystem
import com.gabrii.spool8.session.SpoolSession
import kotlinx.coroutines.channels.Channel

/** A loop whose time goes on only in [run]. */
internal class FakeLoop : EngineLoop {
    private class Due(val at: Long, val task: LoopTask?, val block: () -> Unit)

    /** What was posted and not seen by the test's thread yet: on the iPhone the mirror's core is loaded on another one. */
    private val posted = Channel<Due>(Channel.UNLIMITED)
    private val waiting = mutableListOf<Due>()
    private var now = 1_000L

    override fun nowMs(): Long = now
    override fun post(block: () -> Unit) {
        posted.trySend(Due(now, null, block))
    }

    override fun postDelayed(task: LoopTask, delayMs: Long) {
        posted.trySend(Due(now + delayMs, task, task.run))
    }

    override fun cancel(task: LoopTask) {
        collect()
        waiting.removeAll { it.task === task }
    }

    private fun collect() {
        while (true) waiting += posted.tryReceive().getOrNull() ?: return
    }

    /** Everything due in the next [ms], by its time, and in the order it was posted in. */
    fun run(ms: Long = 0L) {
        val end = now + ms
        while (true) {
            collect()
            val next = waiting.filter { it.at <= end }.minByOrNull { it.at } ?: break
            waiting.remove(next)
            now = maxOf(now, next.at)
            next.block()
        }
        now = end
    }
}

internal class FakeStore : KeyValueStore {
    val values = mutableMapOf<String, Any?>()
    override fun getString(key: String, default: String?): String? = values[key] as? String ?: default
    override fun getInt(key: String, default: Int): Int = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long): Long = values[key] as? Long ?: default
    override fun getBoolean(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
    override fun putAll(values: Map<String, Any?>) {
        this.values.putAll(values)
    }
}

/** What was sent and closed, over both links, in one list: the order is what matters when the FM-1 changes over. */
internal class Wire {
    val log = mutableListOf<Pair<String, ByteArray>>()

    fun lcp(on: String): List<Int> =
        log.filter { (to, m) -> to == on && m.size > 5 && m[0] == 0xF0.toByte() }.map { it.second[5].toInt() and 0x7F }

    fun note(what: String) {
        log.add(what to ByteArray(0))
    }

    fun indexOfNote(what: String): Int = log.indexOfFirst { it.first == what }
}

internal class FakeUsb(private val loop: FakeLoop, private val wire: Wire) : MidiSystem {
    private val plugged = LinkedHashMap<Int, MidiDeviceDesc>()
    private var listener: MidiSystem.Listener? = null
    private val heard = mutableMapOf<Pair<Int, Int>, (ByteArray) -> Unit>()

    /** What takes each message that is sent to a device. */
    var onSent: (MidiDeviceDesc, ByteArray) -> Unit = { _, _ -> }

    override fun start(listener: MidiSystem.Listener) {
        this.listener = listener
    }

    override fun stop() {
        listener = null
    }

    override fun devices(): List<MidiDeviceDesc> = plugged.values.toList()

    override fun open(deviceId: Int, onOpened: (MidiConnection?) -> Unit) = loop.post {
        val device = plugged[deviceId]
        onOpened(device?.let { Link(it) })
    }

    private inner class Link(private val device: MidiDeviceDesc) : MidiConnection {
        override fun openSender(portNumber: Int) = MidiSender {
            wire.log.add(nameOf(device) to it.copyOf())
            onSent(device, it)
        }

        override fun openReceiver(portNumber: Int, onBytes: (ByteArray) -> Unit): Boolean {
            heard[device.id to portNumber] = onBytes
            return true
        }

        override fun close() = wire.note("${nameOf(device)} closed")
    }

    fun plug(device: MidiDeviceDesc) {
        plugged[device.id] = device
        loop.post { listener?.onDeviceAdded(device) }
        loop.run()
    }

    fun unplug(device: MidiDeviceDesc) {
        plugged.remove(device.id)
        loop.post { listener?.onDeviceRemoved(device.id) }
        loop.run()
    }

    fun says(device: MidiDeviceDesc, port: Int, bytes: ByteArray) {
        loop.post { heard.getValue(device.id to port)(bytes) }
        loop.run()
    }

    private fun nameOf(d: MidiDeviceDesc) = if (d === FM1) "usb" else "apc"

    companion object {
        val FM1 = MidiDeviceDesc(
            id = 1, name = "SPOOL-8 FM-1", vendorId = 0x1209, productId = 1,
            ports = listOf(MidiPortDesc(0, isOutput = false), MidiPortDesc(0, isOutput = true)),
        )
        val APC = MidiDeviceDesc(
            id = 2, name = "APC Key 25 mk2", vendorId = 0x09E8, productId = 0x4E,
            ports = listOf(
                MidiPortDesc(0, isOutput = false, name = "Keys"), MidiPortDesc(1, isOutput = false, name = "Control"),
                MidiPortDesc(0, isOutput = true, name = "Keys"), MidiPortDesc(1, isOutput = true, name = "Control"),
            ),
        )
    }
}

internal class FakeBle(private val listener: BleMidiLink.Listener, private val wire: Wire) : BleMidiLink {
    var target: String? = null
    var reconnects = false
    private var ready = false

    var isScanning = false
    var scans = 0

    /** Bluetooth is switched on. */
    var isOn = true

    override fun isConnectedAndReady() = ready
    override fun setAutoReconnect(enabled: Boolean) {
        reconnects = enabled
    }

    override fun startScan() {
        if (!isOn) return listener.onBleStateChanged(BleConnectionState.DISCONNECTED, null, null, 20, "Bluetooth is turned off")
        scans++
        isScanning = true
        listener.onBleDevicesUpdated(emptyList(), true)
    }

    override fun stopScan() {
        isScanning = false
        listener.onBleDevicesUpdated(emptyList(), false)
    }

    override fun connect(address: String, displayName: String?, isAutoReconnect: Boolean) {
        if (!isAutoReconnect) stopScan()
        target = address
        listener.onBleStateChanged(BleConnectionState.CONNECTING, displayName, address, 20, null)
    }

    /** The link that was being made isn't. */
    fun fail() = listener.onBleStateChanged(BleConnectionState.DISCONNECTED, "FM-1", ADDRESS, 20, "Couldn't connect")

    override fun disconnect(clearTarget: Boolean) {
        val was = ready
        ready = false
        target = null
        wire.note("ble closed")
        if (was) listener.onBleStateChanged(BleConnectionState.DISCONNECTED, "FM-1", ADDRESS, 20, null)
    }

    /** What takes each message that is sent. */
    var onSent: (ByteArray) -> Unit = {}
    var hasSent: () -> Boolean = { true }
    override val isSent: Boolean get() = hasSent()

    override fun sendMidi(message: ByteArray) {
        if (!ready) return
        wire.log.add("ble" to message.copyOf())
        onSent(message)
    }

    fun says(message: ByteArray) = listener.onBleMidiMessageReceived(message)

    /** Out of reach: nobody asked for that. */
    fun lose() {
        ready = false
        listener.onBleStateChanged(BleConnectionState.DISCONNECTED, "FM-1", ADDRESS, 20, "BLE disconnected")
    }

    override fun destroy() = disconnect(clearTarget = true)

    fun link() {
        ready = true
        listener.onBleStateChanged(BleConnectionState.CONNECTED, "FM-1 01A1", ADDRESS, 244, null)
    }

    companion object {
        const val ADDRESS = "AA:BB"
    }
}

/** The session on fake devices, not started yet. */
internal class SessionRig(val store: FakeStore = FakeStore()) {
    val loop = FakeLoop()
    val wire = Wire()
    val usb = FakeUsb(loop, wire)
    lateinit var ble: FakeBle
    var linked: Boolean? = null
    val session = SpoolSession(
        loop = loop,
        configStore = SpoolConfigStore(store),
        usb = usb,
        ble = { listener -> FakeBle(listener, wire).also { ble = it } },
        host = object : SpoolSession.Host {
            override fun keepRunning() = Unit
            override fun onLinksChanged(anyLinked: Boolean) {
                linked = anyLinked
            }

            override fun onDashboardChanged(dashboard: SpoolDashboardState) = Unit
        },
        initialReqId = 1,
    )

    val connection get() = session.connectionState.value

    fun start(): SessionRig {
        session.start()
        loop.run()
        return this
    }

    fun linkBle() {
        loop.post { ble.link() }
        loop.run()
    }
}
