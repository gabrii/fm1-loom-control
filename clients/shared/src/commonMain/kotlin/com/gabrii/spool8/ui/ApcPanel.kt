package com.gabrii.spool8.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.gabrii.spool8.engine.ApcKeys
import com.gabrii.spool8.engine.ApcPadUi
import com.gabrii.spool8.engine.ApcUi
import com.gabrii.spool8.engine.PadMotion
import com.gabrii.spool8.engine.RecordState
import com.gabrii.spool8.engine.SustainState
import kotlin.math.PI
import kotlin.math.sin

/** What is pressed on the APC's picture, by its notes ([ApcKeys]). */
internal class ApcActions(
    val onPress: (note: Int, down: Boolean) -> Unit = { _, _ -> },
    val onTapWithShift: (note: Int) -> Unit = {},
    val onTapSustain: () -> Unit = {},
)

private val GAP = 5.dp
private val GROUP_GAP = 12.dp

/** A button beside the pads, as wide as this many pads. */
private const val WIDE = 1.25f

private fun padWidth(panelWidth: Dp): Dp = (panelWidth - GAP * 8 - GROUP_GAP * 2) / (8 + 3 * WIDE)

/** How high the panel is, at [width], with pads as high as they are wide. */
internal fun apcPanelHeight(width: Dp): Dp = padWidth(width) * 6 + GAP * 5 + GROUP_GAP - GAP

/**
 * The APC Key 25 MK2's pads and buttons where they are on it, lit as on it, and the buttons that take Shift there on their
 * own: all that a keyboard plugged in can do but its keys. Several fingers hold several of them; with a mouse, the right
 * button holds one until it is clicked again.
 */
@Composable
internal fun ApcPanel(apc: ApcUi, palette: SpoolUiPalette, actions: ApcActions, modifier: Modifier = Modifier) {
    val isMoving = apc.blinking.isNotEmpty() || apc.pads.any { it.motion != PadMotion.STEADY }
    val phase = if (isMoving) blinkPhase() else null
    BoxWithConstraints(modifier) {
        val pad = padWidth(maxWidth)
        val high = (maxHeight - GAP * 4 - GROUP_GAP) / 6
        val wide = pad * WIDE
        Row(horizontalArrangement = Arrangement.spacedBy(GROUP_GAP)) {
            Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
                for (row in 0 until 5) {
                    Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                        for (col in 0 until ApcKeys.COLUMNS) {
                            val i = row * ApcKeys.COLUMNS + col
                            Pad(apc.pads[i], "Pad ${row + 1}-${col + 1}", phase, palette, Modifier.size(pad, high)) {
                                actions.onPress(ApcKeys.pad(i), it)
                            }
                        }
                    }
                }
                Row(Modifier.padding(top = GROUP_GAP - GAP), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                    for (key in bottomKeys(apc)) Key(key, apc, phase, palette, actions, Modifier.size(pad, high))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
                val keys = sideKeys(apc)
                for (key in keys.dropLast(1)) Key(key, apc, phase, palette, actions, Modifier.size(wide, high))
                Key(keys.last(), apc, phase, palette, actions, Modifier.padding(top = GROUP_GAP - GAP).size(wide, high))
            }
            Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
                val both = wide * 2 + GAP
                Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                    val tall = Modifier.size(wide, high * 2 + GAP)
                    HeldKey(
                        "Play", apc.isPlaying, palette, tall,
                        lit = lerp(palette.text, palette.panel2, if (apc.isPlaying && !apc.isOnBeat) 0.25f else 0f),
                        onHold = { actions.onPress(ApcKeys.PLAY, it) },
                    ) { ink, _ -> playOrPause(apc.isPlaying, ink) }
                    HeldKey(
                        "Record", apc.record == RecordState.RECORDING, palette, tall, lit = palette.rec, litInk = palette.lighter,
                        ring = palette.rec.takeIf { apc.record == RecordState.ARMED },
                        onHold = { actions.onPress(ApcKeys.RECORD, it) },
                    ) { ink, on -> drawCircle(if (on) ink else palette.rec, size.minDimension * 0.42f) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                    TapKey("HOME", palette, Modifier.size(wide, high)) { actions.onTapWithShift(ApcKeys.STOP_ALL) }
                    TapKey("SEL", palette, Modifier.size(wide, high)) { actions.onTapWithShift(ApcKeys.SELECT) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                    TapKey("UNDO", palette, Modifier.size(wide, high)) { actions.onTapWithShift(ApcKeys.RECORD) }
                    TapKey("FULL\nVEL", palette, Modifier.size(wide, high), apc.isFixedVelocity) { actions.onTapWithShift(ApcKeys.VOLUME) }
                }
                TapKey(
                    "SUSTAIN", palette, Modifier.size(both, high), apc.sustain == SustainState.ON,
                    ring = palette.text.takeIf { apc.sustain == SustainState.ARMED }, onTap = actions.onTapSustain,
                )
                HeldKey(
                    "Shift", apc.isShiftHeld, palette, Modifier.padding(top = GROUP_GAP - GAP).size(both, high), label = "SHIFT",
                    onHold = { actions.onPress(ApcKeys.SHIFT, it) },
                )
            }
        }
    }
}

