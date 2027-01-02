package com.gabrii.spool8.update

import kotlinx.browser.window
import org.w3c.dom.url.URL

/** Beside the app's own folder: the page may fetch from its own site only (index.html), which is RELEASES_ON_THE_SITE there. */
internal actual fun releasesAddress(): String = URL("../releases/", window.location.href).href
