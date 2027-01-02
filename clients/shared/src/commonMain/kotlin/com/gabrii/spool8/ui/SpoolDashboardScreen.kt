package com.gabrii.spool8.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.ApcUi
import com.gabrii.spool8.engine.AuxTrackButtonUi
import com.gabrii.spool8.engine.BATTERY_USB
import com.gabrii.spool8.engine.FmSection
import com.gabrii.spool8.engine.HeaderPillUi
import com.gabrii.spool8.engine.KnobCellUi
import com.gabrii.spool8.engine.LinkStatus
import com.gabrii.spool8.engine.SpoolDashboardState
import com.gabrii.spool8.engine.OptionsUi
import com.gabrii.spool8.engine.PLAY
import com.gabrii.spool8.engine.TrackRowUi
import com.gabrii.spool8.engine.TrackStatusKind
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.ui.theme.Spool8Theme
import com.gabrii.spool8.ui.update.UpdateSignPlace
import kotlin.math.roundToInt

/**
 * Pure FM-1-mimetic landscape dashboard reproducing TouchOSC v0.9 (`build_tosc.py` 960x432)
 * using the firmware's exact Barlow Semi Condensed typography (`tnum` tabular figures).
 */
@Composable
internal fun SpoolDashboardScreen(
    state: SpoolDashboardState,
    activeTransport: ActiveFm1Transport = ActiveFm1Transport.NONE,
    bridgeStopped: Boolean = false,
    onSelectTrack: (Int) -> Unit = {},
    onToggleTrackMute: (Int) -> Unit = {},
    onSelectAuxTrack: (Int) -> Unit = {},
    onAskOptions: (Int) -> Unit = {},
    onPick: (row: Int, value: Int) -> Unit = { _, _ -> },
    onToggleTrackSolo: (Int) -> Unit = {},
    onNavigate: PageActions = PageActions(),
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGuide: () -> Unit,
    modifier: Modifier = Modifier,
    large: LargeScreen = LargeScreen(),
    mirror: MirrorPlace = MirrorPlace(),
) {
    val palette = remember(state.theme) { spoolPaletteFor(state.theme) }
    var tapped by remember { mutableStateOf<Tapped?>(null) }
    val onTapRow: (Int, Rect) -> Unit = { row, bounds ->
        tapped = Tapped(row, bounds)
        if (row != ROW_SECTIONS && row != LcpConstants.ROW_PAGES) onAskOptions(row) // (those two are known already)
    }
    val onTapKnob: (KnobCellUi, Rect) -> Unit = { knob, bounds ->
        val row = LcpConstants.ROW_KNOB + knob.index - 1
        onTapRow(row, bounds)
    }

    val at = tapped
    val options = when (at?.row) {
        ROW_SECTIONS -> OptionsUi(ROW_SECTIONS, state.sections.indexOfFirst { it.name == state.headerSectionText }, state.sections.map { it.name })
        LcpConstants.ROW_PAGES -> OptionsUi(LcpConstants.ROW_PAGES, state.pages.current, state.pages.names)
        else -> state.options
    }
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().silentWhen(at != null && options?.row == at.row)) {
            Dashboard(
                state, activeTransport, bridgeStopped, palette, onSelectTrack, onToggleTrackMute, onToggleTrackSolo, onSelectAuxTrack, onTapKnob,
                onTapRow, onOpenDevices, onOpenSettings, onOpenGuide, large, mirror,
            )
        }
        if (at != null && options?.row == at.row) {
            val knob = (state.row1Knobs + state.row2Knobs).getOrNull(at.row - LcpConstants.ROW_KNOB) // (null: none of them)
            val isSound = at.row == LcpConstants.ROW_SOUND
            Picker(
                options, knob?.name ?: if (isSound) "Preset" else "Engine",
                knob?.valueText ?: if (isSound) state.headerSoundText else state.headerEngineText, at,
                (knob?.accentRgb ?: state.headerTrackBgRgb).toComposeColor(), palette,
                onPick = {
                    when (at.row) {
                        ROW_SECTIONS -> state.sections.getOrNull(it)?.let(onNavigate.onOpenSection)
                        LcpConstants.ROW_PAGES -> onNavigate.onOpenPage(it)
                        else -> onPick(at.row, it)
                    }
                },
                onDismiss = { tapped = null },
                isBipolar = knob?.isBipolar == true,
                areButtons = at.row == ROW_SECTIONS,
            )
        }
    }
}

/** The sections, tapped in the header: no row the FM-1 knows. */
private const val ROW_SECTIONS = -1

/** Around the FM-1's pages: to one of its button's ([SpoolDashboardState.pages]), the next or the last one, another button's, and SEL. */
internal class PageActions(
    val onOpenPage: (Int) -> Unit = {},
    val onTurnPage: (Int) -> Unit = {},
    val onOpenSection: (FmSection) -> Unit = {},
    val onOpenMenu: () -> Unit = {},
)

/**
 * The FM-1's screen in the place of the upper knobs, while it is shown ([screen] is null while it is not): it is given the
 * place for both, and the lower knobs to put under it. [message] is what the FM-1 says for a moment, shown in the header.
 */
internal class MirrorPlace(
    val onShow: (Boolean) -> Unit = {},
    val message: (@Composable (Modifier) -> Unit)? = null,
    val screen: (@Composable (Modifier, knobs: @Composable (Modifier) -> Unit) -> Unit)? = null,
)

/** What a large screen has besides ([WindowForm.isLarge]): the APC to play on, unless [apc] is null, and knobs to turn. */
internal class LargeScreen(
    val apc: ApcUi? = null,
    val onApc: ApcActions = ApcActions(),
    val onShowApc: (Boolean) -> Unit = {},
    val onTurnKnob: (knob: Int, clicks: Int) -> Unit = { _, _ -> },
)