/** A button's place on the APC, with what it does now. */
internal data class ApcKeyUi(val note: Int, val label: String, val arrow: Arrow? = null)

internal enum class Arrow { UP, DOWN, LEFT, RIGHT }

/** Under the pads. A button with two pages of its own says which is open; with Shift held, each says what it does then. */
internal fun bottomKeys(apc: ApcUi): List<ApcKeyUi> {
    fun either(note: Int, one: String, two: String) = when (note) {
        in apc.lit -> one
        in apc.blinking -> two
        else -> "$one\n$two"
    }
    val turns = if (apc.isShiftHeld) "ENGINE" else "PRESET"
    return listOf(
        ApcKeyUi(ApcKeys.UP, turns, Arrow.UP),
        ApcKeyUi(ApcKeys.DOWN, turns, Arrow.DOWN),
        ApcKeyUi(ApcKeys.LEFT, "PAGE", Arrow.LEFT),
        ApcKeyUi(ApcKeys.RIGHT, "PAGE", Arrow.RIGHT),
        ApcKeyUi(ApcKeys.VOLUME, if (apc.isShiftHeld) "FULL\nVEL" else "MIX"),
        ApcKeyUi(ApcKeys.PAN, either(ApcKeys.PAN, "ARP", "LFO")),
        ApcKeyUi(ApcKeys.SEND, "SENDS"),
        ApcKeyUi(ApcKeys.DEVICE, either(ApcKeys.DEVICE, "EDIT", "ENV")),
    )
}

/** Beside them, from the top. */
internal fun sideKeys(apc: ApcUi): List<ApcKeyUi> = listOf(
    ApcKeyUi(ApcKeys.CLIP_STOP, "SCENES"),
    ApcKeyUi(ApcKeys.SOLO, "DRUMS"),
    ApcKeyUi(ApcKeys.MUTE, "MUTE"),
    ApcKeyUi(ApcKeys.REC_ARM, if (apc.isShiftHeld) "UNDO" else "REC ARM"),
    ApcKeyUi(ApcKeys.SELECT, if (apc.isShiftHeld) "SEL" else "PATTERNS"),
    ApcKeyUi(ApcKeys.STOP_ALL, if (apc.isShiftHeld) "HOME" else "STEPS"),
)

/** From 0 to 1 again and again, as fast as the APC's own lights blink. */
@Composable
private fun blinkPhase(): State<Float> =
    rememberInfiniteTransition(label = "lights").animateFloat(0f, 1f, infiniteRepeatable(tween(500, easing = LinearEasing)), "phase")

