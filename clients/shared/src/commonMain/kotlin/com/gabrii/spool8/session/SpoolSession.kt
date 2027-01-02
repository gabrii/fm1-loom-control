package com.gabrii.spool8.session

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.ApcUi
import com.gabrii.spool8.engine.BleConnectionState
import com.gabrii.spool8.engine.ConnectionState
import com.gabrii.spool8.engine.DiscoveredBleDevice
import com.gabrii.spool8.engine.EngineLoop
import com.gabrii.spool8.engine.Fm1TransportPreference
import com.gabrii.spool8.engine.SpoolConfig
import com.gabrii.spool8.engine.SpoolConfigStore
import com.gabrii.spool8.engine.SpoolEngine
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.engine.MidiTransportSink
import com.gabrii.spool8.engine.UsbMidiDeviceSummary
import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.SessionLine
import com.gabrii.spool8.midi.BleMidiLink
import com.gabrii.spool8.midi.MidiSystem
import com.gabrii.spool8.midi.UsbMidiBridge
import com.gabrii.spool8.mirror.MirrorFacts
import com.gabrii.spool8.mirror.MirrorPicture
import com.gabrii.spool8.mirror.MirrorStatus
import com.gabrii.spool8.mirror.SiteCores
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.Fm1ThemeAccess
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.ReleaseFeed
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * The bridge between the APC Key 25 MK2 (USB MIDI) and the FM-1 (USB MIDI or BLE MIDI): the engine, both links, which of them
 * the FM-1 is on, the settings, and what the screens show. The same on every platform; what keeps it running is the [Host]'s.
 */