@Composable
private fun Dashboard(
    state: SpoolDashboardState,
    activeTransport: ActiveFm1Transport,
    bridgeStopped: Boolean,
    palette: SpoolUiPalette,
    onSelectTrack: (Int) -> Unit,
    onToggleTrackMute: (Int) -> Unit,
    onToggleTrackSolo: (Int) -> Unit,
    onSelectAuxTrack: (Int) -> Unit,
    onTapKnob: (KnobCellUi, Rect) -> Unit,
    onTapHeader: (row: Int, Rect) -> Unit,
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGuide: () -> Unit,
    large: LargeScreen,
    mirror: MirrorPlace,
) {
    val edges = LocalScreenEdges.current
    val form = LocalWindowForm.current
    val knobArea: @Composable (Modifier) -> Unit = { place ->
        val onTurnKnob = large.onTurnKnob.takeIf { form.isLarge }
        mirror.screen?.invoke(place) { KnobRowSection(state.row2Knobs, palette, onTapKnob, modifier = it, onTurnKnob = onTurnKnob) } ?: KnobArea(
            state, palette, onTapKnob,
            onFooterClick = { if (state.linkStatus != LinkStatus.LINKED || bridgeStopped) onOpenDevices() },
            modifier = place, onTurnKnob = onTurnKnob, hasButtons = large.apc != null,
        )
    }
    if (form.isLarge) {
        val header: @Composable () -> Unit = {
            HeaderBar(
                state, activeTransport, bridgeStopped, palette, onTapHeader, onOpenDevices, onOpenSettings, onOpenGuide,
                mirror, isApcShown = large.apc != null, onShowApc = large.onShowApc,
            )
        }
        val tracks: @Composable (Modifier) -> Unit = {
            TrackColumn(
                state.tracks, state.auxTracks, palette, onSelectTrack, onToggleTrackMute, onToggleTrackSolo, onSelectAuxTrack, it,
                isLarge = true, columns = if (form.isUpright) 2 else 1,
            )
        }
        LargeDashboard(palette, header, knobArea, tracks, apc = large.apc?.let { { ApcPanel(it, palette, large.onApc, Modifier.fillMaxSize()) } })
        return
    }
    // (the first track's number stands clear of a round corner of the screen, and its row is as round)
    val tracksLeft = max(edges.panelLeft, edges.clearOfCorner(edges.panelTop + 12.dp) - 10.dp)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .absolutePadding(tracksLeft, edges.panelTop, edges.panelRight, edges.panelBottom)
            // (only a small window is upright: its round corners are nobody's to ask about)
            .padding(if (form.isUpright) 4.dp else 0.dp),
    ) {
        if (maxWidth >= maxHeight) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TrackColumn(
                    tracks = state.tracks,
                    auxTracks = state.auxTracks,
                    palette = palette,
                    onSelectTrack = onSelectTrack,
                    onToggleTrackMute = onToggleTrackMute,
                    onToggleTrackSolo = onToggleTrackSolo,
                    onSelectAuxTrack = onSelectAuxTrack,
                    topLeft = edges.roundAt(tracksLeft, edges.panelTop),
                    bottomLeft = edges.roundAt(tracksLeft + BUTTON_ROOM, edges.panelBottom + BUTTON_ROOM),
                    modifier = Modifier
                        .fillMaxHeight()
                        .weight(0.27f),
                )

                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .weight(0.73f),
                ) {
                    HeaderBar(
                        state = state,
                        activeTransport = activeTransport,
                        bridgeStopped = bridgeStopped,
                        palette = palette,
                        onTapHeader = onTapHeader,
                        onOpenDevices = onOpenDevices,
                        onOpenSettings = onOpenSettings,
                        onOpenGuide = onOpenGuide,
                        mirror = mirror,
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    knobArea(Modifier.fillMaxWidth().weight(1f))
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HeaderBar(
                    state = state,
                    activeTransport = activeTransport,
                    bridgeStopped = bridgeStopped,
                    palette = palette,
                    onTapHeader = onTapHeader,
                    onOpenDevices = onOpenDevices,
                    onOpenSettings = onOpenSettings,
                    onOpenGuide = onOpenGuide,
                    mirror = mirror,
                )

                knobArea(Modifier.fillMaxWidth().weight(0.56f))

                TrackColumn(
                    tracks = state.tracks,
                    auxTracks = state.auxTracks,
                    palette = palette,
                    onSelectTrack = onSelectTrack,
                    onToggleTrackMute = onToggleTrackMute,
                    onToggleTrackSolo = onToggleTrackSolo,
                    onSelectAuxTrack = onSelectAuxTrack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.44f),
                )
            }
        }
    }
}

/** On its side: the tracks along all of it, the rest beside them. Upright: one under the other, the APC nearest the hands. */
@Composable
private fun LargeDashboard(
    palette: SpoolUiPalette,
    header: @Composable () -> Unit,
    knobs: @Composable (Modifier) -> Unit,
    tracks: @Composable (Modifier) -> Unit,
    apc: (@Composable () -> Unit)?,
) {
    val edges = LocalScreenEdges.current
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            .screenPadding(edges)
            .padding(4.dp),
    ) {
        if (LocalWindowForm.current.isUpright) {
            // (its pads as high as they are wide: the tracks and the knobs share the rest)
            val apcHeight = min(apcPanelHeight(maxWidth), maxHeight * 0.45f)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                header()
                knobs(Modifier.fillMaxWidth().weight(1f))
                tracks(Modifier.fillMaxWidth().weight(0.9f))
                if (apc != null) Box(Modifier.fillMaxWidth().height(apcHeight)) { apc() }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                tracks(Modifier.fillMaxHeight().weight(0.3f))
                Column(Modifier.fillMaxHeight().weight(0.7f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    header()
                    knobs(Modifier.fillMaxWidth().weight(0.42f))
                    if (apc != null) Box(Modifier.fillMaxWidth().weight(0.58f)) { apc() }
                }
            }
        }
    }
}

