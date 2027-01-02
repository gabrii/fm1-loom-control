package com.gabrii.spool8.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.backup.BackupsState
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.BleConnectionState
import com.gabrii.spool8.engine.ConnectionState
import com.gabrii.spool8.engine.DiscoveredBleDevice
import com.gabrii.spool8.engine.EncoderFormat
import com.gabrii.spool8.engine.Fm1TransportPreference
import com.gabrii.spool8.engine.LinkStatus
import com.gabrii.spool8.engine.SpoolConfig
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.engine.UsbMidiDeviceSummary
import com.gabrii.spool8.hub.SpoolHub
import com.gabrii.spool8.mirror.MirrorFacts
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.ui.backups.BackupsScreen
import com.gabrii.spool8.ui.backups.mustStay
import com.gabrii.spool8.ui.library.Tabs
import com.gabrii.spool8.ui.library.TopBar
import com.gabrii.spool8.ui.licences.LicencesPage
import com.gabrii.spool8.ui.projects.ProjectsScreen
import com.gabrii.spool8.ui.theme.Spool8Theme
import kotlinx.coroutines.delay

/** The app's privacy policy (tools/installer_page/privacy.html), which the stores want in the app too. */
private const val PRIVACY_POLICY = "https://gabrii.com/spool/privacy/"

enum class ControlCenterTab(val label: String) {
    DEVICES("Devices"),
    PROJECTS("Projects"),
    BACKUPS("Backups"),
    SETTINGS("Settings"),
}

/** What the FM-1's button opens: the backups, while an FM-1 that has only a part of its own waits for the rest. */
internal fun firstTab(backups: BackupsState?): ControlCenterTab =
    if (backups?.unfinished.isNullOrEmpty()) ControlCenterTab.DEVICES else ControlCenterTab.BACKUPS

/**
 * Focused FM-1-themed landscape Control Center with separate Devices, Projects, Backups & Settings tabs:
 * - Devices: FM-1 over USB Cable or Bluetooth LE, APC Key 25 MK2 + interactive "Not showing?"
 *   troubleshooting guide, and unmistakable Start/Stop Background Bridge control.
 * - Settings: Controller behavior, meters, theme override, and typography attribution.
 */
