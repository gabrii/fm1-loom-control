package com.example.loom8control.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.loom8control.engine.LoomDashboardState
import com.example.loom8control.engine.MenuOptionsUi
import com.example.loom8control.engine.MenuRowKind
import com.example.loom8control.engine.MenuRowUi
import com.example.loom8control.engine.MenuUi
import com.example.loom8control.ui.theme.LOOM8ControlTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The list the FM-1 opened with SEL, filling the screen and made for fingers: tap an action or a submenu, pick a value
 * from its names, − and + on an amount. It knows no menu by name: whatever the firmware lists is drawn by the kind of
 * each row.
 */
@Composable
fun MenuScreen(
    menu: MenuUi,
    state: LoomDashboardState,
    onTap: (Int) -> Unit,
    onTurn: (row: Int, delta: Int) -> Unit,
    onAskOptions: (Int) -> Unit,
    onPick: (row: Int, option: Int) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = remember(state.themeIx) { loomPaletteFor(state.themeIx) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    // The row whose values are shown, and where its value is on the screen
    var picking by remember(menu.gen, menu.isQuestion) { mutableStateOf<Pair<Int, Rect>?>(null) }
    BackHandler(enabled = picking != null) { picking = null }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bg)
            // (nothing behind the list is tapped through it)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {})
            .safeDrawingPadding()
            .onGloballyPositioned { origin = it.boundsInRoot().topLeft },
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
            if (menu.isQuestion) {
                Question(menu.title, palette, onYes = onConfirm, onNo = onBack)
                return@Column
            }
            MenuHeader(menu, state, palette, onTurn, onBack, onClose)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 6.dp)) {
                val columns = if (maxWidth >= 640.dp && menu.rows.size > 4) 2 else 1
                key(menu.title, menu.depth) {
                    val scroll = rememberScrollState()
                    MenuGrid(
                        columns = columns,
                        kindOf = { menu.rows.getOrNull(it)?.kind },
                        scroll = scroll,
                        modifier = Modifier
                            .fillMaxSize()
                            .scrollBar(scroll, palette, 7.dp)
                            .verticalScroll(scroll)
                            .padding(bottom = 6.dp),
                    ) {
                        menu.rows.forEachIndexed { i, row ->
                            MenuRow(
                                row, i == menu.selected, palette,
                                onTap = { onTap(i) },
                                onTurn = { onTurn(i, it) },
                                onOpen = { bounds -> picking = i to bounds; onAskOptions(i) },
                            )
                        }
                    }
                }
            }
        }
        val options = menu.options
        picking?.let { (row, bounds) ->
            if (options?.row == row) {
                OptionList(
                    options, bounds.translate(-origin), palette,
                    onPick = { picking = null; if (it != options.current) onPick(row, it) },
                    onDismiss = { picking = null },
                )
            }
        }
    }
}

/** Where the list is (track, section, the lists above it), with the way back on the left and the way out on the right. */
@Composable
private fun MenuHeader(
    menu: MenuUi,
    state: LoomDashboardState,
    palette: LoomUiPalette,
    onTurn: (row: Int, delta: Int) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(46.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (menu.depth > 0) MenuButton("‹ Back", palette, onBack, Modifier.widthIn(min = 88.dp))
        TrackAndSectionBadges(state, palette)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (menu.path.isNotEmpty()) {
                Text(
                    text = menu.path.joinToString("") { "$it  ›  " },
                    color = palette.dim,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).onHeaderLine(),
                )
            }
            Text(
                text = menu.title,
                color = palette.text,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.onHeaderLine(),
            )
        }
        if (menu.isFiles) {
            val n = menu.rows.size
            Text(
                text = if (menu.total == 0) "empty" else "${menu.first + 1}–${menu.first + n} of ${menu.total}",
                color = palette.dim,
                fontSize = 18.sp,
                maxLines = 1,
                modifier = Modifier.onHeaderLine(),
            )
            // (the FM-1 scrolls to keep its cursor in view: past the window's edge by a windowful)
            MenuButton("▲", palette, { onTurn(0, -menu.selected - n) }, Modifier.width(56.dp), menu.first > 0)
            MenuButton(
                "▼", palette, { onTurn(0, 2 * n - 1 - menu.selected) }, Modifier.width(56.dp),
                menu.first + n < menu.total,
            )
        }
        MenuButton("Close", palette, onClose, Modifier.widthIn(min = 84.dp))
    }
}

