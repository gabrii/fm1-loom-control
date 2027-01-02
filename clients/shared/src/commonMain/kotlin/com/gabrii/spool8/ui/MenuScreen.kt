package com.gabrii.spool8.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absolutePadding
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.engine.MenuRowKind
import com.gabrii.spool8.engine.MenuRowUi
import com.gabrii.spool8.engine.MenuUi
import com.gabrii.spool8.ui.theme.Spool8Theme
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The list the FM-1 opened with SEL, filling the screen and made for fingers: tap an action or a submenu, or a value to
 * set it ([Picker]: from its names, or on a slider). It knows no menu by name: whatever the firmware lists is drawn by
 * the kind of each row.
 */
@Composable
fun MenuScreen(
    menu: MenuUi,
    state: SpoolDashboardState,
    onTap: (Int) -> Unit,
    onTurn: (row: Int, delta: Int) -> Unit,
    onAskOptions: (Int) -> Unit,
    onPick: (row: Int, value: Int) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = remember(state.theme) { spoolPaletteFor(state.theme) }
    var tapped by remember(menu.gen, menu.isQuestion) { mutableStateOf<Tapped?>(null) }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bg)
            // (nothing behind the list is tapped through it)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {}),
    ) {
        val edges = LocalScreenEdges.current
        Column(modifier = Modifier.fillMaxSize().screenPadding(edges)) {
            if (menu.isQuestion) {
                Question(menu.title, palette, onYes = onConfirm, onNo = onBack)
                return@Column
            }
            MenuHeader(menu, state, palette, onTurn, onBack, onClose)
            // (beside the camera the scroll bar has its place already)
            val barRoom = max(0.dp, 9.dp - edges.panelRight)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f).absolutePadding(top = 6.dp, right = barRoom)) {
                val columns = if (maxWidth >= 640.dp && menu.rows.size > 4) 2 else 1
                key(menu.title, menu.depth) {
                    val scroll = rememberScrollState()
                    val places = remember { mutableListOf<IntRange>() }
                    FollowSelection(menu, scroll, places)
                    MenuGrid(
                        columns = columns,
                        kindOf = { menu.rows.getOrNull(it)?.kind },
                        scroll = scroll,
                        places = places,
                        modifier = Modifier
                            .fillMaxSize()
                            .scrollBar(scroll, palette, 7.dp, end = edges.rightOfPanel(EDGE, 2.dp))
                            .verticalScroll(scroll)
                            // (scrolled to the end, the last rows are whole in the screen's corners)
                            .padding(bottom = max(6.dp, edges.clearOfCorner(EDGE, 10.dp) - EDGE)),
                    ) {
                        menu.rows.forEachIndexed { i, row ->
                            MenuRow(
                                row, i == menu.selected, palette,
                                onTap = { onTap(i) },
                                onTurn = { onTurn(i, it) },
                                onOpen = { value, line -> tapped = Tapped(i, value, line); onAskOptions(i) },
                            )
                        }
                    }
                }
            }
        }
        val at = tapped
        val options = state.options
        val row = at?.let { menu.rows.getOrNull(it.row) }
        if (at != null && row != null && options?.row == at.row) {
            Picker(
                options, row.name, row.value, at, palette.text, palette,
                onPick = { onPick(at.row, it) },
                onDismiss = { tapped = null },
            )
        }
    }
}

/**
 * Keeps the FM-1's cursor in view as SELECT turns, on the FM-1 or the keyboard: a line at a time, no further than it takes.
 * A list just opened starts there at once (its rows arrive a few at a time). A finger's scrolling is left alone until then.
 */
@Composable
private fun FollowSelection(menu: MenuUi, scroll: ScrollState, places: List<IntRange>) {
    var opened by remember { mutableStateOf(false) }
    val arrived = menu.rows.count { it != null }
    val density = LocalDensity.current
    LaunchedEffect(menu.gen, menu.selected, arrived) {
        withFrameNanos {} // (the rows have their places by now)
        val row = places.getOrNull(menu.selected) ?: return@LaunchedEffect
        val to = with(density) {
            scrollToShow(row, scroll.value, scroll.viewportSize, over = (HEAD + LINE_GAP).roundToPx(), under = LINE_GAP.roundToPx())
        }
        val jump = !opened
        opened = arrived == menu.rows.size
        if (jump) scroll.scrollTo(to) else if (to != scroll.value) scroll.animateScrollTo(to)
    }
}

/** Where to scroll to, from [scroll], for [row] to be seen whole: clear of the section's name [over] it, and with [under] below. */
internal fun scrollToShow(row: IntRange, scroll: Int, height: Int, over: Int, under: Int): Int = when {
    row.first - over < scroll -> maxOf(0, row.first - over)
    row.last + under > scroll + height -> row.last + under - height
    else -> scroll
}

