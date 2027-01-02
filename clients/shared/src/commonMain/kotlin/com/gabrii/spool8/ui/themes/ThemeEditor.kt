package com.gabrii.spool8.ui.themes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.mirror.MirrorPicture
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.Hsv
import com.gabrii.spool8.theme.ThemeEdit
import com.gabrii.spool8.theme.ThemesModel
import com.gabrii.spool8.theme.ThemesState
import com.gabrii.spool8.theme.inHex
import com.gabrii.spool8.theme.rgbIn
import com.gabrii.spool8.theme.toHsv
import com.gabrii.spool8.ui.BackHandler
import com.gabrii.spool8.ui.Band
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.library.BUTTON_SHAPE
import com.gabrii.spool8.ui.library.ButtonLook
import com.gabrii.spool8.ui.library.PageButton
import com.gabrii.spool8.ui.library.PageHead
import com.gabrii.spool8.ui.library.Question
import com.gabrii.spool8.ui.library.RowText
import com.gabrii.spool8.ui.library.Said
import com.gabrii.spool8.ui.library.Saying
import com.gabrii.spool8.ui.library.behindQuestion
import com.gabrii.spool8.ui.library.focusRing
import com.gabrii.spool8.ui.scrollBar
import com.gabrii.spool8.ui.toComposeColor
import kotlin.math.roundToInt

/** A theme that is being made: one of the FM-1's pages in it, its colors, and what changes the one that is picked. */
@Composable
internal fun ThemeEditor(edit: ThemeEdit, state: ThemesState, model: ThemesModel, palette: SpoolUiPalette) {
    val draft = edit.draft
    var word by rememberSaveable { mutableIntStateOf(FmTheme.BG) }
    var page by rememberSaveable { mutableIntStateOf(STEPS) }
    val pick = { its: Int ->
        word = its
        // (the other two pages are track 2's)
        if (its in FmTheme.INK until FmTheme.SHARES && its != FmTheme.INK + 1) page = MIX
    }
    var asksToLeave by remember { mutableStateOf(false) }
    val name = rememberTextFieldState(draft.name)
    val latest by rememberUpdatedState(draft)
    LaunchedEffect(Unit) {
        snapshotFlow { name.text.toString() }.collect { typed ->
            if (FmTheme.nameFrom(typed).isNotEmpty() && FmTheme.nameFrom(typed) != latest.name) model.draft(latest.named(typed))
        }
    }
    val canSave = edit.isChanged && FmTheme.nameFrom(name.text.toString()).isNotEmpty()
    fun leave() {
        if (edit.isChanged) asksToLeave = true else model.cancelEdit()
    }
    BackHandler(onBack = ::leave)

    val head: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            ThemeField(name, "The theme's name", palette, Modifier.weight(1f), input = NAME)
            PageButton("Cancel", palette, ::leave)
            PageButton("Save", palette, model::saveEdit, look = ButtonLook.MAIN, enabled = canSave)
        }
    }
    val says: @Composable () -> Unit = {
        state.error?.let { Said(it, isError = true, palette, model::dismiss) }
        if (state.fm1.status == Fm1Themes.Status.READY) RowText("The FM-1 shows it too, until you save or cancel.", palette, maxLines = 3)
        if (FmTheme.nameFrom(name.text.toString()).isEmpty()) RowText("Give it a name to save it.", palette, maxLines = 2)
        edit.copyOf?.let { RowText("A new theme, from \"$it\".", palette, maxLines = 2) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val (width, high) = maxWidth to maxHeight
        val isWide = width >= 620.dp || width >= 480.dp && high < 640.dp
        val isLow = high < 400.dp
        val half = (width - 16.dp) / 2
        Box(Modifier.fillMaxSize().behindQuestion(asksToLeave)) {
            if (isWide && isLow) {
                Row(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp)) {
                    Column(
                        Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Preview(draft, model, page, { page = it }, min((half - 90.dp) / PICTURE_RATIO, high * 0.62f), palette)
                        says()
                        Hints(draft, palette, pick)
                    }
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        head(Modifier.fillMaxWidth())
                        Scrolled(palette, Modifier.weight(1f)) {
                            Picking(draft, word, palette, model::draft)
                            Colors(draft, word, columns = 2, palette, pick)
                        }
                    }
                }
            } else if (isWide) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    head(Modifier.fillMaxWidth())
                    Row(Modifier.weight(1f), Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Preview(draft, model, page, { page = it }, min((half - 90.dp) / PICTURE_RATIO, high - 290.dp), palette)
                            Picking(draft, word, palette, model::draft)
                        }
                        Scrolled(palette, Modifier.weight(1f).fillMaxHeight()) {
                            says()
                            Hints(draft, palette, pick)
                            Colors(draft, word, columns = if (half >= 400.dp) 3 else 2, palette, pick)
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    head(Modifier.fillMaxWidth())
                    Preview(draft, model, page, { page = it }, min((width - 90.dp) / PICTURE_RATIO, high * 0.24f), palette)
                    Scrolled(palette, Modifier.weight(1f)) {
                        says()
                        Hints(draft, palette, pick)
                        Colors(draft, word, columns = 2, palette, pick)
                    }
                    Picking(draft, word, palette, model::draft)
                }
            }
        }
        if (asksToLeave) {
            Question(
                "Leave without saving?", yes = "Leave", palette, look = ButtonLook.DELETES, no = "Keep editing",
                onYes = { asksToLeave = false; model.cancelEdit() }, onNo = { asksToLeave = false },
            )
        }
    }
}

