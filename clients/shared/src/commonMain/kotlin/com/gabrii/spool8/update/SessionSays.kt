package com.gabrii.spool8.update

import com.gabrii.spool8.engine.LinkStatus
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.session.SpoolSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** What the session knows of the FM-1 that it doesn't tell an installer. */
data class SessionSays(
    /** It answers the session's own messages, as only SPOOL-8 does. Null while that isn't known. */
    val speaksLcp: Boolean? = null,
    /** "0.48" */
    val version: String? = null,
    val build: Int? = null,
    val interfaceNumber: Int? = null,
    val edition: MirrorEdition? = null,
    /** The FM-1's name on USB. */
    val usbName: String? = null,
    /** How many FM-1s there are on a cable. A browser shows them all as one. */
    val onCable: Int = 0,
)

/** (the build, the interface and the edition are for the firmware that tells them: none does yet) */
fun SpoolSession.says(scope: CoroutineScope): StateFlow<SessionSays> = combine(dashboardState, connectionState) { plays, links ->
    val isLinked = plays.linkStatus == LinkStatus.LINKED || plays.linkStatus == LinkStatus.SYNCING
    SessionSays(
        speaksLcp = if (isLinked) true else null,
        version = if (isLinked) plays.fwVersion.removePrefix("v").ifEmpty { null } else null,
        usbName = links.usbFm1DeviceName,
        onCable = links.usbMidiDevices.count { it.isFm1Candidate },
    )
}.stateIn(scope, SharingStarted.Eagerly, SessionSays())
