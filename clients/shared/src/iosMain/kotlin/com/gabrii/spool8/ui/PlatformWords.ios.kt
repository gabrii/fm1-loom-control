package com.gabrii.spool8.ui

import androidx.compose.ui.platform.UriHandler
import platform.UIKit.UIDevice
import platform.UIKit.UIUserInterfaceIdiomPad

private val device = if (UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad) "iPad" else "iPhone"

internal actual val platformWords = PlatformWords(
    device = device,
    here = "this $device",
    hasBackgroundService = false,
    noPower = "your $device isn't giving it the 500 mA it asks for — plug it in through a powered USB-C hub.",
    securityTitle = "Let the $device use it",
    securityBody = "Unlock your $device before connecting, and tap Allow if it asks whether the accessory may connect.",
    portsReversed = "Some USB hubs expose the Control and Keys MIDI ports in reverse order.",
    newerApp = "Update the app in TestFlight.",
    getNewerApp = "Open TestFlight",
)

internal actual fun openNewerApp(links: UriHandler) {
    runCatching { links.openUri("https://testflight.apple.com/join/mPmZH6jE") }
}
