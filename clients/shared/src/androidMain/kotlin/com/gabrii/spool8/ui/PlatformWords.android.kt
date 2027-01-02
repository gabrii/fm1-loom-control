package com.gabrii.spool8.ui

import android.content.res.Resources
import androidx.compose.ui.platform.UriHandler

// (Android's own line between the two)
private val isTablet = Resources.getSystem()?.configuration?.let { it.smallestScreenWidthDp >= 600 } == true

internal actual val platformWords = PlatformWords(
    device = "phone",
    here = if (isTablet) "this tablet" else "this phone",
    hasBackgroundService = true,
    noPower = "your phone's USB-C port cannot supply the 500 mA it asks for — plug it in through a powered USB-C hub or power splitter.",
    securityTitle = "Check phone USB security settings",
    securityBody = "Unlock your phone before connecting, and verify that features like Samsung Auto Blocker or USB data restrictions aren't blocking external devices.",
    portsReversed = "Some Android devices and USB hubs expose the Control and Keys MIDI ports in reverse order.",
    newerApp = "Update the app, in Google Play or from the site, whichever you have it from.",
    getNewerApp = "Get the new app",
)

// (a phone may have nothing that opens pages)
internal actual fun openNewerApp(links: UriHandler) {
    runCatching { links.openUri("https://gabrii.com/spool/#app") }
}