@Composable
fun ConnectionSettingsOverlay(
    dashboard: SpoolDashboardState,
    connection: ConnectionState,
    config: SpoolConfig,
    hasBluetoothPermissions: Boolean,
    initialTab: ControlCenterTab = ControlCenterTab.DEVICES,
    onSelectTab: (ControlCenterTab) -> Unit = {},
    initialShowApcHelp: Boolean = false,
    onRequestPermissions: () -> Unit,
    onSetFm1TransportPreference: (Fm1TransportPreference) -> Unit,
    onStartBleScan: () -> Unit,
    onStopBleScan: () -> Unit,
    onConnectBle: (address: String, name: String) -> Unit,
    onDisconnectBle: () -> Unit,
    onRefreshUsb: () -> Unit,
    onSelectUsbApc: (deviceId: Int) -> Unit,
    onConnectUsbFm1: (deviceId: Int) -> Unit,
    onDisconnectUsbFm1: () -> Unit,
    onUpdateConfig: ((SpoolConfig) -> SpoolConfig) -> Unit,
    onResync: () -> Unit,
    onRefreshApcLeds: () -> Unit,
    onStartBackgroundService: () -> Unit,
    onStopBackgroundService: () -> Unit,
    onOpenGuide: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** Null where the app only plays: then there are no projects, backups or firmware here. */
    hub: SpoolHub? = null,
    onOpenUpdate: () -> Unit = {},
    /** An install or a copy has the FM-1 to itself: what would cut it off is off meanwhile. */
    isFm1Busy: Boolean = false,
    mirrorFacts: (suspend () -> MirrorFacts)? = null,
) {
    val palette = remember(dashboard.theme) { spoolPaletteFor(dashboard.theme) }
    val accent = remember(dashboard.theme) { dashboard.theme.ink[1].toComposeColor() }
    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }
    val edges = LocalScreenEdges.current
    val shape = edges.panelShape(12.dp)
    val isLarge = LocalWindowForm.current.isLarge // (then a MenuPanel is around it)
    val mustStay = hub?.backups?.mustStay() == true

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isLarge) {
                    Modifier
                } else {
                    Modifier.background(Color.Black.copy(alpha = 0.74f)).onBareTap { if (!mustStay) onDismiss() }.screenPadding(edges)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(palette.bg)
                .border(1.dp, palette.line, shape)
                .pointerInput(Unit) { detectTapGestures {} }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (!mustStay) {
                // Top bar: status + segmented tabs + actions
                TopBar(
                    modifier = Modifier.fillMaxWidth().absolutePadding(
                        left = max(0.dp, edges.leftOfPanel(edges.panelTop + 14.dp) - 14.dp),
                        right = max(0.dp, edges.rightOfPanel(edges.panelTop + 10.dp, 5.dp) - 14.dp),
                    ),
                    tabs = { room ->
                        val tabs = if (hub != null) ControlCenterTab.entries else listOf(ControlCenterTab.DEVICES, ControlCenterTab.SETTINGS)
                        Tabs(tabs.map { it.label }, tabs.indexOf(activeTab), room, palette) { i -> activeTab = tabs[i]; onSelectTab(tabs[i]) }
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val dotColor = if (connection.bridgeStopped) {
                            palette.faint
                        } else {
                            palette.linkDot(dashboard.linkDotRgb)
                        }
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = "SPOOL-8",
                            color = palette.text,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.4.sp,
                        )
                        val badgeText = when {
                            connection.bridgeStopped -> "STOPPED"
                            isFm1Busy -> "FM-1 BUSY"
                            dashboard.linkStatus == LinkStatus.LINKED && connection.activeFm1Transport == ActiveFm1Transport.USB ->
                                "${dashboard.fwVersion.ifEmpty { "FM-1" }} · USB"
                            dashboard.linkStatus == LinkStatus.LINKED && connection.activeFm1Transport == ActiveFm1Transport.BLUETOOTH ->
                                "${dashboard.fwVersion.ifEmpty { "FM-1" }} · BLE"
                            connection.activeFm1Transport == ActiveFm1Transport.USB -> "USB SYNCING"
                            connection.activeFm1Transport == ActiveFm1Transport.BLUETOOTH -> "BLE SYNCING"
                            else -> "OFFLINE"
                        }
                        val badgeColor = when {
                            connection.bridgeStopped || isFm1Busy -> palette.warn
                            dashboard.linkStatus == LinkStatus.LINKED -> palette.ok
                            else -> palette.dim
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(palette.panel)
                                .border(1.dp, palette.line, RoundedCornerShape(5.dp))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = badgeText,
                                color = badgeColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.4.sp,
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hub != null) {
                            ActionChip(
                                label = "FIRMWARE",
                                bg = palette.panel,
                                fg = palette.text,
                                border = palette.line,
                                onClick = onOpenUpdate,
                            )
                        }
                        ActionChip(
                            label = "? GUIDE",
                            bg = palette.panel,
                            fg = palette.text,
                            border = palette.line,
                            onClick = onOpenGuide,
                        )
                        ActionChip(
                            label = "CLOSE",
                            bg = palette.panel2,
                            fg = palette.text,
                            onClick = onDismiss,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = palette.line, thickness = 1.dp)
                Spacer(modifier = Modifier.height(10.dp))
            }

            when (if (mustStay) ControlCenterTab.BACKUPS else activeTab) {
                ControlCenterTab.DEVICES -> DevicesTabContent(
                    dashboard = dashboard,
                    connection = connection,
                    config = config,
                    palette = palette,
                    accent = accent,
                    isFm1Busy = isFm1Busy,
                    hasBluetoothPermissions = hasBluetoothPermissions,
                    initialShowApcHelp = initialShowApcHelp,
                    onRequestPermissions = onRequestPermissions,
                    onSetFm1TransportPreference = onSetFm1TransportPreference,
                    onStartBleScan = onStartBleScan,
                    onStopBleScan = onStopBleScan,
                    onConnectBle = onConnectBle,
                    onDisconnectBle = onDisconnectBle,
                    onRefreshUsb = onRefreshUsb,
                    onSelectUsbApc = onSelectUsbApc,
                    onConnectUsbFm1 = onConnectUsbFm1,
                    onDisconnectUsbFm1 = onDisconnectUsbFm1,
                    onSwapApcPorts = { onUpdateConfig { it.copy(swapApcPorts = !it.swapApcPorts) } },
                    onResync = onResync,
                    onRefreshApcLeds = onRefreshApcLeds,
                    onStartBackgroundService = onStartBackgroundService,
                    onStopBackgroundService = onStopBackgroundService,
                    modifier = Modifier.weight(1f),
                )

                ControlCenterTab.PROJECTS -> if (hub != null) {
                    val asks by hub.asks.collectAsState(null)
                    ProjectsScreen(hub.projects, palette, Modifier.weight(1f), asks)
                }

                ControlCenterTab.BACKUPS -> if (hub != null) BackupsScreen(hub.backups, palette, Modifier.weight(1f))

                ControlCenterTab.SETTINGS -> SettingsTabContent(
                    config = config,
                    palette = palette,
                    onUpdateConfig = onUpdateConfig,
                    mirrorFacts = mirrorFacts,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DevicesTabContent(
    dashboard: SpoolDashboardState,
    connection: ConnectionState,
    config: SpoolConfig,
    palette: SpoolUiPalette,
    accent: Color,
    isFm1Busy: Boolean,
    hasBluetoothPermissions: Boolean,
    initialShowApcHelp: Boolean,
    onRequestPermissions: () -> Unit,
    onSetFm1TransportPreference: (Fm1TransportPreference) -> Unit,
    onStartBleScan: () -> Unit,
    onStopBleScan: () -> Unit,
    onConnectBle: (address: String, name: String) -> Unit,
    onDisconnectBle: () -> Unit,
    onRefreshUsb: () -> Unit,
    onSelectUsbApc: (deviceId: Int) -> Unit,
    onConnectUsbFm1: (deviceId: Int) -> Unit,
    onDisconnectUsbFm1: () -> Unit,
    onSwapApcPorts: () -> Unit,
    onResync: () -> Unit,
    onRefreshApcLeds: () -> Unit,
    onStartBackgroundService: () -> Unit,
    onStopBackgroundService: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        // Unmistakable restart banner whenever the user previously stopped the bridge/service
        if (connection.bridgeStopped) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.panel2)
                    .border(1.dp, palette.ok.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "MIDI Bridge Stopped",
                        color = palette.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = (if (platformWords.hasBackgroundService) "Background service and all" else "All") + " USB / Bluetooth MIDI links are paused.",
                        color = palette.dim,
                        fontSize = 12.sp,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                ActionChip(
                    label = "START BRIDGE",
                    bg = palette.ok,
                    fg = palette.bg,
                    onClick = onStartBackgroundService,
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        val browser = LocalBrowserLinks.current
        if (browser != null && browser.midi != MidiAccess.ALLOWED) {
            BrowserMidiRow(browser, palette)
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (isFm1Busy) {
            Text(
                text = "FM-1 busy: installing or copying",
                color = palette.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.panel2)
                    .border(1.dp, palette.warn.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Spacer(modifier = Modifier.height(10.dp))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // LEFT COLUMN: M-VAVE FM-1 (USB Cable + Bluetooth LE parity)
            Column(
                modifier = Modifier
                    .weight(1.08f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Fm1DeviceCard(
                    dashboard = dashboard,
                    connection = connection,
                    config = config,
                    palette = palette,
                    accent = accent,
                    isFm1Busy = isFm1Busy,
                    hasBluetoothPermissions = hasBluetoothPermissions,
                    onRequestPermissions = onRequestPermissions,
                    onSetFm1TransportPreference = onSetFm1TransportPreference,
                    onStartBleScan = onStartBleScan,
                    onStopBleScan = onStopBleScan,
                    onConnectBle = onConnectBle,
                    onDisconnectBle = onDisconnectBle,
                    onRefreshUsb = onRefreshUsb,
                    onConnectUsbFm1 = onConnectUsbFm1,
                    onDisconnectUsbFm1 = onDisconnectUsbFm1,
                    onResync = onResync,
                    onRefreshApcLeds = onRefreshApcLeds,
                )
            }

            // RIGHT COLUMN: APC Key 25 MK2 (+ "Not showing?") + Background Service Control
            Column(
                modifier = Modifier
                    .weight(0.92f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ApcDeviceCard(
                    connection = connection,
                    config = config,
                    palette = palette,
                    accent = accent,
                    isFm1Busy = isFm1Busy,
                    initialShowApcHelp = initialShowApcHelp,
                    onRefreshUsb = onRefreshUsb,
                    onSelectUsbApc = onSelectUsbApc,
                    onSwapApcPorts = onSwapApcPorts,
                )

                BackgroundServiceCard(
                    connection = connection,
                    palette = palette,
                    isFm1Busy = isFm1Busy,
                    onStartBackgroundService = onStartBackgroundService,
                    onStopBackgroundService = onStopBackgroundService,
                )
            }
        }
    }
}

/** Above both devices: over USB the browser shows neither before the person allows it. */
@Composable
private fun BrowserMidiRow(browser: BrowserLinks, palette: SpoolUiPalette) {
    val canAsk = browser.midi == MidiAccess.TO_ASK
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(palette.panel2)
            .border(1.dp, (if (canAsk) palette.ok else palette.warn).copy(alpha = 0.65f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = when (browser.midi) {
                    MidiAccess.MISSING -> "No USB in this browser"
                    MidiAccess.REFUSED -> "USB isn't allowed for this page"
                    else -> "Let this page use your USB devices"
                },
                color = palette.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = when (browser.midi) {
                    MidiAccess.MISSING -> "Chrome and Edge can use the FM-1 and the APC over USB, on a computer or an Android phone."
                    MidiAccess.REFUSED -> "Allow MIDI devices in the browser's settings for this site, beside the address, and load the page again."
                    else -> "The browser asks once whether it may use MIDI devices: that's the FM-1 and the APC."
                },
                color = palette.dim,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }
        if (canAsk) {
            Spacer(modifier = Modifier.width(10.dp))
            ActionChip(label = "ALLOW MIDI", bg = palette.ok, fg = palette.bg, onClick = browser.onAllowMidi)
        }
    }
}

@Composable
private fun Fm1DeviceCard(
    dashboard: SpoolDashboardState,
    connection: ConnectionState,
    config: SpoolConfig,
    palette: SpoolUiPalette,
    accent: Color,
    isFm1Busy: Boolean,
    hasBluetoothPermissions: Boolean,
    onRequestPermissions: () -> Unit,
    onSetFm1TransportPreference: (Fm1TransportPreference) -> Unit,
    onStartBleScan: () -> Unit,
    onStopBleScan: () -> Unit,
    onConnectBle: (address: String, name: String) -> Unit,
    onDisconnectBle: () -> Unit,
    onRefreshUsb: () -> Unit,
    onConnectUsbFm1: (deviceId: Int) -> Unit,
    onDisconnectUsbFm1: () -> Unit,
    onResync: () -> Unit,
    onRefreshApcLeds: () -> Unit,
) {
    val fm1UsbCandidates = connection.usbMidiDevices.filter { it.isFm1Candidate }
    val otherUsbDevices = connection.usbMidiDevices.filter { !it.isApcCandidate && !it.isFm1Candidate }
    val showUsb = config.fm1TransportPreference != Fm1TransportPreference.BLUETOOTH
    val showBle = config.fm1TransportPreference != Fm1TransportPreference.USB
    val browser = LocalBrowserLinks.current

    SectionCard(
        title = "M-VAVE FM-1  (SPOOL-8)",
        palette = palette,
        trailing = {
            val statusPillText = when {
                connection.bridgeStopped -> "PAUSED"
                isFm1Busy -> "BUSY"
                dashboard.linkStatus == LinkStatus.LINKED && connection.activeFm1Transport == ActiveFm1Transport.USB -> "LINKED · USB"
                dashboard.linkStatus == LinkStatus.LINKED && connection.activeFm1Transport == ActiveFm1Transport.BLUETOOTH -> "LINKED · BLE"
                connection.activeFm1Transport != ActiveFm1Transport.NONE -> "SYNCING"
                else -> "OFFLINE"
            }
            val pillColor = when {
                dashboard.linkStatus == LinkStatus.LINKED -> palette.ok
                connection.activeFm1Transport != ActiveFm1Transport.NONE -> palette.warn
                else -> palette.dim
            }
            Text(
                text = statusPillText,
                color = pillColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            )
        },
    ) {
        // Transport mode segmented bar: Auto | USB Cable | Bluetooth
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Connection",
                color = palette.dim,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.bg)
                    .border(1.dp, palette.line, RoundedCornerShape(6.dp))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Fm1TransportPreference.entries.forEach { pref ->
                    val selected = config.fm1TransportPreference == pref
                    Box(
                        modifier = Modifier
                            .alpha(if (isFm1Busy) OFF_ALPHA else 1f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (selected) accent else Color.Transparent)
                            .clickable(enabled = !isFm1Busy) { onSetFm1TransportPreference(pref) }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = pref.label,
                            color = if (selected) palette.bg else palette.dim,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // USB Cable section
        if (showUsb) {
            Spacer(modifier = Modifier.height(8.dp))
            SubSectionBox(palette = palette) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "USB CABLE MIDI",
                            color = palette.dim,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp,
                        )
                        val usbStatusText = when {
                            connection.usbFm1Connected ->
                                "Connected: ${connection.usbFm1DeviceName ?: "SPOOL-8 FM-1"}"
                            fm1UsbCandidates.isNotEmpty() ->
                                "Detected: ${fm1UsbCandidates.first().name}"
                            else ->
                                "No FM-1 detected on USB"
                        }
                        Text(
                            text = usbStatusText,
                            color = if (connection.usbFm1Connected) palette.ok else palette.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (connection.usbFm1Connected) {
                        ActionChip(
                            label = "DISCONNECT",
                            bg = palette.bg,
                            fg = palette.rec,
                            border = palette.line,
                            isEnabled = !isFm1Busy,
                            onClick = onDisconnectUsbFm1,
                        )
                    } else if (fm1UsbCandidates.isNotEmpty()) {
                        ActionChip(
                            label = "CONNECT USB",
                            bg = palette.ok,
                            fg = palette.bg,
                            isEnabled = !isFm1Busy,
                            onClick = { onConnectUsbFm1(fm1UsbCandidates.first().id) },
                        )
                    } else {
                        ActionChip(
                            label = "RESCAN",
                            bg = palette.bg,
                            fg = palette.text,
                            border = palette.line,
                            isEnabled = !isFm1Busy,
                            onClick = onRefreshUsb,
                        )
                    }
                }

                if (!connection.usbFm1Connected && fm1UsbCandidates.isEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Plug FM-1 into your ${platformWords.device} or powered USB-C hub to link automatically. (Set Setup → USB PORT to Device.)",
                        color = palette.dim,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }

                if (!connection.usbFm1Connected && otherUsbDevices.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    otherUsbDevices.forEach { dev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(5.dp))
                                .background(palette.bg)
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = dev.name,
                                color = palette.dim,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            ActionChip(
                                label = "USE AS FM-1",
                                bg = palette.panel2,
                                fg = palette.text,
                                isEnabled = !isFm1Busy,
                                onClick = { onConnectUsbFm1(dev.id) },
                            )
                        }
                    }
                }
            }
        }

        // Bluetooth LE section
        if (showBle) {
            Spacer(modifier = Modifier.height(8.dp))
            SubSectionBox(palette = palette) {
                Text(
                    text = "BLUETOOTH LE MIDI",
                    color = palette.dim,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                )
                Spacer(modifier = Modifier.height(3.dp))
                if (browser != null && !browser.hasBluetooth) {
                    Text(
                        text = "This browser has no Bluetooth. Chrome and Edge have it, or use a USB cable.",
                        color = palette.dim,
                        fontSize = 12.sp,
                    )
                } else if (!hasBluetoothPermissions) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Grant Bluetooth permission to scan & link FM-1 wirelessly.",
                            color = palette.warn,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        ActionChip(
                            label = "GRANT",
                            bg = palette.bg,
                            fg = palette.text,
                            border = palette.line,
                            onClick = onRequestPermissions,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val bleLabel = when (connection.bleState) {
                                BleConnectionState.CONNECTED ->
                                    "Connected: ${connection.bleDeviceName ?: "FM-1"}" +
                                        if (connection.bleMtuPayload > 0) " (MTU ${connection.bleMtuPayload}B)" else ""
                                BleConnectionState.CONNECTING ->
                                    "Connecting to ${connection.bleDeviceName ?: "FM-1"}..."
                                BleConnectionState.SCANNING -> "Scanning nearby BLE MIDI..."
                                BleConnectionState.DISCONNECTED ->
                                    if (connection.usbFm1Connected) {
                                        "Standby (USB cable active)"
                                    } else if (connection.bleScanning) {
                                        "Looking for your FM-1..."
                                    } else {
                                        "Disconnected"
                                    }
                            }
                            Text(
                                text = bleLabel,
                                color = if (connection.bleState == BleConnectionState.CONNECTED) palette.ok else palette.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        if (connection.bleState == BleConnectionState.CONNECTED ||
                            connection.bleState == BleConnectionState.CONNECTING
                        ) {
                            ActionChip(
                                label = "DISCONNECT",
                                bg = palette.bg,
                                fg = palette.rec,
                                border = palette.line,
                                isEnabled = !isFm1Busy,
                                onClick = onDisconnectBle,
                            )
                        } else {
                            ActionChip(
                                label = if (browser != null) "CHOOSE FM-1" else if (connection.bleScanning) "STOP SCAN" else "SCAN BLE",
                                bg = palette.bg,
                                fg = palette.text,
                                border = palette.line,
                                isEnabled = !isFm1Busy,
                                onClick = if (connection.bleScanning) onStopBleScan else onStartBleScan,
                            )
                        }
                    }

                    // Remembered FM-1 quick-connect
                    val lastAddr = config.lastBleAddress
                    val lastName = config.lastBleName
                    if (!lastAddr.isNullOrBlank() &&
                        connection.bleState == BleConnectionState.DISCONNECTED &&
                        !connection.usbFm1Connected
                    ) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(5.dp))
                                .background(palette.bg)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Last Bluetooth FM-1: ${lastName ?: "FM-1"}",
                                    color = palette.text,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                // (a browser's is only a number it made up)
                                if (browser == null) {
                                    Text(
                                        text = lastAddr,
                                        color = palette.dim,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                            ActionChip(
                                label = "CONNECT",
                                bg = palette.panel2,
                                fg = palette.ok,
                                isEnabled = !isFm1Busy,
                                onClick = { onConnectBle(lastAddr, lastName ?: "FM-1") },
                            )
                        }
                    }

                    // Discovered BLE MIDI devices
                    if (connection.discoveredBleDevices.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            connection.discoveredBleDevices.forEach { dev ->
                                BleDeviceRow(
                                    device = dev,
                                    isActive = dev.address == connection.bleDeviceAddress &&
                                        connection.bleState == BleConnectionState.CONNECTED,
                                    palette = palette,
                                    isEnabled = !isFm1Busy,
                                    onConnect = { onConnectBle(dev.address, dev.name) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (connection.lastTransportError != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = connection.lastTransportError,
                color = palette.warn,
                fontSize = 11.sp,
            )
        }

        if (!connection.bridgeStopped) {
            // Quick live actions
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionChip(
                    label = "RE-SYNC FM-1",
                    bg = palette.panel2,
                    fg = palette.text,
                    isEnabled = !isFm1Busy,
                    onClick = onResync,
                )
                ActionChip(
                    label = "REDRAW APC LEDS",
                    bg = palette.panel2,
                    fg = palette.text,
                    onClick = onRefreshApcLeds,
                )
            }
        }
    }
}

@Composable
private fun ApcDeviceCard(
    connection: ConnectionState,
    config: SpoolConfig,
    palette: SpoolUiPalette,
    accent: Color,
    isFm1Busy: Boolean,
    initialShowApcHelp: Boolean,
    onRefreshUsb: () -> Unit,
    onSelectUsbApc: (deviceId: Int) -> Unit,
    onSwapApcPorts: () -> Unit,
) {
    var showTroubleshooting by remember(initialShowApcHelp) { mutableStateOf(initialShowApcHelp) }

    SectionCard(
        title = "AKAI APC KEY 25 MK2  (USB MIDI)",
        palette = palette,
        trailing = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (connection.apcConnected) "READY" else "NOT DETECTED",
                    color = if (connection.apcConnected) palette.ok else palette.dim,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp,
                )
                ActionChip(
                    label = "RESCAN",
                    bg = palette.panel2,
                    fg = palette.text,
                    isEnabled = !isFm1Busy,
                    onClick = onRefreshUsb,
                )
            }
        },
    ) {
        if (connection.apcConnected) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = connection.apcDeviceName ?: "APC Key 25 MK2",
                        color = palette.ok,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Control: ${connection.apcControlPortLabel ?: "—"}   ·   Keys: ${connection.apcKeysPortLabel ?: "—"}",
                        color = palette.dim,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                ActionChip(
                    label = if (config.swapApcPorts) "PORTS SWAPPED" else "SWAP PORTS",
                    bg = if (config.swapApcPorts) accent else palette.panel2,
                    fg = if (config.swapApcPorts) palette.bg else palette.text,
                    onClick = onSwapApcPorts,
                )
            }
        } else {
            Text(
                text = "Plug in APC Key 25 MK2 via USB to enable pads, encoders, and piano keys.",
                color = palette.text,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }

        // Manual APC picker if multiple USB MIDI devices are attached
        val apcCandidates = connection.usbMidiDevices.filter { !it.isFm1Candidate }
        if (apcCandidates.isNotEmpty() && (!connection.apcConnected || apcCandidates.size > 1)) {
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                apcCandidates.forEach { dev ->
                    val isSelectedApc = connection.apcConnected && connection.apcDeviceId == dev.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.panel2)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = dev.name,
                                color = if (isSelectedApc) palette.ok else palette.text,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${dev.inputPortCount} in / ${dev.outputPortCount} out",
                                color = palette.dim,
                                fontSize = 10.sp,
                            )
                        }
                        if (!isSelectedApc) {
                            ActionChip(
                                label = "SELECT APC",
                                bg = palette.bg,
                                fg = palette.text,
                                border = palette.line,
                                onClick = { onSelectUsbApc(dev.id) },
                            )
                        }
                    }
                }
            }
        }

        // "Not showing?" troubleshooting callout
        Spacer(modifier = Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(7.dp))
                .background(palette.panel2)
                .border(
                    1.dp,
                    if (showTroubleshooting || !connection.apcConnected) accent.copy(alpha = 0.55f) else palette.line,
                    RoundedCornerShape(7.dp),
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showTroubleshooting = !showTroubleshooting }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.18f))
                            .border(1.dp, accent.copy(alpha = 0.7f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "?",
                            color = accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        text = "Not showing? Troubleshooting checklist",
                        color = palette.text,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = if (showTroubleshooting) "HIDE ▲" else "SHOW ▼",
                    color = palette.dim,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            if (showTroubleshooting) {
                HorizontalDivider(color = palette.line, thickness = 1.dp)
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    TroubleshootingStepRow(
                        number = "1",
                        title = "Test the cable on a computer first",
                        body = "Plug the APC into a laptop or desktop with the same cable to confirm it works as a MIDI device. Many USB cables are power-only and have no data lines.",
                        palette = palette,
                        accent = accent,
                    )
                    TroubleshootingStepRow(
                        number = "2",
                        title = "Watch the APC pads when plugging in",
                        body = "The pads and LEDs should blink once as soon as the keyboard gets power. If it stays completely dark, ${platformWords.noPower}",
                        palette = palette,
                        accent = accent,
                    )
                    TroubleshootingStepRow(
                        number = "3",
                        title = platformWords.securityTitle,
                        body = platformWords.securityBody,
                        palette = palette,
                        accent = accent,
                    )
                    TroubleshootingStepRow(
                        number = "4",
                        title = "Detected, but pads or keys don't react?",
                        body = "Tap Swap Ports above. ${platformWords.portsReversed}",
                        palette = palette,
                        accent = accent,
                    )
                }
            }
        }
    }
}

