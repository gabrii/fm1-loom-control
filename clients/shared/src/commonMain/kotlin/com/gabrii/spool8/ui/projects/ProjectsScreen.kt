package com.gabrii.spool8.ui.projects

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.projects.ProjectsModel
import com.gabrii.spool8.ui.SpoolUiPalette

@Composable
internal fun ProjectsScreen(model: ProjectsModel, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    DisposableEffect(model) {
        model.setShown(true)
        onDispose { model.setShown(false) }
    }
    Column(modifier) {
        Text("${state.onFm1.orEmpty().count { it.project != null }} projects on the FM-1", color = palette.text, fontSize = 15.sp)
    }
}