class SpoolSession(
    private val loop: EngineLoop,
    private val configStore: SpoolConfigStore,
    usb: MidiSystem,
    ble: (BleMidiLink.Listener) -> BleMidiLink,
    private val host: Host,
    initialReqId: Int = Random.nextInt(0, 127),
) {
    /** What the platform does around the bridge. Called from any thread. */
    interface Host {
        /** The bridge is in use: keep it alive with the screen off, where the platform can. */
        fun keepRunning()

        /** A device came or went: is any of them linked, or work under way that waits for the FM-1? */
        fun onLinksChanged(anyLinked: Boolean)

        fun onDashboardChanged(dashboard: SpoolDashboardState)
    }

    @Volatile
    private var bridgeStopped = false

    @Volatile
    private var uiVisible = false

    /** The Devices screen is open, and Bluetooth allowed: see [updateSearch]. Of the loop only, as the four below. */
    private var isDevicesOpen = false
    private var isSearching = false

    /** The person stopped the search, until the Devices screen is opened again. */
    private var isSearchDeclined = false

    /** The last try to search couldn't start, and said why. */
    private var isSearchRefused = false

    /** The person picked an FM-1, and it's being linked. */
    private var isLinkingPicked = false

    private val _config = MutableStateFlow(configStore.load())
    val config: StateFlow<SpoolConfig> = _config.asStateFlow()

    private val _dashboardState = MutableStateFlow(SpoolDashboardState())
    val dashboardState: StateFlow<SpoolDashboardState> = _dashboardState.asStateFlow()

    /** The APC's picture, told only while a screen shows it: see [setApcShown]. */
    private val _apcState = MutableStateFlow(ApcUi())
    val apcState: StateFlow<ApcUi> = _apcState.asStateFlow()
    private var isApcShown = false

    private val _connectionState = MutableStateFlow(ConnectionState())
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    /** The bridge is stopped, and what the engine has to say at the end is still going out. Of the loop only. */
    private var sayingGoodbye = false

    /** Nothing goes to the devices of a stopped bridge but its goodbye. */
    private val isSilent: Boolean get() = bridgeStopped && !sayingGoodbye

    /** The FM-1 for installs, backups and projects, beside this session or instead of it. */
    val fm1: Fm1Access = object : Fm1Access {
        override val transport: StateFlow<ActiveFm1Transport> get() = _fm1Transport.asStateFlow()
        override val isTaken: StateFlow<Boolean> get() = _isFm1Taken.asStateFlow()

        override suspend fun <T> use(use: LineUse, work: suspend Fm1Line.() -> T): T = withContext(loopDispatcher) {
            val opened = openLine(use)
            try {
                opened.work()
            } finally {
                closeLine(opened)
            }
        }
    }
    private val loopDispatcher = LoopDispatcher(loop)

    /** The FM-1's theme slots, and what is drawn in a theme that is being made. */
    val themes: Fm1ThemeAccess = object : Fm1ThemeAccess {
        override val slots: StateFlow<Fm1Themes> get() = engine.themes

        override fun look() = loop.post { engine.readThemesAgain() }

        override fun show(draft: FmTheme?) = loop.post { engine.showTheme(draft, loop.nowMs()) }

        override suspend fun keep(theme: FmTheme, slot: Int): Boolean = withContext(loopDispatcher) {
            val isThere = CompletableDeferred<Boolean>()
            engine.keepTheme(theme, slot) { isThere.complete(it) }
            isThere.await()
        }

        override suspend fun sample(page: Int, theme: FmTheme): MirrorPicture? = withContext(loopDispatcher) {
            val drawn = CompletableDeferred<MirrorPicture?>()
            engine.mirror.sample(page, theme.toBytes()) { drawn.complete(it) }
            drawn.await()
        }

        override val display: StateFlow<AppTheme?> get() = _display.asStateFlow()

        override fun setDisplay(theme: AppTheme?) = updateConfig { it.copy(displayTheme = theme) }
    }
    private val _display = MutableStateFlow(_config.value.displayTheme)
    private val _fm1Transport = MutableStateFlow(ActiveFm1Transport.NONE)
    private val _isFm1Taken = MutableStateFlow(false)

    /** The work that talks with the FM-1 now ([fm1]). Of the loop only. */
    private var line: SessionLine? = null

    /** The session has no part in what goes to the FM-1 and comes from it. */
    private val isAway: Boolean get() = line?.use == LineUse.ALONE

    private fun openLine(use: LineUse): SessionLine {
        if (line != null) throw LineBusyException()
        if (bridgeStopped || fm1Now() == ActiveFm1Transport.NONE) throw LineLostException()
        host.keepRunning()
        if (use == LineUse.ALONE) {
            engine.sendByeIfReady()
            engine.onFm1TransportDisconnected(FM1_TAKEN)
        }
        val opened = SessionLine(loop, use, ::fm1Now, ::writeToFm1, usbBridge::findRestarted, usbBridge::countFm1s, bleClient::isSent)
        line = opened
        if (isAway) {
            keepLinkOf(opened)
            _isFm1Taken.value = true
            linksChanged()
            publishDashboardImmediately()
        }
        return opened
    }

    /**
     * The link that [work] began on is opened again, however its use is set: the FM-1 restarts, and Bluetooth goes by itself. A cable
     * that is plugged in cuts off nothing over Bluetooth: it waits until the work is done, or Bluetooth is lost.
     */
    private fun keepLinkOf(work: SessionLine) {
        if (work.openedOn == ActiveFm1Transport.USB) return usbBridge.setAutoConnectFm1(true)
        bleClient.setAutoReconnect(true)
        usbBridge.setAutoConnectFm1(fm1Now() == ActiveFm1Transport.NONE && shouldAutoConnectUsbFm1(_config.value))
    }

    private fun closeLine(opened: SessionLine) {
        opened.close()
        val wasAway = isAway
        line = null
        if (!wasAway) return
        _isFm1Taken.value = false
        if (bridgeStopped) return
        bleClient.setAutoReconnect(shouldAutoReconnectBle(_config.value))
        usbBridge.setAutoConnectFm1(shouldAutoConnectUsbFm1(_config.value))
        if (fm1Now() != ActiveFm1Transport.NONE) {
            engine.onFm1TransportConnected(loop.nowMs())
        } else {
            engine.onFm1TransportDisconnected("FM-1 disconnected")
            reconnectRememberedBle()
        }
        linksChanged()
        updateSearch()
        publishDashboardImmediately()
        host.onDashboardChanged(_dashboardState.value)
    }

    /** For what opens or closes a link: it would cut off the work that has the FM-1 to itself, so it does nothing meanwhile. */
    private fun postUnlessAway(action: () -> Unit) = loop.post { if (!isAway) action() }

    private fun fm1Now(): ActiveFm1Transport =
        computeActiveFm1Transport(usbBridge.isUsbFm1Connected(), bleClient.isConnectedAndReady())

    private fun writeToFm1(message: ByteArray) {
        if (usbBridge.isUsbFm1Connected()) {
            usbBridge.sendToUsbFm1(message)
        } else if (bleClient.isConnectedAndReady()) {
            bleClient.sendMidi(message)
        }
    }

    private val transportSink: MidiTransportSink = object : MidiTransportSink {
        override fun sendToApcControl(message: ByteArray) {
            if (isSilent) return
            usbBridge.sendToApcControl(message)
        }

        override fun sendToApcControlBatch(messages: ByteArray) {
            if (isSilent) return
            usbBridge.sendToApcControl(messages)
        }

        override fun sendToFm1(message: ByteArray) {
            if (isSilent || isAway) return
            writeToFm1(message)
        }

        override fun isFm1TransportReady(): Boolean =
            !isSilent && !isAway && (usbBridge.isUsbFm1Connected() || bleClient.isConnectedAndReady())
    }

    private val engine: SpoolEngine = SpoolEngine(
        sink = transportSink,
        initialConfig = _config.value,
        initialReqId = initialReqId,
    )

    /**
     * What the linked FM-1 runs: SPOOL-8 for certain, and null while none is linked or it hasn't told yet. An install takes the
     * FM-1 from the session ([fm1]), and this is null then: look before.
     */
    val firmware: StateFlow<Fm1Firmware?> get() = engine.firmware

    /** The FM-1's screen, told only while the app shows it: see [setMirrorShown]. */
    val mirrorPicture: StateFlow<MirrorPicture> get() = engine.mirror.picture
    val mirrorStatus: StateFlow<MirrorStatus> get() = engine.mirror.status
    private var isMirrorShown = false

    private val tick: LoopTask = LoopTask { onTick() }

    private fun onTick() {
        if (bridgeStopped) return
        engine.tick(loop.nowMs())
        publishIfDirty()
        loop.postDelayed(tick, if (uiVisible || engine.isActivelyAnimating()) 16L else 50L)
    }

    private val bleListener: BleMidiLink.Listener = object : BleMidiLink.Listener {
        override fun onBleStateChanged(
            state: BleConnectionState,
            deviceName: String?,
            deviceAddress: String?,
            mtuPayload: Int,
            error: String?,
        ) {
            val wasReady = _connectionState.value.bleState == BleConnectionState.CONNECTED
            _connectionState.update {
                it.copy(
                    bleState = state,
                    bleDeviceName = deviceName,
                    bleDeviceAddress = deviceAddress,
                    bleMtuPayload = mtuPayload,
                    activeFm1Transport = computeActiveFm1Transport(
                        usbConnected = usbBridge.isUsbFm1Connected(),
                        bleConnected = state == BleConnectionState.CONNECTED,
                    ),
                    lastTransportError = error,
                )
            }
            if (state != BleConnectionState.CONNECTING) isLinkingPicked = false
            fm1LinkChanged()
            updateSearch()
            if (bridgeStopped) return

            val nowMs = loop.nowMs()
            if (state == BleConnectionState.CONNECTED) {
                if (deviceAddress != null) {
                    persistLastBleDevice(deviceAddress, deviceName)
                }
                // If USB FM-1 is not active, bind the LCP session to BLE
                if (!usbBridge.isUsbFm1Connected() && !isAway) {
                    engine.onFm1TransportConnected(nowMs)
                    publishDashboardImmediately()
                }
                linksChanged()
            } else if (wasReady && !usbBridge.isUsbFm1Connected()) {
                val reason = error ?: "FM-1 Bluetooth disconnected"
                if (!isAway) engine.onFm1TransportDisconnected(reason)
                publishDashboardImmediately()
                linksChanged()
            }
            host.onDashboardChanged(_dashboardState.value)
        }

        override fun onBleDevicesUpdated(devices: List<DiscoveredBleDevice>, scanning: Boolean) {
            val isAllowedNow = scanning && isSearchRefused
            if (isAllowedNow) isSearchRefused = false
            _connectionState.update {
                it.copy(
                    discoveredBleDevices = devices,
                    bleScanning = scanning,
                    lastTransportError = if (isAllowedNow) null else it.lastTransportError,
                )
            }
        }

        override fun onBleMidiMessageReceived(message: ByteArray) {
            if (bridgeStopped || usbBridge.isUsbFm1Connected()) return
            line?.hear(message)
            if (isAway) return
            engine.onFm1MidiMessage(message, loop.nowMs())
            publishIfDirty()
        }
    }

    private val usbListener: UsbMidiBridge.Listener = object : UsbMidiBridge.Listener {
        override fun onApcControlReceived(message: ByteArray) {
            if (bridgeStopped) return
            engine.onApcControlMessage(message, loop.nowMs())
            publishIfDirty()
        }

        override fun onApcKeysReceived(message: ByteArray) {
            if (bridgeStopped) return
            engine.onApcKeysMessage(message, loop.nowMs())
            publishIfDirty()
        }

        override fun onApcConnectionChanged(
            connected: Boolean,
            deviceId: Int?,
            deviceName: String?,
            controlPortLabel: String?,
            keysPortLabel: String?,
        ) {
            _connectionState.update {
                it.copy(
                    apcConnected = connected,
                    apcDeviceId = deviceId,
                    apcDeviceName = deviceName,
                    apcControlPortLabel = controlPortLabel,
                    apcKeysPortLabel = keysPortLabel,
                )
            }
            if (!bridgeStopped) {
                if (connected) {
                    host.keepRunning()
                    engine.onApcConnected(loop.nowMs())
                } else {
                    engine.onApcDisconnected()
                }
                publishDashboardImmediately()
                linksChanged()
                host.onDashboardChanged(_dashboardState.value)
            }
        }

        override fun onUsbFm1Received(message: ByteArray) {
            if (bridgeStopped) return
            line?.hear(message)
            if (isAway) return
            engine.onFm1MidiMessage(message, loop.nowMs())
            publishIfDirty()
        }

        override fun onUsbFm1ConnectionChanged(
            connected: Boolean,
            deviceId: Int?,
            deviceName: String?,
            error: String?,
        ) {
            if (connected && !bridgeStopped && bleClient.isConnectedAndReady()) {
                // Send BYE over BLE before switching FM-1 over to USB so FM-1 drops TO_BLE_HOST cleanly
                bleClient.sendMidi(buildByeSysex())
                bleClient.disconnect(clearTarget = false)
            }

            _connectionState.update {
                it.copy(
                    usbFm1Connected = connected,
                    usbFm1DeviceId = deviceId,
                    usbFm1DeviceName = deviceName,
                    activeFm1Transport = computeActiveFm1Transport(
                        usbConnected = connected,
                        bleConnected = bleClient.isConnectedAndReady(),
                    ),
                    lastTransportError = error ?: if (connected) null else it.lastTransportError,
                )
            }
            fm1LinkChanged()
            updateSearch()
            if (bridgeStopped) return

            val nowMs = loop.nowMs()
            if (connected) {
                host.keepRunning()
                if (!isAway) engine.onFm1TransportConnected(nowMs)
            } else if (!bleClient.isConnectedAndReady() && !isAway) {
                engine.onFm1TransportDisconnected("FM-1 USB disconnected")
                reconnectRememberedBle()
            }
            publishDashboardImmediately()
            linksChanged()
            host.onDashboardChanged(_dashboardState.value)
        }

        override fun onUsbDevicesListChanged(devices: List<UsbMidiDeviceSummary>) {
            _connectionState.update { it.copy(usbMidiDevices = devices) }
        }
    }

    private fun fm1LinkChanged() {
        val on = fm1Now()
        _fm1Transport.value = on
        line?.onLinkChanged()
        line?.takeIf { isAway && !bridgeStopped }?.let(::keepLinkOf)
    }

    /** In Auto mode, gracefully fall back to remembered BLE FM-1 if configured */
    private fun reconnectRememberedBle() {
        val cfg = _config.value
        if (cfg.fm1TransportPreference != Fm1TransportPreference.AUTO || !cfg.autoReconnectBle || cfg.lastBleAddress.isNullOrBlank()) return
        bleClient.connect(
            address = cfg.lastBleAddress,
            displayName = cfg.lastBleName ?: "FM-1",
            isAutoReconnect = true,
        )
    }

    private val bleClient: BleMidiLink = ble(bleListener)
    private val usbBridge: UsbMidiBridge = UsbMidiBridge(usb, usbListener)

    /** Opens the links there are and goes on from there. Once, when the platform is ready. */
    fun start() {
        _dashboardState.value = engine.buildUiState()
        loop.post { startBridgeInternal(_config.value) }
    }

    fun isBridgeStopped(): Boolean = bridgeStopped

    /** Where the FM-1's pages come from when it runs another release than the app was built with. [files] keeps the last ones. */
    fun setReleases(feed: ReleaseFeed, files: FileStore) {
        loop.post { engine.mirror.hosted = SiteCores(feed, files, CoroutineScope(loopDispatcher)) }
    }

    /** The FM-1's pages couldn't be fetched, and the person asks for them once more. */
    fun tryMirrorAgain() {
        loop.post { engine.mirror.tryAgain() }
    }

    /** How long the FM-1's pages take to draw on this device. */
    suspend fun mirrorFacts(): MirrorFacts = withContext(loopDispatcher) { engine.mirror.facts() }

    /** The FM-1's screen on this one, or not any more. */
    fun setMirrorShown(shown: Boolean) {
        loop.post {
            isMirrorShown = shown
            engine.isFm1ScreenShown = shown
            engine.mirror.show(shown && uiVisible)
            _dashboardState.value = engine.buildUiState()
        }
    }

    fun setUiVisible(visible: Boolean) {
        loop.post {
            uiVisible = visible
            engine.mirror.show(isMirrorShown && visible)
            updateSearch()
            if (visible) {
                _dashboardState.value = engine.buildUiState()
            }
        }
    }

    /** The [Host] says whether the bridge goes on with the screen off, and why not when it tried and couldn't. */
    fun setRunningInBackground(running: Boolean, error: String? = null) {
        _connectionState.update {
            it.copy(
                serviceRunningInBackground = running,
                lastTransportError = error ?: it.lastTransportError,
            )
        }
    }

    fun startOrRestartBridge() {
        bridgeStopped = false
        _connectionState.update {
            it.copy(
                bridgeStopped = false,
                lastTransportError = null,
            )
        }
        host.keepRunning()
        postUnlessAway { startBridgeInternal(_config.value) }
    }

    /** The Devices screen is open (and Bluetooth allowed), or not any more. */
    fun setDevicesOpen(open: Boolean) {
        loop.post {
            isDevicesOpen = open
            isSearchDeclined = false
            updateSearch()
            if (!open) stopScan()
        }
    }

    /**
     * While the Devices screen is open and the FM-1 has no link, Bluetooth is searched for it all the time, however it came to
     * that: the screen just opened, the permission just given, the cable out, or back from another app.
     */
    private fun updateSearch() {
        val connection = _connectionState.value
        val should = bleClient.findsByItself && isDevicesOpen && uiVisible && !bridgeStopped && !isAway && !isSearchDeclined && !isLinkingPicked &&
            _config.value.fm1TransportPreference != Fm1TransportPreference.USB &&
            !usbBridge.isUsbFm1Connected() && connection.bleState != BleConnectionState.CONNECTED
        if (should == isSearching) return
        isSearching = should
        if (should) {
            loop.cancel(endScan)
            // (the remembered FM-1 links sooner without a scan beside it)
            loop.postDelayed(search, if (connection.bleState == BleConnectionState.CONNECTING) SEARCH_WAIT_MS else 0L)
        } else {
            stopScan()
        }
    }

    /** Goes on until [updateSearch] ends it: a scan that couldn't start, with Bluetooth off, is tried again. */
    private val search: LoopTask = LoopTask { onSearch() }

    private fun onSearch() {
        if (!_connectionState.value.bleScanning) {
            bleClient.startScan()
            isSearchRefused = !_connectionState.value.bleScanning
        }
        loop.postDelayed(search, SEARCH_AGAIN_MS)
    }

    private val endScan = LoopTask { bleClient.stopScan() }

    private fun stopScan() {
        loop.cancel(search)
        loop.cancel(endScan)
        bleClient.stopScan()
    }

    /** By hand: what was found is forgotten first. */
    fun startBleScan() {
        if (bridgeStopped) startOrRestartBridge()
        loop.post {
            isSearchDeclined = false
            updateSearch()
            bleClient.startScan()
            // (beside a cable, say, nothing else would end it)
            loop.cancel(endScan)
            if (!isSearching) loop.postDelayed(endScan, SCAN_MS)
        }
    }

    fun stopBleScan() {
        loop.post {
            isSearchDeclined = true
            updateSearch()
            stopScan()
        }
    }

    fun connectBle(address: String, name: String) {
        if (bridgeStopped) startOrRestartBridge()
        host.keepRunning()
        postUnlessAway {
            // If currently on USB FM-1, send BYE first so FM-1 clears TO_USB cleanly
            if (usbBridge.isUsbFm1Connected()) {
                engine.sendByeIfReady()
                usbBridge.setAutoConnectFm1(false)
                usbBridge.disconnectUsbFm1()
            }
            isLinkingPicked = true
            updateSearch()
            bleClient.setAutoReconnect(_config.value.autoReconnectBle)
            bleClient.connect(address, name, isAutoReconnect = false)
        }
    }

    fun disconnectBle() {
        postUnlessAway {
            if (bleClient.isConnectedAndReady()) {
                engine.sendByeIfReady()
                engine.onFm1TransportDisconnected("FM-1 Bluetooth disconnected")
            }
            bleClient.disconnect(clearTarget = false)
            publishDashboardImmediately()
        }
    }

    fun connectUsbFm1(deviceId: Int) {
        if (bridgeStopped) startOrRestartBridge()
        host.keepRunning()
        postUnlessAway {
            if (bleClient.isConnectedAndReady()) {
                engine.sendByeIfReady()
                bleClient.disconnect(clearTarget = false)
            }
            usbBridge.connectUsbFm1ById(deviceId)
        }
    }

    fun disconnectUsbFm1() {
        postUnlessAway {
            if (usbBridge.isUsbFm1Connected()) {
                engine.sendByeIfReady()
            }
            usbBridge.disconnectUsbFm1()
        }
    }

    /** A touch on the app's screen, done on the engine's own thread and shown at once. */
    fun withEngine(action: SpoolEngine.() -> Unit) {
        if (bridgeStopped) return
        loop.post {
            engine.action()
            publishDashboardImmediately()
        }
    }

    fun selectTrack(trackNumber1: Int) = withEngine { selectTrack(trackNumber1, loop.nowMs()) }

    fun pickOption(row: Int, value: Int) = withEngine { pickOption(row, value, loop.nowMs()) }

    fun openPage(index: Int) = withEngine { openPage(index, loop.nowMs()) }

    fun turnPage(by: Int) = withEngine { turnPage(by, loop.nowMs()) }

    fun toggleTrackMute(trackNumber1: Int) = withEngine { toggleTrackMute(trackNumber1, loop.nowMs()) }

    fun selectAuxTrack(trackId0: Int) = withEngine { selectAuxTrack(trackId0, loop.nowMs()) }

    fun toggleTrackSolo(trackNumber1: Int) = withEngine { toggleTrackSolo(trackNumber1, loop.nowMs()) }

    fun turnKnob(knob: Int, clicks: Int) = withEngine { turnKnob(knob, clicks, loop.nowMs()) }

    fun pressApc(note: Int, down: Boolean) = withEngine { pressApc(note, down, loop.nowMs()) }

    fun tapApcWithShift(note: Int) = withEngine { tapApcWithShift(note, loop.nowMs()) }

    fun tapSustain() = withEngine { tapSustain(loop.nowMs()) }

    /** A screen large enough for the APC's picture shows it, or not any more. */
    fun setApcShown(shown: Boolean) {
        loop.post {
            isApcShown = shown
            if (shown) _apcState.value = engine.buildApcUi()
        }
    }

    fun setFm1TransportPreference(pref: Fm1TransportPreference) {
        if (bridgeStopped) startOrRestartBridge()
        postUnlessAway {
            val prev = _config.value.fm1TransportPreference
            val updated = _config.value.copy(fm1TransportPreference = pref)
            _config.value = updated
            configStore.save(updated)

            when (pref) {
                Fm1TransportPreference.USB -> {
                    if (bleClient.isConnectedAndReady()) {
                        engine.sendByeIfReady()
                    }
                    bleClient.setAutoReconnect(false)
                    bleClient.disconnect(clearTarget = false)
                    usbBridge.setAutoConnectFm1(true)
                    if (!usbBridge.isUsbFm1Connected()) {
                        usbBridge.refreshDevices()
                        if (!usbBridge.isUsbFm1Connected()) {
                            usbBridge.connectFirstDetectedUsbFm1()
                        }
                    }
                }
                Fm1TransportPreference.BLUETOOTH -> {
                    if (usbBridge.isUsbFm1Connected()) {
                        engine.sendByeIfReady()
                    }
                    usbBridge.setAutoConnectFm1(false)
                    usbBridge.disconnectUsbFm1()
                    bleClient.setAutoReconnect(updated.autoReconnectBle)
                    if (!bleClient.isConnectedAndReady() && !updated.lastBleAddress.isNullOrBlank()) {
                        bleClient.connect(
                            address = updated.lastBleAddress,
                            displayName = updated.lastBleName ?: "FM-1",
                            isAutoReconnect = true,
                        )
                    }
                }
                Fm1TransportPreference.AUTO -> {
                    bleClient.setAutoReconnect(updated.autoReconnectBle)
                    usbBridge.setAutoConnectFm1(true)
                    if (prev != Fm1TransportPreference.AUTO && !usbBridge.isUsbFm1Connected()) {
                        usbBridge.refreshDevices()
                    }
                    if (!usbBridge.isUsbFm1Connected() &&
                        !bleClient.isConnectedAndReady() &&
                        updated.autoReconnectBle &&
                        !updated.lastBleAddress.isNullOrBlank()
                    ) {
                        bleClient.connect(
                            address = updated.lastBleAddress,
                            displayName = updated.lastBleName ?: "FM-1",
                            isAutoReconnect = true,
                        )
                    }
                }
            }
            updateSearch()
            publishDashboardImmediately()
        }
    }

    fun selectUsbApc(deviceId: Int) {
        if (bridgeStopped) startOrRestartBridge()
        loop.post { usbBridge.selectApcDeviceById(deviceId) }
    }

    fun refreshUsbDevices() {
        if (bridgeStopped) startOrRestartBridge()
        postUnlessAway { usbBridge.refreshDevices() }
    }

    fun updateConfig(transform: (SpoolConfig) -> SpoolConfig) {
        loop.post {
            val prev = _config.value
            val updated = transform(prev)
            _config.value = updated
            _display.value = updated.displayTheme
            configStore.save(updated)
            usbBridge.setSwapApcPorts(updated.swapApcPorts)
            if (!isAway) {
                bleClient.setAutoReconnect(shouldAutoReconnectBle(updated))
                usbBridge.setAutoConnectFm1(shouldAutoConnectUsbFm1(updated))
            }
            engine.updateConfig(updated, loop.nowMs())
            publishDashboardImmediately()
        }
    }

    fun requestResync() {
        if (bridgeStopped) startOrRestartBridge()
        loop.post {
            engine.requestResync(loop.nowMs())
            publishDashboardImmediately()
        }
    }

    fun refreshApcLeds() {
        if (bridgeStopped) startOrRestartBridge()
        loop.post {
            engine.refreshApcLeds(loop.nowMs())
        }
    }

    /** Lets go of both links until [startOrRestartBridge]. False while work has the FM-1 to itself: it goes on. */
    fun stopBridge(): Boolean {
        if (fm1.isTaken.value) return false
        bridgeStopped = true
        loop.cancel(tick)
        loop.post {
            line?.close()
            updateSearch()
            stopScan()
            sayGoodbye()
            bleClient.setAutoReconnect(false)
            bleClient.disconnect(clearTarget = false)
            usbBridge.pause()
            engine.onFm1TransportDisconnected("Bridge stopped — open Devices to start")
            publishDashboardImmediately()
        }
        _connectionState.update {
            it.copy(
                serviceRunningInBackground = false,
                bridgeStopped = true,
                activeFm1Transport = ActiveFm1Transport.NONE,
                usbFm1Connected = false,
                usbFm1DeviceId = null,
                usbFm1DeviceName = null,
                apcConnected = false,
                apcDeviceId = null,
                apcDeviceName = null,
                apcControlPortLabel = null,
                apcKeysPortLabel = null,
                bleScanning = false,
            )
        }
        return true
    }

    /** The end: says goodbye to the FM-1, darkens the APC and closes everything, then calls [onDone] on the loop. */
    fun destroy(onDone: () -> Unit = {}) {
        bridgeStopped = true
        loop.cancel(tick)
        loop.post {
            try {
                line?.close()
                updateSearch()
                sayGoodbye()
                bleClient.destroy()
                usbBridge.destroy()
            } finally {
                onDone()
            }
        }
        _connectionState.update { it.copy(serviceRunningInBackground = false, bridgeStopped = true) }
    }

    /** Lets go of the held keys, tells the FM-1, darkens the APC: before the links close. */
    private fun sayGoodbye() {
        sayingGoodbye = true
        try {
            engine.shutdownCleanly()
        } finally {
            sayingGoodbye = false
        }
    }

    private fun startBridgeInternal(cfg: SpoolConfig) {
        if (bridgeStopped) return
        val allowUsbFm1 = shouldAutoConnectUsbFm1(cfg)
        bleClient.setAutoReconnect(shouldAutoReconnectBle(cfg))
        usbBridge.start(swapPorts = cfg.swapApcPorts, autoConnectFm1 = allowUsbFm1)

        // Start BLE reconnect if allowed and no USB FM-1 was immediately detected
        if (shouldAutoReconnectBle(cfg) && !usbBridge.hasDetectedUsbFm1() && !usbBridge.isUsbFm1Connected()) {
            val lastAddr = cfg.lastBleAddress
            if (!lastAddr.isNullOrBlank()) {
                bleClient.connect(
                    address = lastAddr,
                    displayName = cfg.lastBleName ?: "FM-1",
                    isAutoReconnect = true,
                )
            }
        }

        if (!transportSink.isFm1TransportReady()) {
            engine.onFm1TransportDisconnected("Tap link dot to connect FM-1")
            publishDashboardImmediately()
        }

        updateSearch()
        loop.cancel(tick)
        loop.postDelayed(tick, 0L)
        host.onDashboardChanged(_dashboardState.value)
    }

    private fun shouldAutoConnectUsbFm1(cfg: SpoolConfig): Boolean =
        cfg.fm1TransportPreference != Fm1TransportPreference.BLUETOOTH

    private fun shouldAutoReconnectBle(cfg: SpoolConfig): Boolean =
        cfg.autoReconnectBle && cfg.fm1TransportPreference != Fm1TransportPreference.USB

    private fun computeActiveFm1Transport(
        usbConnected: Boolean,
        bleConnected: Boolean,
    ): ActiveFm1Transport = when {
        usbConnected -> ActiveFm1Transport.USB
        bleConnected -> ActiveFm1Transport.BLUETOOTH
        else -> ActiveFm1Transport.NONE
    }

    private fun buildByeSysex(): ByteArray = byteArrayOf(
        LcpConstants.SYSEX_START.toByte(),
        LcpConstants.H0.toByte(),
        LcpConstants.H1.toByte(),
        LcpConstants.H2.toByte(),
        LcpConstants.VER.toByte(),
        LcpConstants.CMD_BYE.toByte(),
        0x01,
        LcpConstants.SYSEX_END.toByte(),
    )

    private fun publishDashboardImmediately() {
        engine.consumeUiDirty()
        engine.consumeApcDirty()
        val snap = engine.buildUiState()
        _dashboardState.value = snap
        if (isApcShown) _apcState.value = engine.buildApcUi()
        host.onDashboardChanged(snap)
    }

    private fun persistLastBleDevice(address: String, name: String?) {
        val current = _config.value
        if (current.lastBleAddress == address && current.lastBleName == name) return
        val updated = current.copy(lastBleAddress = address, lastBleName = name)
        _config.value = updated
        configStore.save(updated)
    }

    private fun publishIfDirty() {
        val isApcDirty = engine.consumeApcDirty()
        val isUiDirty = engine.consumeUiDirty()
        // (what a pad stands for changes with the screen, not only with its light)
        if (isApcShown && (isApcDirty || isUiDirty)) _apcState.value = engine.buildApcUi()
        if (isUiDirty) {
            val snapshot = engine.buildUiState()
            _dashboardState.value = snapshot
            host.onDashboardChanged(snapshot)
        }
    }

    private fun linksChanged() {
        // (an install restarts the FM-1, and has to see it come back)
        host.onLinksChanged(
            !bridgeStopped &&
                (isAway || bleClient.isConnectedAndReady() || usbBridge.isUsbFm1Connected() || usbBridge.isApcConnected()),
        )
    }

    private companion object {
        const val FM1_TAKEN = "FM-1 busy: installing or copying"
        const val SCAN_MS = 12_000L
        const val SEARCH_WAIT_MS = 2_000L

        /** (Android refuses a sixth scan within 30 seconds) */
        const val SEARCH_AGAIN_MS = 6_500L
    }
}