/** How far a list is scrolled, [outside] its right edge; nothing when all of it fits. */
private fun Modifier.scrollBar(scroll: ScrollState, palette: LoomUiPalette, outside: Dp): Modifier = drawWithContent {
    drawContent()
    if (scroll.maxValue in 1 until Int.MAX_VALUE) {
        val w = 4.dp.toPx()
        val x = size.width + outside.toPx() - w
        val whole = size.height + scroll.maxValue
        val thumb = (size.height * size.height / whole).coerceAtLeast(28.dp.toPx())
        val round = CornerRadius(w / 2)
        drawRoundRect(palette.panel2, Offset(x, 0f), Size(w, size.height), round)
        drawRoundRect(
            palette.dim, Offset(x, (size.height - thumb) * scroll.value / scroll.maxValue), Size(w, thumb), round,
        )
    }
}

/** A row's values by name, under it or over it, wherever there is room. */
@Composable
private fun OptionList(
    options: MenuOptionsUi,
    anchor: Rect,
    palette: LoomUiPalette,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val shape = RoundedCornerShape(10.dp)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
    ) {
        val most = maxHeight - 16.dp
        val scroll = rememberScrollState(with(density) { (OPTION * (options.current - 2)).roundToPx() }.coerceAtLeast(0))
        Box(
            modifier = Modifier
                .layout { measurable, constraints ->
                    val margin = 8.dp.roundToPx()
                    val near = 4.dp.roundToPx()
                    val list = measurable.measure(
                        Constraints(
                            minWidth = anchor.width.roundToInt().coerceAtMost(constraints.maxWidth - 2 * margin),
                            maxWidth = constraints.maxWidth - 2 * margin,
                            maxHeight = most.roundToPx(),
                        ),
                    )
                    val under = anchor.bottom.roundToInt() + near
                    val over = anchor.top.roundToInt() - near - list.height
                    val lowest = constraints.maxHeight - margin - list.height
                    val y = if (under <= lowest) under else if (over >= margin) over else lowest
                    val x = (anchor.right.roundToInt() - list.width).coerceAtLeast(margin)
                    layout(constraints.maxWidth, constraints.maxHeight) { list.place(x, y) }
                }
                .clip(shape)
                .background(palette.panel)
                .border(1.dp, palette.dim, shape)
                .scrollBar(scroll, palette, (-4).dp),
        ) {
            Column(Modifier.width(IntrinsicSize.Max).verticalScroll(scroll).padding(vertical = 4.dp)) {
                options.names.forEachIndexed { i, name ->
                    val now = i == options.current
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(OPTION)
                            .background(if (now) palette.panel2 else Color.Transparent)
                            .clickable(enabled = name != null) { onPick(i) }
                            .padding(start = 12.dp, end = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("✓", color = if (now) palette.text else Color.Transparent, fontSize = 18.sp, modifier = Modifier.width(26.dp))
                        Text(
                            text = name.orEmpty(),
                            color = if (now) palette.text else palette.dim,
                            fontSize = 20.sp,
                            fontWeight = if (now) FontWeight.Bold else FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

private val OPTION = 46.dp

private val LINE = 56.dp
private val LINE_GAP = 6.dp

/**
 * Rows in order, each in the column with room first: two single rows stand beside one of two lines. The name of the
 * section at the top stays there as its rows scroll under it.
 */
@Composable
private fun MenuGrid(
    columns: Int,
    kindOf: (Int) -> MenuRowKind?,
    scroll: ScrollState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { children, constraints ->
        val gapX = 8.dp.roundToPx()
        val gapY = LINE_GAP.roundToPx()
        val near = 3.dp.roundToPx() // (two rows and their gap can round to a pixel more than one of two lines)
        val cell = (constraints.maxWidth - gapX * (columns - 1)) / columns
        val bottoms = IntArray(columns)
        val placed = children.mapIndexed { i, child ->
            if (kindOf(i) == MenuRowKind.HEAD || kindOf(i) == MenuRowKind.NOTE) {
                val y = bottoms.max()
                val row = child.measure(Constraints.fixedWidth(constraints.maxWidth))
                bottoms.fill(y + row.height + gapY)
                Triple(row, 0, y)
            } else {
                val col = bottoms.indexOfFirst { it <= bottoms.min() + near }
                val y = bottoms[col]
                val row = child.measure(Constraints.fixedWidth(cell))
                bottoms[col] = y + row.height + gapY
                Triple(row, col * (cell + gapX), y)
            }
        }
        // (at least the height of the place: a short list stays at its top)
        layout(constraints.maxWidth, maxOf(bottoms.max(), constraints.minHeight)) {
            val heads = placed.indices.filter { kindOf(it) == MenuRowKind.HEAD }
            placed.forEachIndexed { i, (row, x, y) ->
                if (i in heads) {
                    val next = heads.firstOrNull { it > i }?.let { placed[it].third - row.height } ?: Int.MAX_VALUE
                    row.place(x, maxOf(y, minOf(scroll.value, next)), zIndex = 1f)
                } else {
                    row.place(x, y)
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
    onOpen: (Rect) -> Unit,
) {
    if (row?.kind == MenuRowKind.HEAD) {
        Row(
            modifier = Modifier.fillMaxWidth().background(palette.bg).height(30.dp).padding(start = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(row.name, color = palette.dim, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Box(Modifier.weight(1f).height(1.dp).background(palette.line))
        }
        return
    }
    if (row?.kind == MenuRowKind.NOTE) {
        Text(
            text = listOf(row.name, row.value).filter { it.isNotEmpty() }.joinToString("  "),
            color = palette.dim,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 6.dp, top = 6.dp),
        )
        return
    }
    val shape = RoundedCornerShape(10.dp)
    val turns = row != null && !row.isOff && (row.kind == MenuRowKind.VALUE || row.kind == MenuRowKind.CHOICE)
    // A value with names: picked from their list. (A sample's or a target's has the FM-1's own list instead.)
    val lists = turns && row?.hasOptions == true && !row.opens
    val taps = row != null && !row.isOff && (lists || row.opens || !turns)
    var valueBounds by remember { mutableStateOf(Rect.Zero) }
    val name = row?.name.orEmpty()
    val value = row?.value.orEmpty()
    val hasValue = value.isNotEmpty() || turns
    val hasOk = turns && row?.kind == MenuRowKind.CHOICE // (a value to choose first: nothing is done before this)
    val okText = verbOf(name)
    val hasArrow = row != null && !row.isOff && !hasOk && (row.kind == MenuRowKind.MENU || row.opens)
    val nameStyle = LocalTextStyle.current.copy(fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
    val valueStyle = LocalTextStyle.current.copy(fontSize = 21.sp, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.panel)
            .border(1.dp, if (isSelected) palette.dim else palette.line, shape)
            .then(if (taps) Modifier.clickable { if (lists) onOpen(valueBounds) else onTap() } else Modifier)
            .padding(horizontal = INSET),
    ) {
        fun width(text: String, style: TextStyle): Dp =
            with(density) { measurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toDp() } + 1.dp

        // The widest value so far: − stays put, and a row that took a second line keeps it, while the value turns
        val widest = remember(name, maxWidth, density) { floatArrayOf(if (turns) 76f else 0f) }
        if (hasValue) widest[0] = maxOf(widest[0], width(value, valueStyle).value)
        val valueWidth = widest[0].dp

        val room = maxWidth
        val gap = INSET
        val okWidth = maxOf(BUTTON, width(okText, valueStyle.copy(fontSize = 19.sp)) + 24.dp)
        val turnButtons = if (lists) DROP_EXTRA else if (turns) (BUTTON + gap) * 2 else 0.dp
        val margin = if (turns || hasArrow) 0.dp else 8.dp // (a button or › brings its own)
        val end = if (hasOk) okWidth + gap else if (hasArrow) ARROW + gap else margin
        val nameRoom = room - NAME_START - turnButtons - end - if (hasValue) valueWidth + gap else 0.dp
        val twoLines = width(name, nameStyle) > nameRoom

        val nameText: @Composable (Modifier) -> Unit = {
            Text(
                text = name,
                color = if (row?.isOff == true) palette.faint else palette.text,
                style = nameStyle,
                maxLines = if (twoLines && !hasValue) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = it.padding(start = NAME_START),
            )
        }
        val valueText: @Composable (Modifier, Dp) -> Unit = { modifier, most ->
            val small = width(value, valueStyle) > most
            Text(
                text = value,
                color = if (row?.isOff == true) palette.faint else if (turns) palette.text else palette.dim,
                style = if (small) valueStyle.copy(fontSize = 16.sp, lineHeight = 18.sp) else valueStyle,
                textAlign = if (turns) TextAlign.Center else TextAlign.Start,
                maxLines = if (small) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = modifier,
            )
        }
        val arrow: @Composable () -> Unit = {
            Text("›", color = palette.dim, fontSize = 30.sp, textAlign = TextAlign.Center, modifier = Modifier.width(ARROW))
        }
        // − value +, or the value as a button that opens its names; then what does it, where something does
        val switcher: @Composable RowScope.(fills: Boolean) -> Unit = { fills ->
            val most = if (fills) room - turnButtons - if (hasOk) okWidth + gap else 0.dp else valueWidth
            if (lists) {
                Row(
                    modifier = Modifier
                        .then(if (fills) Modifier.weight(1f) else Modifier.width(valueWidth + DROP_EXTRA))
                        .fillMaxHeight()
                        .padding(vertical = INSET)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.panel2)
                        .onGloballyPositioned { valueBounds = it.boundsInRoot() }
                        .clickable { onOpen(valueBounds) }
                        .semantics { contentDescription = "$name: $value" }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    valueText(Modifier.weight(1f), most)
                    Spacer(Modifier.width(6.dp))
                    DropArrow(palette.dim)
                }
            } else {
                if (turns) RepeatButton("−", "Less $name", palette) { onTurn(-1) }
                if (hasValue) valueText(if (fills) Modifier.weight(1f) else Modifier.padding(end = margin).width(valueWidth), most)
                if (turns) RepeatButton("+", "More $name", palette) { onTurn(1) }
            }
            if (hasOk) {
                MenuButton(okText, palette, onTap, Modifier.width(okWidth), background = palette.text, ink = palette.bg)
            }
        }
        val line = Modifier.fillMaxWidth().height(LINE)
        val spaced = Arrangement.spacedBy(gap)
        when {
            row == null -> Box(line)

            !twoLines -> Row(line, spaced, Alignment.CenterVertically) {
                nameText(Modifier.weight(1f))
                switcher(false)
                if (hasArrow) arrow()
            }

            // The name over − value +, as high as two rows
            turns -> Column(Modifier.fillMaxWidth().height(LINE * 2 + LINE_GAP)) {
                Row(Modifier.fillMaxWidth().weight(1f), spaced, Alignment.CenterVertically) {
                    nameText(Modifier.weight(1f))
                    if (hasArrow) arrow()
                }
                Row(line, spaced, Alignment.CenterVertically) { switcher(true) }
            }

            else -> Row(Modifier.fillMaxWidth().height(LINE * 2 + LINE_GAP), spaced, Alignment.CenterVertically) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    nameText(Modifier)
                    if (hasValue) valueText(Modifier.padding(start = NAME_START), room - NAME_START - end)
                }
                if (hasArrow) arrow()
            }
        }
    }
}

/** The same room on every side of a button in its row, and between two. */
private val INSET = 6.dp
private val NAME_START = 8.dp // (after INSET)
private val BUTTON = 52.dp
private val ARROW = 28.dp
private val DROP_EXTRA = 42.dp // (a value button's, over its text: its margins and arrow)

/** What the button of a choice says: its own verb ("SAVE TO": Save), or "Load" ("KIT", "ENGINE", "PRESET"). */
private fun verbOf(name: String): String =
    name.substringBefore(' ').lowercase().takeIf { it in VERBS }?.replaceFirstChar { it.uppercase() } ?: "Load"

private val VERBS = setOf("save", "clear", "paste", "rotate", "shift", "forget", "start", "add", "copy")

@Composable
private fun DropArrow(color: Color) {
    Canvas(Modifier.size(12.dp, 7.dp)) {
        val arrow = Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width / 2, size.height); close() }
        drawPath(arrow, color)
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
            .padding(vertical = INSET)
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
            .width(BUTTON)
            .fillMaxHeight()
            .padding(vertical = INSET)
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
                gen = 1, title = "Steps", depth = 1, selected = 2, path = listOf("Mix"),
                rows = listOf(
                    MenuRowUi(0, MenuRowKind.HEAD, "PATTERN"),
                    MenuRowUi(1, MenuRowKind.ACTION, "COPY PATTERN"),
                    MenuRowUi(2, MenuRowKind.ACTION, "PASTE", isOff = true),
                    MenuRowUi(3, MenuRowKind.VALUE, "SWING", "12 %"),
                    MenuRowUi(4, MenuRowKind.CHOICE, "CLEAR", "notes and locks", hasOptions = true),
                    MenuRowUi(5, MenuRowKind.MENU, "MORE"),
                    MenuRowUi(6, MenuRowKind.VALUE, "CLOCK", "receive", hasOptions = true),
                ),
            ),
            state = LoomDashboardState(),
            onTap = {}, onTurn = { _, _ -> }, onAskOptions = {}, onPick = { _, _ -> },
            onBack = {}, onClose = {}, onConfirm = {},
        )
    }
}
