package com.gabrii.spool8

import android.app.Application
import com.gabrii.spool8.hub.HubParts
import com.gabrii.spool8.hub.HubPlatform
import com.gabrii.spool8.library.AndroidFileExchange
import com.gabrii.spool8.library.AndroidFileStore
import com.gabrii.spool8.net.AndroidFetcher

/** What the screen and the service share, and what stays when either of them goes. */
class SpoolApplication : Application() {
    val parts: HubParts by lazy {
        HubParts(HubPlatform(AndroidFetcher(), AndroidFileStore(this), AndroidFileExchange(this), System::currentTimeMillis))
    }
}