@Composable
private fun TroubleshootingStepRow(
    number: String,
    title: String,
    body: String,
    palette: SpoolUiPalette,
    accent: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 1.dp)
                .size(18.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(palette.bg)
                .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number,
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = palette.text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = body,
                color = palette.dim,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
        }
    }
}

@Composable
private fun BackgroundServiceCard(
    connection: ConnectionState,
    palette: SpoolUiPalette,
    isFm1Busy: Boolean,
    onStartBackgroundService: () -> Unit,
    onStopBackgroundService: () -> Unit,
) {
    // (without a service of its own the bridge runs as long as the app is on screen)
    val inBackground = connection.serviceRunningInBackground
    val asGoodAsItGets = inBackground || !platformWords.hasBackgroundService
    SectionCard(
        title = if (platformWords.hasBackgroundService) "BACKGROUND BRIDGE SERVICE" else "MIDI BRIDGE",
        palette = palette,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val dotColor = when {
                    connection.bridgeStopped -> palette.rec
                    asGoodAsItGets -> palette.ok
                    else -> palette.warn
                }
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Column {
                    Text(
                        text = when {
                            connection.bridgeStopped -> "Stopped"
                            inBackground -> "Running in Background"
                            asGoodAsItGets -> "Running"
                            else -> "Active in App Only"
                        },
                        color = palette.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = when {
                            connection.bridgeStopped -> "Tap Start Bridge to reconnect USB & Bluetooth MIDI."
                            inBackground -> "Keeps APC & FM-1 linked while screen is off."
                            asGoodAsItGets -> platformWords.runsUntil
                            else -> "Tap Start Service to keep bridge alive in background."
                        },
                        color = palette.dim,
                        fontSize = 11.sp,
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (connection.bridgeStopped || !asGoodAsItGets) {
                ActionChip(
                    label = if (connection.bridgeStopped) "START BRIDGE" else "START SERVICE",
                    bg = palette.ok,
                    fg = palette.bg,
                    onClick = onStartBackgroundService,
                )
            } else {
                ActionChip(
                    label = "STOP BRIDGE",
                    bg = palette.panel2,
                    fg = palette.rec,
                    border = palette.rec.copy(alpha = 0.5f),
                    isEnabled = !isFm1Busy,
                    onClick = onStopBackgroundService,
                )
            }
        }
    }
}

@Composable
private fun SettingsTabContent(
    config: SpoolConfig,
    palette: SpoolUiPalette,
    onUpdateConfig: ((SpoolConfig) -> SpoolConfig) -> Unit,
    mirrorFacts: (suspend () -> MirrorFacts)?,
    modifier: Modifier = Modifier,
) {
    var showLicences by remember { mutableStateOf(false) }
    if (showLicences) return LicencesPage(palette, onBack = { showLicences = false }, modifier)
    Row(
        modifier = modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Left column: Controller behavior
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionCard(title = "CONTROLLER & ENCODERS", palette = palette) {
                ConfigCycleRow(
                    label = "Encoder Format",
                    value = config.encoderFormat.label,
                    palette = palette,
                    onClick = {
                        onUpdateConfig {
                            it.copy(
                                encoderFormat = if (it.encoderFormat == EncoderFormat.SIGNED) {
                                    EncoderFormat.OFFSET
                                } else {
                                    EncoderFormat.SIGNED
                                },
                            )
                        }
                    },
                )
                ConfigCycleRow(
                    label = "Knob Sensitivity",
                    value = "${config.sensitivity}x",
                    palette = palette,
                    onClick = {
                        onUpdateConfig { it.copy(sensitivity = if (it.sensitivity == 1) 2 else 1) }
                    },
                )
                ConfigCycleRow(
                    label = "Default Drum Kit Track",
                    value = "T${config.kitTrack}",
                    palette = palette,
                    onClick = {
                        onUpdateConfig { it.copy(kitTrack = (it.kitTrack % 8) + 1) }
                    },
                )
                ConfigCycleRow(
                    label = "Preset ▲ Arrow Direction",
                    value = if (config.presetUpDir < 0) "Prev (-1)" else "Next (+1)",
                    palette = palette,
                    onClick = {
                        onUpdateConfig { it.copy(presetUpDir = -it.presetUpDir) }
                    },
                )
                ConfigCycleRow(
                    label = "Delete Long-Hold",
                    value = "${config.deleteHoldMs / 1000.0} s",
                    palette = palette,
                    onClick = {
                        onUpdateConfig {
                            val next = when (it.deleteHoldMs) {
                                1500L -> 2000L
                                2000L -> 3000L
                                3000L -> 4000L
                                else -> 1500L
                            }
                            it.copy(deleteHoldMs = next)
                        }
                    },
                )
            }
        }

        // Right column: Display, Meters & App
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionCard(title = "DISPLAY, METERS & APP", palette = palette) {
                ConfigCycleRow(
                    label = "Display Theme",
                    value = Themes.find(config.displayTheme)?.label ?: "Follow FM-1",
                    palette = palette,
                    onClick = {
                        onUpdateConfig {
                            val all = listOf(null, Themes.BW.id, Themes.TAPE_DECK.id, Themes.BLUEPRINT.id)
                            it.copy(displayTheme = all[(all.indexOf(it.displayTheme) + 1) % all.size])
                        }
                    },
                )
                ConfigCycleRow(
                    label = "FM-1's Screen",
                    value = if (config.showFm1Screen) "ON" else "OFF",
                    palette = palette,
                    onClick = {
                        onUpdateConfig { it.copy(showFm1Screen = !it.showFm1Screen) }
                    },
                )
                if (LocalWindowForm.current.isLarge) {
                    ConfigCycleRow(
                        label = "Pads & Buttons on Screen",
                        value = if (config.showPads) "ON" else "OFF",
                        palette = palette,
                        onClick = {
                            onUpdateConfig { it.copy(showPads = !it.showPads) }
                        },
                    )
                }
                ConfigCycleRow(
                    label = "Show Stopped Meters",
                    value = if (config.showStoppedMeters) "ON" else "OFF",
                    palette = palette,
                    onClick = {
                        onUpdateConfig { it.copy(showStoppedMeters = !it.showStoppedMeters) }
                    },
                )
                ConfigCycleRow(
                    label = "Meter Update Rate",
                    value = "${config.meterMs} ms",
                    palette = palette,
                    onClick = {
                        onUpdateConfig {
                            val next = when (it.meterMs) {
                                67 -> 50
                                50 -> 100
                                else -> 67
                            }
                            it.copy(meterMs = next)
                        }
                    },
                )
                ConfigCycleRow(
                    label = "Keep Screen On",
                    value = if (config.keepScreenOn) "ON" else "OFF",
                    palette = palette,
                    onClick = {
                        onUpdateConfig { it.copy(keepScreenOn = !it.keepScreenOn) }
                    },
                )
                ConfigCycleRow(
                    label = "Auto-Reconnect Bluetooth",
                    value = if (config.autoReconnectBle) "ON" else "OFF",
                    palette = palette,
                    onClick = {
                        onUpdateConfig { it.copy(autoReconnectBle = !it.autoReconnectBle) }
                    },
                )
                ConfigCycleRow(
                    label = "Swap APC MIDI Ports",
                    value = if (config.swapApcPorts) "SWAPPED" else "DEFAULT",
                    palette = palette,
                    onClick = {
                        onUpdateConfig { it.copy(swapApcPorts = !it.swapApcPorts) }
                    },
                )
            }

            if (mirrorFacts != null) MirrorFactsLine(mirrorFacts, palette)

            Row(modifier = Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "SPOOL-8 v0.19.0",
                    color = palette.faint,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
                val links = LocalUriHandler.current
                FooterLink("Licenses", palette) { showLicences = true }
                // (a device may have nothing that opens pages)
                FooterLink("Privacy Policy", palette) { runCatching { links.openUri(PRIVACY_POLICY) } }
            }
        }
    }
}

