package com.gabrii.spool8.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.engine.AmountUi
import com.gabrii.spool8.engine.OptionsUi
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.ui.theme.Spool8Theme
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** What was tapped to be set ([row] as in [OptionsUi]), and where its value and (in a list) all of its row are on the screen. */
internal data class Tapped(val row: Int, val value: Rect, val line: Rect? = null)

/**
 * What a value can be set to, over the screen and next to the value: a list of names (picking one closes it), or a
 * slider from the least to the most (it stays open). A tap anywhere else closes it. The knobs of the main screen and the
 * rows of the SEL lists use the same one: centered on a knob, ending where a row's value ends, a slider as wide as the row.
 */
@Composable
internal fun Picker(
    options: OptionsUi,
    name: String,
    value: String,
    at: Tapped,
    accent: Color,
    palette: SpoolUiPalette,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isBipolar: Boolean = false,
    areButtons: Boolean = false, // (the FM-1's, drawn as the header draws the one it is on)
) {
    // (a long run of numbers is an amount with steps: nobody looks for theirs in a list of 64)
    val numbers = options.names.size > LONG && options.names.all { it == null || it.firstOrNull()?.let { c -> c in "0123456789+-." } == true }
    if (numbers && null in options.names) return // (more of them on their way)
    val amount = options.amount ?: if (numbers) {
        AmountUi(options.names.size - 1, options.names.first().orEmpty(), options.names.last().orEmpty())
    } else {
        null
    }
    BackHandler(onBack = onDismiss)
    val edges = LocalScreenEdges.current
    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
    ) {
        Box(
            Modifier
                .screenPadding(edges)
                .nextTo(if (amount != null) at.line ?: at.value else at.value, centered = at.line == null)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.panel)
                // (a tap beside the slider is not one outside)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {}),
            propagateMinConstraints = true, // (as wide as the value's place: a picked name's row too)
        ) {
            if (amount != null) {
                val width = at.line?.let { with(LocalDensity.current) { it.width.toDp() } } ?: SLIDER_WIDTH
                AmountSlider(amount, options.current, name, value, accent, isBipolar, palette, onPick, Modifier.width(width))
            } else {
                NameList(options, palette, areButtons) { onDismiss(); if (it != options.current) onPick(it) }
            }
        }
    }
}

private const val LONG = 12

/** Under [anchor] (its place in the window) or over it, wherever there is room, and at least as wide. */
private fun Modifier.nextTo(anchor: Rect, centered: Boolean): Modifier = layout { measurable, constraints ->
    val margin = 10.dp.roundToPx()
    val near = 4.dp.roundToPx()
    val box = measurable.measure(
        Constraints(
            minWidth = anchor.width.roundToInt().coerceIn(0, constraints.maxWidth - 2 * margin),
            maxWidth = constraints.maxWidth - 2 * margin,
            maxHeight = constraints.maxHeight - 2 * margin,
        ),
    )
    layout(constraints.maxWidth, constraints.maxHeight) {
        val value = anchor.translate(-(coordinates?.positionInRoot() ?: Offset.Zero))
        val under = value.bottom.roundToInt() + near
        val over = value.top.roundToInt() - near - box.height
        val lowest = constraints.maxHeight - margin - box.height
        val y = if (under <= lowest) under else if (over >= margin) over else lowest
        val x = if (centered) value.center.x.roundToInt() - box.width / 2 else value.right.roundToInt() - box.width
        box.place(x.coerceIn(margin, constraints.maxWidth - margin - box.width), y)
    }
}

@Composable
private fun NameList(options: OptionsUi, palette: SpoolUiPalette, areButtons: Boolean, onPick: (Int) -> Unit) {
    val density = LocalDensity.current
    // (the eight buttons in one column are too high for a phone on its side)
    val columns = if (areButtons && options.names.size > 4) 2 else 1
    val rows = (options.names.size + columns - 1) / columns
    val scroll = rememberScrollState(with(density) { (OPTION * (options.current % rows.coerceAtLeast(1) - 2)).roundToPx() }.coerceAtLeast(0))
    Box(Modifier.scrollBar(scroll, palette), propagateMinConstraints = true) {
        Row(Modifier.width(IntrinsicSize.Max).verticalScroll(scroll)) {
            for (column in options.names.withIndex().chunked(rows.coerceAtLeast(1))) {
                Column(Modifier.weight(1f).width(IntrinsicSize.Max)) {
                    for ((i, name) in column) {
                        val now = i == options.current
                        if (name == "-" && !now) continue // (not there on this engine: the FM-1 skips it too)
                        val color = if (now) palette.text else palette.dim
                        val place = Modifier
                            .fillMaxWidth()
                            .background(if (now) palette.panel2 else Color.Transparent)
                            .clickable(enabled = name != null) { onPick(i) }
                            .height(OPTION)
                        if (areButtons) {
                            Box(place.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) { ButtonBadge(name.orEmpty(), palette, color = color) }
                            continue
                        }
                        Text(
                            text = name.orEmpty(),
                            color = color,
                            fontSize = 20.sp,
                            fontWeight = if (now) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            modifier = place.padding(start = 16.dp, end = 24.dp).centeredLine(),
                        )
                    }
                }
            }
        }
    }
}

private val OPTION = 46.dp

/** One line of text in the middle of its height. */
private fun Modifier.centeredLine(): Modifier = layout { measurable, constraints ->
    val text = measurable.measure(constraints.copy(minHeight = 0))
    layout(maxOf(text.width, constraints.minWidth), constraints.maxHeight) { text.place(0, (constraints.maxHeight - text.height) / 2) }
}

