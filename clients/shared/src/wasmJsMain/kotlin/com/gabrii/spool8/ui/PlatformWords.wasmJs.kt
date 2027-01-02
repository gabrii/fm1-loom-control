package com.gabrii.spool8.ui

import androidx.compose.ui.platform.UriHandler
import kotlinx.browser.window

internal actual val platformWords = PlatformWords(
    device = "computer",
    here = "this browser",
    keptHere = "Kept in this browser. Download a copy to be safe.",
    stay = "Don't leave this tab until it's done",
    howToLeave = "Don't close or reload this tab, switch to another one or let the computer sleep.",
    hasBackgroundService = false,
    runsUntil = "Goes on behind other windows and tabs too, as long as this page is open.",
    noPower = "the computer isn't giving it the 500 mA it asks for: plug it in through a powered USB hub.",
    securityTitle = "Close other music programs",
    securityBody = "On Windows only one program at a time can use a MIDI device. A Mac laptop may ask whether the accessory may connect.",
    portsReversed = "Some computers list the Control and Keys MIDI ports in reverse order.",
    newerApp = "Load this page again to get the newest one.",
    getNewerApp = "Load it again",
)

internal actual fun openNewerApp(links: UriHandler) = window.location.reload()
