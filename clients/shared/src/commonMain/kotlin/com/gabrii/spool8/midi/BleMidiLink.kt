package com.gabrii.spool8.midi

import com.gabrii.spool8.engine.BleConnectionState
import com.gabrii.spool8.engine.DiscoveredBleDevice

/** The FM-1 over Bluetooth LE MIDI, by the platform's own Bluetooth. Used and answering on the engine's loop only. */
interface BleMidiLink {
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

    /** False in a browser: it shows a list of its own, and only when the person asks for it ([startScan]). */
    val findsByItself: Boolean get() = true

    fun isConnectedAndReady(): Boolean
    fun setAutoReconnect(enabled: Boolean)

    /** Until [stopScan], or [connect] to a device that was picked. */
    fun startScan()
    fun stopScan()

    /** [address] is what the platform knows the device by: a MAC address on Android, an identifier of its own elsewhere. */
    fun connect(address: String, displayName: String? = null, isAutoReconnect: Boolean = false)
    fun disconnect(clearTarget: Boolean = true)
    fun sendMidi(message: ByteArray)

    /** Nothing of it waits to go out any more, as far as the platform tells. */
    val isSent: Boolean
    fun destroy()
}

/** What a scan found, best first: FM-1s, then those that say they do MIDI, then the nearest. */
class BleDiscoveries {
    private val found = LinkedHashMap<String, DiscoveredBleDevice>()

    fun clear() = found.clear()
    fun nameOf(address: String): String? = found[address]?.name
    operator fun contains(address: String): Boolean = address in found

    /** One more advertisement (or a device the platform already knew). [rawName] is empty when it has none. */
    fun add(address: String, rawName: String, rssi: Int, advertisesMidi: Boolean) {
        val prev = found[address]
        val name = rawName.ifBlank { "BLE MIDI ($address)" }
        // Prefer full scan-response name (e.g. "FM-1 01A1") over short ADV name ("FM-1")
        val best = if (prev != null && prev.name.length > name.length && !prev.name.startsWith("BLE MIDI")) prev.name else name
        found[address] = DiscoveredBleDevice(
            address = address,
            name = best,
            rssi = rssi,
            advertisesMidiService = advertisesMidi || prev?.advertisesMidiService == true,
        )
    }

    fun sorted(): List<DiscoveredBleDevice> = found.values.sortedWith(
        compareByDescending<DiscoveredBleDevice> { isFm1(it.name) }
            .thenByDescending { it.advertisesMidiService }
            .thenByDescending { it.rssi },
    )

    companion object {
        private fun isFm1(name: String): Boolean = name.uppercase().let { it.startsWith("FM-1") || it.startsWith("FM1") }

        fun looksLikeFm1OrMidi(name: String): Boolean =
            isFm1(name) || name.uppercase().let { it.contains("SPOOL") || it.contains("LOOM") || it.contains("MIDI") }
    }
}