@Composable
private fun HeaderBar(
    state: SpoolDashboardState,
    activeTransport: ActiveFm1Transport,
    bridgeStopped: Boolean,
    palette: SpoolUiPalette,
    onTapHeader: (row: Int, Rect) -> Unit,
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGuide: () -> Unit,
    mirror: MirrorPlace,
    isApcShown: Boolean = false,
    onShowApc: ((Boolean) -> Unit)? = null,
) {
    val edges = LocalScreenEdges.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(HEADER_HEIGHT)
            .absolutePadding(right = edges.rightOfPanel(edges.panelTop + (HEADER_HEIGHT - 24.dp) / 2, 5.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val message = mirror.message
        if (message == null) {
            TrackAndSectionBadges(state, palette, onTapSection = { it: Rect -> onTapHeader(ROW_SECTIONS, it) }.takeIf { state.sections.isNotEmpty() })
            Spacer(modifier = Modifier.width(8.dp))
        }

        // Plain bold page title (e.g. "Steps", "Envelope") + preset/sound & engine tag
        if (message != null) message(Modifier.weight(1f)) else Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = state.headerPageText,
                color = palette.text,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .opensList("Go to another page", isEnabled = state.sections.isNotEmpty() && state.pages.names.size > 1) {
                        onTapHeader(LcpConstants.ROW_PAGES, it)
                    }
                    .onHeaderLine(),
            )
            state.headerDrum?.let { drum ->
                Spacer(modifier = Modifier.width(7.dp))
                Box(
                    modifier = Modifier
                        .height(24.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(drum.bgRgb.toComposeColor())
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CapsText(text = drum.text, color = drum.fgRgb.toComposeColor(), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (state.headerSoundText.isNotEmpty()) {
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = state.headerSoundText,
                    color = palette.dim,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .opensList("Set preset", isEnabled = state.hasPresets) { onTapHeader(LcpConstants.ROW_SOUND, it) }
                        .onHeaderLine(),
                )
            }
            if (state.headerEngineText.isNotEmpty()) {
                Text(
                    text = state.headerEngineText,
                    color = palette.faint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    // (small letters: the room around them is tapped too)
                    modifier = Modifier
                        .opensList("Set engine", isEnabled = state.linkStatus == LinkStatus.LINKED, room = 8.dp) {
                            onTapHeader(LcpConstants.ROW_ENGINE, it)
                        }
                        .onHeaderLine(),
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Scene, BPM & Link indicator — tappable to open Devices & Bridge
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onOpenDevices,
                )
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // (the FM-1's own header has it; the knobs' footer, when it's shown, says more)
            if (state.isRecording && mirror.screen != null) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(palette.rec).semantics { contentDescription = "Recording" })
            }

            Text(
                text = state.sceneText,
                color = when {
                    state.linkStatus != LinkStatus.LINKED && state.linkStatus != LinkStatus.SYNCING -> palette.faint
                    state.sceneActiveHighlight -> palette.text
                    else -> palette.dim
                },
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                textAlign = TextAlign.End,
                modifier = Modifier.onHeaderLine(),
            )

            Text(
                text = state.bpmText,
                color = palette.text,
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                textAlign = TextAlign.End,
                modifier = Modifier.onHeaderLine().widthIn(min = 44.dp),
            )

            state.batteryBars?.let { Battery(it, palette) }

            // Compact live link pill (dot + USB/BLE/OFF)
            Row(
                modifier = Modifier
                    .height(24.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(palette.panel)
                    .border(1.dp, palette.line, RoundedCornerShape(5.dp))
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (bridgeStopped) palette.faint else palette.linkDot(state.linkDotRgb)),
                )
                val linkTag = when {
                    bridgeStopped -> "OFF"
                    activeTransport == ActiveFm1Transport.USB -> "USB"
                    activeTransport == ActiveFm1Transport.BLUETOOTH -> "BLE"
                    else -> "LINK"
                }
                Text(
                    text = linkTag,
                    color = if (state.linkStatus == LinkStatus.LINKED && !bridgeStopped) palette.text else palette.dim,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp,
                    maxLines = 1,
                )
            }
        }

        UpdateSignPlace(palette)

        Spacer(modifier = Modifier.width(5.dp))

        // The FM-1's screen, there or not: a screen with what stands on it
        val isMirrored = mirror.screen != null
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(if (isMirrored) palette.text else palette.panel)
                .border(1.dp, palette.line, RoundedCornerShape(5.dp))
                .clickable { mirror.onShow(!isMirrored) }
                .semantics { contentDescription = if (isMirrored) "Hide the FM-1's screen" else "Show the FM-1's screen" },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(13.dp)) {
                val ink = if (isMirrored) palette.bg else palette.dim
                val line = 1.4.dp.toPx()
                drawRoundRect(
                    ink, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(2.dp.toPx()), style = Stroke(line),
                )
                for ((k, wide) in listOf(0.5f, 0.3f).withIndex()) {
                    val y = size.height * (0.36f + 0.28f * k)
                    drawLine(ink, Offset(size.width * 0.25f, y), Offset(size.width * (0.25f + wide), y), line)
                }
            }
        }
        Spacer(modifier = Modifier.width(5.dp))

        // The APC on the screen, there or not (its pads and the row under them)
        if (onShowApc != null) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (isApcShown) palette.text else palette.panel)
                    .border(1.dp, palette.line, RoundedCornerShape(5.dp))
                    .clickable { onShowApc(!isApcShown) }
                    .semantics { contentDescription = if (isApcShown) "Hide the pads" else "Show the pads" },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(12.dp)) {
                    val side = size.width * 0.26f
                    for (i in 0 until 9) {
                        drawRect(
                            color = if (isApcShown) palette.bg else palette.dim,
                            topLeft = Offset(i % 3 * side * 1.42f, i / 3 * side * 1.42f),
                            size = Size(side, side),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(5.dp))
        }

        // Quiet FM-1-styled sliders button for Controller Settings
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(palette.panel)
                .border(1.dp, palette.line, RoundedCornerShape(5.dp))
                .clickable(onClick = onOpenSettings)
                .semantics { contentDescription = "Settings" },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(12.dp)) {
                val stroke = 1.4.dp.toPx()
                val ys = listOf(size.height * 0.22f, size.height * 0.50f, size.height * 0.78f)
                val knobs = listOf(size.width * 0.30f, size.width * 0.72f, size.width * 0.45f)
                ys.forEachIndexed { idx, y ->
                    drawLine(
                        color = palette.dim,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = stroke,
                    )
                    drawCircle(
                        color = palette.text,
                        radius = 1.8.dp.toPx(),
                        center = Offset(knobs[idx], y),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(5.dp))

        // Quiet FM-1-styled "?" badge to open the interactive Visual Guide
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(palette.panel)
                .border(1.dp, palette.line, RoundedCornerShape(5.dp))
                .clickable(onClick = onOpenGuide),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "?",
                color = palette.dim,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

/** Tapped, it opens the list of what to put in its place, next to it; [room] beside it is tapped too. */
@Composable
private fun Modifier.opensList(label: String, isEnabled: Boolean, room: Dp = 0.dp, onTap: (Rect) -> Unit): Modifier {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    return clickable(remember { MutableInteractionSource() }, indication = null, enabled = isEnabled, onClickLabel = label) { onTap(bounds) }
        .padding(horizontal = room)
        .onGloballyPositioned { bounds = it.boundsInRoot() }
}

private val HEADER_HEIGHT = 36.dp
private val BADGE_HEIGHT = 26.dp

/** The mark of a track that sounds: the header's fills with its level, a row's of the tracks is full. */
private val SOUND_MARK = DpSize(7.dp, BADGE_HEIGHT)
private val SOUND_MARK_ROUND = 3.dp

private fun DrawScope.drawSoundMark(ink: Color, topLeft: Offset, height: Float) =
    drawRoundRect(ink, topLeft, Size(SOUND_MARK.width.toPx(), height), CornerRadius(SOUND_MARK_ROUND.toPx()))

/** The FM-1's battery as its own header has it (draw_batt()): three bars from the foot, a bolt while USB powers it. */
@Composable
private fun Battery(bars: Int, palette: SpoolUiPalette) {
    val says = if (bars == BATTERY_USB) "Powered over USB" else "Battery: $bars of 3 bars"
    Canvas(Modifier.size(width = 9.dp, height = 19.dp).semantics { contentDescription = says }) {
        val px = size.height / 15f // (one of the FM-1's pixels: it's 7 wide and 15 high there)
        val left = (size.width - 7 * px) / 2
        val isLow = bars <= 1
        val shell = if (isLow) palette.rec else palette.dim
        drawRect(shell, Offset(left + 2 * px, 0f), Size(3 * px, 2 * px))
        drawRoundRect(shell, Offset(left + px / 2, 2.5f * px), Size(6 * px, 12 * px), CornerRadius(px), style = Stroke(px))
        if (bars == BATTERY_USB) {
            val bolt = Path().apply {
                moveTo(left + 4.6f * px, 4 * px)
                lineTo(left + 2 * px, 9 * px)
                lineTo(left + 4.8f * px, 8 * px)
                lineTo(left + 2.2f * px, 13 * px)
            }
            drawPath(bolt, palette.text, style = Stroke(1.2f * px, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            for (i in 0 until bars) {
                drawRect(if (isLow) palette.rec else palette.text, Offset(left + 2 * px, (11 - 3 * i) * px), Size(3 * px, 2 * px))
            }
        }
    }
}

/** On the line all of the header's text stands on, whatever its size: that of capitals centered in its height. */
internal fun Modifier.onHeaderLine(): Modifier = layout { measurable, constraints ->
    val text = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val height = HEADER_HEIGHT.roundToPx()
    val line = (height / 2f + 22.sp.toPx() * 0.35f).roundToInt()
    layout(text.width, height) { text.place(0, line - text[FirstBaseline]) }
}

/** The track's pill and the section's box ("T1" "[EDIT]"), as in the FM-1's header (draw_header()). */
@Composable
internal fun TrackAndSectionBadges(state: SpoolDashboardState, palette: SpoolUiPalette, onTapSection: ((Rect) -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // What the track plays now, from the foot
        val ink = state.headerTrackBgRgb.toComposeColor()
        val level = animateFloatAsState(state.headerMeter, METER_GLIDE, label = "header level")
        Canvas(Modifier.size(SOUND_MARK).clip(RoundedCornerShape(SOUND_MARK_ROUND))) {
            drawRect(palette.panel)
            val high = level.value * size.height
            if (high > 0f) drawSoundMark(ink, Offset(0f, size.height - high), high)
        }

        Spacer(modifier = Modifier.width(5.dp))

        // Track pill (e.g. "T1", "COND") — mirrors FM-1 draw_header()
        Box(
            modifier = Modifier
                .height(BADGE_HEIGHT)
                .widthIn(min = 33.dp)
                .clip(CircleShape)
                .background(ink)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            CapsText(text = state.headerTrackText, color = palette.bg, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        }

        Spacer(modifier = Modifier.width(6.dp))

        // Outlined section box (e.g. "[SEQ]", "[EDIT]", "[ENV]") — exact mirror of FM-1 draw_header()
        // (the header's height is tapped, not only the badge's)
        Box(
            Modifier.height(HEADER_HEIGHT).then(
                if (onTapSection == null) Modifier else Modifier.opensList("Go to another section", isEnabled = true, onTap = onTapSection),
            ),
            contentAlignment = Alignment.Center,
        ) {
            ButtonBadge(state.headerSectionText.ifEmpty { "–" }, palette)
        }
    }
}

/** A button of the FM-1's, as its header writes the one it is on. */
@Composable
internal fun ButtonBadge(
    name: String,
    palette: SpoolUiPalette,
    height: Dp = BADGE_HEIGHT,
    fontSize: TextUnit = 20.sp,
    color: Color = palette.dim,
) {
    Box(
        modifier = Modifier
            .height(height)
            .clip(RoundedCornerShape(4.dp))
            .background(palette.bg)
            .border(1.dp, color, RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        CapsText(text = name, color = color, fontSize = fontSize, fontWeight = FontWeight.Medium)
    }
}

/** Capitals and digits centered by their own height: the font's line leaves more room above them than below. */
@Composable
private fun CapsText(text: String, color: Color, fontSize: TextUnit, fontWeight: FontWeight) {
    val up = with(LocalDensity.current) { fontSize.toDp() } * 0.05f
    Text(
        text = text,
        color = color,
        style = LocalTextStyle.current.copy(
            fontSize = fontSize,
            fontWeight = fontWeight,
            lineHeight = 1.2.em,
            letterSpacing = 0.sp,
        ),
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.wrapContentHeight(unbounded = true).offset(y = -up),
    )
}

@Composable
private fun StatusPill(
    pill: HeaderPillUi,
    minWidthDp: Int,
) {
    Box(
        modifier = Modifier
            .height(24.dp)
            .widthIn(min = minWidthDp.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(pill.bgRgb.toComposeColor())
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = pill.text,
            color = pill.fgRgb.toComposeColor(),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.3.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun TrackColumn(
    tracks: List<TrackRowUi>,
    auxTracks: List<AuxTrackButtonUi>,
    palette: SpoolUiPalette,
    onSelectTrack: (Int) -> Unit,
    onToggleTrackMute: (Int) -> Unit,
    onToggleTrackSolo: (Int) -> Unit,
    onSelectAuxTrack: (Int) -> Unit,
    modifier: Modifier = Modifier,
    // How round the first row and the first button have to be, in the screen's own corners
    topLeft: Dp = 0.dp,
    bottomLeft: Dp = 0.dp,
    isLarge: Boolean = false,
    columns: Int = 1,
) {
    if (isLarge) {
        LargeTracks(tracks, auxTracks, columns, palette, onSelectTrack, onToggleTrackMute, onToggleTrackSolo, onSelectAuxTrack, modifier)
        return
    }
    BoxWithConstraints(modifier = modifier) {
        // SOLO and MUTE as high as the buttons under the tracks, and as far from the edges of their row
        val row = (maxHeight - ROW_GAP * tracks.size) / (tracks.size + 1)
        val aux = (maxWidth - BUTTON_ROOM * 2 - AUX_GAP * 3) / 4
        val button = DpSize(min(aux * 0.72f, 44.dp), (row - BUTTON_ROOM * 2).coerceAtLeast(20.dp))
        val soloed = soloedOf(tracks)
        Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
            val patternWidth = plainPatternWidth(tracks)
            tracks.forEachIndexed { i, row ->
                TrackRowItem(
                    row = row,
                    shape = if (i == 0) cornerShape(10.dp, topLeft = topLeft) else RoundedCornerShape(10.dp),
                    markTop = if (i == 0) ScreenEdges(corner = topLeft).clearOfCorner(SOUND_MARK_LEFT, SOUND_MARK_ROUND) else 0.dp,
                    patternWidth = patternWidth,
                    buttonSize = button,
                    isSoloed = row == soloed || row.statusKind == TrackStatusKind.SOLO,
                    palette = palette,
                    onSelectTrack = onSelectTrack,
                    onToggleTrackMute = onToggleTrackMute,
                    onToggleTrackSolo = onToggleTrackSolo,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
            if (auxTracks.isNotEmpty()) {
                AuxTrackRow(
                    auxTracks = auxTracks,
                    palette = palette,
                    onSelectAuxTrack = onSelectAuxTrack,
                    bottomLeft = bottomLeft,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(BUTTON_ROOM),
                )
            }
        }
    }
}

/** The one track that sounds: all the others are muted, which is how the FM-1's SOLO on its keys does it too. */
private fun soloedOf(tracks: List<TrackRowUi>): TrackRowUi? = tracks.singleOrNull { !it.isEffectivelyMuted }?.takeIf { tracks.size > 1 }

/** The tracks, one under the other or in two columns, and the four special ones under them. */
@Composable
private fun LargeTracks(
    tracks: List<TrackRowUi>,
    auxTracks: List<AuxTrackButtonUi>,
    columns: Int,
    palette: SpoolUiPalette,
    onSelectTrack: (Int) -> Unit,
    onToggleTrackMute: (Int) -> Unit,
    onToggleTrackSolo: (Int) -> Unit,
    onSelectAuxTrack: (Int) -> Unit,
    modifier: Modifier,
) {
    val patternWidth = plainPatternWidth(tracks)
    val soloed = soloedOf(tracks)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
        val rows = (tracks.size + columns - 1) / columns
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in 0 until columns) {
                    val row = tracks.getOrNull(c * rows + r) ?: continue
                    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                        TrackRowItem(
                            row = row,
                            shape = RoundedCornerShape(10.dp),
                            patternWidth = patternWidth,
                            buttonSize = DpSize(44.dp, min(maxHeight - BUTTON_ROOM * 2, 44.dp)),
                            palette = palette,
                            onSelectTrack = onSelectTrack,
                            onToggleTrackMute = onToggleTrackMute,
                            modifier = Modifier.fillMaxSize(),
                            onToggleTrackSolo = onToggleTrackSolo,
                            isSoloed = row == soloed || row.statusKind == TrackStatusKind.SOLO,
                            isTall = maxHeight >= 54.dp,
                        )
                    }
                }
            }
        }
        if (auxTracks.isNotEmpty()) {
            AuxTrackRow(auxTracks, palette, onSelectAuxTrack, bottomLeft = 0.dp, Modifier.fillMaxWidth().weight(0.8f).padding(BUTTON_ROOM))
        }
    }
}

private fun cornerShape(round: Dp, topLeft: Dp = 0.dp, bottomLeft: Dp = 0.dp) = AbsoluteRoundedCornerShape(
    topLeft = max(round, topLeft), topRight = round, bottomRight = round, bottomLeft = max(round, bottomLeft),
)

private val ROW_GAP = 2.dp
private val AUX_GAP = 5.dp
private val BUTTON_ROOM = 5.dp
private val BUTTON_LABELS = listOf("COND", "THROW", "WEAVE", "MOD") // (all in one size)

@Composable
private fun AuxTrackRow(
    auxTracks: List<AuxTrackButtonUi>,
    palette: SpoolUiPalette,
    onSelectAuxTrack: (Int) -> Unit,
    bottomLeft: Dp,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(AUX_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        auxTracks.forEachIndexed { i, aux ->
            val bg = if (aux.isSelected) palette.aux else palette.panel2
            val fg = if (aux.isSelected) palette.bg else palette.dim
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(if (i == 0) cornerShape(6.dp, bottomLeft = bottomLeft) else RoundedCornerShape(6.dp))
                    .background(bg)
                    .clickable { onSelectAuxTrack(aux.trackId0) },
                contentAlignment = Alignment.Center,
            ) {
                FitText(
                    text = aux.label,
                    sameSizeAs = BUTTON_LABELS,
                    maxSize = if (LocalWindowForm.current.isLarge) 17.dp else 96.dp,
                    color = fg,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun TrackRowItem(
    row: TrackRowUi,
    shape: Shape,
    patternWidth: Dp,
    buttonSize: DpSize,
    isSoloed: Boolean,
    palette: SpoolUiPalette,
    onSelectTrack: (Int) -> Unit,
    onToggleTrackMute: (Int) -> Unit,
    onToggleTrackSolo: (Int) -> Unit,
    modifier: Modifier = Modifier,
    markTop: Dp = 0.dp, // (where the round corner of the row leaves room for its mark)
    isTall: Boolean = false,
) {
    val ink = row.inkRgb.toComposeColor()
    val numColor = when {
        row.isSelected -> palette.text
        row.isEffectivelyMuted -> palette.faint
        else -> palette.dim
    }
    val isMuted = row.statusKind == TrackStatusKind.MUTE

    // (read only while drawing: a level that moves lays nothing out again)
    val level = animateFloatAsState(row.meterNormalized, METER_GLIDE, label = "level")

    Row(
        modifier = modifier
            // Lit while it sounds. (Shorter in the first row, whose corner is as round as the phone's: whole, not cut by the screen)
            .drawWithContent {
                drawContent()
                val top = maxOf((size.height - SOUND_MARK.height.toPx()) / 2f, markTop.toPx())
                val bottom = (size.height + SOUND_MARK.height.toPx()) / 2f
                if (level.value > 0f) drawSoundMark(ink, Offset(SOUND_MARK_LEFT.toPx(), top), bottom - top)
            }
            .clip(shape)
            .background(if (row.isSelected) palette.panel else Color.Transparent)
            .clickable { onSelectTrack(row.trackNumber) }
            .padding(start = SOUND_MARK_LEFT + SOUND_MARK.width + 3.dp, end = BUTTON_ROOM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Track number (1..8)
        Text(
            text = row.trackNumber.toString(),
            color = numColor,
            fontSize = 22.sp,
            fontWeight = if (row.isSelected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.width(14.dp),
        )

        Spacer(modifier = Modifier.width(2.dp))

        // Pattern label (P1 / P2→3)
        Text(
            text = row.patternText,
            color = ink,
            fontSize = PATTERN_SP.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.widthIn(min = patternWidth),
        )

        Spacer(modifier = Modifier.width(8.dp))

        // Track name + horizontal level meter bar
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = row.name,
                color = numColor,
                // (SOLO and MUTE leave a phone's longer names less than they take)
                autoSize = TextAutoSize.StepBased(minFontSize = 13.sp, maxFontSize = if (isTall) 20.sp else 17.sp, stepSize = 0.5.sp),
                lineHeight = if (isTall) 22.sp else 18.sp,
                fontWeight = if (row.isSelected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(if (isTall) 5.dp else 2.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTall) 11.dp else 9.dp)
                    .clip(CircleShape),
            ) {
                drawRect(palette.panel2)
                // (its round end slides in from the left, so the lowest levels move too)
                val end = level.value * size.width
                val long = maxOf(end, size.height)
                drawRoundRect(ink, Offset(end - long, 0f), Size(long, size.height), CornerRadius(size.height / 2f))
            }
        }

        TrackButton(
            if (isSoloed) "Unsolo track ${row.trackNumber}" else "Solo track ${row.trackNumber}", buttonSize,
            background = if (isSoloed) palette.text else palette.panel2, onTap = { onToggleTrackSolo(row.trackNumber) },
        ) {
            HeadphonesIcon(if (isSoloed) palette.bg else palette.dim, it)
        }
        Spacer(Modifier.width(BUTTON_ROOM))
        TrackButton(
            if (isMuted) "Unmute track ${row.trackNumber}" else "Mute track ${row.trackNumber}", buttonSize,
            background = if (isMuted) palette.rec else palette.panel2, onTap = { onToggleTrackMute(row.trackNumber) },
        ) {
            // (only what it sends to the effects is heard: Mix's own word for it)
            if (row.statusKind == TrackStatusKind.WET) {
                FitText("WET", color = palette.dim, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxSize().padding(horizontal = 3.dp))
            } else {
                SpeakerIcon(isMuted, if (isMuted) Color.White else palette.dim, it)
            }
        }
    }
}

/** SOLO or MUTE of a track's row, called [says], with an icon as large as it is given. */
@Composable
private fun TrackButton(says: String, size: DpSize, background: Color, onTap: () -> Unit, icon: @Composable (Dp) -> Unit) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .clickable(onClick = onTap)
            .semantics { contentDescription = says },
        contentAlignment = Alignment.Center,
    ) {
        icon(min(min(size.width, size.height) * 0.78f, 26.dp))
    }
}

private const val PATTERN_SP = 19
private val SOUND_MARK_LEFT = 4.dp

/** The FM-1 tells the levels about 15 times a second: a bar takes that long to the next one, so it never stands still. */
private val METER_GLIDE = tween<Float>(80, easing = LinearEasing)

/** Room for the widest "P1", so names line up; only a row with a queued pattern ("P1→2") takes more. */
@Composable
private fun plainPatternWidth(tracks: List<TrackRowUi>): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = LocalTextStyle.current.copy(fontSize = PATTERN_SP.sp, fontWeight = FontWeight.Bold)
    val plain = tracks.map { it.patternText.substringBefore('→') }
    return remember(plain, style, density) {
        with(density) { (plain.maxOfOrNull { measurer.measure(it, style, maxLines = 1).size.width } ?: 0).toDp() }
    }
}

@Composable
private fun KnobArea(
    state: SpoolDashboardState,
    palette: SpoolUiPalette,
    onTapKnob: (KnobCellUi, Rect) -> Unit,
    onFooterClick: () -> Unit,
    modifier: Modifier = Modifier,
    onTurnKnob: ((knob: Int, clicks: Int) -> Unit)? = null,
    hasButtons: Boolean = false, // (sustain, record and play are on the screen, and lit there)
) {
    val edges = LocalScreenEdges.current
    Column(modifier = modifier) {
        KnobRowSection(
            knobs = state.row1Knobs,
            palette = palette,
            compact = true,
            onTapKnob = onTapKnob,
            onTurnKnob = onTurnKnob,
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.62f),
        )

        Spacer(modifier = Modifier.height(6.dp))

        KnobRowSection(
            knobs = state.row2Knobs,
            palette = palette,
            compact = false,
            onTapKnob = onTapKnob,
            onTurnKnob = onTurnKnob,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        Spacer(modifier = Modifier.height(4.dp))

        // Footer hint (left) + relocated status pills: Mode, (VEL), SUS, REC, PLAY (right)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .absolutePadding(right = edges.rightOfPanel(edges.panelBottom + (28.dp - 24.dp) / 2, 5.dp)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = state.footerText,
                color = if (state.footerProminent) palette.text else palette.dim,
                fontSize = if (state.footerProminent) 18.sp else 16.sp,
                fontWeight = if (state.footerProminent) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onFooterClick,
                    )
                    .padding(horizontal = 4.dp),
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(pill = state.modePill, minWidthDp = 54)
                if (hasButtons) return@Row
                if (state.fixedVelocity) {
                    StatusPill(
                        pill = HeaderPillUi(
                            text = "VEL",
                            bgRgb = state.theme.text,
                            fgRgb = state.theme.bg,
                        ),
                        minWidthDp = 38,
                    )
                }
                StatusPill(pill = state.susPill, minWidthDp = 40)
                StatusPill(pill = state.recPill, minWidthDp = 42)
                StatusPill(pill = state.playPill, minWidthDp = 32)
            }
        }
    }
}

@Composable
private fun KnobRowSection(
    knobs: List<KnobCellUi>,
    palette: SpoolUiPalette,
    onTapKnob: (KnobCellUi, Rect) -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onTurnKnob: ((knob: Int, clicks: Int) -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(palette.panel)
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val names = knobs.map { it.name }
        knobs.forEachIndexed { idx, knob ->
            if (idx > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight(if (compact) 0.76f else 0.84f)
                        .background(palette.line),
                )
            }
            KnobCell(
                knob = knob,
                rowNames = names,
                palette = palette,
                onTap = { onTapKnob(knob, it) },
                compact = compact,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (onTurnKnob != null && knob.available && knob.isLinked) {
                            Modifier.turnable { onTurnKnob(knob.index, it) }
                        } else {
                            Modifier
                        },
                    ),
            )
        }
    }
}

@Composable
private fun KnobCell(
    knob: KnobCellUi,
    rowNames: List<String>,
    palette: SpoolUiPalette,
    onTap: (Rect) -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    // Tapped anywhere, it opens what it can be set to next to its value
    var valueBounds by remember { mutableStateOf(Rect.Zero) }
    val placed = Modifier.onGloballyPositioned { valueBounds = it.boundsInRoot() }
    val cell = modifier
        .clickable(
            remember { MutableInteractionSource() },
            indication = null,
            enabled = knob.available && knob.isLinked && knob.optionCount > 1,
            onClickLabel = "Set ${knob.name}",
        ) { onTap(valueBounds) }
        .padding(horizontal = 5.dp)
    val nameColor = when {
        knob.isTouched && knob.available && knob.isLinked -> palette.bright
        !knob.isLinked || knob.available -> palette.dim
        else -> palette.faint
    }
    val valColor = when {
        !knob.isLinked -> palette.faint
        knob.isTouched && knob.available -> palette.bright
        knob.isLiveLocked -> palette.rec
        else -> palette.text
    }
    // (from an arm's length the value is what matters: names smaller than a phone's, values larger)
    val isLarge = LocalWindowForm.current.isLarge
    if (compact) {
        Column(cell, horizontalAlignment = Alignment.CenterHorizontally) {
            FitText(
                text = knob.name,
                sameSizeAs = rowNames,
                maxSize = if (isLarge) 34.dp else 24.dp,
                color = nameColor,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.fillMaxWidth().weight(if (isLarge) 0.25f else 0.33f),
            )
            Column(Modifier.fillMaxWidth().weight(if (isLarge) 0.75f else 0.67f)) {
                if (knob.isPages && knob.available && knob.isLinked) {
                    PageDots(knob, palette, placed.fillMaxSize().padding(horizontal = 6.dp))
                    return@Column
                }
                FitText(
                    text = knob.valueText,
                    maxSize = if (isLarge) 64.dp else 28.dp,
                    color = valColor,
                    fontWeight = FontWeight.Bold,
                    modifier = placed.fillMaxWidth().weight(1f),
                )
                val place = Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(BAR_PLACE)
                // (nothing to choose from here: no bar, which would look like one at its least)
                if (knob.showBar || !knob.isLinked) KnobValueBar(knob, palette, place) else Spacer(place)
            }
        }
        return
    }
    Column(cell) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val style = fitStyle(FontWeight.Medium)
            val valueHeight = if (isLarge) min(maxHeight * 0.6f, 110.dp) else VALUE_HEIGHT
            val labelRoom = min((maxHeight - valueHeight) * 0.9f, if (isLarge) max(maxHeight * 0.18f, 24.dp) else LABEL_MAX * 2)
            val labels = remember(rowNames, style, constraints, density) {
                fitLabels(rowNames, measurer, density, style, maxWidth, labelRoom)
            }
            // Room for a second line only when a label of this row has one: name and value stay evenly spaced
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(labels.size * labels.lines),
                    contentAlignment = Alignment.Center,
                ) {
                    FittedText(labels.shown[knob.name] ?: knob.name, nameColor, style, labels.size)
                }
                FitText(
                    text = knob.valueText,
                    maxSize = if (isLarge) valueHeight * 0.84f else 36.dp,
                    color = valColor,
                    fontWeight = FontWeight.Bold,
                    modifier = placed.fillMaxWidth().height(valueHeight).padding(horizontal = if (isLarge) 8.dp else 0.dp),
                )
            }
        }
        KnobValueBar(
            knob = knob,
            palette = palette,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp)
                .height(BAR_PLACE),
        )
    }
}

