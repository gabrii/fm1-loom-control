package com.gabrii.spool8.ui.backups

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.backup.BackupsModel
import com.gabrii.spool8.ui.SpoolUiPalette

@Composable
internal fun BackupsScreen(model: BackupsModel, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    Column(modifier) {
        Text("${state.entries.size} backups", color = palette.text, fontSize = 15.sp)
    }
}