@Composable
private fun Scrolled(palette: SpoolUiPalette, modifier: Modifier, content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    Column(modifier.scrollBar(scroll, palette, outside = 6.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/** The name as the FM-1 can draw it. */
private val NAME = InputTransformation {
    if (asCharSequence().any { it.code !in 32..126 } || length > FmTheme.MOST_LETTERS) revertAllChanges()
}

/** One of the FM-1's pages in the theme, with a made-up song on it. */
@Composable
private fun Preview(draft: FmTheme, model: ThemesModel, page: Int, onPage: (Int) -> Unit, height: Dp, palette: SpoolUiPalette) {
    var picture by remember { mutableStateOf<MirrorPicture?>(null) }
    val latest by rememberUpdatedState(draft)
    val latestPage by rememberUpdatedState(page)
    LaunchedEffect(model) {
        // (as it's dragged, the newest one only: a snapshot's flow skips what it has no time for)
        snapshotFlow { latestPage to latest }.collect { (its, theme) -> picture = model.sample(its, theme) }
    }
    val now = picture
    if (now == null) {
        ThemeStrip(draft, palette, height = 64.dp)
        return
    }
    Row(Modifier.fillMaxWidth().height(height.coerceAtLeast(36.dp * PAGES.size)), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.clip(BUTTON_SHAPE).background(draft.bg.toComposeColor())) {
            Band(
                now, MirrorPicture.PAGE_TOP, MirrorPicture.PAGE_BOTTOM - MirrorPicture.PAGE_TOP, MirrorPicture.SIDE, height,
                Modifier.semantics { contentDescription = "The FM-1's ${PAGES[page].lowercase()} page in this theme" },
            )
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PAGES.forEachIndexed { i, its ->
                val source = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(BUTTON_SHAPE)
                        .background(if (i == page) palette.text else palette.panel)
                        .focusRing(source, palette, if (i == page) palette.bg else palette.text, BUTTON_SHAPE)
                        .selectable(i == page, source, ripple(), role = Role.Tab) { onPage(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(its, color = if (i == page) palette.bg else palette.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

/** In the order of the core's sample pages. */
private val PAGES = listOf("Steps", "Mix", "Sound")
private const val TINTS = "How tracks are tinted"
private const val STEPS = 0
private const val MIX = 1
private const val PICTURE_RATIO = MirrorPicture.SIDE.toFloat() / (MirrorPicture.PAGE_BOTTOM - MirrorPicture.PAGE_TOP)

/** Every color with its name, to pick one of them. After them the tracks' tints. */
@Composable
private fun Colors(draft: FmTheme, picked: Int, columns: Int, palette: SpoolUiPalette, onPick: (Int) -> Unit) {
    val hard = draft.hints().map { it.word }.toSet()
    for ((head, words) in listOf("Screen" to (0 until FmTheme.INK), "Tracks" to (FmTheme.INK until FmTheme.SHARES))) {
        PageHead(head, palette)
        words.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                row.forEach { word ->
                    val color = draft.color(word)
                    val spoken = "${colorName(word)}, ${color.inHex()}"
                    ColorChip(colorName(word), spoken, listOf(color.toComposeColor()), word == picked, word in hard, palette, Modifier.weight(1f)) {
                        onPick(word)
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    val tints = listOf(draft.tint, draft.mid).map { mixed(draft, it) }
    val spoken = "$TINTS, weak ${draft.tint} and strong ${draft.mid} of ${FmTheme.MOST_SHARE}"
    ColorChip(TINTS, spoken, tints, picked == FmTheme.SHARES, false, palette, Modifier.fillMaxWidth()) { onPick(FmTheme.SHARES) }
}

/** Track 1's ink, [share] of 16 over the background, as the FM-1 mixes it. */
private fun mixed(theme: FmTheme, share: Int): Color {
    val ink = theme.ink[0].toComposeColor()
    val ground = theme.bg.toComposeColor()
    fun of(a: Float, b: Float) = (a * share + b * (FmTheme.MOST_SHARE - share)) / FmTheme.MOST_SHARE
    return Color(of(ink.red, ground.red), of(ink.green, ground.green), of(ink.blue, ground.blue))
}

@Composable
private fun ColorChip(
    name: String,
    spoken: String,
    colors: List<Color>,
    isPicked: Boolean,
    isHard: Boolean,
    palette: SpoolUiPalette,
    modifier: Modifier,
    onPick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(BUTTON_SHAPE)
            .background(palette.panel)
            .then(if (isPicked) Modifier.border(2.dp, palette.text, BUTTON_SHAPE) else Modifier)
            .focusRing(source, palette, shape = BUTTON_SHAPE)
            .selectable(isPicked, source, ripple(), role = Role.RadioButton, onClick = onPick)
            .semantics { contentDescription = if (isHard) "$spoken, has a warning" else spoken }
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        colors.forEach { color ->
            Box(Modifier.size(28.dp).clip(BUTTON_SHAPE).background(color).border(1.dp, palette.faint, BUTTON_SHAPE))
        }
        Text(
            name, Modifier.weight(1f), color = palette.text, fontSize = 14.sp, lineHeight = 16.sp,
            fontWeight = if (isPicked) FontWeight.Bold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (isHard) Text("!", color = palette.warn, fontSize = 18.sp, fontWeight = FontWeight.Black)
    }
}

/** What is hard to read in it, and which tracks look alike on the pads. A tap picks the color. */
@Composable
private fun Hints(draft: FmTheme, palette: SpoolUiPalette, onPick: (Int) -> Unit) {
    val hints = draft.hints()
    if (hints.isEmpty()) return
    val shape = BUTTON_SHAPE
    Column(Modifier.fillMaxWidth().clip(shape).background(palette.panel).border(1.dp, palette.warn, shape).padding(vertical = 4.dp)) {
        hints.forEach { hint ->
            val source = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .focusRing(source, palette)
                    .clickable(source, ripple(), role = Role.Button, onClickLabel = "Pick this color") { onPick(hint.word) }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) { Saying(hint.text, palette) }
        }
    }
}

/** What changes the color [word], or the tints. */
@Composable
private fun Picking(draft: FmTheme, word: Int, palette: SpoolUiPalette, onDraft: (FmTheme) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (word == FmTheme.SHARES) {
            Share("Weak tint", draft.tint, draft, palette) { onDraft(draft.with(tint = it)) }
            Share("Strong tint", draft.mid, draft, palette) { onDraft(draft.with(mid = it)) }
            return@Column
        }
        val color = draft.color(word)
        // (what the sliders say, as long as it comes to this color: a gray keeps its hue, and the FM-1's rounding moves none of them)
        var mine by remember(word) { mutableStateOf(color.toHsv()) }
        val hsv = mine.takeIf { FmTheme.rgb565(it.toRgb()) == draft.words[word] } ?: color.toHsv()
        fun pick(now: Hsv) {
            mine = now
            onDraft(draft.with(word, now.toRgb()))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            PageHead(colorName(word), palette, Modifier.weight(1f))
            HexField(draft, word, palette, onDraft)
        }
        val hues = List(7) { Hsv(it * 60f, 1f, 1f).toRgb().toComposeColor() }
        Amount("Hue", colorName(word), hsv.hue / 360f, hues, "${hsv.hue.roundToInt()} degrees", palette) {
            pick(hsv.copy(hue = (it * 360f).coerceAtMost(359.9f)))
        }
        val weak = hsv.copy(strength = 0f).toRgb().toComposeColor()
        val strong = hsv.copy(strength = 1f).toRgb().toComposeColor()
        Amount("Color", colorName(word), hsv.strength, listOf(weak, strong), percent(hsv.strength), palette) { pick(hsv.copy(strength = it)) }
        val light = hsv.copy(light = 1f).toRgb().toComposeColor()
        Amount("Light", colorName(word), hsv.light, listOf(Color.Black, light), percent(hsv.light), palette) { pick(hsv.copy(light = it)) }
    }
}

private fun percent(part: Float) = "${(part * 100).roundToInt()} %"

@Composable
private fun Share(name: String, value: Int, draft: FmTheme, palette: SpoolUiPalette, onPick: (Int) -> Unit) {
    val most = FmTheme.MOST_SHARE
    Amount(name, TINTS, value.toFloat() / most, listOf(mixed(draft, 0), mixed(draft, most)), "$value of $most", palette, steps = most - 1) {
        onPick((it * most).roundToInt())
    }
}

@Composable
private fun HexField(draft: FmTheme, word: Int, palette: SpoolUiPalette, onDraft: (FmTheme) -> Unit) {
    val field = rememberTextFieldState(draft.color(word).inHex())
    val latest by rememberUpdatedState(draft)
    LaunchedEffect(word, draft.words[word]) {
        // (not while its own text says the same: the FM-1's rounding would change it under the person's fingers)
        val typed = rgbIn(field.text.toString())
        if (typed == null || FmTheme.rgb565(typed) != draft.words[word]) field.setTextAndPlaceCursorAtEnd(draft.color(word).inHex())
    }
    LaunchedEffect(word) {
        snapshotFlow { field.text.toString() }.collect { text ->
            val typed = rgbIn(text) ?: return@collect
            if (FmTheme.rgb565(typed) != latest.words[word]) onDraft(latest.with(word, typed))
        }
    }
    ThemeField(field, "${colorName(word)} as a number", palette, Modifier.width(widthAt(15, 112.dp)), input = HEX, size = 15)
}

/** [width], which fits a text of [size] at the usual size, for the size that the person has their text at. */
@Composable
private fun widthAt(size: Int, width: Dp): Dp = with(LocalDensity.current) { width * (size.sp.toDp() / size.dp) }

private val HEX = InputTransformation { if (length > 7) revertAllChanges() }

/** A slider over the colors that it goes through. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Amount(
    name: String,
    of: String,
    value: Float,
    colors: List<Color>,
    says: String,
    palette: SpoolUiPalette,
    steps: Int = 0,
    onPick: (Float) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(48.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Text(name, Modifier.width(widthAt(14, if (steps > 0) 84.dp else 44.dp)), color = palette.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        val slider = remember(steps) { SliderState(value, steps) }
        slider.value = value
        Slider(
            slider, onPick, Modifier.weight(1f).semantics { contentDescription = "$of, ${name.lowercase()}"; stateDescription = says },
            thumb = {
                Canvas(Modifier.size(20.dp, 34.dp)) {
                    val round = CornerRadius(6.dp.toPx())
                    drawRoundRect(palette.bg, cornerRadius = round)
                    val edge = 2.dp.toPx()
                    drawRoundRect(palette.text, Offset(edge, edge), Size(size.width - 2 * edge, size.height - 2 * edge), round)
                }
            },
            track = {
                Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                    val round = CornerRadius(size.height / 2)
                    drawRoundRect(Brush.horizontalGradient(colors), cornerRadius = round)
                    drawRoundRect(palette.faint, cornerRadius = round, style = Stroke(1.dp.toPx()))
                }
            },
        )
    }
}