/** A bar's thickness, and the height of its place (a parameter lock's live marker is taller than the bar). */
private val BAR = 17.dp
private val BAR_PLACE = 25.dp
private val VALUE_HEIGHT = 38.dp
private val LABEL_MAX = 40.dp
private val LABEL_MAX_TWO_LINES = 32.dp

/** The labels of one row: their shared size, the most lines one of them takes, and each with its line break. */
private class FittedLabels(val size: Dp, val lines: Int, val shown: Map<String, String>)

/**
 * The largest size, up to a limit, that every label of the row fits in. A label may break at a space (never inside a
 * word) when that makes it clearly larger.
 */
private fun fitLabels(
    names: List<String>,
    measurer: TextMeasurer,
    density: Density,
    style: TextStyle,
    width: Dp,
    height: Dp,
): FittedLabels {
    fun one(t: String) = minOf(measurer.fitWidth(t, density, style, width), height, LABEL_MAX)
    fun split(t: String): Pair<String, Dp>? = t.indices.filter { t[it] == ' ' }
        .map { listOf(t.take(it).trim(), t.drop(it).trim()) }
        .map { two ->
            val fit = two.minOf { measurer.fitWidth(it, density, style, width) }
            two.joinToString("\n") to minOf(fit, height / 2, LABEL_MAX_TWO_LINES)
        }
        .maxByOrNull { it.second }
    val size = names.minOfOrNull { t ->
        val line = one(t)
        split(t)?.second?.takeIf { it > line * 1.15f } ?: line
    }?.coerceAtLeast(11.dp) ?: 11.dp
    val shown = names.associateWith { t -> if (one(t) >= size * 0.999f) t else split(t)?.first ?: t }
    return FittedLabels(size, if (shown.values.any { '\n' in it }) 2 else 1, shown)
}

