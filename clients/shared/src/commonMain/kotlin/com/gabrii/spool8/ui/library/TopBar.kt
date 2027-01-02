package com.gabrii.spool8.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.ui.SpoolUiPalette

/** How much room the tabs of the control centre have. */
internal enum class TabsRoom { WIDE, TIGHT, OWN_LINE }

/** The control centre's top: the two of [ends] with [tabs] between them, or under them where there isn't the room. */
@Composable
internal fun TopBar(modifier: Modifier, tabs: @Composable (TabsRoom) -> Unit, ends: @Composable () -> Unit) {
    SubcomposeLayout(modifier.watchesKeyboard()) { constraints ->
        val width = constraints.maxWidth
        val gap = 10.dp.roundToPx()
        val (left, right) = subcompose("ends", ends)
        val atRight = right.measure(Constraints(maxWidth = width))
        val atLeft = left.measure(Constraints(maxWidth = (width - atRight.width - gap).coerceAtLeast(0)))
        val between = width - atLeft.width - atRight.width - gap * 2
        val inLine = listOf(TabsRoom.WIDE, TabsRoom.TIGHT).firstNotNullOfOrNull { room ->
            subcompose(room) { tabs(room) }.single().takeIf { it.maxIntrinsicWidth(Constraints.Infinity) <= between }
        }?.measure(Constraints(maxWidth = between))
        val below = if (inLine != null) {
            null
        } else {
            subcompose(TabsRoom.OWN_LINE) { AtOwnSize { tabs(TabsRoom.OWN_LINE) } }.single().measure(Constraints.fixedWidth(width))
        }
        val first = maxOf(atLeft.height, atRight.height, inLine?.height ?: 0)
        layout(width, first + if (below != null) gap + below.height else 0) {
            atLeft.placeRelative(0, (first - atLeft.height) / 2)
            atRight.placeRelative(width - atRight.width, (first - atRight.height) / 2)
            inLine?.placeRelative(atLeft.width + gap + (between - inLine.width) / 2, (first - inLine.height) / 2)
            below?.placeRelative(0, first + gap)
        }
    }
}

@Composable
internal fun Tabs(names: List<String>, current: Int, room: TabsRoom, palette: SpoolUiPalette, onPick: (Int) -> Unit) {
    val isOwnLine = room == TabsRoom.OWN_LINE
    Row(
        Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(palette.panel)
            .border(1.dp, palette.line, RoundedCornerShape(7.dp))
            .padding(2.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        names.forEachIndexed { i, name ->
            val isCurrent = i == current
            val source = remember { MutableInteractionSource() }
            val shape = RoundedCornerShape(5.dp)
            Box(
                (if (isOwnLine) Modifier.weight(1f).heightIn(min = 44.dp) else Modifier)
                    .clip(shape)
                    .background(if (isCurrent) palette.text else Color.Transparent)
                    .focusRing(source, palette, if (isCurrent) palette.bg else palette.text, shape)
                    .selectable(isCurrent, source, ripple(), role = Role.Tab) { onPick(i) }
                    .padding(
                        horizontal = when (room) {
                            TabsRoom.WIDE -> 14.dp
                            TabsRoom.TIGHT -> 8.dp
                            TabsRoom.OWN_LINE -> 2.dp
                        },
                        vertical = 5.dp,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name.uppercase(),
                    color = if (isCurrent) palette.bg else palette.dim,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = if (isOwnLine) 0.2.sp else 0.5.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
