package com.gabrii.spool8.midi

/**
 * The platform's MIDI devices with a cable (Android's MidiManager, the iPhone's CoreMIDI, a browser's Web MIDI): what [UsbMidiBridge] needs of them.
 * Every callback comes on the engine's loop.
 */
interface MidiSystem {
    interface Listener {
        fun onDeviceAdded(device: MidiDeviceDesc)
        fun onDeviceRemoved(deviceId: Int)
    }

    /** Starts telling [listener] about devices that come and go; those already there are in [devices]. */
    fun start(listener: Listener)

    fun stop()

    fun devices(): List<MidiDeviceDesc>

    /** Answers with null when the device can't be opened. */
    fun open(deviceId: Int, onOpened: (MidiConnection?) -> Unit)
}

interface MidiConnection {
    /** Something to send with to the port the device listens on, or null when it's taken. */
    fun openSender(portNumber: Int): MidiSender?

    /** Hears what the device sends on this port, as it comes: pieces of messages, or many at once. False when it can't. */
    fun openReceiver(portNumber: Int, onBytes: (ByteArray) -> Unit): Boolean

    /** Closes the device and every port of it that was opened. */
    fun close()
}

fun interface MidiSender {
    fun send(bytes: ByteArray)
}

data class MidiDeviceDesc(
    val id: Int,
    val name: String? = null,
    val product: String? = null,
    val manufacturer: String? = null,
    val vendorId: Int? = null,
    val productId: Int? = null,
    val isUsb: Boolean = true,
    val ports: List<MidiPortDesc> = emptyList(),
    /** More than one where the platform only tells of ports, and these are as many devices': a browser. */
    val count: Int = 1,
) {
    val displayName: String
        get() = name?.takeIf { it.isNotBlank() } ?: product?.takeIf { it.isNotBlank() } ?: "MIDI Device #$id"
}

/** [isOutput]: the device sends on it (the words are Android's: a device's output port is what an app listens to). */
data class MidiPortDesc(
    val number: Int,
    val isOutput: Boolean,
    val name: String? = null,
) {
    val label: String
        get() = "${name?.takeIf { it.isNotBlank() } ?: "Port ${number + 1}"} (#$number ${if (isOutput) "OUT" else "IN"})"
}
