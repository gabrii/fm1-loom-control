package com.gabrii.spool8.ui

import android.content.ClipData
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

internal actual suspend fun Clipboard.putText(text: String) = setClipEntry(ClipEntry(ClipData.newPlainText("SPOOL-8", text)))

internal actual suspend fun Clipboard.takeText(): String? =
    getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
