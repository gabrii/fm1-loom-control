package com.gabrii.spool8.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.ui.ALARM
import com.gabrii.spool8.ui.LocalWindowForm
import com.gabrii.spool8.ui.SpoolUiPalette
import kotlin.math.roundToInt

// What the pages of the projects and of the backups are made of.

/** [content] as large as it is meant, where a narrow window has the dashboard and the menus smaller: text is to be read, and tapped. */
@Composable
internal fun AtOwnSize(content: @Composable () -> Unit) {
    val scale = LocalWindowForm.current.scale
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides if (scale < 1f) Density(density.density / scale, density.fontScale) else density,
        content = content,
    )
}

internal enum class ButtonLook {
    /** The one thing to do. */
    MAIN,
    PLAIN,

    /** It takes something away for good. */
    DELETES,
}

internal val BUTTON_SHAPE = RoundedCornerShape(8.dp)

@Composable
internal fun PageButton(
    text: String,
    palette: SpoolUiPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    look: ButtonLook = ButtonLook.PLAIN,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    val isMain = look == ButtonLook.MAIN && enabled
    Box(
        modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 64.dp)
            .clip(BUTTON_SHAPE)
            .background(if (isMain) palette.text else if (enabled) palette.panel2 else palette.panel)
            .focusRing(source, palette, if (isMain) palette.bg else palette.text, BUTTON_SHAPE)
            .clickable(source, ripple(), enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (!enabled) palette.faint else if (isMain) palette.bg else palette.text,
            fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

private var isByKeyboard by mutableStateOf(false)

/** Knows for [focusRing] whether the person is at the keyboard: a click moves the focus too, and needs no ring. */
internal fun Modifier.watchesKeyboard(): Modifier = this
    .onPreviewKeyEvent {
        isByKeyboard = true
        false
    }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) isByKeyboard = false
        }
    }

/** Where the keyboard is. */
@Composable
internal fun Modifier.focusRing(source: InteractionSource, palette: SpoolUiPalette, color: Color = palette.text, shape: Shape = ROW_SHAPE): Modifier {
    val isFocused by source.collectIsFocusedAsState()
    return if (isFocused && isByKeyboard) border(1.dp, palette.bg, shape).padding(1.dp).border(2.dp, color, shape).padding(1.dp) else this
}

internal val ROW_SHAPE = RoundedCornerShape(8.dp)

/** A row of a list, [isPicked] or not: by its frame, not only by its color. */
internal fun Modifier.pageRow(isPicked: Boolean, palette: SpoolUiPalette): Modifier = this
    .fillMaxWidth()
    .heightIn(min = 52.dp)
    .clip(ROW_SHAPE)
    .background(palette.panel)
    .then(if (isPicked) Modifier.border(2.dp, palette.text, ROW_SHAPE) else Modifier)

@Composable
internal fun RowTitle(text: String, palette: SpoolUiPalette, modifier: Modifier = Modifier, isPicked: Boolean = false, isQuiet: Boolean = false) {
    Text(
        text, modifier, color = if (isQuiet) palette.dim else palette.text, fontSize = 16.sp, lineHeight = 19.sp,
        fontWeight = if (isQuiet) FontWeight.Medium else FontWeight.Bold, maxLines = if (isPicked) 4 else 1, overflow = TextOverflow.Ellipsis,
    )
}