/** How the FM-1's screen draws on this device, for somebody who has a slow one to read out. */
@Composable
private fun MirrorFactsLine(ask: suspend () -> MirrorFacts, palette: SpoolUiPalette) {
    var facts by remember { mutableStateOf<MirrorFacts?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            facts = ask()
            delay(1000L)
        }
    }
    val line = facts?.line ?: return
    Text(text = line, color = palette.faint, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
private fun FooterLink(text: String, palette: SpoolUiPalette, onClick: () -> Unit) {
    Text(
        text = text,
        color = palette.dim,
        fontSize = 11.sp,
        textDecoration = TextDecoration.Underline,
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp),
    )
}

@Composable
private fun SectionCard(
    title: String,
    palette: SpoolUiPalette,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(palette.panel)
            .border(1.dp, palette.line, RoundedCornerShape(8.dp))
            .padding(11.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = palette.dim,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.7.sp,
                // (on a narrow card the title takes a second line, and what follows it stays whole)
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            trailing?.invoke()
        }
        Spacer(modifier = Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun SubSectionBox(
    palette: SpoolUiPalette,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(7.dp))
            .background(palette.panel2)
            .border(1.dp, palette.line, RoundedCornerShape(7.dp))
            .padding(9.dp),
    ) {
        content()
    }
}

