package com.example.loom8control.midi

import android.content.Context
import android.hardware.usb.UsbDevice
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Handler
import android.util.Log
import com.example.loom8control.engine.UsbMidiDeviceSummary
import com.example.loom8control.protocol.MidiStreamParser
import java.io.IOException

/**
 * Manages USB MIDI devices via Android's [MidiManager]:
 * - Auto-discovers and opens Akai APC Key 25 MK2 Control (In + Out) & Keys (Out) ports.
 * - Auto-discovers and opens M-VAVE FM-1 running LOOM-8 firmware over USB cable MIDI
 *   (VID 0x1209 / PID 0x0001, product "LOOM-8 FM-1" / "Felucca") with full parity to BLE MIDI.
 */
class UsbMidiBridge(
    context: Context,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onApcControlReceived(message: ByteArray)
        fun onApcKeysReceived(message: ByteArray)
        fun onApcConnectionChanged(
            connected: Boolean,
            deviceId: Int?,
            deviceName: String?,
            controlPortLabel: String?,
            keysPortLabel: String?,
        )

        fun onUsbFm1Received(message: ByteArray)
        fun onUsbFm1ConnectionChanged(
            connected: Boolean,
            deviceId: Int?,
            deviceName: String?,
            error: String? = null,
        )

        fun onUsbDevicesListChanged(devices: List<UsbMidiDeviceSummary>)
    }

    private val midiManager: MidiManager? =
        context.getSystemService(Context.MIDI_SERVICE) as? MidiManager

    private var swapApcPorts: Boolean = false
    private var autoConnectFm1: Boolean = true
    private var paused: Boolean = false

    // APC Key 25 MK2 active connection
    private var apcDeviceInfo: MidiDeviceInfo? = null
    private var apcDevice: MidiDevice? = null
    private var apcControlIn: MidiInputPort? = null
    private var apcControlOut: MidiOutputPort? = null
    private var apcKeysOut: MidiOutputPort? = null
    private val apcControlParser = MidiStreamParser()
    private val apcKeysParser = MidiStreamParser()

    // USB FM-1 active connection
    private var usbFm1Info: MidiDeviceInfo? = null
    private var usbFm1Device: MidiDevice? = null
    private var usbFm1In: MidiInputPort? = null
    private var usbFm1Out: MidiOutputPort? = null
    private val usbFm1Parser = MidiStreamParser()

    private val knownDevices = LinkedHashMap<Int, MidiDeviceInfo>()
    private var callbackRegistered = false

    private val deviceCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) {
            handler.post {
                knownDevices[device.id] = device
                publishDeviceList()
                if (paused) return@post
                if (apcDeviceInfo == null && isApcDevice(device)) {
                    openApcDevice(device)
                } else if (autoConnectFm1 && usbFm1Info == null && isFm1Device(device)) {
                    openUsbFm1Device(device)
                }
            }
        }

        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            handler.post {
                knownDevices.remove(device.id)
                if (apcDeviceInfo?.id == device.id) {
                    closeApcInternal()
                }
                if (usbFm1Info?.id == device.id) {
                    closeUsbFm1Internal()
                }
                publishDeviceList()
            }
        }
    }

    fun start(swapPorts: Boolean, autoConnectFm1: Boolean) {
        this.swapApcPorts = swapPorts
        this.autoConnectFm1 = autoConnectFm1
        this.paused = false
        val mm = midiManager ?: return
        if (!callbackRegistered) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mm.registerDeviceCallback(
                    MidiManager.TRANSPORT_MIDI_BYTE_STREAM,
                    { cmd -> handler.post(cmd) },
                    deviceCallback,
                )
            } else {
                @Suppress("DEPRECATION")
                mm.registerDeviceCallback(deviceCallback, handler)
            }
            callbackRegistered = true
        }
        refreshDevices()
    }

    fun pause() {
        paused = true
        closeApcInternal()
        closeUsbFm1Internal()
    }

    fun setAutoConnectFm1(enabled: Boolean) {
        autoConnectFm1 = enabled
        if (enabled && !paused && usbFm1Info == null) {
            val candidate = knownDevices.values.firstOrNull { info ->
                info.id != apcDeviceInfo?.id && isFm1Device(info)
            }
            if (candidate != null) {
                openUsbFm1Device(candidate)
            }
        }
    }

    fun refreshDevices() {
        val mm = midiManager ?: return
        knownDevices.clear()
        val list: Collection<MidiDeviceInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            mm.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM)
        } else {
            @Suppress("DEPRECATION")
            mm.devices.toList()
        }
        for (info in list) {
            knownDevices[info.id] = info
        }
        publishDeviceList()

        if (paused) return

        // Auto-attach APC Key 25 MK2 if present and not already open
        if (apcDeviceInfo == null) {
            val candidate = knownDevices.values.firstOrNull { info ->
                info.id != usbFm1Info?.id && isApcDevice(info)
            }
            if (candidate != null) {
                openApcDevice(candidate)
            }
        }

        // Auto-attach FM-1 over USB if present, enabled, and not already open
        if (autoConnectFm1 && usbFm1Info == null) {
            val candidate = knownDevices.values.firstOrNull { info ->
                info.id != apcDeviceInfo?.id && isFm1Device(info)
            }
            if (candidate != null) {
                openUsbFm1Device(candidate)
            }
        }
    }

    fun setSwapApcPorts(swap: Boolean) {
        if (swapApcPorts == swap) return
        swapApcPorts = swap
        val current = apcDeviceInfo
        if (current != null && !paused) {
            closeApcInternal()
            openApcDevice(current)
        }
    }

    fun selectApcDeviceById(deviceId: Int) {
        if (paused) return
        val info = knownDevices[deviceId] ?: return
        if (usbFm1Info?.id == deviceId) {
            closeUsbFm1Internal()
        }
        closeApcInternal()
        openApcDevice(info)
    }

    fun disconnectApc() {
        closeApcInternal()
    }

    fun connectUsbFm1ById(deviceId: Int) {
        if (paused) return
        val info = knownDevices[deviceId] ?: return
        if (apcDeviceInfo?.id == deviceId) {
            closeApcInternal()
        }
        closeUsbFm1Internal()
        openUsbFm1Device(info)
    }

    fun connectFirstDetectedUsbFm1(): Boolean {
        if (paused) return false
        val candidate = knownDevices.values.firstOrNull { info ->
            info.id != apcDeviceInfo?.id && isFm1Device(info)
        } ?: return false
        closeUsbFm1Internal()
        openUsbFm1Device(candidate)
        return true
    }

    fun disconnectUsbFm1() {
        closeUsbFm1Internal()
    }

    fun hasDetectedUsbFm1(): Boolean =
        knownDevices.values.any { info -> info.id != apcDeviceInfo?.id && isFm1Device(info) }

    fun isApcConnected(): Boolean = apcDevice != null && (apcControlIn != null || apcControlOut != null)

    fun isUsbFm1Connected(): Boolean = usbFm1Device != null && usbFm1In != null && usbFm1Out != null

    fun hasAnyUsbMidiConnected(): Boolean = isApcConnected() || isUsbFm1Connected()

    fun sendToApcControl(message: ByteArray) {
        val port = apcControlIn ?: return
        try {
            port.send(message, 0, message.size)
        } catch (e: IOException) {
            Log.w(TAG, "USB sendToApcControl failed", e)
        }
    }

    fun sendToUsbFm1(message: ByteArray) {
        val port = usbFm1In ?: return
        try {
            port.send(message, 0, message.size)
        } catch (e: IOException) {
            Log.w(TAG, "USB sendToUsbFm1 failed", e)
        }
    }

    fun destroy() {
        paused = true
        closeApcInternal()
        closeUsbFm1Internal()
        if (callbackRegistered) {
            try {
                midiManager?.unregisterDeviceCallback(deviceCallback)
            } catch (_: Exception) {
            }
            callbackRegistered = false
        }
        knownDevices.clear()
    }

    private fun openApcDevice(info: MidiDeviceInfo) {
        val mm = midiManager ?: return
        apcDeviceInfo = info
        mm.openDevice(
            info,
            { device ->
                if (device == null) {
                    Log.w(TAG, "Failed to open APC USB MIDI device ${deviceDisplayName(info)}")
                    apcDeviceInfo = null
                    listener.onApcConnectionChanged(false, null, null, null, null)
                    return@openDevice
                }
                if (paused || apcDeviceInfo?.id != info.id) {
                    closeQuietly(device)
                    return@openDevice
                }
                attachApcPorts(info, device)
            },
            handler,
        )
    }

    private fun attachApcPorts(info: MidiDeviceInfo, device: MidiDevice) {
        apcDevice = device
        apcControlParser.reset()
        apcKeysParser.reset()

        val outputPorts = info.ports.filter { it.type == MidiDeviceInfo.PortInfo.TYPE_OUTPUT }
        val inputPorts = info.ports.filter { it.type == MidiDeviceInfo.PortInfo.TYPE_INPUT }

        val (controlOutInfo, keysOutInfo) = resolveApcOutputPorts(outputPorts, swapApcPorts)
        val controlInInfo = resolveApcControlInputPort(inputPorts, controlOutInfo?.portNumber, swapApcPorts)

        if (controlInInfo != null) {
            apcControlIn = device.openInputPort(controlInInfo.portNumber)
        }

        if (controlOutInfo != null) {
            val outPort = device.openOutputPort(controlOutInfo.portNumber)
            outPort?.connect(
                object : MidiReceiver() {
                    override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                        val copy = msg.copyOfRange(offset, (offset + count).coerceAtMost(msg.size))
                        handler.post {
                            if (paused) return@post
                            apcControlParser.feed(copy) { complete ->
                                listener.onApcControlReceived(complete)
                            }
                        }
                    }
                },
            )
            apcControlOut = outPort
        }

        if (keysOutInfo != null && keysOutInfo.portNumber != controlOutInfo?.portNumber) {
            val outPort = device.openOutputPort(keysOutInfo.portNumber)
            outPort?.connect(
                object : MidiReceiver() {
                    override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                        val copy = msg.copyOfRange(offset, (offset + count).coerceAtMost(msg.size))
                        handler.post {
                            if (paused) return@post
                            apcKeysParser.feed(copy) { complete ->
                                listener.onApcKeysReceived(complete)
                            }
                        }
                    }
                },
            )
            apcKeysOut = outPort
        }

        val ctrlLabel = controlOutInfo?.let { portLabel(it) } ?: controlInInfo?.let { portLabel(it) }
        val keysLabel = keysOutInfo?.let { portLabel(it) }
        listener.onApcConnectionChanged(
            connected = true,
            deviceId = info.id,
            deviceName = deviceDisplayName(info),
            controlPortLabel = ctrlLabel,
            keysPortLabel = keysLabel,
        )
    }

    private fun openUsbFm1Device(info: MidiDeviceInfo) {
        val mm = midiManager ?: return
        usbFm1Info = info
        mm.openDevice(
            info,
            { device ->
                if (device == null) {
                    Log.w(TAG, "Failed to open FM-1 USB MIDI device ${deviceDisplayName(info)}")
                    usbFm1Info = null
                    listener.onUsbFm1ConnectionChanged(
                        connected = false,
                        deviceId = null,
                        deviceName = null,
                        error = "Could not open ${deviceDisplayName(info)} over USB",
                    )
                    return@openDevice
                }
                if (paused || usbFm1Info?.id != info.id) {
                    closeQuietly(device)
                    return@openDevice
                }
                usbFm1Device = device
                usbFm1Parser.reset()
                val inPortInfo = info.ports
                    .filter { it.type == MidiDeviceInfo.PortInfo.TYPE_INPUT }
                    .minByOrNull { it.portNumber }
                val outPortInfo = info.ports
                    .filter { it.type == MidiDeviceInfo.PortInfo.TYPE_OUTPUT }
                    .minByOrNull { it.portNumber }

                val openedIn = inPortInfo?.let { device.openInputPort(it.portNumber) }
                val openedOut = outPortInfo?.let { portInfo ->
                    device.openOutputPort(portInfo.portNumber)?.also { outPort ->
                        outPort.connect(
                            object : MidiReceiver() {
                                override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                                    val copy = msg.copyOfRange(offset, (offset + count).coerceAtMost(msg.size))
                                    handler.post {
                                        if (paused) return@post
                                        usbFm1Parser.feed(copy) { complete ->
                                            listener.onUsbFm1Received(complete)
                                        }
                                    }
                                }
                            },
                        )
                    }
                }

                if (openedIn == null || openedOut == null) {
                    Log.w(TAG, "USB FM-1 port open incomplete (in=${openedIn != null}, out=${openedOut != null})")
                    closeQuietly(openedIn)
                    closeQuietly(openedOut)
                    closeQuietly(device)
                    usbFm1Device = null
                    usbFm1Info = null
                    listener.onUsbFm1ConnectionChanged(
                        connected = false,
                        deviceId = null,
                        deviceName = null,
                        error = "FM-1 USB ports busy or unavailable",
                    )
                    return@openDevice
                }

                usbFm1In = openedIn
                usbFm1Out = openedOut
                listener.onUsbFm1ConnectionChanged(
                    connected = true,
                    deviceId = info.id,
                    deviceName = deviceDisplayName(info),
                )
            },
            handler,
        )
    }

    private fun closeApcInternal() {
        val hadApc = apcDevice != null || apcDeviceInfo != null
        closeQuietly(apcControlIn)
        closeQuietly(apcControlOut)
        closeQuietly(apcKeysOut)
        closeQuietly(apcDevice)
        apcControlIn = null
        apcControlOut = null
        apcKeysOut = null
        apcDevice = null
        apcDeviceInfo = null
        apcControlParser.reset()
        apcKeysParser.reset()
        if (hadApc) {
            listener.onApcConnectionChanged(false, null, null, null, null)
        }
    }

    private fun closeUsbFm1Internal() {
        val hadFm1 = usbFm1Device != null || usbFm1Info != null
        closeQuietly(usbFm1In)
        closeQuietly(usbFm1Out)
        closeQuietly(usbFm1Device)
        usbFm1In = null
        usbFm1Out = null
        usbFm1Device = null
        usbFm1Info = null
        usbFm1Parser.reset()
        if (hadFm1) {
            listener.onUsbFm1ConnectionChanged(false, null, null)
        }
    }

    private fun publishDeviceList() {
        val summaries = knownDevices.values.map { info ->
            val props = info.properties
            UsbMidiDeviceSummary(
                id = info.id,
                name = deviceDisplayName(info),
                manufacturer = props.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER).orEmpty(),
                inputPortCount = info.inputPortCount,
                outputPortCount = info.outputPortCount,
                portNames = info.ports.map { portLabel(it) },
                isApcCandidate = isApcDevice(info),
                isFm1Candidate = isFm1Device(info),
            )
        }
        listener.onUsbDevicesListChanged(summaries)
    }

    private fun closeQuietly(closeable: AutoCloseable?) {
        if (closeable == null) return
        try {
            closeable.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "UsbMidiBridge"
        private const val FM1_USB_VID = 0x1209
        private const val FM1_USB_PID = 0x0001
        private const val AKAI_USB_VID = 0x09E8

        fun isApcDevice(info: MidiDeviceInfo): Boolean {
            if (info.type != MidiDeviceInfo.TYPE_USB) return false
            val usbDev = extractUsbDevice(info)
            val props = info.properties
            return matchesApcDescriptor(
                vendorId = usbDev?.vendorId,
                productId = usbDev?.productId,
                name = props.getString(MidiDeviceInfo.PROPERTY_NAME),
                product = props.getString(MidiDeviceInfo.PROPERTY_PRODUCT),
                manufacturer = props.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER),
            )
        }

        fun isFm1Device(info: MidiDeviceInfo): Boolean {
            if (info.type != MidiDeviceInfo.TYPE_USB) return false
            if (isApcDevice(info)) return false
            val usbDev = extractUsbDevice(info)
            val props = info.properties
            return matchesFm1Descriptor(
                vendorId = usbDev?.vendorId,
                productId = usbDev?.productId,
                name = props.getString(MidiDeviceInfo.PROPERTY_NAME),
                product = props.getString(MidiDeviceInfo.PROPERTY_PRODUCT),
                manufacturer = props.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER),
            )
        }

        internal fun matchesApcDescriptor(
            vendorId: Int?,
            productId: Int?,
            name: String?,
            product: String?,
            manufacturer: String?,
        ): Boolean {
            if (vendorId == AKAI_USB_VID && productId == 0x004E) return true
            val hay = listOfNotNull(name, product, manufacturer).joinToString(" ").lowercase()
            return hay.contains("apc") || hay.contains("key 25") || hay.contains("key25")
        }

        internal fun matchesFm1Descriptor(
            vendorId: Int?,
            productId: Int?,
            name: String?,
            product: String?,
            manufacturer: String?,
        ): Boolean {
            if (matchesApcDescriptor(vendorId, productId, name, product, manufacturer)) return false
            if (vendorId == FM1_USB_VID && productId == FM1_USB_PID) return true
            val hay = listOfNotNull(name, product, manufacturer).joinToString(" ").lowercase()
            return hay.contains("loom-8") ||
                hay.contains("loom8") ||
                hay.contains("fm-1") ||
                hay.contains("fm1") ||
                hay.contains("felucca") ||
                hay.contains("hügelton") ||
                hay.contains("hugelton")
        }

        private fun extractUsbDevice(info: MidiDeviceInfo): UsbDevice? {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                info.properties.getParcelable(MidiDeviceInfo.PROPERTY_USB_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                info.properties.getParcelable(MidiDeviceInfo.PROPERTY_USB_DEVICE) as? UsbDevice
            }
        }

        fun deviceDisplayName(info: MidiDeviceInfo): String {
            val props = info.properties
            return props.getString(MidiDeviceInfo.PROPERTY_NAME)?.takeIf { it.isNotBlank() }
                ?: props.getString(MidiDeviceInfo.PROPERTY_PRODUCT)?.takeIf { it.isNotBlank() }
                ?: "MIDI Device #${info.id}"
        }

        private fun portLabel(port: MidiDeviceInfo.PortInfo): String {
            val dir = if (port.type == MidiDeviceInfo.PortInfo.TYPE_OUTPUT) "OUT" else "IN"
            val nm = port.name?.takeIf { it.isNotBlank() } ?: "Port ${port.portNumber + 1}"
            return "$nm (#${port.portNumber} $dir)"
        }

        /**
         * Resolves Akai APC Key 25 MK2 Control & Keys output ports:
         * 1. Match explicit port names ("control" / "key") when exposed by USB descriptor.
         * 2. Otherwise default to Akai APC Key 25 MK2 standard order: Port 0 = Keys, Port 1 = Control
         *    (swappable via [swapPorts]).
         */
        internal fun resolveApcOutputPorts(
            outputPorts: List<MidiDeviceInfo.PortInfo>,
            swapPorts: Boolean,
        ): Pair<MidiDeviceInfo.PortInfo?, MidiDeviceInfo.PortInfo?> {
            if (outputPorts.isEmpty()) return null to null
            if (outputPorts.size == 1) return outputPorts[0] to null

            val sorted = outputPorts.sortedBy { it.portNumber }
            val byNameControl = sorted.firstOrNull { (it.name ?: "").contains("control", ignoreCase = true) }
            val byNameKeys = sorted.firstOrNull { (it.name ?: "").contains("key", ignoreCase = true) }

            val baseControl = byNameControl ?: sorted[1]
            val baseKeys = byNameKeys?.takeIf { it.portNumber != baseControl.portNumber }
                ?: sorted.firstOrNull { it.portNumber != baseControl.portNumber }

            return if (swapPorts) (baseKeys to baseControl) else (baseControl to baseKeys)
        }

        internal fun resolveApcControlInputPort(
            inputPorts: List<MidiDeviceInfo.PortInfo>,
            controlOutPortNumber: Int?,
            swapPorts: Boolean,
        ): MidiDeviceInfo.PortInfo? {
            if (inputPorts.isEmpty()) return null
            if (inputPorts.size == 1) return inputPorts[0]

            val sorted = inputPorts.sortedBy { it.portNumber }
            val byName = sorted.firstOrNull { (it.name ?: "").contains("control", ignoreCase = true) }
            val base = byName
                ?: controlOutPortNumber?.let { num -> sorted.firstOrNull { it.portNumber == num } }
                ?: sorted[1]
            return if (!swapPorts) {
                base
            } else {
                sorted.firstOrNull { it.portNumber != base.portNumber } ?: base
            }
        }
    }
}