/** The size at which [text] takes [width] on one line. In dp, so the phone's text size setting doesn't push it out. */
private fun TextMeasurer.fitWidth(text: String, density: Density, style: TextStyle, width: Dp): Dp = with(density) {
    val probe = style.copy(fontSize = 100.dp.toSp())
    val full = measure(text, probe, maxLines = 1, softWrap = false).size.width.coerceAtLeast(1)
    98.dp * (width.toPx() / full)
}

@Composable
private fun fitStyle(fontWeight: FontWeight): TextStyle = LocalTextStyle.current.copy(
    fontWeight = fontWeight,
    lineHeight = 1.em,
    letterSpacing = 0.sp,
)

/** One line in the largest size that fits its place, up to [maxSize]; with [sameSizeAs], that all of those fit in. */
@Composable
private fun FitText(
    text: String,
    color: Color,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier,
    maxSize: Dp = 96.dp,
    sameSizeAs: List<String> = listOf(text),
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = fitStyle(fontWeight)
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val size = remember(sameSizeAs, maxSize, style, constraints, density) {
            minOf(sameSizeAs.minOf { measurer.fitWidth(it, density, style, maxWidth) }, maxHeight * 0.98f, maxSize)
                .coerceAtLeast(11.dp)
        }
        FittedText(text, color, style, size)
    }
}