/** Where the list is (track, section, the lists above it), with the way back on the left and the way out on the right. */
@Composable
private fun MenuHeader(
    menu: MenuUi,
    state: SpoolDashboardState,
    palette: SpoolUiPalette,
    onTurn: (row: Int, delta: Int) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val edges = LocalScreenEdges.current
    val buttonTop = edges.panelTop + INSET
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .absolutePadding(left = edges.leftOfPanel(buttonTop, 8.dp), right = edges.rightOfPanel(buttonTop, 8.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (menu.depth > 0) MenuButton("Back", palette, onBack, Modifier.widthIn(min = 84.dp))
        TrackAndSectionBadges(state, palette)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            menu.path.forEach {
                Text(
                    text = it,
                    color = palette.dim,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).onHeaderLine(),
                )
                MenuGlyphIcon(MenuGlyph.OPENS, palette.faint, Modifier.padding(horizontal = 9.dp), pixel = 1.2.dp)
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

private val HEAD = 30.dp
private val LINE = 56.dp
private val LINE_GAP = 6.dp

/**
 * Rows in order, each in the column with room first: two single rows stand beside one of two lines. The name of the
 * section at the top stays there as its rows scroll under it. [places] is told from where to where each row is.
 */
@Composable
private fun MenuGrid(
    columns: Int,
    kindOf: (Int) -> MenuRowKind?,
    scroll: ScrollState,
    places: MutableList<IntRange>,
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
        places.clear()
        placed.mapTo(places) { (row, _, y) -> y..y + row.height }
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
    palette: SpoolUiPalette,
    onTap: () -> Unit,
    onTurn: (Int) -> Unit,
    onOpen: (value: Rect, line: Rect) -> Unit,
) {
    if (row?.kind == MenuRowKind.HEAD) {
        Row(
            modifier = Modifier.fillMaxWidth().background(palette.bg).height(HEAD).padding(start = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(row.name, color = palette.dim, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1)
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
    val turns = row != null && !row.isOff && !row.isSwitch && (row.kind == MenuRowKind.VALUE || row.kind == MenuRowKind.CHOICE)
    // A value set from a list or on a slider. (A sample's or a target's has the FM-1's own list instead.)
    val lists = turns && row?.hasOptions == true && !row.opens
    val taps = row != null && !row.isOff && (lists || row.opens || !turns)
    var valueBounds by remember { mutableStateOf(Rect.Zero) }
    var lineBounds by remember { mutableStateOf(Rect.Zero) }
    val name = row?.name.orEmpty()
    val value = row?.value.orEmpty()
    val hasValue = value.isNotEmpty() || turns
    val hasOk = turns && row?.kind == MenuRowKind.CHOICE // (a value to choose first: nothing is done before this)
    // Set by its value's two triangles, a list by its arrow, an action by its enter key, on or off by a switch: as the
    // FM-1 marks them
    val glyph = when {
        row == null || row.isOff || turns && !row.opens -> null
        row.isSwitch -> if (row.value.startsWith("on")) MenuGlyph.ON else MenuGlyph.OFF
        row.kind == MenuRowKind.MENU || row.opens -> MenuGlyph.OPENS
        else -> MenuGlyph.DOES
    }
    val nameStyle = LocalTextStyle.current.copy(fontSize = 21.sp, fontWeight = FontWeight.Medium)
    val valueStyle = LocalTextStyle.current.copy(fontSize = 21.sp, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { lineBounds = it.boundsInRoot() }
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) palette.panel2 else palette.panel)
            .then(if (taps) Modifier.clickable { if (lists) onOpen(valueBounds, lineBounds) else onTap() } else Modifier)
            .padding(horizontal = INSET),
    ) {
        fun width(text: String, style: TextStyle): Dp =
            with(density) { measurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toDp() } + 1.dp

        // The widest value so far: ◂ stays put, and a row that took a second line keeps it, while the value turns
        val widest = remember(name, maxWidth, density) { floatArrayOf(if (turns) 76f else 0f) }
        if (hasValue) widest[0] = maxOf(widest[0], width(value, valueStyle).value)
        val valueWidth = widest[0].dp

        val room = maxWidth
        val gap = INSET
        val okWidth = maxOf(BUTTON, width(APPLY, valueStyle.copy(fontSize = 19.sp)) + 24.dp)
        val turnButtons = if (lists) DROP_EXTRA else if (turns) (BUTTON + gap) * 2 else 0.dp
        val margin = if (turns || glyph != null) 0.dp else 8.dp // (a button or a glyph brings its own)
        val end = if (hasOk) okWidth + gap else if (glyph != null) GLYPH + gap else margin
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
                color = if (row?.isOff == true) palette.faint else palette.text,
                style = if (small) valueStyle.copy(fontSize = 16.sp, lineHeight = 18.sp) else valueStyle,
                textAlign = if (lists) TextAlign.End else if (turns) TextAlign.Center else TextAlign.Start,
                maxLines = if (small) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = modifier,
            )
        }
        val mark: @Composable () -> Unit = {
            if (glyph != null) Box(Modifier.width(GLYPH)) { MenuGlyphIcon(glyph, palette.text) }
        }
        // The value, tapped to set it (◂ value ▸ when the FM-1 can't tell its range); then what does it, where something does
        val switcher: @Composable RowScope.(fills: Boolean) -> Unit = { fills ->
            val most = if (fills) room - turnButtons - if (hasOk) okWidth + gap else 0.dp else valueWidth
            if (lists) {
                Row(
                    modifier = Modifier
                        .then(if (fills) Modifier.weight(1f) else Modifier.width(valueWidth + DROP_EXTRA))
                        .fillMaxHeight()
                        .padding(vertical = INSET)
                        .onGloballyPositioned { valueBounds = it.boundsInRoot() }
                        .semantics { contentDescription = "$name: $value" }
                        .padding(end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    valueText(Modifier.weight(1f), most)
                    Spacer(Modifier.width(10.dp))
                    MenuGlyphIcon(MenuGlyph.SETS, palette.text)
                }
            } else {
                if (turns) RepeatButton(MenuGlyph.LESS, "Less $name", palette, isSelected) { onTurn(-1) }
                if (hasValue) valueText(if (fills) Modifier.weight(1f) else Modifier.padding(end = margin).width(valueWidth), most)
                if (turns) RepeatButton(MenuGlyph.MORE, "More $name", palette, isSelected) { onTurn(1) }
            }
            if (hasOk) {
                MenuButton(APPLY, palette, onTap, Modifier.width(okWidth), background = palette.text, ink = palette.bg)
            }
        }
        val line = Modifier.fillMaxWidth().height(LINE)
        val spaced = Arrangement.spacedBy(gap)
        when {
            row == null -> Box(line)

            !twoLines -> Row(line, spaced, Alignment.CenterVertically) {
                nameText(Modifier.weight(1f))
                switcher(false)
                mark()
            }

            // The name over ◂ value ▸, as high as two rows
            turns -> Column(Modifier.fillMaxWidth().height(LINE * 2 + LINE_GAP)) {
                Row(Modifier.fillMaxWidth().weight(1f), spaced, Alignment.CenterVertically) {
                    nameText(Modifier.weight(1f))
                    mark()
                }
                Row(line, spaced, Alignment.CenterVertically) { switcher(true) }
            }

            else -> Row(Modifier.fillMaxWidth().height(LINE * 2 + LINE_GAP), spaced, Alignment.CenterVertically) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    nameText(Modifier)
                    if (hasValue) valueText(Modifier.padding(start = NAME_START), room - NAME_START - end)
                }
                mark()
            }
        }
    }
}

/** The same room on every side of a button in its row, and between two. */
private val INSET = 6.dp
private val NAME_START = 8.dp // (after INSET)
private val BUTTON = 52.dp
private val GLYPH = 28.dp // (with its margin on the right)
private val DROP_EXTRA = 38.dp // (beside a value that opens: its glyph and margins)

/** The button of a choice: its row says what it does ("ROTATE", "SAVE TO"). */
private const val APPLY = "Apply"

@Composable
private fun Question(title: String, palette: SpoolUiPalette, onYes: () -> Unit, onNo: () -> Unit) {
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
    palette: SpoolUiPalette,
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

/** ◂ or ▸: once on touch, then again and again while it is held. */
@Composable
private fun RepeatButton(glyph: MenuGlyph, label: String, palette: SpoolUiPalette, onSelected: Boolean, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .width(BUTTON)
            .fillMaxHeight()
            .padding(vertical = INSET)
            .clip(RoundedCornerShape(8.dp))
            .background(if (pressed) palette.faint else if (onSelected) palette.panel else palette.panel2)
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
        MenuGlyphIcon(glyph, palette.text, pixel = 2.dp)
    }
}

@Preview(widthDp = 915, heightDp = 412)
@Composable
fun MenuScreenPreview() {
    Spool8Theme {
        MenuScreen(
            menu = MenuUi(
                gen = 1, title = "Steps", depth = 1, selected = 2, path = listOf("Mix"),
                rows = listOf(
                    MenuRowUi(0, MenuRowKind.HEAD, "PATTERN"),
                    MenuRowUi(1, MenuRowKind.ACTION, "COPY PATTERN"),
                    MenuRowUi(2, MenuRowKind.ACTION, "PASTE", isOff = true),
                    MenuRowUi(3, MenuRowKind.VALUE, "SWING", "12 %", hasOptions = true),
                    MenuRowUi(4, MenuRowKind.CHOICE, "CLEAR", "notes and locks", hasOptions = true),
                    MenuRowUi(5, MenuRowKind.MENU, "MORE"),
                    MenuRowUi(6, MenuRowKind.VALUE, "CLOCK", "receive", hasOptions = true),
                    MenuRowUi(7, MenuRowKind.VALUE, "MIDI OUT", "on", hasOptions = true, isSwitch = true),
                    MenuRowUi(8, MenuRowKind.VALUE, "KIT FILTER", "off", hasOptions = true, isSwitch = true),
                ),
            ),
            state = SpoolDashboardState(),
            onTap = {}, onTurn = { _, _ -> }, onAskOptions = {}, onPick = { _, _ -> },
            onBack = {}, onClose = {}, onConfirm = {},
        )
    }
}