/** Under a row's title. */
@Composable
internal fun RowText(text: String, palette: SpoolUiPalette, modifier: Modifier = Modifier, isPicked: Boolean = false, maxLines: Int = 1) {
    Text(
        text, modifier, color = if (isPicked) palette.text else palette.dim, fontSize = 13.sp, lineHeight = 17.sp,
        fontWeight = FontWeight.Medium, maxLines = if (isPicked) Int.MAX_VALUE else maxLines, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun PageHead(text: String, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    Text(
        text, modifier.semantics { heading() }, color = palette.dim, fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold,
        maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

/** What the page says by itself, and what a screen reader says as it changes. */
@Composable
internal fun Saying(text: String, palette: SpoolUiPalette, modifier: Modifier = Modifier, isQuiet: Boolean = false, isUrgent: Boolean = false) {
    Text(
        text,
        modifier.semantics { liveRegion = if (isUrgent) LiveRegionMode.Assertive else LiveRegionMode.Polite },
        color = if (isQuiet) palette.dim else palette.text, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium,
    )
}

/** What went wrong, or what was done, until the person has read it. [onAgain]: for what may go well the next time. */
@Composable
internal fun Said(
    text: String,
    isError: Boolean,
    palette: SpoolUiPalette,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    isNarrow: Boolean = false,
    onAgain: (() -> Unit)? = null,
) {
    val box = modifier
        .fillMaxWidth()
        .clip(ROW_SHAPE)
        .background(palette.panel)
        .border(1.dp, if (isError) palette.warn else palette.line, ROW_SHAPE)
    if (onAgain != null && isNarrow) {
        Column(box.padding(4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Saying(text, palette, Modifier.padding(start = 8.dp, top = 6.dp, end = 8.dp), isUrgent = isError)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                PageButton("OK", palette, onClose, Modifier.weight(1f))
                PageButton("Try again", palette, onAgain, Modifier.weight(1f), ButtonLook.MAIN)
            }
        }
        return
    }
    Row(
        box.padding(start = 12.dp, top = 4.dp, end = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Saying(text, palette, Modifier.weight(1f).padding(vertical = 4.dp), isUrgent = isError)
        PageButton("OK", palette, onClose)
        if (onAgain != null) PageButton("Try again", palette, onAgain, look = ButtonLook.MAIN)
    }
}

/** What must not be done, or an FM-1 wouldn't start any more: nobody is to miss it. [isNow]: it counts from this moment. */
@Composable
internal fun Warning(title: String, text: String, palette: SpoolUiPalette, isNow: Boolean = false) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(ROW_SHAPE)
            .background(ALARM)
            // (on a light ground it's the frame that stands out)
            .then(if (palette.isLight) Modifier.border(if (isNow) 4.dp else 3.dp, Color.Black, ROW_SHAPE) else Modifier)
            .padding(horizontal = if (isNow) 18.dp else 12.dp, vertical = if (isNow) 16.dp else 10.dp)
            .semantics(mergeDescendants = true) { liveRegion = if (isNow) LiveRegionMode.Assertive else LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(if (isNow) 8.dp else 4.dp),
    ) {
        // (in very large text it's large as it is)
        val (large, small) = if (isNow && LocalDensity.current.fontScale < 1.6f) 25 to 18 else 17 to 15
        Text(title, color = Color.Black, fontSize = large.sp, lineHeight = (large * 1.2f).sp, fontWeight = FontWeight.Black)
        Text(text, color = Color.Black, fontSize = small.sp, lineHeight = (small * 1.3f).sp, fontWeight = FontWeight.Bold)
    }
}

/** [text] and how far it is, with what must not be done [meanwhile] under it. */
@Composable
internal fun Working(text: String, progress: Float, meanwhile: String?, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
            Text(
                text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, color = palette.text,
                fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold,
            )
            Text(
                "${(progress.coerceIn(0f, 1f) * 100).roundToInt()} %", Modifier.clearAndSetSemantics {}, color = palette.text,
                fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold,
            )
        }
        Canvas(
            Modifier.fillMaxWidth().height(8.dp).semantics {
                contentDescription = text
                progressBarRangeInfo = ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f)
            },
        ) {
            val round = CornerRadius(size.height / 2)
            drawRoundRect(palette.panel2, cornerRadius = round)
            drawRoundRect(palette.ok, size = Size((size.width * progress.coerceIn(0f, 1f)).coerceAtLeast(size.height), size.height), cornerRadius = round)
        }
        if (meanwhile != null) RowText(meanwhile, palette, maxLines = 3)
    }
}

/** Nothing of it is tapped, read out or reached with the keyboard while a question is over it. */
internal fun Modifier.behindQuestion(isAsked: Boolean): Modifier =
    if (!isAsked) this else clearAndSetSemantics {}.focusProperties { onEnter = { cancelFocusChange() } }.focusGroup()

/** How far a long list is scrolled, [outside] of its right edge: by its rows, which are about as high as each other. */
internal fun Modifier.scrollBar(list: LazyListState, palette: SpoolUiPalette, outside: Dp): Modifier = drawWithContent {
    drawContent()
    val info = list.layoutInfo
    val seen = info.visibleItemsInfo
    if (seen.isEmpty() || (!list.canScrollForward && !list.canScrollBackward)) return@drawWithContent
    val first = seen.first().let { it.index + (-it.offset.toFloat() / it.size).coerceIn(0f, 1f) }
    val share = (seen.size.toFloat() / info.totalItemsCount).coerceIn(0.06f, 1f)
    val w = 4.dp.toPx()
    val thumb = (size.height * share).coerceAtLeast(28.dp.toPx())
    val at = if (!list.canScrollForward) 1f else (first / (info.totalItemsCount - seen.size + 1).coerceAtLeast(1)).coerceIn(0f, 1f)
    drawRoundRect(palette.faint, Offset(size.width + outside.toPx() - w, (size.height - thumb) * at), Size(w, thumb), CornerRadius(w / 2))
}
