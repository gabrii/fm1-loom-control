package com.gabrii.spool8.midi

import com.gabrii.spool8.engine.BleConnectionState
import com.gabrii.spool8.engine.EngineLoop
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.protocol.BleMidiDecoder
import com.gabrii.spool8.protocol.BleMidiEncoder
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.web.bytesOf
import com.gabrii.spool8.web.errorName
import com.gabrii.spool8.web.errorText
import com.gabrii.spool8.web.toJs
import kotlin.js.Promise

/**
 * The FM-1 over Bluetooth LE MIDI by the browser's Web Bluetooth, with the app's own BLE-MIDI codec, as on Android and the iPhone.
 *
 * A page can't look around by itself: the browser shows its own list, after a click, and tells of the one that was chosen. It
 * forgets that one with the page (a few remember it: [recall]), so after a reload it is chosen again.
 */
internal class WebBluetoothMidiClient(
    private val loop: EngineLoop,
    private val listener: BleMidiLink.Listener,
    /** The person chose this one in the browser's list. */
    private val onChosen: (address: String, name: String) -> Unit,
) : BleMidiLink {
    private val service = LcpConstants.BLE_MIDI_SERVICE_UUID.lowercase()
    private val characteristic = LcpConstants.BLE_MIDI_CHARACTERISTIC_UUID.lowercase()

    private val decoder = BleMidiDecoder()
    private val writeQueue = ArrayDeque<ByteArray>()
    private var isWriting = false
    private var midiChar: JsAny? = null
    private var device: JsBluetoothDevice? = null

    /** Counts the links, so that a late answer to an old one is told from the present one's. */
    private var link = 0

    /** The browser doesn't tell how much fits in a packet. What the FM-1 sends does: as much fits the other way. */
    private var maxPayloadBytes = SMALLEST_PAYLOAD

    private var state = BleConnectionState.DISCONNECTED
    private var targetAddress: String? = null
    private var targetName: String? = null
    private var userRequestedDisconnect = false
    private var autoReconnect = true
    private var isChoosing = false

    private val known = HashMap<String, JsBluetoothDevice>()

    private val reconnectTask = LoopTask {
        val address = targetAddress
        if (!userRequestedDisconnect && autoReconnect && address != null && state == BleConnectionState.DISCONNECTED) {
            connect(address, targetName, isAutoReconnect = true)
        }
    }

    override val findsByItself: Boolean get() = false

    override fun isConnectedAndReady(): Boolean = midiChar != null

    override fun setAutoReconnect(enabled: Boolean) {
        autoReconnect = enabled
        if (!enabled) loop.cancel(reconnectTask)
    }

    /** Opens the browser's list. It has to come from a click, or the browser refuses. */
    override fun startScan() {
        if (!hasWebBluetooth() || isChoosing) return
        isChoosing = true
        requestDevice(service).then { chosen ->
            loop.post {
                isChoosing = false
                known[chosen.id] = chosen
                onChosen(chosen.id, chosen.name ?: "FM-1")
            }
            null
        }.catch { error ->
            loop.post {
                isChoosing = false
                // (NotFoundError: the list was closed without choosing, or there is no Bluetooth, which the browser says itself)
                if (errorName(error) != "NotFoundError") emit(state, "Bluetooth: ${errorText(error)}")
            }
            null
        }
    }

    /** The browser's list is closed by the person only. */
    override fun stopScan() = Unit

    override fun connect(address: String, displayName: String?, isAutoReconnect: Boolean) {
        loop.cancel(reconnectTask)
        letGo()
        userRequestedDisconnect = false
        targetAddress = address
        targetName = displayName ?: targetName ?: "FM-1"
        val found = known[address]
        when {
            found != null -> open(found)
            isAutoReconnect -> {
                emit(BleConnectionState.DISCONNECTED, null)
                recall(address)
            }
            else -> {
                emit(BleConnectionState.DISCONNECTED, null)
                startScan()
            }
        }
    }

    /** One that was chosen on an earlier visit, where the browser remembers them. */
    private fun recall(address: String) {
        val asked = link
        rememberedDevices().then { all ->
            loop.post {
                all.toList().forEach { known[it.id] = it }
                val found = known[address]
                if (found != null && asked == link && state == BleConnectionState.DISCONNECTED) open(found)
            }
            null
        }.catch { null }
    }

    private fun open(found: JsBluetoothDevice) {
        val current = ++link
        device = found
        onDisconnected(found) { loop.post { if (current == link) lost("BLE disconnected") } }
        emit(BleConnectionState.CONNECTING, null)
        openMidi(found, service, characteristic) { data ->
            val packet = bytesOf(data)
            loop.post { if (current == link) heard(packet) }
        }.then { opened ->
            loop.post {
                if (current != link) return@post
                midiChar = opened
                emit(BleConnectionState.CONNECTED, null)
                drain()
            }
            null
        }.catch { error ->
            loop.post {
                if (current != link) return@post
                lost(if (errorName(error) == "NotFoundError") "Device does not expose BLE MIDI service" else "Bluetooth: ${errorText(error)}")
            }
            null
        }
    }

    private fun heard(packet: ByteArray) {
        maxPayloadBytes = maxOf(maxPayloadBytes, packet.size.coerceAtMost(LARGEST_PAYLOAD))
        if (isConnectedAndReady()) decoder.decode(packet) { listener.onBleMidiMessageReceived(it) }
    }

    override fun disconnect(clearTarget: Boolean) {
        userRequestedDisconnect = true
        loop.cancel(reconnectTask)
        letGo()
        if (clearTarget) {
            targetAddress = null
            targetName = null
        }
        emit(BleConnectionState.DISCONNECTED, null)
    }

    override fun sendMidi(message: ByteArray) {
        if (!isConnectedAndReady() || message.isEmpty()) return
        for (packet in BleMidiEncoder.encode(message, loop.nowMs(), maxPayloadBytes)) {
            if (writeQueue.size >= MAX_WRITE_QUEUE) writeQueue.removeFirst()
            writeQueue.addLast(packet)
        }
        drain()
    }

    override val isSent: Boolean get() = writeQueue.isEmpty() && !isWriting

    override fun destroy() = disconnect(clearTarget = true)

    /** One packet at a time: the browser refuses a second before it is done with the first. */
    private fun drain() {
        val to = midiChar ?: return
        if (isWriting) return
        val packet = writeQueue.removeFirstOrNull() ?: return
        val current = link
        isWriting = true
        val next = {
            loop.post {
                if (current == link) {
                    isWriting = false
                    drain()
                }
            }
            null
        }
        write(to, packet.toJs()).then { next() }.catch { next() }
    }

    private fun letGo() {
        link++
        midiChar = null
        isWriting = false
        writeQueue.clear()
        decoder.reset()
        maxPayloadBytes = SMALLEST_PAYLOAD
        device?.let(::closeLink)
        device = null
    }

    /** The link broke, or couldn't be made: says why, and tries again in a while. */
    private fun lost(error: String?) {
        letGo()
        emit(BleConnectionState.DISCONNECTED, error)
        if (!userRequestedDisconnect && autoReconnect && targetAddress != null) {
            loop.cancel(reconnectTask)
            loop.postDelayed(reconnectTask, RECONNECT_MS)
        }
    }

    private fun emit(state: BleConnectionState, error: String?) {
        this.state = state
        // (0: how much fits in a packet isn't known)
        listener.onBleStateChanged(state, targetName, targetAddress, 0, error)
    }

    companion object {
        private const val RECONNECT_MS = 2_500L
        private const val MAX_WRITE_QUEUE = 256
        private const val SMALLEST_PAYLOAD = 20
        private const val LARGEST_PAYLOAD = 244

        fun isSupported(): Boolean = hasWebBluetooth()
    }
}

