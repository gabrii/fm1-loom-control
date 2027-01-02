package com.gabrii.spool8.ui

/** What the Devices menu says and offers where Android, the iPhone and a browser differ. */
internal class PlatformWords(
    /** What the app runs on, after "your". */
    val device: String,
    /** Where it keeps its files: "this phone". */
    val here: String,
    /** Under the backups: what would take them away. */
    val keptHere: String = "Kept in this app. Download a copy to keep it if you remove the app.",
    /** The bridge can go on with the screen off: a service of its own, to start and to stop. */
    val hasBackgroundService: Boolean,
    /** Without one: until when the bridge goes on. */
    val runsUntil: String = "Keep the app on screen: it lets go of the APC & FM-1 in the background.",
    val noPower: String,
    val securityTitle: String,
    val securityBody: String,
    val portsReversed: String,
)

internal expect val platformWords: PlatformWords
