package com.gabrii.spool8.web

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.ComposeViewport
import com.gabrii.spool8.engine.BrowserLoop
import com.gabrii.spool8.engine.LocalStorageStore
import com.gabrii.spool8.engine.SpoolConfigStore
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.hub.HubParts
import com.gabrii.spool8.hub.HubPlatform
import com.gabrii.spool8.library.BrowserFileExchange
import com.gabrii.spool8.library.BrowserFileStore
import com.gabrii.spool8.midi.WebBluetoothMidiClient
import com.gabrii.spool8.midi.WebMidiSystem
import com.gabrii.spool8.net.BrowserFetcher
import com.gabrii.spool8.resources.Res
import com.gabrii.spool8.resources.symbols
import com.gabrii.spool8.session.SpoolSession
import com.gabrii.spool8.ui.BrowserLinks
import com.gabrii.spool8.ui.ControlCenterTab
import com.gabrii.spool8.ui.LocalBrowserLinks
import com.gabrii.spool8.ui.SpoolApp
import com.gabrii.spool8.ui.SpoolAppState
import com.gabrii.spool8.ui.MidiAccess
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.preloadFont
import org.w3c.dom.events.Event

/** The browser's app: one session for as long as the page is open. */
private class SpoolWebApp {
    private val loop = BrowserLoop()
    private val app = SpoolAppState()
    private var midiAccess by mutableStateOf(MidiAccess.TO_ASK)
    private var hasSymbols by mutableStateOf(false)
    private var keepsScreenOn = false

    private val midi = WebMidiSystem(loop, ::onMidiAccess)

    private val session: SpoolSession = SpoolSession(
        loop = loop,
        configStore = SpoolConfigStore(LocalStorageStore()),
        usb = midi,
        ble = { listener -> WebBluetoothMidiClient(loop, listener, ::onFm1Chosen) },
        host = object : SpoolSession.Host {
            override fun keepRunning() = Unit
            override fun onLinksChanged(anyLinked: Boolean) = Unit
            override fun onDashboardChanged(dashboard: SpoolDashboardState) = Unit
        },
    )

    private val parts = HubParts(HubPlatform(BrowserFetcher(), BrowserFileStore(), BrowserFileExchange(), now = { millisNow().toLong() }))

    private fun onFm1Chosen(address: String, name: String) = session.connectBle(address, name)

    private fun onMidiAccess(access: MidiAccess) {
        midiAccess = access
    }

    @OptIn(ExperimentalComposeUiApi::class, ExperimentalResourceApi::class)
    fun run() {
        session.start()
        parts.onSession(session)
        midi.begin()
        // A first visit starts where the devices are allowed
        if (!wasHere()) app.activeOverlayTab = ControlCenterTab.DEVICES
        session.setUiVisible(isPageVisible())
        document.addEventListener("visibilitychange") {
            session.setUiVisible(isPageVisible())
            if (isPageVisible() && keepsScreenOn) keepScreenOn(true) // (the browser lets go of it with the page)
        }
        // (the FM-1 would be left in the middle of an install or a copy)
        window.addEventListener("beforeunload") { if (session.fm1.isTaken.value) askBeforeLeaving(it) }
        // The goodbye goes out before the page is gone; one that comes back from the browser's memory links again
        var isPaused = false
        window.addEventListener("pagehide") {
            isPaused = !session.isBridgeStopped() && session.stopBridge()
            loop.runPosted()
        }
        window.addEventListener("pageshow") {
            if (isPaused) session.startOrRestartBridge()
            isPaused = false
        }
        ComposeViewport("app") {
            // The symbols come first, or Compose would look for them on a server
            val symbols by preloadFont(Res.font.symbols)
            val fonts = LocalFontFamilyResolver.current
            LaunchedEffect(symbols) {
                fonts.preload(FontFamily(symbols ?: return@LaunchedEffect))
                hasSymbols = true
            }
            if (!hasSymbols) return@ComposeViewport
            val links = BrowserLinks(midiAccess, WebBluetoothMidiClient.isSupported(), onAllowMidi = midi::ask)
            CompositionLocalProvider(LocalBrowserLinks provides links) {
                SpoolApp(
                    svc = session,
                    app = app,
                    hasBtPermissions = true,
                    onRequestPermissions = {},
                    onStartBridge = session::startOrRestartBridge,
                    onStopBridge = session::stopBridge,
                    onKeepScreenOn = { on ->
                        keepsScreenOn = on
                        keepScreenOn(on)
                    },
                    hub = parts.hub,
                )
            }
            LaunchedEffect(Unit) {
                document.getElementById("loading")?.remove()
                focusApp()
            }
        }
    }
}

/** The keyboard is the app's from the start, not only after a click on it. */
private fun focusApp(): Unit = js(
    """{
        const find = root => root.querySelector('canvas') ||
            [...root.querySelectorAll('*')].map(e => e.shadowRoot && find(e.shadowRoot)).find(Boolean);
        const canvas = find(document);
        if (canvas) canvas.focus();
    }""",
)

/** The browser asks, in its own words, whether the page is really to be closed or loaded again. */
private fun askBeforeLeaving(event: Event): Unit = js("{ event.preventDefault(); event.returnValue = true; }")

private fun millisNow(): Double = js("Date.now()")

private fun isPageVisible(): Boolean = js("document.visibilityState === 'visible'")

/** Whether the app was opened in this browser before; from now on it was. */
private fun wasHere(): Boolean = js(
    "{ try { const was = localStorage.getItem('loom8.seen'); localStorage.setItem('loom8.seen', '1'); return was !== null } catch (e) { return false } }",
)

private fun keepScreenOn(on: Boolean): Unit = js(
    """{
        const old = globalThis.spool8Awake;
        globalThis.spool8Awake = null;
        if (old) old.then(lock => lock && lock.release());
        if (on && navigator.wakeLock) globalThis.spool8Awake = navigator.wakeLock.request('screen').catch(() => null);
    }""",
)

fun main() = SpoolWebApp().run()