@Composable
private fun FittedText(text: String, color: Color, style: TextStyle, size: Dp) {
    Text(
        text = text,
        color = color,
        style = style.copy(fontSize = with(LocalDensity.current) { size.toSp() }),
        // (the font's own line is taller than its letters: placed by them, not pushed down by it)
        modifier = Modifier.wrapContentHeight(unbounded = true),
        softWrap = false,
        overflow = TextOverflow.Visible,
        textAlign = TextAlign.Center,
    )
}

/** Where a knob is in its range: filled from the least, or from the middle; one of a few names: which of them. */
@Composable
private fun KnobValueBar(
    knob: KnobCellUi,
    palette: SpoolUiPalette,
    modifier: Modifier = Modifier,
) {
    val fillColor = if (knob.isTouched) palette.bright else knob.accentRgb.toComposeColor()
    val has = knob.showBar && knob.available && knob.isLinked

    Canvas(modifier = modifier) {
        val barH = BAR.toPx()
        if (has && knob.isList) {
            listBar(knob, palette.line, fillColor, barH)
        } else {
            amountBar(knob.normalizedValue.takeIf { has }, knob.isBipolar, palette.line, fillColor, barH)
        }

        val liveNorm = knob.liveNormalizedValue
        if (knob.isLiveLocked && liveNorm != null && knob.showBar && knob.isLinked) {
            val markerW = 8.dp.toPx()
            drawRoundRect(
                color = palette.rec,
                topLeft = Offset((liveNorm * (size.width - markerW)).coerceIn(0f, size.width - markerW), 0f),
                size = Size(markerW, size.height),
                cornerRadius = CornerRadius(markerW / 2f, markerW / 2f),
            )
        }
    }
}