@Composable
private fun BleDeviceRow(
    device: DiscoveredBleDevice,
    isActive: Boolean,
    palette: SpoolUiPalette,
    isEnabled: Boolean,
    onConnect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(palette.bg)
            .clickable(enabled = isEnabled, onClick = onConnect)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                color = if (isActive) palette.ok else palette.text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${device.address}  ·  ${device.rssi} dBm" +
                    if (device.advertisesMidiService) "  ·  BLE MIDI" else "",
                color = palette.dim,
                fontSize = 10.sp,
                maxLines = 1,
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        ActionChip(
            label = if (isActive) "CONNECTED" else "CONNECT",
            bg = palette.panel2,
            fg = if (isActive) palette.ok else palette.text,
            isEnabled = isEnabled,
            onClick = onConnect,
        )
    }
}

@Composable
private fun ConfigCycleRow(
    label: String,
    value: String,
    palette: SpoolUiPalette,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(palette.panel2)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = palette.dim,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = value,
            color = palette.text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** How much is left of a control that is off for now. */
private const val OFF_ALPHA = 0.4f

@Composable
private fun ActionChip(
    label: String,
    bg: Color,
    fg: Color,
    border: Color? = null,
    isEnabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .alpha(if (isEnabled) 1f else OFF_ALPHA)
            .clip(shape)
            .background(bg)
            .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)
            .clickable(enabled = isEnabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
            maxLines = 1,
        )
    }
}

