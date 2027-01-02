package com.gabrii.spool8.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.engine.PagesUi
import com.gabrii.spool8.mirror.MirrorPicture
import com.gabrii.spool8.mirror.MirrorRegion
import com.gabrii.spool8.ui.theme.LocalSpoolFontFamily
import com.gabrii.spool8.ui.update.Action
import com.gabrii.spool8.ui.update.ActionButton
import com.gabrii.spool8.ui.update.InItsOwnSize
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * The FM-1's page, as large as there is room for and drawn at this screen's own sharpness ([ScreenMirror]), with the app's
 * own [knobs] in the place of the FM-1's under it, to tap and turn, and the FM-1's hints at the foot. Its header is the app's.
 * A swipe over it turns its [pages], which have a tab each beside it. While there is no page to show, its place [says] why.
 */
@Composable
internal fun MirrorView(
    picture: MirrorPicture,
    says: MirrorSays?,
    onAct: (MirrorAction) -> Unit,
    palette: SpoolUiPalette,
    pages: PagesUi,
    onNavigate: PageActions,
    /** What the app has to say for a moment, in the place of the FM-1's hints. */
    notice: String?,
    modifier: Modifier = Modifier,
    knobs: @Composable (Modifier) -> Unit,
) {
    val shown = says?.let { settled(it) }
    BoxWithConstraints(modifier) {
        val gap = 6.dp
        val hintsHeight = min(maxWidth / (MirrorPicture.HINTS_WIDTH / HINTS_PIXELS), if (LocalWindowForm.current.isLarge) 30.dp else 22.dp)
        val rest = maxHeight - hintsHeight - gap * 2
        val pageHeight = pageHeight(maxWidth, rest)
        val pageWidth = pageHeight / PAGE_PIXELS * MirrorPicture.SIDE
        val knobsHeight = min(rest - pageHeight, rest * 0.4f)
        val space = (maxHeight - pageHeight - knobsHeight - hintsHeight) / 2
        // (what stays takes more words than fit beside the tabs; what passes leaves them where they are)
        val isAlone = shown?.body != null || (says != null && pages.names.isEmpty() && picture.regions.isEmpty())
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(pageHeight + space)) {
                if (isAlone) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (shown != null) InItsOwnSize { NoScreen(shown, onAct, palette) }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().height(pageHeight), horizontalArrangement = Arrangement.spacedBy(TABS_GAP)) {
                        Box(
                            Modifier.size(pageWidth, pageHeight).clipToBounds().swiped(pages.names.size > 1, onNavigate.onTurnPage),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (shown != null) {
                                InItsOwnSize { NoScreen(shown, onAct, palette) }
                            } else {
                                // (a taller page: all of it in the same place, so smaller)
                                Band(
                                    picture, MirrorPicture.PAGE_TOP, picture.pageBottom - MirrorPicture.PAGE_TOP, MirrorPicture.SIDE, pageHeight,
                                    Modifier.semantics { contentDescription = "The FM-1's screen" },
                                )
                            }
                        }
                        PageTabs(pages, palette, onNavigate, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
            knobs(Modifier.fillMaxWidth().height(knobsHeight))
            Spacer(Modifier.height(space))
            Box(Modifier.fillMaxWidth().height(hintsHeight).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                if (notice != null) {
                    Text(
                        notice, color = palette.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else if (shown == null) {
                    Band(picture, MirrorPicture.HINTS_TOP, HINTS_PIXELS, MirrorPicture.HINTS_WIDTH, hintsHeight)
                }
            }
        }
    }
}

/** [says] once it has lasted ([MirrorSays.afterMs]), and until then what was said before: nothing flickers on the way to a screen. */
@Composable
private fun settled(says: MirrorSays): MirrorSays? {
    var shown by remember { mutableStateOf<MirrorSays?>(null) }
    LaunchedEffect(says) {
        delay(says.afterMs)
        shown = says
    }
    return shown
}

/** In the place of the FM-1's screen: why there is none, and what to do about it. */
@Composable
private fun NoScreen(says: MirrorSays, onAct: (MirrorAction) -> Unit, palette: SpoolUiPalette) {
    // (a try that fails at once would look like a button that does nothing)
    var isTrying by remember { mutableStateOf(false) }
    LaunchedEffect(isTrying) {
        delay(TRYING_MS)
        isTrying = false
    }
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.widthIn(max = 640.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                says.title, color = palette.text, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            if (says.body != null) {
                Text(says.body, color = palette.dim, fontSize = 15.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
            }
        }
        if (says.action != null) {
            val again = says.action == MirrorAction.TRY_AGAIN
            ActionButton(
                Action(if (again && isTrying) "Trying…" else says.button, isMain = true, isEnabled = !(again && isTrying)) {
                    isTrying = again
                    onAct(says.action)
                },
                palette, Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** What the FM-1 says for a moment ([MirrorPicture.message]), as its own header does. */
@Composable
internal fun MirrorMessage(message: MirrorRegion, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        Band(MirrorPicture(listOf(message)), 0, message.h, message.w, min(maxWidth / message.w * message.h, 30.dp))
    }
}

/**
 * How high the FM-1's page is, with the knobs in [rest] too: where it's as wide as it can be, they get what it leaves. A very low window,
 * as over the keyboard of a phone on its side, has no room for it: then it's 0, as a lower one would end the app.
 */
internal fun pageHeight(width: Dp, rest: Dp): Dp =
    min((width - TABS_LEAST - TABS_GAP) / MirrorPicture.SIDE * PAGE_PIXELS, rest - max(rest * 0.3f, 76.dp)).coerceAtLeast(0.dp)

private val TABS_GAP = 10.dp
private val TABS_LEAST = 120.dp

private const val TRYING_MS = 1000L
private const val PAGE_PIXELS = MirrorPicture.PAGE_BOTTOM - MirrorPicture.PAGE_TOP
private const val HINTS_PIXELS = MirrorPicture.SIDE - MirrorPicture.HINTS_TOP

/** [rows] of the FM-1's pixels from [top] on, [across] of them wide, [height] high here. */
@Composable
internal fun Band(picture: MirrorPicture, top: Int, rows: Int, across: Int, height: Dp, modifier: Modifier = Modifier) {
    val scale = with(LocalDensity.current) { height.toPx() } / rows
    val font = LocalSpoolFontFamily.current
    val measurer = rememberTextMeasurer(cacheSize = 128)
    val painter = remember(scale, font, measurer) { MirrorPainter(scale, font, measurer) }
    Box(
        modifier
            .layout { measurable, _ ->
                val all = measurable.measure(Constraints.fixed(painter.edge(across), painter.edge(top + rows) - painter.edge(top)))
                layout(all.width, all.height) { all.place(0, 0) }
            }
            .clipToBounds(),
    ) {
        for (region in picture.regions) {
            if (region.y >= top + rows || region.y + region.h <= top) continue
            key(region.x, region.y, region.w, region.h) { Region(region, painter, top) }
        }
    }
}

/** A part of the screen on a layer of its own, so that only the parts that changed are drawn again. */
@Composable
private fun Region(region: MirrorRegion, painter: MirrorPainter, bandTop: Int) {
    Spacer(
        Modifier
            .layout { measurable, _ ->
                // (its edges on whole pixels, the same ones as its neighbours')
                val left = painter.edge(region.x)
                val top = painter.edge(region.y)
                val it = measurable.measure(
                    Constraints.fixed(painter.edge(region.x + region.w) - left, painter.edge(region.y + region.h) - top),
                )
                layout(it.width, it.height) { it.place(left, top - painter.edge(bandTop)) }
            }
            .graphicsLayer { clip = true }
            .drawBehind { painter.run { paint(region) } },
    )
}

/** Paints the lists of core/gfx_list.h, a pixel of the FM-1's as [scale] of this screen's. */
private class MirrorPainter(private val scale: Float, private val font: FontFamily, private val measurer: TextMeasurer) {
    fun edge(pixel: Int): Int = (pixel * scale).roundToInt()

    /** The firmware's faces: XS, S, B, M, L (tools/gen_font.py), L at the two sizes large type has it, and at Grid's smallest. */
    private val faces = listOf(
        FontWeight.SemiBold to 12f, FontWeight.Medium to 15f, FontWeight.Bold to 15f, FontWeight.SemiBold to 23f,
        FontWeight.Bold to 31f, FontWeight.Bold to 17.4f, FontWeight.Bold to 19.4f, FontWeight.Bold to 9.7f,
    ).map { (weight, size) ->
        // (a density of 1: a size in sp is one in pixels, whatever the text size the device is set to)
        TextStyle(fontFamily = font, fontWeight = weight, fontSize = (size * scale).sp, fontFeatureSettings = "tnum")
    }
    private val pixels = Density(1f)
    private val path = Path()

    fun DrawScope.paint(region: MirrorRegion) {
        drawRect(rgb565(region.background))
        val w = region.words
        // (the region began on a whole pixel: what of its place that left out)
        withTransform({ translate(region.x * scale - edge(region.x), region.y * scale - edge(region.y)) }) {
            var i = 0
            while (i < w.size) i = one(w, i)
        }
    }

    private fun at(v: Short): Float = v * scale / 64f

    /** Draws what is at [i]: where the next is. */
    private fun DrawScope.one(w: ShortArray, i: Int): Int {
        when (w[i].toInt()) {
            RECT -> {
                drawRect(color(w[i + 5]), Offset(at(w[i + 1]), at(w[i + 2])), Size(at(w[i + 3]), at(w[i + 4])))
                return i + 6
            }

            ROUND, FRAME -> {
                val topLeft = Offset(at(w[i + 1]), at(w[i + 2]))
                val size = Size(at(w[i + 3]), at(w[i + 4]))
                val r = at(w[i + 5])
                drawRoundRect(color(w[i + 6]), topLeft, size, CornerRadius(r))
                if (w[i].toInt() == ROUND) return i + 7
                val inner = Size(size.width - 2 * scale, size.height - 2 * scale)
                if (inner.minDimension > 0f) {
                    drawRoundRect(color(w[i + 7]), topLeft + Offset(scale, scale), inner, CornerRadius((r - scale).coerceAtLeast(0f)))
                }
                return i + 8
            }

            LINE -> {
                drawLine(
                    color(w[i + 6]), Offset(at(w[i + 1]), at(w[i + 2])), Offset(at(w[i + 3]), at(w[i + 4])), at(w[i + 5]), StrokeCap.Round,
                )
                return i + 7
            }

            POLY -> {
                val n = w[i + 1].toInt()
                path.rewind()
                for (k in 0 until n) {
                    val x = at(w[i + 4 + 2 * k])
                    val y = at(w[i + 5 + 2 * k])
                    if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                val isFilled = w[i + 2].toInt() == 0
                drawPath(path, color(w[i + 3]), style = if (isFilled) Fill else Stroke(at(w[i + 2]), cap = StrokeCap.Round, join = StrokeJoin.Round))
                return i + 4 + 2 * n
            }

            DOT -> {
                drawCircle(color(w[i + 4]), at(w[i + 3]), Offset(at(w[i + 1]), at(w[i + 2])))
                return i + 5
            }

            TEXT -> return text(w, i)
            AREA -> return area(w, i)

            WASH -> {
                val alpha = w[i + 6] / 256f
                drawRect(color(w[i + 5]), Offset(at(w[i + 1]), at(w[i + 2])), Size(at(w[i + 3]), at(w[i + 4])), alpha)
                return i + 7
            }

            CURTAIN -> return curtain(w, i)
        }
        return w.size // (another version's: the rest can't be told apart)
    }

    /** The letters where the FM-1 has them, exactly as wide as there, so that everything around them fits. */
    private fun DrawScope.text(w: ShortArray, i: Int): Int {
        val n = w[i + 6].toInt()
        val end = i + 7 + (n + 1) / 2
        val letters = CharArray(n) { (w[i + 7 + it / 2].toInt() shr (it % 2 * 8) and 0xFF).toChar() }.concatToString()
        val width = at(w[i + 4])
        if (letters.isBlank() || width <= 0f) return end
        val face = w[i + 1].toInt()
        val style = faces.getOrElse(face and 0xFF) { faces[0] }
        val laid = measurer.measure(letters, style, softWrap = false, maxLines = 1, density = pixels)
        if (laid.size.width == 0) return end
        val color = color(w[i + 5])
        val left = at(w[i + 2])
        val stretch = width / laid.getLineRight(0)
        withTransform({
            translate(left, at(w[i + 3]) - laid.firstBaseline)
            scale(stretch, 1f, Offset.Zero)
        }) {
            drawText(laid, color, drawStyle = Fill) // (said: Android's would go on with the last one's)
            // (the FM-1 draws it twice, a pixel apart)
            if (face and BOLD != 0) drawText(laid, color, drawStyle = Stroke(scale * 0.6f, join = StrokeJoin.Round))
        }
        return end
    }

    /** Columns a pixel wide: one shape, from the middle of each to the next. Steps upright stay so. */
    private fun DrawScope.area(w: ShortArray, i: Int): Int {
        val n = w[i + 1].toInt()
        val x0 = at(w[i + 3])
        val step = at(w[i + 4])
        val first = i + 5
        fun top(k: Int) = at(w[first + 2 * k])
        fun bottom(k: Int) = at(w[first + 2 * k + 1])
        // (a column is drawn from its left edge: in the other direction too)
        val half = scale / 2
        path.rewind()
        path.moveTo(x0 + half - step / 2, top(0))
        for (k in 0 until n) path.lineTo(x0 + half + k * step, top(k))
        path.lineTo(x0 + half + (n - 0.5f) * step, top(n - 1))
        path.lineTo(x0 + half + (n - 0.5f) * step, bottom(n - 1))
        for (k in n - 1 downTo 0) path.lineTo(x0 + half + k * step, bottom(k))
        path.lineTo(x0 + half - step / 2, bottom(0))
        path.close()
        drawPath(path, color(w[i + 2]), style = Fill)
        return first + 2 * n
    }

    /** Columns that fade upward from their foot. */
    private fun DrawScope.curtain(w: ShortArray, i: Int): Int {
        val n = w[i + 1].toInt()
        val color = color(w[i + 2])
        val hem = color(w[i + 5])
        for (k in 0 until n) {
            val at = i + 6 + 4 * k
            val x = at(w[i + 3]) + k * at(w[i + 4])
            val foot = at(w[at])
            val height = at(w[at + 1])
            val share = w[at + 2] / 256f
            if (height > 0f && share > 0f) {
                val stops = Array(FADE) { s ->
                    val up = 1f - s / (FADE - 1f)
                    s / (FADE - 1f) to color.copy(alpha = (share * (1f - up) * (1f - up)).coerceIn(0f, 1f))
                }
                drawRect(
                    Brush.verticalGradient(*stops, startY = foot - height, endY = foot),
                    Offset(x, foot - height), Size(at(w[i + 4]), height),
                )
            }
            if (w[at + 3] > 0) drawRect(hem, Offset(x, foot - scale), Size(at(w[i + 4]), scale), (w[at + 3] / 256f).coerceAtMost(1f))
        }
        return i + 6 + 4 * n
    }

    private companion object {
        const val RECT = 2
        const val ROUND = 3
        const val FRAME = 4
        const val LINE = 5
        const val POLY = 6
        const val DOT = 7
        const val TEXT = 8
        const val AREA = 9
        const val WASH = 10
        const val CURTAIN = 11
        const val BOLD = 0x100
        const val FADE = 6
    }
}

private fun color(v: Short): Color = rgb565(v.toInt() and 0xFFFF)

private fun rgb565(v: Int): Color = Color((v shr 11 and 31) * 255 / 31, (v shr 5 and 63) * 255 / 63, (v and 31) * 255 / 31)