/** A switch with as many places as the list has names: an outline with a pill in it, or without when it is at none. */
private fun DrawScope.listBar(knob: KnobCellUi, line: Color, fill: Color, barH: Float) {
    val top = (size.height - barH) / 2f
    val strokeW = barH * 0.25f
    val innerH = barH - strokeW
    drawRoundRect(
        color = line,
        topLeft = Offset(strokeW / 2f, top + strokeW / 2f),
        size = Size((size.width - strokeW).coerceAtLeast(1f), innerH),
        cornerRadius = CornerRadius(innerH / 2f, innerH / 2f),
        style = Stroke(width = strokeW),
    )
    if (knob.valueIndex < 0) return
    // Up to five names the pill is as wide as its share; with more, twice as long as high
    val n = knob.optionCount.coerceAtLeast(2)
    val least = (barH * 2f).coerceAtMost(size.width)
    val pillW = if (n > 5) least else ((size.width - barH) / n + barH).coerceIn(least, size.width)
    drawRoundRect(
        color = fill,
        topLeft = Offset((knob.normalizedValue * (size.width - pillW)).coerceIn(0f, size.width - pillW), top),
        size = Size(pillW, barH),
        cornerRadius = CornerRadius(barH / 2f, barH / 2f),
    )
}

/**
 * The pages SELECT turns, as the FM-1's header has them: a dot each, this one bright, on the line of the other knobs' bars.
 * When they are many, a second line over that one.
 */
