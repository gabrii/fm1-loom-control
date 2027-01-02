@file:OptIn(ExperimentalForeignApi::class)

package com.gabrii.spool8.midi

import com.gabrii.spool8.engine.BleConnectionState
import com.gabrii.spool8.engine.DispatchLoop
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.protocol.BleMidiDecoder
import com.gabrii.spool8.protocol.BleMidiEncoder
import com.gabrii.spool8.protocol.LcpConstants
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.CoreBluetooth.*
import platform.Foundation.NSArray
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.darwin.NSObject
import platform.posix.memcpy

/**
 * The FM-1 over Bluetooth LE MIDI by the iPhone's CoreBluetooth, with the app's own BLE-MIDI codec, as Android's BleMidiClient:
 * the same packets, and the link's state known at once.
 *
 * CoreBluetooth asks for the permission when it's first used, so nothing here touches it before [isAllowed] or [askPermission].
 */
internal class CoreBluetoothMidiClient(
    private val loop: DispatchLoop,
    private val listener: BleMidiLink.Listener,
    /** The person said yes or no, or switched Bluetooth on or off: [isAllowed] may have changed. */
    private val onAccessChanged: () -> Unit,
) : BleMidiLink {
    private val service = CBUUID.UUIDWithString(LcpConstants.BLE_MIDI_SERVICE_UUID)
    private val characteristic = CBUUID.UUIDWithString(LcpConstants.BLE_MIDI_CHARACTERISTIC_UUID)

    private val delegate = Delegate()
    private var central: CBCentralManager? = null

    private val decoder = BleMidiDecoder()
    private val writeQueue = ArrayDeque<ByteArray>()
    private var peripheral: CBPeripheral? = null
    private var midiChar: CBCharacteristic? = null
    private var maxPayloadBytes = 20
    private var isReady = false

    private var state = BleConnectionState.DISCONNECTED
    private var targetAddress: String? = null
    private var targetName: String? = null
    private var userRequestedDisconnect = false
    private var autoReconnect = true

    private var isScanning = false

    /** Asked for before Bluetooth was up: done when it is. */
    private var scanWhenOn = false
    private var connectWhenOn = false

    private val discovered = BleDiscoveries()

    /** CoreBluetooth forgets a peripheral nobody holds. */
    private val seen = HashMap<String, CBPeripheral>()

    private val reconnectTask = LoopTask {
        val address = targetAddress
        if (!userRequestedDisconnect && autoReconnect && address != null && state == BleConnectionState.DISCONNECTED) {
            connect(address, targetName, isAutoReconnect = true)
        }
    }

    /** Starts CoreBluetooth, which asks the person the first time. */
    fun askPermission() {
        manager()
    }

    private fun manager(): CBCentralManager = central ?: CBCentralManager(delegate, loop.queue).also { central = it }

    private fun isOn(): Boolean = manager().state == CBManagerStatePoweredOn

    override fun isConnectedAndReady(): Boolean = isReady && midiChar != null

    override fun setAutoReconnect(enabled: Boolean) {
        autoReconnect = enabled
        if (!enabled) loop.cancel(reconnectTask)
    }

    override fun startScan() {
        if (!isAllowed()) {
            tell("Bluetooth permission required")
            return
        }
        if (!isOn()) {
            scanWhenOn = manager().state == CBManagerStateUnknown
            if (!scanWhenOn) tell(offReason())
            return
        }
        stopScan()
        discovered.clear()
        // Already linked to the iPhone (by another app, or by its own Bluetooth MIDI): it doesn't advertise then
        manager().retrieveConnectedPeripheralsWithServices(listOf(service)).forEach {
            val p = it as? CBPeripheral ?: return@forEach
            add(p, p.name.orEmpty(), rssi = -40, advertisesMidi = true)
        }
        // (the FM-1's full name comes in its scan response, after the first packet)
        manager().scanForPeripheralsWithServices(null, mapOf<Any?, Any?>(CBCentralManagerScanOptionAllowDuplicatesKey to true))
        isScanning = true
        publishDiscovered()
    }

    override fun stopScan() {
        scanWhenOn = false
        if (!isScanning) return
        isScanning = false
        central?.stopScan()
        publishDiscovered()
    }

    override fun connect(address: String, displayName: String?, isAutoReconnect: Boolean) {
        if (!isAutoReconnect) stopScan()
        loop.cancel(reconnectTask)
        letGo()
        userRequestedDisconnect = false
        targetAddress = address
        targetName = displayName ?: discovered.nameOf(address) ?: address
        if (!isAllowed()) {
            emit(BleConnectionState.DISCONNECTED, "Bluetooth connect permission missing")
            return
        }
        if (!isOn()) {
            connectWhenOn = true
            emit(BleConnectionState.DISCONNECTED, if (manager().state == CBManagerStateUnknown) null else offReason())
            return
        }
        connectWhenOn = false
        val found = seen[address]
            ?: runCatching { NSUUID(uUIDString = address) }.getOrNull()?.let { id ->
                manager().retrievePeripheralsWithIdentifiers(listOf(id)).firstOrNull() as? CBPeripheral
            }
        if (found == null) {
            emit(BleConnectionState.DISCONNECTED, "FM-1 not known here: scan for it")
            return
        }
        peripheral = found
        found.delegate = delegate
        emit(BleConnectionState.CONNECTING, null)
        // (waits as long as it takes: links by itself when the FM-1 is switched on)
        manager().connectPeripheral(found, null)
    }

    override fun disconnect(clearTarget: Boolean) {
        userRequestedDisconnect = true
        connectWhenOn = false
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

    override val isSent: Boolean get() = writeQueue.isEmpty()

    override fun destroy() {
        stopScan()
        disconnect(clearTarget = true)
    }

    private fun drain() {
        val p = peripheral ?: return
        val c = midiChar ?: return
        // (when it can't take more, peripheralIsReadyToSendWriteWithoutResponse goes on)
        while (writeQueue.isNotEmpty() && p.canSendWriteWithoutResponse) {
            p.writeValue(writeQueue.removeFirst().toNSData(), c, CBCharacteristicWriteWithoutResponse)
        }
    }

    private fun letGo() {
        isReady = false
        midiChar = null
        writeQueue.clear()
        decoder.reset()
        maxPayloadBytes = 20
        val p = peripheral ?: return
        peripheral = null
        p.delegate = null
        if (central?.state == CBManagerStatePoweredOn) central?.cancelPeripheralConnection(p)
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

    private fun add(p: CBPeripheral, name: String, rssi: Int, advertisesMidi: Boolean) {
        val address = p.identifier.UUIDString
        seen[address] = p
        discovered.add(address, name, rssi, advertisesMidi)
    }

    private fun publishDiscovered() = listener.onBleDevicesUpdated(discovered.sorted(), isScanning)

    private fun offReason(): String = when (manager().state) {
        CBManagerStateUnauthorized -> "Bluetooth permission required"
        CBManagerStateUnsupported -> "This device has no Bluetooth LE"
        else -> "Bluetooth is turned off"
    }

    /** Something to say, with the link as it is. */
    private fun tell(error: String?) = emit(state, error)

    private fun emit(state: BleConnectionState, error: String?) {
        this.state = state
        listener.onBleStateChanged(state, targetName, targetAddress, maxPayloadBytes, error)
    }

    private inner class Delegate : NSObject(), CBCentralManagerDelegateProtocol, CBPeripheralDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            onAccessChanged()
            if (central.state == CBManagerStatePoweredOn) {
                if (scanWhenOn) startScan()
                val address = targetAddress
                if (connectWhenOn && address != null) connect(address, targetName, isAutoReconnect = true)
            } else if (central.state != CBManagerStateUnknown && central.state != CBManagerStateResetting) {
                // (every peripheral is gone with it, without a word of their own)
                isScanning = false
                publishDiscovered()
                val hadTarget = targetAddress != null && !userRequestedDisconnect
                letGo()
                emit(BleConnectionState.DISCONNECTED, offReason())
                connectWhenOn = hadTarget && autoReconnect
            }
        }

        override fun centralManager(
            central: CBCentralManager,
            didDiscoverPeripheral: CBPeripheral,
            advertisementData: Map<Any?, *>,
            RSSI: NSNumber,
        ) {
            val uuids = advertisementData[CBAdvertisementDataServiceUUIDsKey] as? List<*>
            val advertisesMidi = uuids?.contains(service) == true
            val name = advertisementData[CBAdvertisementDataLocalNameKey] as? String ?: didDiscoverPeripheral.name.orEmpty()
            if (!advertisesMidi && !BleDiscoveries.looksLikeFm1OrMidi(name)) return
            add(didDiscoverPeripheral, name, RSSI.intValue, advertisesMidi)
            publishDiscovered()
        }

        override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) {
            if (didConnectPeripheral != peripheral) return
            didConnectPeripheral.discoverServices(listOf(service))
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) {
            if (didFailToConnectPeripheral == peripheral) lost(error?.localizedDescription ?: "Couldn't connect over Bluetooth")
        }

        @ObjCSignatureOverride
        override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) {
            if (didDisconnectPeripheral == peripheral) lost(error?.let { "BLE disconnected (${it.localizedDescription})" })
        }

        override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
            if (peripheral != this@CoreBluetoothMidiClient.peripheral) return
            val midi = peripheral.services?.firstOrNull { (it as? CBService)?.UUID == service } as? CBService
            if (didDiscoverServices != null || midi == null) {
                lost("Device does not expose BLE MIDI service")
            } else {
                peripheral.discoverCharacteristics(listOf(characteristic), midi)
            }
        }

        override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) {
            if (peripheral != this@CoreBluetoothMidiClient.peripheral) return
            val c = didDiscoverCharacteristicsForService.characteristics
                ?.firstOrNull { (it as? CBCharacteristic)?.UUID == characteristic } as? CBCharacteristic
            if (error != null || c == null) {
                lost("Device does not expose BLE MIDI service")
                return
            }
            midiChar = c
            // (asks the person to pair first, where the FM-1 wants that)
            peripheral.setNotifyValue(true, c)
        }

        @ObjCSignatureOverride
        override fun peripheral(
            peripheral: CBPeripheral,
            didUpdateNotificationStateForCharacteristic: CBCharacteristic,
            error: NSError?,
        ) {
            if (peripheral != this@CoreBluetoothMidiClient.peripheral) return
            if (error != null || !didUpdateNotificationStateForCharacteristic.isNotifying) {
                lost("Failed to enable BLE MIDI notifications (${error?.localizedDescription})")
                return
            }
            maxPayloadBytes = peripheral.maximumWriteValueLengthForType(CBCharacteristicWriteWithoutResponse).toInt().coerceIn(20, 244)
            isReady = true
            decoder.reset()
            emit(BleConnectionState.CONNECTED, null)
            drain()
        }

        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateValueForCharacteristic: CBCharacteristic, error: NSError?) {
            if (peripheral != this@CoreBluetoothMidiClient.peripheral || !isReady || error != null) return
            val packet = didUpdateValueForCharacteristic.value?.toByteArray() ?: return
            decoder.decode(packet) { listener.onBleMidiMessageReceived(it) }
        }

        override fun peripheralIsReadyToSendWriteWithoutResponse(peripheral: CBPeripheral) {
            if (peripheral == this@CoreBluetoothMidiClient.peripheral) drain()
        }
    }

    companion object {
        private const val RECONNECT_MS = 2_500L
        private const val MAX_WRITE_QUEUE = 256

        fun isAllowed(): Boolean = CBManager.authorization == CBManagerAuthorizationAllowedAlways

        /** The person said no (or a parent did): only the Settings app can change that. */
        fun isDenied(): Boolean =
            CBManager.authorization == CBManagerAuthorizationDenied || CBManager.authorization == CBManagerAuthorizationRestricted

        private fun ByteArray.toNSData(): NSData =
            if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

        private fun NSData.toByteArray(): ByteArray {
            val out = ByteArray(length.toInt())
            if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
            return out
        }
    }
}
