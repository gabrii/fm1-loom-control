package com.gabrii.spool8.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.ApcUi
import com.gabrii.spool8.engine.BleConnectionState
import com.gabrii.spool8.engine.ConnectionState
import com.gabrii.spool8.engine.SpoolConfig
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.hub.SpoolHub
import com.gabrii.spool8.mirror.MirrorPicture
import com.gabrii.spool8.mirror.MirrorStatus
import com.gabrii.spool8.session.SpoolSession
import com.gabrii.spool8.ui.backups.mustStay
import com.gabrii.spool8.ui.theme.Spool8Theme
import com.gabrii.spool8.ui.update.LocalUpdateSign
import com.gabrii.spool8.ui.update.UpdateScreen
import com.gabrii.spool8.ui.update.UpdateSignAction
import com.gabrii.spool8.update.UpdateState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Which of the screens is open. Kept by the platform's side, so that it outlives the screens' own life. */
class SpoolAppState {
    var activeOverlayTab by mutableStateOf<ControlCenterTab?>(null)
    var showGuide by mutableStateOf(false)

    /** What the FM-1 runs, and a newer one for it. */
    var showUpdate by mutableStateOf(false)
    var showSplash by mutableStateOf(true)
    internal var lastGuideTabIndex by mutableIntStateOf(0)
    internal var lastGuideActionIndex by mutableIntStateOf(0)
}

private val noDashboard = MutableStateFlow(SpoolDashboardState())
private val noConnection = MutableStateFlow(ConnectionState())
private val noConfig = MutableStateFlow(SpoolConfig())
private val noApc = MutableStateFlow(ApcUi())
private val noMirror = MutableStateFlow(MirrorPicture())
private val noMirrorStatus = MutableStateFlow(MirrorStatus.WAITING)
private val noUpdate = MutableStateFlow(UpdateState())
private val notTaken = MutableStateFlow(false)

/** As the Devices screen says it. */
private const val FM1_BUSY = "FM-1 busy: installing or copying"

/** As the firmware screen does. */
internal const val FM1_ASKED = "Looking at your FM-1…"

/** The whole app, on any platform. [svc] is null until the platform has it running. */
@Composable
fun SpoolApp(
    svc: SpoolSession?,
    app: SpoolAppState,
    hasBtPermissions: Boolean,
    onRequestPermissions: () -> Unit,
    onStartBridge: () -> Unit,
    onStopBridge: () -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    hub: SpoolHub? = null,
    /** The app's ground became light, or dark again: what the system draws over it has to follow. */
    onLightGround: (Boolean) -> Unit = {},
) {
    Spool8Theme {
        InWindow {
            CompositionLocalProvider(LocalScreenEdges provides screenEdges()) {
                SpoolScreens(svc, app, hasBtPermissions, onRequestPermissions, onStartBridge, onStopBridge, onKeepScreenOn, hub, onLightGround)
            }
        }
    }
}

