package com.gabrii.spool8.ui

import androidx.compose.ui.platform.Clipboard

/** Puts [text] where the person can paste it from. */
internal expect suspend fun Clipboard.putText(text: String)

/** The text that the person copied somewhere, or null when it's none, or the platform doesn't give it. */
internal expect suspend fun Clipboard.takeText(): String?
