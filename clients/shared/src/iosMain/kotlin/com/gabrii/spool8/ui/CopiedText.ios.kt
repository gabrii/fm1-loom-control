package com.gabrii.spool8.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

@OptIn(ExperimentalComposeUiApi::class)
internal actual suspend fun Clipboard.putText(text: String) = setClipEntry(ClipEntry.withPlainText(text))

@OptIn(ExperimentalComposeUiApi::class)
internal actual suspend fun Clipboard.takeText(): String? = getClipEntry()?.getPlainText()
