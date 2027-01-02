package com.gabrii.spool8.ui

import androidx.compose.ui.platform.UriHandler

/** What the Devices menu says and offers where Android, the iPhone and a browser differ. */
internal class PlatformWords(
    /** What the app runs on, after "your". */
    val device: String,
    /** Where it keeps its files: "this phone". */
    val here: String,
    /** Under the backups: what would take them away. */
    val keptHere: String = "Kept in this app. Download a copy to keep it if you remove the app.",
    /** While the FM-1 wouldn't start if it was cut off: what must not be left, and how that would happen. */
    val stay: String = "Don't leave this app until it's done",
    val howToLeave: String = "Don't switch to another app, close this one or lock $here.",
    /** The bridge can go on with the screen off: a service of its own, to start and to stop. */
    val hasBackgroundService: Boolean,
    /** Without one: until when the bridge goes on. */
    val runsUntil: String = "Keep the app on screen: it lets go of the APC & FM-1 in the background.",
    val noPower: String,
    val securityTitle: String,
    val securityBody: String,
    val portsReversed: String,
    /** How this app gets a newer version, and what that is called on a button ([openNewerApp]). */
    val newerApp: String,
    val getNewerApp: String,
)

internal expect val platformWords: PlatformWords

/** Goes where a newer version of this app is. */
internal expect fun openNewerApp(links: UriHandler)
