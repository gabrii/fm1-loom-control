package com.example.loom8control.midi

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.loom8control.engine.BleConnectionState
import com.example.loom8control.engine.DiscoveredBleDevice
import com.example.loom8control.protocol.BleMidiDecoder
import com.example.loom8control.protocol.BleMidiEncoder
import com.example.loom8control.protocol.LcpConstants
import java.util.ArrayDeque

/**
 * Direct Android BluetoothGatt BLE-MIDI 1.0 client for M-VAVE FM-1 (LOOM-8).
 *
 * Uses direct GATT instead of Android's system BluetoothMidiService to avoid OEM SysEx
 * fragmentation bugs, control MTU + CONNECTION_PRIORITY_HIGH directly, and provide
 * immediate disconnect/auto-reconnect lifecycle callbacks.
 */
class BleMidiClient(
    private val context: Context,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onBleStateChanged(
            state: BleConnectionState,
            deviceName: String?,
            deviceAddress: String?,
            mtuPayload: Int,
            error: String? = null,
        )

        fun onBleDevicesUpdated(devices: List<DiscoveredBleDevice>, scanning: Boolean)
        fun onBleMidiMessageReceived(message: ByteArray)
    }

    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val decoder = BleMidiDecoder(maxSysExBytes = 256)
    private val writeQueue = ArrayDeque<ByteArray>(128)
    private var writeInFlight = false
    private var gatt: BluetoothGatt? = null
    private var midiChar: BluetoothGattCharacteristic? = null
    private var maxPayloadBytes: Int = 20
    private var isReady = false

    private var currentState: BleConnectionState = BleConnectionState.DISCONNECTED
    private var targetAddress: String? = null
    private var targetName: String? = null
    private var userRequestedDisconnect = false
    private var autoReconnectEnabled = true

    private var isScanning = false
    private val discovered = LinkedHashMap<String, DiscoveredBleDevice>()

    private val writeWatchdog = Runnable {
        if (writeInFlight) {
            writeInFlight = false
            drainWriteQueue()
        }
    }

    private val mtuFallbackRunnable = Runnable {
        val g = gatt
        if (g != null && currentState == BleConnectionState.CONNECTING && !isReady) {
            safeDiscoverServices(g)
        }
    }

    private val stopScanRunnable = Runnable {
        stopScan()
    }

    private val reconnectRunnable = Runnable {
        val addr = targetAddress
        if (!userRequestedDisconnect && autoReconnectEnabled && addr != null &&
            currentState == BleConnectionState.DISCONNECTED
        ) {
            connect(addr, targetName, isAutoReconnect = true)
        }
    }

    fun isConnectedAndReady(): Boolean = isReady && gatt != null && midiChar != null

    fun setAutoReconnect(enabled: Boolean) {
        autoReconnectEnabled = enabled
        if (!enabled) {
            handler.removeCallbacks(reconnectRunnable)
        }
    }

    fun hasScanPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun hasConnectPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

    @SuppressLint("MissingPermission")
    fun startScan(durationMs: Long = 12_000L) {
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            listener.onBleStateChanged(
                state = currentState,
                deviceName = targetName,
                deviceAddress = targetAddress,
                mtuPayload = maxPayloadBytes,
                error = "Bluetooth is turned off",
            )
            return
        }
        if (!hasScanPermission() || !hasConnectPermission()) {
            listener.onBleStateChanged(
                state = currentState,
                deviceName = targetName,
                deviceAddress = targetAddress,
                mtuPayload = maxPayloadBytes,
                error = "Bluetooth permission required",
            )
            return
        }

        stopScan()
        discovered.clear()
        seedKnownDevices()

        val scanner = btAdapter.bluetoothLeScanner
        if (scanner == null) {
            listener.onBleStateChanged(
                state = currentState,
                deviceName = targetName,
                deviceAddress = targetAddress,
                mtuPayload = maxPayloadBytes,
                error = "BLE scanner unavailable",
            )
            return
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            scanner.startScan(null, settings, scanCallback)
            isScanning = true
            handler.removeCallbacks(stopScanRunnable)
            handler.postDelayed(stopScanRunnable, durationMs)
            publishDiscovered()
        } catch (e: SecurityException) {
            Log.w(TAG, "BLE startScan denied", e)
            isScanning = false
            publishDiscovered()
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        handler.removeCallbacks(stopScanRunnable)
        if (!isScanning) return
        isScanning = false
        try {
            if (hasScanPermission()) {
                adapter?.bluetoothLeScanner?.stopScan(scanCallback)
            }
        } catch (e: Exception) {
            Log.w(TAG, "BLE stopScan failed", e)
        }
        publishDiscovered()
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String, displayName: String? = null, isAutoReconnect: Boolean = false) {
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            emitState(BleConnectionState.DISCONNECTED, displayName, address, "Bluetooth is off")
            return
        }
        if (!hasConnectPermission()) {
            emitState(BleConnectionState.DISCONNECTED, displayName, address, "Bluetooth connect permission missing")
            return
        }

        if (!isAutoReconnect) {
            stopScan()
        }
        handler.removeCallbacks(reconnectRunnable)
        handler.removeCallbacks(mtuFallbackRunnable)
        closeGattInternal()

        userRequestedDisconnect = false
        targetAddress = address
        targetName = displayName ?: discovered[address]?.name ?: address
        maxPayloadBytes = 20
        decoder.reset()
        writeQueue.clear()
        writeInFlight = false
        isReady = false

        val device = try {
            btAdapter.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            emitState(BleConnectionState.DISCONNECTED, targetName, address, "Invalid Bluetooth address")
            return
        }

        emitState(BleConnectionState.CONNECTING, targetName, address, null)
        try {
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            emitState(BleConnectionState.DISCONNECTED, targetName, address, "BLE connect denied: ${e.message}")
        }
    }

    fun disconnect(clearTarget: Boolean = true) {
        userRequestedDisconnect = true
        handler.removeCallbacks(reconnectRunnable)
        handler.removeCallbacks(mtuFallbackRunnable)
        handler.removeCallbacks(writeWatchdog)
        closeGattInternal()
        if (clearTarget) {
            targetAddress = null
            targetName = null
        }
        emitState(BleConnectionState.DISCONNECTED, targetName, targetAddress, null)
    }

    fun sendMidi(message: ByteArray) {
        if (!isConnectedAndReady() || message.isEmpty()) return
        val packets = BleMidiEncoder.encode(
            midiMessage = message,
            timestampMs = SystemClock.elapsedRealtime(),
            maxPayloadBytes = maxPayloadBytes,
        )
        for (pkt in packets) {
            if (writeQueue.size >= MAX_WRITE_QUEUE) {
                writeQueue.removeFirst()
            }
            writeQueue.addLast(pkt)
        }
        if (!writeInFlight) {
            drainWriteQueue()
        }
    }

    fun destroy() {
        stopScan()
        disconnect(clearTarget = true)
    }

    @SuppressLint("MissingPermission")
    private fun seedKnownDevices() {
        if (!hasConnectPermission()) return
        val connectedGatt = try {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }
        for (dev in connectedGatt) {
            val nm = dev.name ?: continue
            if (looksLikeFm1OrMidi(nm)) {
                discovered[dev.address] = DiscoveredBleDevice(
                    address = dev.address,
                    name = nm,
                    rssi = -40,
                    advertisesMidiService = true,
                )
            }
        }
        val bonded = try {
            adapter?.bondedDevices.orEmpty()
        } catch (_: SecurityException) {
            emptySet()
        }
        for (dev in bonded) {
            val nm = dev.name ?: continue
            if (looksLikeFm1OrMidi(nm) && !discovered.containsKey(dev.address)) {
                discovered[dev.address] = DiscoveredBleDevice(
                    address = dev.address,
                    name = nm,
                    rssi = -70,
                    advertisesMidiService = true,
                )
            }
        }
    }

    private fun looksLikeFm1OrMidi(name: String): Boolean {
        val u = name.uppercase()
        return u.startsWith("FM-1") || u.startsWith("FM1") || u.contains("LOOM") || u.contains("MIDI")
    }

    @SuppressLint("MissingPermission")
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handler.post { handleScanResult(result) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            handler.post { results.forEach(::handleScanResult) }
        }

        override fun onScanFailed(errorCode: Int) {
            handler.post {
                isScanning = false
                publishDiscovered()
                listener.onBleStateChanged(
                    state = currentState,
                    deviceName = targetName,
                    deviceAddress = targetAddress,
                    mtuPayload = maxPayloadBytes,
                    error = "BLE scan failed (code $errorCode)",
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(result: ScanResult) {
        val record = result.scanRecord
        val uuids = record?.serviceUuids.orEmpty()
        val hasMidiUuid = uuids.any { it == MIDI_PARCEL_UUID }
        val rawName = record?.deviceName ?: run {
            if (hasConnectPermission()) result.device.name else null
        } ?: ""

        if (!hasMidiUuid && !looksLikeFm1OrMidi(rawName)) return

        val addr = result.device.address
        val displayName = rawName.ifBlank { "BLE MIDI ($addr)" }
        val prev = discovered[addr]
        // Prefer full scan-response name (e.g. "FM-1 01A1") over short ADV name ("FM-1")
        val bestName = if (prev != null && prev.name.length > displayName.length && !prev.name.startsWith("BLE MIDI")) {
            prev.name
        } else {
            displayName
        }
        discovered[addr] = DiscoveredBleDevice(
            address = addr,
            name = bestName,
            rssi = result.rssi,
            advertisesMidiService = hasMidiUuid || (prev?.advertisesMidiService == true),
        )
        publishDiscovered()
    }

    private fun publishDiscovered() {
        val sorted = discovered.values.sortedWith(
            compareByDescending<DiscoveredBleDevice> { it.name.uppercase().startsWith("FM-1") || it.name.uppercase().startsWith("FM1") }
                .thenByDescending { it.advertisesMidiService }
                .thenByDescending { it.rssi },
        )
        listener.onBleDevicesUpdated(sorted, isScanning)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (g !== gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    @SuppressLint("MissingPermission")
                    if (hasConnectPermission()) {
                        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                        val mtuRequested = g.requestMtu(128)
                        if (mtuRequested) {
                            handler.removeCallbacks(mtuFallbackRunnable)
                            handler.postDelayed(mtuFallbackRunnable, 1500L)
                        } else {
                            safeDiscoverServices(g)
                        }
                    }
                } else {
                    val wasExpected = userRequestedDisconnect
                    closeGattInternal()
                    val err = if (!wasExpected && status != BluetoothGatt.GATT_SUCCESS) {
                        "BLE disconnected (GATT $status)"
                    } else {
                        null
                    }
                    emitState(BleConnectionState.DISCONNECTED, targetName, targetAddress, err)
                    if (!wasExpected && autoReconnectEnabled && targetAddress != null) {
                        handler.removeCallbacks(reconnectRunnable)
                        handler.postDelayed(reconnectRunnable, 2500L)
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                if (g !== gatt) return@post
                handler.removeCallbacks(mtuFallbackRunnable)
                if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) {
                    maxPayloadBytes = (mtu - 3).coerceIn(20, 244)
                }
                safeDiscoverServices(g)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (g !== gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    closeGattInternal()
                    emitState(BleConnectionState.DISCONNECTED, targetName, targetAddress, "GATT service discovery failed ($status)")
                    return@post
                }
                val service = g.getService(LcpConstants.BLE_MIDI_SERVICE_UUID)
                val ch = service?.getCharacteristic(LcpConstants.BLE_MIDI_CHARACTERISTIC_UUID)
                if (ch == null) {
                    closeGattInternal()
                    emitState(BleConnectionState.DISCONNECTED, targetName, targetAddress, "Device does not expose BLE MIDI service")
                    return@post
                }
                midiChar = ch
                enableMidiNotifications(g, ch)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            handler.post {
                if (g !== gatt) return@post
                if (descriptor.uuid == LcpConstants.CCCD_UUID) {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        isReady = true
                        decoder.reset()
                        emitState(BleConnectionState.CONNECTED, targetName, targetAddress, null)
                        drainWriteQueue()
                    } else {
                        closeGattInternal()
                        emitState(BleConnectionState.DISCONNECTED, targetName, targetAddress, "Failed to enable BLE MIDI notifications ($status)")
                    }
                }
            }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val payload = characteristic.value?.copyOf() ?: return
            if (characteristic.uuid == LcpConstants.BLE_MIDI_CHARACTERISTIC_UUID) {
                handler.post { handleInboundBlePacket(g, payload) }
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (characteristic.uuid == LcpConstants.BLE_MIDI_CHARACTERISTIC_UUID) {
                val copy = value.copyOf()
                handler.post { handleInboundBlePacket(g, copy) }
            }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            handler.post {
                if (g !== gatt) return@post
                handler.removeCallbacks(writeWatchdog)
                writeInFlight = false
                drainWriteQueue()
            }
        }
    }

    private fun handleInboundBlePacket(g: BluetoothGatt, payload: ByteArray) {
        if (g !== gatt || !isReady) return
        decoder.decode(payload) { midiMsg ->
            listener.onBleMidiMessageReceived(midiMsg)
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeDiscoverServices(g: BluetoothGatt) {
        if (!hasConnectPermission()) return
        try {
            g.discoverServices()
        } catch (e: SecurityException) {
            emitState(BleConnectionState.DISCONNECTED, targetName, targetAddress, "Service discovery denied")
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableMidiNotifications(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        if (!hasConnectPermission()) return
        g.setCharacteristicNotification(ch, true)
        val cccd = ch.getDescriptor(LcpConstants.CCCD_UUID)
        if (cccd == null) {
            // Rare device without CCCD: treat ready immediately
            isReady = true
            emitState(BleConnectionState.CONNECTED, targetName, targetAddress, null)
            return
        }
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(cccd)
        }
        if (!ok) {
            closeGattInternal()
            emitState(BleConnectionState.DISCONNECTED, targetName, targetAddress, "Could not write BLE MIDI CCCD")
        }
    }

    @SuppressLint("MissingPermission")
    private fun drainWriteQueue() {
        if (writeInFlight || writeQueue.isEmpty()) return
        val g = gatt ?: return
        val ch = midiChar ?: return
        if (!isReady || !hasConnectPermission()) return

        val next = writeQueue.removeFirst()
        writeInFlight = true
        val accepted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, next, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                ch.value = next
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "BLE write denied", e)
            false
        }

        if (accepted) {
            handler.removeCallbacks(writeWatchdog)
            handler.postDelayed(writeWatchdog, 45L)
        } else {
            writeInFlight = false
            // Re-queue briefly if GATT controller buffer was transiently busy
            if (isReady && writeQueue.size < MAX_WRITE_QUEUE) {
                writeQueue.addFirst(next)
                handler.postDelayed({ drainWriteQueue() }, 8L)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeGattInternal() {
        handler.removeCallbacks(writeWatchdog)
        isReady = false
        writeInFlight = false
        writeQueue.clear()
        midiChar = null
        decoder.reset()
        val g = gatt
        gatt = null
        if (g != null && hasConnectPermission()) {
            try {
                g.disconnect()
            } catch (_: Exception) {
            }
            try {
                g.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun emitState(
        state: BleConnectionState,
        name: String?,
        address: String?,
        error: String?,
    ) {
        currentState = state
        listener.onBleStateChanged(state, name, address, maxPayloadBytes, error)
    }

    companion object {
        private const val TAG = "BleMidiClient"
        private const val MAX_WRITE_QUEUE = 256
        private val MIDI_PARCEL_UUID = ParcelUuid(LcpConstants.BLE_MIDI_SERVICE_UUID)
    }
}