@Composable
private fun Pad(
    pad: ApcPadUi,
    name: String,
    phase: State<Float>?,
    palette: SpoolUiPalette,
    modifier: Modifier,
    onHold: (Boolean) -> Unit,
) {
    val dark = lerp(palette.bg, palette.panel2, 0.6f)
    val color = pad.rgb?.toComposeColor() ?: dark
    fun lit(level: Float) = lerp(dark, color, level)
    val isOn by remember(phase, pad.motion) { derivedStateOf { pad.motion != PadMotion.BLINK || phase == null || phase.value < 0.5f } }
    val steady = lit(if (isOn) pad.level else 0f)
    var isDown by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                // (read only while drawing: a light that swells lays nothing out again)
                val swell = if (pad.motion == PadMotion.PULSE && phase != null) 0.6f + 0.4f * sin(phase.value * 2 * PI).toFloat() else 1f
                drawRect(if (swell == 1f) steady else lit(pad.level * swell))
            }
            .then(if (isDown) Modifier.border(2.dp, palette.text, shape) else Modifier)
            .holdable(if (pad.label.isEmpty()) name else "$name, ${pad.label}", { isDown = it }, onHold),
        contentAlignment = Alignment.Center,
    ) {
        KeyLabel(pad.label, padInk(pad, isOn, steady, palette), 20.dp)
    }
}

/** What a pad's name is written in, on [ground], its light just now. */
internal fun padInk(pad: ApcPadUi, isOn: Boolean, ground: Color, palette: SpoolUiPalette): Color = when {
    pad.level >= 0.7f && isOn -> if (ground.luminance() > 0.18f) palette.darker else palette.lighter
    pad.rgb == null || pad.level <= 0.2f -> palette.faint
    ground.luminance() > 0.28f -> palette.darker
    else -> lerp(pad.rgb.toComposeColor(), palette.text, 0.45f)
}

@Composable
private fun Key(key: ApcKeyUi, apc: ApcUi, phase: State<Float>?, palette: SpoolUiPalette, actions: ApcActions, modifier: Modifier) {
    val hasTwo = key.note == ApcKeys.PAN || key.note == ApcKeys.DEVICE // (their second page says its name: no need to blink)
    val isBlinking = key.note in apc.blinking
    val isOn by remember(phase, isBlinking, hasTwo) { derivedStateOf { isBlinking && (hasTwo || phase == null || phase.value < 0.5f) } }
    HeldKey(
        name = listOfNotNull(key.label.replace('\n', ' '), key.arrow?.name?.lowercase()).joinToString(" "),
        isLit = key.note in apc.lit || isOn,
        palette = palette,
        modifier = modifier,
        lit = if (key.note == ApcKeys.REC_ARM) palette.rec else palette.text,
        litInk = if (key.note == ApcKeys.REC_ARM) palette.lighter else palette.bg,
        label = key.label,
        arrow = key.arrow,
        onHold = { actions.onPress(key.note, it) },
    )
}

/** A button that knows for how long it is held. */
@Composable
private fun HeldKey(
    name: String,
    isLit: Boolean,
    palette: SpoolUiPalette,
    modifier: Modifier,
    lit: Color = palette.text,
    litInk: Color = palette.bg,
    ring: Color? = null,
    label: String = "",
    arrow: Arrow? = null,
    onHold: (Boolean) -> Unit,
    icon: (DrawScope.(ink: Color, isLit: Boolean) -> Unit)? = null,
) {
    var isDown by remember { mutableStateOf(false) }
    KeyFace(isLit, palette, modifier, lit, if (isDown) palette.text else ring, Modifier.holdable(name, { isDown = it }, onHold)) {
        val ink = if (isLit) litInk else palette.dim
        if (icon != null) Canvas(Modifier.size(30.dp)) { icon(ink, isLit) }
        if (arrow != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Canvas(Modifier.size(12.dp)) { drawPath(triangle(arrow), ink) }
                KeyLabel(label, ink, 10.dp)
            }
        } else if (label.isNotEmpty()) {
            KeyLabel(label, ink, 14.dp)
        }
    }
}