// -----------------------------------------------------------------------------
// Previews
// -----------------------------------------------------------------------------

@Preview(
    name = "Devices Tab — USB FM-1 & APC Troubleshooting Open",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun DevicesTabPreview() {
    Spool8Theme {
        ConnectionSettingsOverlay(
            dashboard = SpoolDashboardState(
                linkStatus = LinkStatus.LINKED,
                fwVersion = "v0.43",
                linkDotRgb = LcpConstants.STATUS_OK,
            ),
            connection = ConnectionState(
                activeFm1Transport = ActiveFm1Transport.USB,
                usbFm1Connected = true,
                usbFm1DeviceId = 1,
                usbFm1DeviceName = "SPOOL-8 FM-1",
                apcConnected = false,
                serviceRunningInBackground = true,
                bridgeStopped = false,
                usbMidiDevices = listOf(
                    UsbMidiDeviceSummary(
                        id = 1,
                        name = "SPOOL-8 FM-1",
                        manufacturer = "SPOOL-8",
                        inputPortCount = 1,
                        outputPortCount = 1,
                        portNames = listOf("Port 1 (#0 IN)", "Port 1 (#0 OUT)"),
                        isApcCandidate = false,
                        isFm1Candidate = true,
                    ),
                ),
            ),
            config = SpoolConfig(),
            hasBluetoothPermissions = true,
            initialTab = ControlCenterTab.DEVICES,
            initialShowApcHelp = true,
            onRequestPermissions = {},
            onSetFm1TransportPreference = {},
            onStartBleScan = {},
            onStopBleScan = {},
            onConnectBle = { _, _ -> },
            onDisconnectBle = {},
            onRefreshUsb = {},
            onSelectUsbApc = {},
            onConnectUsbFm1 = {},
            onDisconnectUsbFm1 = {},
            onUpdateConfig = {},
            onResync = {},
            onRefreshApcLeds = {},
            onStartBackgroundService = {},
            onStopBackgroundService = {},
            onOpenGuide = {},
            onDismiss = {},
        )
    }
}

@Preview(
    name = "Devices Tab — Bridge Stopped (Restartable)",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun DevicesStoppedPreview() {
    Spool8Theme {
        ConnectionSettingsOverlay(
            dashboard = SpoolDashboardState(
                linkStatus = LinkStatus.OFFLINE,
                linkDotRgb = LcpConstants.STATUS_WARN,
            ),
            connection = ConnectionState(
                bridgeStopped = true,
                serviceRunningInBackground = false,
            ),
            config = SpoolConfig(lastBleAddress = "AA:BB:CC:DD:EE:FF", lastBleName = "SPOOL-8 FM-1"),
            hasBluetoothPermissions = true,
            initialTab = ControlCenterTab.DEVICES,
            onRequestPermissions = {},
            onSetFm1TransportPreference = {},
            onStartBleScan = {},
            onStopBleScan = {},
            onConnectBle = { _, _ -> },
            onDisconnectBle = {},
            onRefreshUsb = {},
            onSelectUsbApc = {},
            onConnectUsbFm1 = {},
            onDisconnectUsbFm1 = {},
            onUpdateConfig = {},
            onResync = {},
            onRefreshApcLeds = {},
            onStartBackgroundService = {},
            onStopBackgroundService = {},
            onOpenGuide = {},
            onDismiss = {},
        )
    }
}

@Preview(
    name = "Settings Tab",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun SettingsTabPreview() {
    Spool8Theme {
        ConnectionSettingsOverlay(
            dashboard = SpoolDashboardState(linkStatus = LinkStatus.LINKED, fwVersion = "v0.43"),
            connection = ConnectionState(serviceRunningInBackground = true),
            config = SpoolConfig(),
            hasBluetoothPermissions = true,
            initialTab = ControlCenterTab.SETTINGS,
            onRequestPermissions = {},
            onSetFm1TransportPreference = {},
            onStartBleScan = {},
            onStopBleScan = {},
            onConnectBle = { _, _ -> },
            onDisconnectBle = {},
            onRefreshUsb = {},
            onSelectUsbApc = {},
            onConnectUsbFm1 = {},
            onDisconnectUsbFm1 = {},
            onUpdateConfig = {},
            onResync = {},
            onRefreshApcLeds = {},
            onStartBackgroundService = {},
            onStopBackgroundService = {},
            onOpenGuide = {},
            onDismiss = {},
        )
    }
}