@Composable
private fun PageDots(knob: KnobCellUi, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    val now = if (knob.isTouched) palette.bright else knob.accentRgb.toComposeColor()
    Canvas(modifier.semantics { contentDescription = "Page ${knob.valueIndex + 1} of ${knob.optionCount}" }) {
        val n = knob.optionCount
        if (n < 1) return@Canvas
        val gap = 0.4f
        val onOne = ((size.width / BAR.toPx() + gap) / (1 + gap)).toInt().coerceAtLeast(1)
        val lines = if (n > onOne) 2 else 1
        val perLine = (n + lines - 1) / lines
        // (the bar's thickness, unless even two lines need smaller ones)
        val dot = minOf(BAR.toPx(), size.width / (perLine + (perLine - 1) * gap))
        val step = dot * (1 + gap)
        for (i in 0 until n) {
            val line = i / perLine
            val inLine = minOf(perLine, n - line * perLine)
            drawCircle(
                color = if (i == knob.valueIndex) now else palette.line,
                radius = dot / 2,
                center = Offset(
                    size.width / 2 + (i % perLine - (inLine - 1) / 2f) * step,
                    size.height - BAR_PLACE.toPx() / 2 - (lines - 1 - line) * step,
                ),
            )
        }
    }
}

// -----------------------------------------------------------------------------
// Previews (mirrors docs/img/touchosc-v09-preview.png with Barlow Semi Condensed)
// -----------------------------------------------------------------------------

private fun sampleLinkedState(th: FmTheme): SpoolDashboardState {
    val t2 = th.ink[1]
    return SpoolDashboardState(
        theme = th,
        linkStatus = LinkStatus.LINKED,
        fwVersion = "v0.43",
        rxCount = 1240,
        headerTrackText = "T2",
        headerTrackBgRgb = t2,
        headerSectionText = "ENV",
        headerPageText = "Amp Env",
        headerSoundText = "warm bass *",
        headerEngineText = "knit",
        modePill = HeaderPillUi("SCNS 1", th.panel, th.dim),
        susPill = HeaderPillUi("SUS", th.text, th.bg),
        recPill = HeaderPillUi("REC", th.rec, th.text),
        playPill = HeaderPillUi(PLAY, th.panel2, th.text),
        sceneText = "S1→4",
        batteryBars = 2,
        headerMeter = 0.7f,
        sceneActiveHighlight = true,
        bpmText = "126.0",
        linkDotRgb = LcpConstants.STATUS_OK,
        tracks = listOf(
            TrackRowUi(1, false, "P1", "808 kit", th.ink[0], false, 0.81f, "", TrackStatusKind.NONE),
            TrackRowUi(2, true, "P2→3", "warm bass", th.ink[1], false, 0.67f, "", TrackStatusKind.NONE),
            TrackRowUi(3, false, "P1", "bell pad", th.ink[2], false, 0.44f, "", TrackStatusKind.NONE),
            TrackRowUi(4, false, "P4", "acid 303", th.faint, true, 0f, "mute", TrackStatusKind.MUTE),
            TrackRowUi(5, false, "P2", "chord stab", th.faint, true, 0f, "mute", TrackStatusKind.MUTE),
            TrackRowUi(6, false, "P1", "pluck", th.ink[5], false, 0.54f, "", TrackStatusKind.NONE),
            TrackRowUi(7, false, "P3", "break", th.ink[6], false, 0f, "", TrackStatusKind.NONE),
            TrackRowUi(8, false, "P1", "ext synth", th.ink[7], false, 0f, "", TrackStatusKind.NONE),
        ),
        shiftActive = false,
        fixedVelocity = true,
        row1Knobs = listOf(
            KnobCellUi(1, "Master", "100", true, true, false, false, true, 100f / 127f, null, th.text, optionCount = 128, valueIndex = 100),
            KnobCellUi(2, "Select", "2/5", true, true, false, false, true, 0.25f, null, th.text, optionCount = 5, isPages = true, valueIndex = 1),
            KnobCellUi(3, "Presets", "warm bass", true, true, false, false, true, 0.4f, null, t2, isList = true, optionCount = 21, valueIndex = 8),
            KnobCellUi(4, "Algorithm", "T2", true, true, false, false, true, 1f / 11f, null, t2, isList = true, optionCount = 12, valueIndex = 1),
        ),
        row2Knobs = listOf(
            KnobCellUi(5, "Attack", "1 ms", true, true, false, false, true, 4f / 159f, null, t2),
            KnobCellUi(6, "Decay", "331 ms", true, true, true, false, true, 72f / 159f, 52f / 159f, t2),
            KnobCellUi(7, "Sustain", "87%", true, true, false, false, true, 110f / 127f, null, t2, isTouched = true),
            KnobCellUi(8, "Release", "18 ms", true, true, false, false, true, 24f / 159f, null, t2),
        ),
        footerText = "T2 knit  >  P2  >  S1",
    )
}

@Preview(
    name = "SPOOL-8 Dashboard — B/W (Barlow Semi Condensed)",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun SpoolDashboardBwPreview() {
    Spool8Theme {
        SpoolDashboardScreen(
            state = sampleLinkedState(Themes.BW.theme),
            activeTransport = ActiveFm1Transport.USB,
            onOpenDevices = {},
            onOpenSettings = {},
            onOpenGuide = {},
        )
    }
}

@Preview(
    name = "SPOOL-8 Dashboard — Tape Deck Theme",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun SpoolDashboardTapeDeckPreview() {
    Spool8Theme {
        SpoolDashboardScreen(
            state = sampleLinkedState(Themes.TAPE_DECK.theme),
            activeTransport = ActiveFm1Transport.BLUETOOTH,
            onOpenDevices = {},
            onOpenSettings = {},
            onOpenGuide = {},
        )
    }
}

@Preview(
    name = "SPOOL-8 Dashboard — Blueprint Theme",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun SpoolDashboardBlueprintPreview() {
    Spool8Theme {
        SpoolDashboardScreen(
            state = sampleLinkedState(Themes.BLUEPRINT.theme),
            activeTransport = ActiveFm1Transport.USB,
            onOpenDevices = {},
            onOpenSettings = {},
            onOpenGuide = {},
        )
    }
}
