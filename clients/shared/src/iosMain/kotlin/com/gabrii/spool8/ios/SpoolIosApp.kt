package com.gabrii.spool8.ios

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.ComposeUIViewController
import com.gabrii.spool8.engine.DispatchLoop
import com.gabrii.spool8.engine.SpoolConfigStore
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.engine.UserDefaultsStore
import com.gabrii.spool8.hub.HubParts
import com.gabrii.spool8.hub.HubPlatform
import com.gabrii.spool8.library.IosFileExchange
import com.gabrii.spool8.library.IosFileStore
import com.gabrii.spool8.midi.CoreBluetoothMidiClient
import com.gabrii.spool8.midi.CoreMidiSystem
import com.gabrii.spool8.net.IosFetcher
import com.gabrii.spool8.session.SpoolSession
import com.gabrii.spool8.ui.SpoolApp
import com.gabrii.spool8.ui.SpoolAppState
import platform.Foundation.NSDate
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIViewController
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** The iPhone's app: one session for as long as it runs. Swift makes one, shows [viewController] and says when it comes and goes. */
class SpoolIosApp {
    private val loop = DispatchLoop()
    private lateinit var bluetooth: CoreBluetoothMidiClient
    private val app = SpoolAppState()
    private var isBluetoothAllowed by mutableStateOf(CoreBluetoothMidiClient.isAllowed())
    private var keepsScreenOn = false

    /** The bridge was let go of because the app left the screen, not by the person. */
    private var isPaused = false

    private val session: SpoolSession = SpoolSession(
        loop = loop,
        configStore = SpoolConfigStore(UserDefaultsStore()),
        usb = CoreMidiSystem(loop, withVirtual = NSProcessInfo.processInfo.environment["SPOOL_VIRTUAL_MIDI"] == "1"),
        ble = { listener -> CoreBluetoothMidiClient(loop, listener, ::onBluetoothAccess).also { bluetooth = it } },
        host = object : SpoolSession.Host {
            // (iOS has no service to start: the bridge runs while the app does)
            override fun keepRunning() = Unit
            override fun onLinksChanged(anyLinked: Boolean) = Unit
            override fun onDashboardChanged(dashboard: SpoolDashboardState) = Unit
        },
    )

    private val parts = HubParts(
        HubPlatform(IosFetcher(), IosFileStore(), IosFileExchange(), now = { (NSDate().timeIntervalSince1970 * 1000).toLong() }),
    )

    fun start() {
        session.start()
        parts.onSession(session)
    }

    fun viewController(): UIViewController = ComposeUIViewController {
        SpoolApp(
            svc = session,
            app = app,
            hasBtPermissions = isBluetoothAllowed,
            onRequestPermissions = ::askForBluetooth,
            onStartBridge = session::startOrRestartBridge,
            onStopBridge = session::stopBridge,
            onKeepScreenOn = { on ->
                keepsScreenOn = on
                UIApplication.sharedApplication.idleTimerDisabled = on
            },
            hub = parts.hub,
        )
    }

    fun didBecomeActive() {
        UIApplication.sharedApplication.idleTimerDisabled = keepsScreenOn
        session.setUiVisible(true)
        if (isPaused) {
            isPaused = false
            session.startOrRestartBridge()
        }
    }

    /**
     * iOS puts the app to sleep some seconds after it left the screen, and hands it all that the APC sent in the meantime when
     * it wakes: old turns and keys, played at once. So the bridge lets go of both here and links again in [didBecomeActive].
     */
    fun didEnterBackground() {
        session.setUiVisible(false)
        if (session.isBridgeStopped()) return
        val application = UIApplication.sharedApplication
        var task = UIBackgroundTaskInvalid
        val end = {
            if (task != UIBackgroundTaskInvalid) application.endBackgroundTask(task)
            task = UIBackgroundTaskInvalid
        }
        task = application.beginBackgroundTaskWithExpirationHandler(end)
        // (an install goes on for as long as iOS lets it, and nobody plays meanwhile)
        if (session.fm1.isTaken.value) return
        isPaused = true
        session.stopBridge()
        // (after the goodbye, which is on the loop already, and with time for it to go out)
        loop.postDelayed(LoopTask { dispatch_async(dispatch_get_main_queue(), end) }, 500L)
    }

    private fun askForBluetooth() {
        if (CoreBluetoothMidiClient.isDenied()) {
            val settings = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
            UIApplication.sharedApplication.openURL(settings, emptyMap<Any?, Any?>(), null)
        } else {
            loop.post { bluetooth.askPermission() }
        }
    }

    private fun onBluetoothAccess(): Unit = dispatch_async(dispatch_get_main_queue()) {
        isBluetoothAllowed = CoreBluetoothMidiClient.isAllowed()
    }
}
