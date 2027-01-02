package com.gabrii.spool8.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.update.UpdateModel

/** What the FM-1 runs, and SPOOL-8 for it: in the whole window on a phone, in a panel on a larger screen. */
@Composable
internal fun UpdateScreen(model: UpdateModel, palette: SpoolUiPalette, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.check() }
    Box(modifier.fillMaxSize().background(palette.bg).clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
        Text(state.fm1?.let { "${it.name} ${it.version.orEmpty()}" } ?: "No FM-1", color = palette.text, fontSize = 15.sp)
    }
}
