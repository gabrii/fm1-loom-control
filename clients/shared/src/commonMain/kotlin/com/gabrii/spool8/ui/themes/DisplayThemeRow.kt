package com.gabrii.spool8.ui.themes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.ui.SpoolUiPalette

/** In the settings: whose colors the app has, the FM-1's or those of one of [themes]. A tap opens the list of them under it. */
@Composable
internal fun DisplayThemeRow(shown: AppTheme?, themes: List<AppTheme>, palette: SpoolUiPalette, onPick: (AppTheme?) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(6.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(shape).background(palette.panel2)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { isOpen = !isOpen }
                .semantics { stateDescription = if (isOpen) "Open" else "Closed" }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically,
        ) {
            Text("Display Theme", color = palette.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(shown?.theme?.name ?: FOLLOW, color = palette.text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        if (!isOpen) return@Column
        Column(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 6.dp), Arrangement.spacedBy(4.dp)) {
            (listOf(null) + themes).forEach { its ->
                val isShown = its?.id == shown?.id
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(shape)
                        .background(palette.panel)
                        .then(if (isShown) Modifier.border(2.dp, palette.text, shape) else Modifier)
                        .selectable(isShown, role = Role.RadioButton) {
                            isOpen = false
                            onPick(its)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                ) {
                    Text(
                        its?.theme?.name ?: FOLLOW, Modifier.weight(1f), color = palette.text, fontSize = 13.sp,
                        fontWeight = if (isShown) FontWeight.Bold else FontWeight.Medium, maxLines = 2,
                    )
                    if (its != null) ThemeStrip(its.theme, palette, Modifier.width(120.dp), height = 28.dp)
                }
            }
        }
    }
}

private const val FOLLOW = "Follow FM-1"
