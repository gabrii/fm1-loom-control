package com.gabrii.spool8.midi

import com.gabrii.spool8.engine.UsbMidiDeviceSummary
import com.gabrii.spool8.protocol.MidiStreamParser

/**
 * Manages the MIDI devices with a cable, through the platform's [MidiSystem]:
 * - Auto-discovers and opens Akai APC Key 25 MK2 Control (In + Out) & Keys (Out) ports.
 * - Auto-discovers and opens M-VAVE FM-1 running SPOOL-8 over USB cable MIDI
 *   (VID 0x1209 / PID 0x0001, product "SPOOL-8 FM-1", "LOOM-8 FM-1" until 0.47-3, or "Felucca") with full parity to BLE MIDI.
 */
class UsbMidiBridge(
    private val system: MidiSystem,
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

    private var swapApcPorts: Boolean = false
    private var autoConnectFm1: Boolean = true
    private var paused: Boolean = false

    // APC Key 25 MK2 active connection
    private var apcDeviceInfo: MidiDeviceDesc? = null
    private var apcDevice: MidiConnection? = null
    private var apcControlIn: MidiSender? = null
    private var apcControlHeard = false
    private val apcControlParser = MidiStreamParser()
    private val apcKeysParser = MidiStreamParser()

    // USB FM-1 active connection
    private var usbFm1Info: MidiDeviceDesc? = null
    private var usbFm1Device: MidiConnection? = null
    private var usbFm1In: MidiSender? = null
    private val usbFm1Parser = MidiStreamParser()

    /** What the person said is the FM-1, whatever it's called: it's known by that name when it comes back from a restart. */
    private var chosenFm1Name: String? = null

    private val knownDevices = LinkedHashMap<Int, MidiDeviceDesc>()
    private var callbackRegistered = false

    private val deviceCallback = object : MidiSystem.Listener {
        override fun onDeviceAdded(device: MidiDeviceDesc) {
            knownDevices[device.id] = device
            publishDeviceList()
            if (paused) return
            if (apcDeviceInfo == null && isApcDevice(device)) {
                openApcDevice(device)
            } else if (autoConnectFm1 && usbFm1Info == null && isOurFm1(device)) {
                openUsbFm1Device(device)
            }
        }

        override fun onDeviceRemoved(deviceId: Int) {
            knownDevices.remove(deviceId)
            if (apcDeviceInfo?.id == deviceId) {
                closeApcInternal()
            }
            if (usbFm1Info?.id == deviceId) {
                closeUsbFm1Internal()
            }
            publishDeviceList()
        }
    }

    fun start(swapPorts: Boolean, autoConnectFm1: Boolean) {
        this.swapApcPorts = swapPorts
        this.autoConnectFm1 = autoConnectFm1
        this.paused = false
        if (!callbackRegistered) {
            system.start(deviceCallback)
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
                info.id != apcDeviceInfo?.id && isOurFm1(info)
            }
            if (candidate != null) {
                openUsbFm1Device(candidate)
            }
        }
    }

    fun refreshDevices() = refresh { true }

    /**
     * Looks for the FM-1 that restarted, of which there may have been no notice. With more than one there none is opened: the
     * other would get what was meant for it.
     */
    fun findRestarted() = refresh { countFm1s() == 1 }

    /** How many FM-1s there are to open. */
    fun countFm1s(): Int = knownDevices.values.filter { it.id != apcDeviceInfo?.id && isOurFm1(it) }.sumOf { it.count }

    private fun refresh(mayOpenFm1: () -> Boolean) {
        knownDevices.clear()
        for (info in system.devices()) {
            knownDevices[info.id] = info
        }
        // (one that went is told of here only, when it was looked for before its notice came)
        if (apcDeviceInfo.let { it != null && it.id !in knownDevices }) closeApcInternal()
        if (usbFm1Info.let { it != null && it.id !in knownDevices }) closeUsbFm1Internal()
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
        if (autoConnectFm1 && usbFm1Info == null && mayOpenFm1()) {
            val candidate = knownDevices.values.firstOrNull { info ->
                info.id != apcDeviceInfo?.id && isOurFm1(info)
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
        chosenFm1Name = info.displayName
        openUsbFm1Device(info)
    }

    fun connectFirstDetectedUsbFm1(): Boolean {
        if (paused) return false
        val candidate = knownDevices.values.firstOrNull { info ->
            info.id != apcDeviceInfo?.id && isOurFm1(info)
        } ?: return false
        closeUsbFm1Internal()
        openUsbFm1Device(candidate)
        return true
    }

    fun disconnectUsbFm1() {
        chosenFm1Name = null
        closeUsbFm1Internal()
    }

    fun hasDetectedUsbFm1(): Boolean =
        knownDevices.values.any { info -> info.id != apcDeviceInfo?.id && isOurFm1(info) }

    fun isApcConnected(): Boolean = apcDevice != null && (apcControlIn != null || apcControlHeard)

    fun isUsbFm1Connected(): Boolean = usbFm1Device != null && usbFm1In != null

    fun hasAnyUsbMidiConnected(): Boolean = isApcConnected() || isUsbFm1Connected()

    fun sendToApcControl(message: ByteArray) {
        apcControlIn?.send(message)
    }

    fun sendToUsbFm1(message: ByteArray) {
        usbFm1In?.send(message)
    }

    fun destroy() {
        paused = true
        closeApcInternal()
        closeUsbFm1Internal()
        if (callbackRegistered) {
            system.stop()
            callbackRegistered = false
        }
        knownDevices.clear()
    }

    private fun isOurFm1(info: MidiDeviceDesc): Boolean =
        isFm1Device(info) || (info.isUsb && !isApcDevice(info) && info.displayName == chosenFm1Name)

    private fun openApcDevice(info: MidiDeviceDesc) {
        apcDeviceInfo = info
        system.open(info.id) { device ->
            if (device == null) {
                apcDeviceInfo = null
                listener.onApcConnectionChanged(false, null, null, null, null)
                return@open
            }
            if (paused || apcDeviceInfo?.id != info.id) {
                device.close()
                return@open
            }
            attachApcPorts(info, device)
        }
    }

    private fun attachApcPorts(info: MidiDeviceDesc, device: MidiConnection) {
        apcDevice = device
        apcControlParser.reset()
        apcKeysParser.reset()

        val outputPorts = info.ports.filter { it.isOutput }
        val inputPorts = info.ports.filter { !it.isOutput }

        val (controlOutInfo, keysOutInfo) = resolveApcOutputPorts(outputPorts, swapApcPorts)
        val controlInInfo = resolveApcControlInputPort(inputPorts, controlOutInfo?.number, swapApcPorts)

        if (controlInInfo != null) {
            apcControlIn = device.openSender(controlInInfo.number)
        }

        if (controlOutInfo != null) {
            apcControlHeard = device.openReceiver(controlOutInfo.number) { bytes ->
                if (!paused && apcDevice === device) {
                    apcControlParser.feed(bytes) { complete -> listener.onApcControlReceived(complete) }
                }
            }
        }

        if (keysOutInfo != null && keysOutInfo.number != controlOutInfo?.number) {
            device.openReceiver(keysOutInfo.number) { bytes ->
                if (!paused && apcDevice === device) {
                    apcKeysParser.feed(bytes) { complete -> listener.onApcKeysReceived(complete) }
                }
            }
        }

        listener.onApcConnectionChanged(
            connected = true,
            deviceId = info.id,
            deviceName = info.displayName,
            controlPortLabel = (controlOutInfo ?: controlInInfo)?.label,
            keysPortLabel = keysOutInfo?.label,
        )
    }

    private fun openUsbFm1Device(info: MidiDeviceDesc) {
        usbFm1Info = info
        system.open(info.id) { device ->
            if (device == null) {
                usbFm1Info = null
                listener.onUsbFm1ConnectionChanged(
                    connected = false,
                    deviceId = null,
                    deviceName = null,
                    error = "Could not open ${info.displayName} over USB",
                )
                return@open
            }
            if (paused || usbFm1Info?.id != info.id) {
                device.close()
                return@open
            }
            usbFm1Device = device
            usbFm1Parser.reset()
            val sender = info.ports.filter { !it.isOutput }.minByOrNull { it.number }?.let { device.openSender(it.number) }
            val heard = info.ports.filter { it.isOutput }.minByOrNull { it.number }?.let { port ->
                device.openReceiver(port.number) { bytes ->
                    if (!paused && usbFm1Device === device) {
                        usbFm1Parser.feed(bytes) { complete -> listener.onUsbFm1Received(complete) }
                    }
                }
            } == true

            if (sender == null || !heard) {
                device.close()
                usbFm1Device = null
                usbFm1Info = null
                listener.onUsbFm1ConnectionChanged(
                    connected = false,
                    deviceId = null,
                    deviceName = null,
                    error = "FM-1 USB ports busy or unavailable",
                )
                return@open
            }

            usbFm1In = sender
            listener.onUsbFm1ConnectionChanged(
                connected = true,
                deviceId = info.id,
                deviceName = info.displayName,
            )
        }
    }

    private fun closeApcInternal() {
        val hadApc = apcDevice != null || apcDeviceInfo != null
        apcDevice?.close()
        apcControlIn = null
        apcControlHeard = false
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
        usbFm1Device?.close()
        usbFm1In = null
        usbFm1Device = null
        usbFm1Info = null
        usbFm1Parser.reset()
        if (hadFm1) {
            listener.onUsbFm1ConnectionChanged(false, null, null)
        }
    }

    private fun publishDeviceList() {
        val summaries = knownDevices.values.map { info ->
            UsbMidiDeviceSummary(
                id = info.id,
                name = info.displayName,
                manufacturer = info.manufacturer.orEmpty(),
                inputPortCount = info.ports.count { !it.isOutput },
                outputPortCount = info.ports.count { it.isOutput },
                portNames = info.ports.map { it.label },
                isApcCandidate = isApcDevice(info),
                isFm1Candidate = isFm1Device(info),
            )
        }
        listener.onUsbDevicesListChanged(summaries)
    }

    companion object {
        private const val FM1_USB_VID = 0x1209

        /** The firmware's, and its update loader's ("Felucca Update"). */
        private val FM1_USB_PIDS = setOf(0x0001, 0x0002)
        private const val AKAI_USB_VID = 0x09E8

        fun isApcDevice(info: MidiDeviceDesc): Boolean {
            if (!info.isUsb) return false
            return matchesApcDescriptor(info.vendorId, info.productId, info.name, info.product, info.manufacturer)
        }

        fun isFm1Device(info: MidiDeviceDesc): Boolean {
            if (!info.isUsb) return false
            if (isApcDevice(info)) return false
            return matchesFm1Descriptor(info.vendorId, info.productId, info.name, info.product, info.manufacturer)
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
            if (vendorId == FM1_USB_VID && productId in FM1_USB_PIDS) return true
            val hay = listOfNotNull(name, product, manufacturer).joinToString(" ").lowercase()
            return FM1_NAMES.any { it in hay } || UPDATE_LOADER.containsMatchIn(hay)
        }

        /** The FM-1's own and those of the firmwares made for it, which name its port (base/web/fm1ports.js). */
        private val FM1_NAMES = listOf(
            "spool-8", "loom-8", "loom8", "fm-1", "fm1", "felucca", "hügelton", "hugelton", "optimist", "sloop", "melodee", "sinco",
        )

        /** M-VAVE's own. */
        private val UPDATE_LOADER = Regex("\\bota\\b")

        /**
         * Resolves Akai APC Key 25 MK2 Control & Keys output ports:
         * 1. Match explicit port names ("control" / "key") when exposed by USB descriptor.
         * 2. Otherwise default to Akai APC Key 25 MK2 standard order: Port 0 = Keys, Port 1 = Control
         *    (swappable via [swapPorts]).
         */
        internal fun resolveApcOutputPorts(
            outputPorts: List<MidiPortDesc>,
            swapPorts: Boolean,
        ): Pair<MidiPortDesc?, MidiPortDesc?> {
            if (outputPorts.isEmpty()) return null to null
            if (outputPorts.size == 1) return outputPorts[0] to null

            val sorted = outputPorts.sortedBy { it.number }
            val byNameControl = sorted.firstOrNull { (it.name ?: "").contains("control", ignoreCase = true) }
            val byNameKeys = sorted.firstOrNull { (it.name ?: "").contains("key", ignoreCase = true) }

            val baseControl = byNameControl ?: sorted[1]
            val baseKeys = byNameKeys?.takeIf { it.number != baseControl.number }
                ?: sorted.firstOrNull { it.number != baseControl.number }

            return if (swapPorts) (baseKeys to baseControl) else (baseControl to baseKeys)
        }

        internal fun resolveApcControlInputPort(
            inputPorts: List<MidiPortDesc>,
            controlOutPortNumber: Int?,
            swapPorts: Boolean,
        ): MidiPortDesc? {
            if (inputPorts.isEmpty()) return null
            if (inputPorts.size == 1) return inputPorts[0]

            val sorted = inputPorts.sortedBy { it.number }
            val byName = sorted.firstOrNull { (it.name ?: "").contains("control", ignoreCase = true) }
            val base = byName
                ?: controlOutPortNumber?.let { num -> sorted.firstOrNull { it.number == num } }
                ?: sorted[1]
            return if (!swapPorts) {
                base
            } else {
                sorted.firstOrNull { it.number != base.number } ?: base
            }
        }
    }
}