@Composable
private fun SpoolScreens(
    svc: SpoolSession?,
    app: SpoolAppState,
    hasBtPermissions: Boolean,
    onRequestPermissions: () -> Unit,
    onStartBridge: () -> Unit,
    onStopBridge: () -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    hub: SpoolHub?,
    onLightGround: (Boolean) -> Unit,
) {
    val dashboard by (svc?.dashboardState ?: noDashboard).collectAsState()
    val connection by (svc?.connectionState ?: noConnection).collectAsState()
    // (a state of its own for each: the session's would begin with what there was without one)
    val config by key(svc) { (svc?.config ?: noConfig).collectAsState() }
    val palette = remember(dashboard.theme) { spoolPaletteFor(dashboard.theme) }
    LaunchedEffect(palette.isLight) { onLightGround(palette.isLight) }
    val isLarge = LocalWindowForm.current.isLarge
    val isApcShown = isLarge && config.showPads
    DisposableEffect(svc, isApcShown) {
        if (isApcShown) svc?.setApcShown(true)
        onDispose { if (isApcShown) svc?.setApcShown(false) }
    }

    BackHandler(enabled = app.showGuide || app.showUpdate || app.activeOverlayTab != null) {
        if (app.showGuide) {
            app.showGuide = false
        } else if (app.showUpdate) {
            app.showUpdate = false
        } else if (app.activeOverlayTab != null) {
            app.activeOverlayTab = null
        }
    }

    val isMirrorShown = config.showFm1Screen // (as it was, when the effect ends: the state has changed by then)
    DisposableEffect(svc, isMirrorShown) {
        if (isMirrorShown) svc?.setMirrorShown(true)
        onDispose { if (isMirrorShown) svc?.setMirrorShown(false) }
    }

    // (only these two: how far an install is changes many times a second)
    val update = hub?.update?.state ?: noUpdate
    val sign by remember(update) { update.map { it.sign }.distinctUntilChanged() }.collectAsState(null)
    // (put off or not: the place of the FM-1's screen has to say why it is empty)
    val toInstall by remember(update) { update.map { it.copy(isPutOff = false).sign }.distinctUntilChanged() }.collectAsState(null)
    val isInstalling by remember(update) { update.map { it.work?.isRunning == true }.distinctUntilChanged() }.collectAsState(false)

    // (one in its update mode is asked what it waits for, which may take ten seconds)
    val isOnlyAsked by remember(update) {
        update.map { it.isLooking && it.work?.isRunning != true && it.fm1?.isUpdating != false }.distinctUntilChanged()
    }.collectAsState(false)

    val isFm1Busy by (svc?.fm1?.isTaken ?: notTaken).collectAsState()

    val mustStay = hub?.backups?.mustStay() == true // (a full backup goes back: its page stays open, and asks nothing of the person)
    LaunchedEffect(mustStay) {
        if (mustStay) {
            app.showGuide = false
            app.showUpdate = false
            app.activeOverlayTab = ControlCenterTab.BACKUPS
        }
    }

    val isScreenKeptOn = config.keepScreenOn || isInstalling || mustStay
    LaunchedEffect(isScreenKeptOn) { onKeepScreenOn(isScreenKeptOn) }

    // (the session looks for the FM-1 by itself while this is open)
    val isDevicesOpen = app.activeOverlayTab == ControlCenterTab.DEVICES && hasBtPermissions
    LaunchedEffect(svc, isDevicesOpen) { svc?.setDevicesOpen(isDevicesOpen) }

    // (only what it says: the picture itself changes many times a second)
    val messages = remember(svc, isMirrorShown) {
        (svc?.mirrorPicture ?: noMirror).map { if (isMirrorShown) it.message else null }.distinctUntilChanged()
    }
    val mirrorMessage = messages.collectAsState(null).value

    val isOverlaid = app.showGuide || app.showUpdate || app.activeOverlayTab != null
    val keyboard = if (!isLarge && LocalBrowserLinks.current == null) Modifier else Modifier.shortcuts(
        isOverlaid = isOverlaid,
        actions = ShortcutActions(
            onPress = { note, down -> svc?.pressApc(note, down) },
            onSelectTrack = { trackNumber1 -> svc?.selectTrack(trackNumber1) },
            onClose = {
                if (mustStay) {
                    // (nothing closes its page)
                } else if (isOverlaid) {
                    app.showGuide = false
                    app.showUpdate = false
                    app.activeOverlayTab = null
                } else if (dashboard.menu != null) {
                    svc?.withEngine { menuBack() }
                }
            },
        ),
    )

    val onNavigate = remember(svc) {
        PageActions(
            onOpenPage = { svc?.openPage(it) },
            onTurnPage = { svc?.turnPage(it) },
            onOpenSection = { svc?.withEngine { openSection(it) } },
            onOpenMenu = { svc?.withEngine { openMenu() } },
        )
    }

    val onOpenDevices = {
        app.showGuide = false
        app.activeOverlayTab = firstTab(hub?.backups?.state?.value)
        if (!connection.bridgeStopped) svc?.refreshUsbDevices()
    }

    // (a screen reader would go through both, the panel and what's under it)
    val underPanel = if (isOverlaid) Modifier.clearAndSetSemantics {} else Modifier
    val signAction = remember(sign) { sign?.let { UpdateSignAction(it) { app.showUpdate = true } } }
    Box(modifier = Modifier.fillMaxSize().then(keyboard)) {
        CompositionLocalProvider(LocalUpdateSign provides signAction) { SpoolDashboardScreen(
            state = when {
                isFm1Busy -> dashboard.copy(footerText = if (isOnlyAsked) FM1_ASKED else FM1_BUSY, footerProminent = true)
                else -> dashboard
            },
            activeTransport = connection.activeFm1Transport,
            bridgeStopped = connection.bridgeStopped,
            onSelectTrack = { trackNumber1 -> svc?.selectTrack(trackNumber1) },
            onToggleTrackMute = { trackNumber1 -> svc?.toggleTrackMute(trackNumber1) },
            onToggleTrackSolo = { trackNumber1 -> svc?.toggleTrackSolo(trackNumber1) },
            onSelectAuxTrack = { trackId0 -> svc?.selectAuxTrack(trackId0) },
            onAskOptions = { row -> svc?.withEngine { askOptions(row) } },
            onPick = { row, value -> svc?.pickOption(row, value) },
            onNavigate = onNavigate,
            onOpenDevices = { onOpenDevices() },
            onOpenSettings = {
                app.showGuide = false
                app.activeOverlayTab = ControlCenterTab.SETTINGS
            },
            onOpenGuide = {
                app.activeOverlayTab = null
                app.showGuide = true
            },
            large = if (!isLarge) LargeScreen() else LargeScreen(
                apc = if (isApcShown) (svc?.apcState ?: noApc).collectAsState().value else null,
                onApc = ApcActions(
                    onPress = { note, down -> svc?.pressApc(note, down) },
                    onTapWithShift = { note -> svc?.tapApcWithShift(note) },
                    onTapSustain = { svc?.tapSustain() },
                ),
                onShowApc = { shown -> svc?.updateConfig { it.copy(showPads = shown) } },
                onTurnKnob = { knob, clicks -> svc?.turnKnob(knob, clicks) },
            ),
            modifier = underPanel,
            mirror = MirrorPlace(
                onShow = { shown -> svc?.updateConfig { it.copy(showFm1Screen = shown) } },
                message = if (mirrorMessage == null) null else { place -> MirrorMessage(mirrorMessage, place) },
                screen = if (!isMirrorShown) null else { place, knobs ->
                    val picture by (svc?.mirrorPicture ?: noMirror).collectAsState()
                    val status by (svc?.mirrorStatus ?: noMirrorStatus).collectAsState()
                    val isConnected = connection.activeFm1Transport != ActiveFm1Transport.NONE || connection.bleState == BleConnectionState.CONNECTING
                    val case = MirrorCase(
                        status, dashboard.linkStatus, isConnected, connection.bridgeStopped, isFm1Busy, isOnlyAsked, toInstall, picture.regions.isNotEmpty(),
                    )
                    val links = LocalUriHandler.current
                    val onAct: (MirrorAction) -> Unit = {
                        when (it) {
                            MirrorAction.DEVICES -> onOpenDevices()
                            MirrorAction.FIRMWARE -> app.showUpdate = true
                            MirrorAction.TRY_AGAIN -> svc?.tryMirrorAgain()
                            MirrorAction.NEWER_APP -> openNewerApp(links)
                        }
                    }
                    // (the button to the firmware's page, where the platform has that)
                    val says = mirrorSays(case).let { if (it?.action == MirrorAction.FIRMWARE && hub == null) it.copy(action = null) else it }
                    MirrorView(
                        picture, says, onAct, palette, dashboard.pages, onNavigate,
                        notice = dashboard.footerText.takeIf { dashboard.footerProminent }, place, knobs,
                    )
                },
            ),
        ) }

        dashboard.menu?.let { menu ->
            BackHandler(enabled = !isOverlaid) { svc?.withEngine { menuBack() } }
            MenuPanel(palette, onDismiss = { svc?.withEngine { menuClose() } }) {
                MenuScreen(
                    menu = menu,
                    state = dashboard,
                    onTap = { row -> svc?.withEngine { menuTap(row) } },
                    onTurn = { row, delta -> svc?.withEngine { menuTurn(row, delta) } },
                    onAskOptions = { row -> svc?.withEngine { askOptions(row) } },
                    onPick = { row, value -> svc?.pickOption(row, value) },
                    onBack = { svc?.withEngine { menuBack() } },
                    onClose = { svc?.withEngine { menuClose() } },
                    onConfirm = { svc?.withEngine { menuConfirm() } },
                    modifier = underPanel,
                )
            }
        }

        val openTab = app.activeOverlayTab
        if (openTab != null) {
            MenuPanel(palette, onDismiss = { if (!mustStay) app.activeOverlayTab = null }) {
                ConnectionSettingsOverlay(
                    dashboard = dashboard,
                    connection = connection,
                    config = config,
                    hasBluetoothPermissions = hasBtPermissions,
                    initialTab = openTab,
                    onSelectTab = { app.activeOverlayTab = it },
                    onRequestPermissions = onRequestPermissions,
                    onSetFm1TransportPreference = { pref ->
                        svc?.setFm1TransportPreference(pref)
                    },
                    onStartBleScan = { svc?.startBleScan() },
                    onStopBleScan = { svc?.stopBleScan() },
                    onConnectBle = { addr, name -> svc?.connectBle(addr, name) },
                    onDisconnectBle = { svc?.disconnectBle() },
                    onRefreshUsb = { svc?.refreshUsbDevices() },
                    onSelectUsbApc = { id -> svc?.selectUsbApc(id) },
                    onConnectUsbFm1 = { id -> svc?.connectUsbFm1(id) },
                    onDisconnectUsbFm1 = { svc?.disconnectUsbFm1() },
                    onUpdateConfig = { transform -> svc?.updateConfig(transform) },
                    onResync = { svc?.requestResync() },
                    onRefreshApcLeds = { svc?.refreshApcLeds() },
                    onStartBackgroundService = onStartBridge,
                    onStopBackgroundService = onStopBridge,
                    onOpenGuide = {
                        app.activeOverlayTab = null
                        app.showGuide = true
                    },
                    onDismiss = { app.activeOverlayTab = null },
                    hub = hub,
                    onOpenUpdate = {
                        app.activeOverlayTab = null
                        app.showUpdate = true
                    },
                    isFm1Busy = isFm1Busy,
                    mirrorFacts = svc?.let { it::mirrorFacts },
                )
            }
        }

        if (app.showUpdate && hub != null) {
            MenuPanel(palette, onDismiss = { app.showUpdate = false }) {
                UpdateScreen(hub.update, palette, onDismiss = { app.showUpdate = false })
            }
        }

        if (app.showGuide) {
            SpoolGuideOverlay(
                theme = dashboard.theme,
                initialTabIndex = app.lastGuideTabIndex,
                initialActionIndex = app.lastGuideActionIndex,
                onSelectionChanged = { tabIdx, actionIdx ->
                    app.lastGuideTabIndex = tabIdx
                    app.lastGuideActionIndex = actionIdx
                },
                onDismiss = { app.showGuide = false },
            )
        }

        if (app.showSplash) {
            SpoolSplashScreen(
                onFinished = { app.showSplash = false },
            )
        }
    }
}