/** How far a list is scrolled, over its right edge (or [outside] it) and up to [end] from its bottom; nothing when all of it fits. */
internal fun Modifier.scrollBar(
    scroll: ScrollState,
    palette: SpoolUiPalette,
    outside: Dp = 0.dp,
    end: Dp = 0.dp,
): Modifier = drawWithContent {
    drawContent()
    if (scroll.maxValue in 1 until Int.MAX_VALUE) {
        val w = 4.dp.toPx()
        val height = size.height - end.toPx()
        val thumb = (height * size.height / (size.height + scroll.maxValue)).coerceAtLeast(28.dp.toPx())
        drawRoundRect(
            palette.faint,
            Offset(size.width + outside.toPx() - w, (height - thumb) * scroll.value / scroll.maxValue),
            Size(w, thumb),
            CornerRadius(w / 2),
        )
    }
}

/** The value in words over a bar that follows the finger, with its least and its most under the ends. */
@Composable
private fun AmountSlider(
    amount: AmountUi,
    current: Int,
    name: String,
    value: String,
    accent: Color,
    isBipolar: Boolean,
    palette: SpoolUiPalette,
    onSet: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val most = amount.most.coerceAtLeast(1)
    var dragged by remember { mutableStateOf<Int?>(null) }
    var held by remember { mutableStateOf(false) }
    // Where the finger left it, until the FM-1 has told where that is
    LaunchedEffect(held, dragged) {
        if (!held && dragged != null) {
            delay(500)
            dragged = null
        }
    }
    val at = dragged ?: current
    val set by rememberUpdatedState(onSet)
    val from by rememberUpdatedState(at)
    fun moveTo(to: Int) {
        if (to != from) {
            dragged = to
            set(to)
        }
    }
    Column(
        modifier = modifier.padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(
                name, color = palette.dim, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                value, color = palette.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.padding(start = 16.dp),
            )
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .semantics {
                    contentDescription = name
                    progressBarRangeInfo = ProgressBarRangeInfo(at.toFloat(), 0f..most.toFloat(), (most - 1).coerceAtLeast(0))
                    setProgress { moveTo(it.roundToInt().coerceIn(0, most)); true }
                }
                .pointerInput(most) {
                    // (the ends of the bar's round caps are its least and its most)
                    val cap = SLIDER_BAR.toPx() / 2
                    fun valueAt(x: Float) = ((x - cap) / (size.width - 2 * cap) * most).roundToInt().coerceIn(0, most)
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        held = true
                        moveTo(valueAt(down.position.x))
                        drag(down.id) { it.consume(); moveTo(valueAt(it.position.x)) }
                        held = false
                    }
                },
        ) {
            val h = SLIDER_BAR.toPx()
            val cap = h / 2
            amountBar(
                at = if (at < 0) null else (cap + at / most.toFloat() * (size.width - h)) / size.width,
                isBipolar = isBipolar || amount.isAroundZero,
                track = palette.panel2,
                fill = if (held) palette.bright else accent,
                height = h,
                roundTo = true,
            )
        }
        // (firmware that doesn't tell them: nothing under the bar)
        if (amount.leastText.isNotEmpty() || amount.mostText.isNotEmpty()) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            for (end in listOf(amount.leastText, amount.mostText)) {
                Text(end, color = palette.dim, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

/** As far under zero as over it ("-64" to "+63"). */
private val AmountUi.isAroundZero: Boolean
    get() {
        val (least, most) = listOf(leastText, mostText).map { t -> t.takeWhile { it in "+-.0123456789" }.toFloatOrNull() ?: return false }
        return least < 0 && abs(least + most) <= 1
    }

private val SLIDER_WIDTH = 460.dp
private val SLIDER_BAR = 32.dp

/**
 * A bar in the middle of its place, both ends always round, filled up to [at] (0 to 1, null for no value) or, when
 * [isBipolar], from the middle to there. With [roundTo] the fill's round end reaches half its height past [at], so it is
 * centered under a finger there.
 */
internal fun DrawScope.amountBar(
    at: Float?,
    isBipolar: Boolean,
    track: Color,
    fill: Color,
    height: Float,
    roundTo: Boolean = false,
) {
    val top = (size.height - height) / 2f
    val round = CornerRadius(height / 2f, height / 2f)
    drawRoundRect(track, Offset(0f, top), Size(size.width, height), round)
    if (at == null) return
    val half = height / 2f
    val x = (at * size.width).coerceIn(0f, size.width)
    val end = if (roundTo) half else 0f
    if (isBipolar) {
        val mid = size.width / 2f
        val (left, right) = when {
            x < mid - half + end -> x - end to mid + end
            x > mid + half - end -> mid - end to x + end
            else -> mid - half to mid + half
        }
        drawRoundRect(fill, Offset(left, top), Size(right - left, height), round)
    } else if (x > 0f && (!roundTo || x > half)) {
        drawRoundRect(fill, Offset(0f, top), Size(max(height, x + end).coerceAtMost(size.width), height), round)
    }
}

@Preview(widthDp = 915, heightDp = 412)
@Composable
fun PickerSliderPreview() {
    val palette = spoolPaletteFor(Themes.BW.theme)
    Spool8Theme {
        Picker(
            OptionsUi(0x44, 64, emptyList(), AmountUi(127, "0%", "100%")), "cutoff", "50%",
            Tapped(0x44, Rect(300f, 700f, 700f, 780f)), palette.ok, palette, onPick = {}, onDismiss = {},
        )
    }
}
