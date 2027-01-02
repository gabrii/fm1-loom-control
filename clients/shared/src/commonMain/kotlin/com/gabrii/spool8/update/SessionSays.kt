package com.gabrii.spool8.update

import com.gabrii.spool8.session.SpoolSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** What the session knows of the FM-1 that it doesn't tell an installer. */
data class SessionSays(
    /** [SpoolSession.firmware]. */
    val firmware: Fm1Firmware? = null,
    /** The FM-1's name on USB. */
    val usbName: String? = null,
    /** How many FM-1s there are on a cable. A browser shows them all as one. */
    val onCable: Int = 0,
)

fun SpoolSession.says(scope: CoroutineScope): StateFlow<SessionSays> = combine(firmware, connectionState) { runs, links ->
    SessionSays(runs, links.usbFm1DeviceName, links.usbMidiDevices.count { it.isFm1Candidate })
}.stateIn(scope, SharingStarted.Eagerly, SessionSays())