@Composable
private fun TapKey(
    label: String,
    palette: SpoolUiPalette,
    modifier: Modifier,
    isLit: Boolean = false,
    ring: Color? = null,
    onTap: () -> Unit,
) {
    var isDown by remember { mutableStateOf(false) }
    KeyFace(
        isLit, palette, modifier, palette.text, if (isDown) palette.text else ring,
        Modifier.holdable(label.replace('\n', ' '), { isDown = it }) { if (it) onTap() },
    ) { KeyLabel(label, if (isLit) palette.bg else palette.dim, 14.dp) }
}

@Composable
private fun KeyFace(
    isLit: Boolean,
    palette: SpoolUiPalette,
    modifier: Modifier,
    lit: Color,
    ring: Color?,
    touch: Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (isLit) lit else palette.panel2)
            .then(if (ring != null) Modifier.border(2.dp, ring, shape) else Modifier)
            .then(touch),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Up to two lines, each as large as fits: these letters are about half as wide as high. */
@Composable
private fun KeyLabel(text: String, color: Color, max: Dp, modifier: Modifier = Modifier) {
    if (text.isEmpty()) return
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val lines = text.split('\n')
        val size = minOf(max, maxWidth * 0.8f / (lines.maxOf { it.length } * 0.53f), maxHeight * 0.8f / (lines.size * 1.1f))
        Text(
            text = text,
            color = color,
            style = LocalTextStyle.current.copy(
                fontSize = with(LocalDensity.current) { size.toSp() },
                fontWeight = FontWeight.Bold,
                lineHeight = 1.1.em,
                textAlign = TextAlign.Center,
            ),
            softWrap = false,
            modifier = Modifier.wrapContentHeight(unbounded = true),
        )
    }
}

private fun DrawScope.triangle(arrow: Arrow): Path {
    val w = size.width
    val h = size.height
    val (a, b, c) = when (arrow) {
        Arrow.UP -> Triple(Offset(0f, h * 0.85f), Offset(w, h * 0.85f), Offset(w / 2, h * 0.1f))
        Arrow.DOWN -> Triple(Offset(0f, h * 0.15f), Offset(w, h * 0.15f), Offset(w / 2, h * 0.9f))
        Arrow.LEFT -> Triple(Offset(w * 0.85f, 0f), Offset(w * 0.85f, h), Offset(w * 0.1f, h / 2))
        Arrow.RIGHT -> Triple(Offset(w * 0.15f, 0f), Offset(w * 0.15f, h), Offset(w * 0.9f, h / 2))
    }
    return Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); close() }
}

private fun DrawScope.playOrPause(isPlaying: Boolean, ink: Color) {
    if (isPlaying) {
        val bar = Size(size.width * 0.28f, size.height * 0.84f)
        drawRect(ink, Offset(size.width * 0.14f, size.height * 0.08f), bar)
        drawRect(ink, Offset(size.width * 0.58f, size.height * 0.08f), bar)
    } else {
        drawPath(triangle(Arrow.RIGHT), ink)
    }
}

/**
 * Told when it is pressed and when it is let go of, whatever the finger does between, one finger each. The mouse's right
 * button holds it until the next click on it, so that one hand can hold a pad and tap another. Let go of when it goes away.
 */
@Composable
private fun Modifier.holdable(name: String, onShow: (Boolean) -> Unit, onHold: (Boolean) -> Unit): Modifier {
    val tell by rememberUpdatedState { down: Boolean -> onShow(down); onHold(down) }
    val held = remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { if (held.value) tell(false) } }
    return clearAndSetSemantics {
        contentDescription = name
        role = Role.Button
        onClick { tell(true); tell(false); true }
    }
        .pointerHoverIcon(PointerIcon.Hand)
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val down = awaitFirstDown()
                    down.consume()
                    val stays = currentEvent.buttons.isSecondaryPressed && !held.value
                    if (!held.value) {
                        held.value = true
                        tell(true)
                    }
                    try {
                        awaitUp(down.id)
                    } finally {
                        if (!stays) {
                            held.value = false
                            tell(false)
                        }
                    }
                }
            }
        }
}

private suspend fun AwaitPointerEventScope.awaitUp(finger: PointerId) {
    do {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == finger }
        change?.consume()
    } while (change?.pressed == true)
}