private external interface JsBluetoothDevice : JsAny {
    val id: String
    val name: String?
}

private fun hasWebBluetooth(): Boolean = js("!!(navigator.bluetooth && navigator.bluetooth.requestDevice)")

private fun requestDevice(service: String): Promise<JsBluetoothDevice> = js(
    "navigator.bluetooth.requestDevice({ filters: [{ services: [service] }, { namePrefix: 'FM-1' }], optionalServices: [service] })",
)

private fun rememberedDevices(): Promise<JsArray<JsBluetoothDevice>> =
    js("(navigator.bluetooth && navigator.bluetooth.getDevices ? navigator.bluetooth.getDevices() : Promise.resolve([]))")

private fun onDisconnected(device: JsBluetoothDevice, lost: () -> Unit): Unit = js("{ device.ongattserverdisconnected = () => lost() }")

/** Links, and answers with the characteristic when it is heard. (The computer asks to pair first, where the FM-1 wants that.) */
private fun openMidi(device: JsBluetoothDevice, service: String, characteristic: String, onData: (JsAny) -> Unit): Promise<JsAny> = js(
    """(async () => {
        const server = await device.gatt.connect();
        const midi = await (await server.getPrimaryService(service)).getCharacteristic(characteristic);
        midi.oncharacteristicvaluechanged = e => onData(e.target.value);
        await midi.startNotifications();
        return midi;
    })()""",
)

private fun closeLink(device: JsBluetoothDevice): Unit = js("{ device.ongattserverdisconnected = null; device.gatt.disconnect() }")

private fun write(to: JsAny, bytes: JsAny): Promise<JsAny?> = js("to.writeValueWithoutResponse(bytes)")
