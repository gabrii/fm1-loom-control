package com.example.loom8control.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.loom8control.engine.MenuRowKind
import com.example.loom8control.engine.MenuRowUi
import com.example.loom8control.engine.MenuUi
import com.example.loom8control.ui.theme.LOOM8ControlTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The list the FM-1 opened with SEL, filling the screen and made for fingers: tap an action or a submenu, − and + on a
 * value. It knows no menu by name: whatever the firmware lists is drawn by the kind of each row.
 */
@Composable
fun MenuScreen(
    menu: MenuUi,
    themeIx: Int,
    onTap: (Int) -> Unit,
    onTurn: (row: Int, delta: Int) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = remember(themeIx) { loomPaletteFor(themeIx) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bg)
            // (nothing behind the list is tapped through it)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {})
            .safeDrawingPadding()
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        if (menu.isQuestion) {
            Question(menu.title, palette, onYes = onConfirm, onNo = onBack)
            return@Column
        }
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MenuButton(if (menu.depth > 0) "‹ Back" else "‹ Done", palette, onBack, Modifier.widthIn(min = 96.dp))
            Text(
                text = menu.title,
                color = palette.text,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (menu.isFiles) {
                val n = menu.rows.size
                Text(
                    text = if (menu.total == 0) "empty" else "${menu.first + 1}–${menu.first + n} of ${menu.total}",
                    color = palette.dim,
                    fontSize = 18.sp,
                )
                // (the FM-1 scrolls to keep its cursor in view: past the window's edge by a windowful)
                MenuButton("▲", palette, { onTurn(0, -menu.selected - n) }, Modifier.width(56.dp), menu.first > 0)
                MenuButton(
                    "▼", palette, { onTurn(0, 2 * n - 1 - menu.selected) }, Modifier.width(56.dp),
                    menu.first + n < menu.total,
                )
            } else if (menu.depth > 0) {
                MenuButton("Close", palette, onClose, Modifier.widthIn(min = 84.dp))
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp)) {
            val columns = if (maxWidth >= 640.dp && menu.rows.size > 4) 2 else 1
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    menu.rows,
                    span = { _, row ->
                        val full = row?.kind == MenuRowKind.HEAD || row?.kind == MenuRowKind.NOTE
                        GridItemSpan(if (full) maxLineSpan else 1)
                    },
                ) { i, row ->
                    MenuRow(row, isSelected = i == menu.selected, palette, onTap = { onTap(i) }, onTurn = { onTurn(i, it) })
                }
            }
        }
    }
}

@Composable
private fun MenuRow(
    row: MenuRowUi?,
    isSelected: Boolean,
    palette: LoomUiPalette,
    onTap: () -> Unit,
    onTurn: (Int) -> Unit,
) {
    if (row != null && (row.kind == MenuRowKind.HEAD || row.kind == MenuRowKind.NOTE)) {
        Text(
            text = listOf(row.name, row.value).filter { it.isNotEmpty() }.joinToString("  "),
            color = palette.dim,
            fontSize = if (row.kind == MenuRowKind.HEAD) 16.sp else 18.sp,
            fontWeight = if (row.kind == MenuRowKind.HEAD) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(start = 6.dp, top = 6.dp),
        )
        return
    }
    val shape = RoundedCornerShape(10.dp)
    val turns = row != null && !row.isOff && (row.kind == MenuRowKind.VALUE || row.kind == MenuRowKind.CHOICE)
    val taps = row != null && !row.isOff && (row.kind != MenuRowKind.VALUE || row.opens)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(shape)
            .background(palette.panel)
            .border(1.dp, if (isSelected) palette.dim else palette.line, shape)
            .then(if (taps) Modifier.clickable(onClick = onTap) else Modifier)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (row == null) return@Row
        Text(
            text = row.name,
            color = if (row.isOff) palette.faint else palette.text,
            fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (turns) RepeatButton("−", "Less ${row.name}", palette) { onTurn(-1) }
        if (row.value.isNotEmpty() || turns) {
            Text(
                text = row.value,
                color = if (row.isOff) palette.faint else if (turns) palette.text else palette.dim,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(min = if (turns) 76.dp else 0.dp, max = 150.dp),
            )
        }
        if (turns) RepeatButton("+", "More ${row.name}", palette) { onTurn(1) }
        when {
            row.isOff -> Unit
            row.kind == MenuRowKind.CHOICE -> MenuButton("OK", palette, onTap, Modifier.width(52.dp))
            row.kind == MenuRowKind.MENU || row.opens ->
                Text("›", color = palette.dim, fontSize = 30.sp, modifier = Modifier.padding(horizontal = 8.dp))
        }
    }
}

@Composable
private fun Question(title: String, palette: LoomUiPalette, onYes: () -> Unit, onNo: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
    ) {
        Text(title, color = palette.text, fontSize = 32.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            val size = Modifier.width(180.dp).height(72.dp)
            MenuButton("No", palette, onNo, size)
            MenuButton("Yes", palette, onYes, size, background = palette.text, ink = palette.bg)
        }
    }
}

@Composable
private fun MenuButton(
    text: String,
    palette: LoomUiPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    background: Color = palette.panel2,
    ink: Color = palette.text,
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (enabled) ink else palette.faint, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** − or +: once on touch, then again and again while it is held. */
@Composable
private fun RepeatButton(text: String, label: String, palette: LoomUiPalette, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .width(52.dp)
            .fillMaxHeight()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (pressed) palette.line else palette.panel2)
            .semantics {
                contentDescription = label
                role = Role.Button
                onClick { step(); true }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    pressed = true
                    val repeat = scope.launch {
                        step()
                        delay(420)
                        while (true) {
                            step()
                            delay(80)
                        }
                    }
                    waitForUpOrCancellation()
                    repeat.cancel()
                    pressed = false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = palette.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    }
}

@Preview(widthDp = 915, heightDp = 412)
@Composable
fun MenuScreenPreview() {
    LOOM8ControlTheme {
        MenuScreen(
            menu = MenuUi(
                gen = 1, title = "Steps", depth = 1, selected = 2,
                rows = listOf(
                    MenuRowUi(0, MenuRowKind.HEAD, "PATTERN"),
                    MenuRowUi(1, MenuRowKind.ACTION, "COPY PATTERN"),
                    MenuRowUi(2, MenuRowKind.ACTION, "PASTE", isOff = true),
                    MenuRowUi(3, MenuRowKind.VALUE, "SWING", "12 %"),
                    MenuRowUi(4, MenuRowKind.CHOICE, "TRANSPOSE", "+12"),
                    MenuRowUi(5, MenuRowKind.MENU, "MORE"),
                    MenuRowUi(6, MenuRowKind.VALUE, "LFO SHAPE", "sine", opens = true),
                ),
            ),
            themeIx = 2, onTap = {}, onTurn = { _, _ -> }, onBack = {}, onClose = {}, onConfirm = {},
        )
    }
}
