package com.example.loom8control.ui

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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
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
import androidx.compose.ui.unit.sp
import com.example.loom8control.engine.ActiveFm1Transport
import com.example.loom8control.engine.AuxTrackButtonUi
import com.example.loom8control.engine.HeaderPillUi
import com.example.loom8control.engine.KnobCellUi
import com.example.loom8control.engine.LinkStatus
import com.example.loom8control.engine.LoomDashboardState
import com.example.loom8control.engine.TrackRowUi
import com.example.loom8control.engine.TrackStatusKind
import com.example.loom8control.protocol.LcpConstants
import com.example.loom8control.ui.theme.LOOM8ControlTheme
import kotlin.math.roundToInt

/**
 * Pure FM-1-mimetic landscape dashboard reproducing TouchOSC v0.9 (`build_tosc.py` 960x432)
 * using LOOM-8's exact Barlow Semi Condensed firmware typography (`tnum` tabular figures).
 */
@Composable
fun LoomDashboardScreen(
    state: LoomDashboardState,
    activeTransport: ActiveFm1Transport = ActiveFm1Transport.NONE,
    bridgeStopped: Boolean = false,
    onSelectTrack: (Int) -> Unit = {},
    onToggleTrackMute: (Int) -> Unit = {},
    onSelectAuxTrack: (Int) -> Unit = {},
    onAskOptions: (Int) -> Unit = {},
    onPick: (row: Int, value: Int) -> Unit = { _, _ -> },
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGuide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = remember(state.themeIx) { loomPaletteFor(state.themeIx) }
    var tapped by remember { mutableStateOf<Tapped?>(null) }
    val onTapKnob: (KnobCellUi, Rect) -> Unit = { knob, bounds ->
        val row = LcpConstants.ROW_KNOB + knob.index - 1
        tapped = Tapped(row, bounds)
        onAskOptions(row)
    }

    Box(modifier.fillMaxSize()) {
        Dashboard(
            state, activeTransport, bridgeStopped, palette, onSelectTrack, onToggleTrackMute, onSelectAuxTrack, onTapKnob,
            onOpenDevices, onOpenSettings, onOpenGuide,
        )
        val at = tapped
        val options = state.options
        if (at != null && options?.row == at.row) {
            val knob = (state.row1Knobs + state.row2Knobs)[at.row - LcpConstants.ROW_KNOB]
            Picker(
                options, knob.name, knob.valueText, at, knob.accentRgb.toComposeColor(), palette,
                onPick = { onPick(at.row, it) },
                onDismiss = { tapped = null },
                isBipolar = knob.isBipolar,
            )
        }
    }
}

@Composable
private fun Dashboard(
    state: LoomDashboardState,
    activeTransport: ActiveFm1Transport,
    bridgeStopped: Boolean,
    palette: LoomUiPalette,
    onSelectTrack: (Int) -> Unit,
    onToggleTrackMute: (Int) -> Unit,
    onSelectAuxTrack: (Int) -> Unit,
    onTapKnob: (KnobCellUi, Rect) -> Unit,
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGuide: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .safeDrawingPadding()
            .padding(horizontal = 8.dp, vertical = 5.dp),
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
                    onSelectAuxTrack = onSelectAuxTrack,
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
                        onOpenDevices = onOpenDevices,
                        onOpenSettings = onOpenSettings,
                        onOpenGuide = onOpenGuide,
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    KnobArea(
                        state = state,
                        palette = palette,
                        onTapKnob = onTapKnob,
                        onFooterClick = {
                            if (state.linkStatus != LinkStatus.LINKED || bridgeStopped) onOpenDevices()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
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
                    onOpenDevices = onOpenDevices,
                    onOpenSettings = onOpenSettings,
                    onOpenGuide = onOpenGuide,
                )

                KnobArea(
                    state = state,
                    palette = palette,
                    onTapKnob = onTapKnob,
                    onFooterClick = {
                        if (state.linkStatus != LinkStatus.LINKED || bridgeStopped) onOpenDevices()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.56f),
                )

                TrackColumn(
                    tracks = state.tracks,
                    auxTracks = state.auxTracks,
                    palette = palette,
                    onSelectTrack = onSelectTrack,
                    onToggleTrackMute = onToggleTrackMute,
                    onSelectAuxTrack = onSelectAuxTrack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.44f),
                )
            }
        }
    }
}

@Composable
private fun HeaderBar(
    state: LoomDashboardState,
    activeTransport: ActiveFm1Transport,
    bridgeStopped: Boolean,
    palette: LoomUiPalette,
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGuide: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(HEADER_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrackAndSectionBadges(state, palette)

        Spacer(modifier = Modifier.width(8.dp))

        // Plain bold page title (e.g. "Steps", "Envelope") + preset/sound & engine tag
        Row(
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
                modifier = Modifier.onHeaderLine(),
            )
            if (state.headerSoundText.isNotEmpty()) {
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = state.headerSoundText,
                    color = palette.dim,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.weight(1f, fill = false).onHeaderLine(),
                )
            }
            if (state.headerEngineText.isNotEmpty()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = state.headerEngineText,
                    color = palette.faint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.onHeaderLine(),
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
                        .background(if (bridgeStopped) palette.faint else state.linkDotRgb.toComposeColor()),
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

        Spacer(modifier = Modifier.width(5.dp))

        // Quiet FM-1-styled sliders button for Controller Settings
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(palette.panel)
                .border(1.dp, palette.line, RoundedCornerShape(5.dp))
                .clickable(onClick = onOpenSettings),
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

private val HEADER_HEIGHT = 36.dp

/** On the line all of the header's text stands on, whatever its size: that of capitals centered in its height. */
internal fun Modifier.onHeaderLine(): Modifier = layout { measurable, constraints ->
    val text = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val height = HEADER_HEIGHT.roundToPx()
    val line = (height / 2f + 22.sp.toPx() * 0.35f).roundToInt()
    layout(text.width, height) { text.place(0, line - text[FirstBaseline]) }
}

/** The track's pill and the section's box ("T1" "[EDIT]"), as in the FM-1's header (draw_header()). */
@Composable
internal fun TrackAndSectionBadges(state: LoomDashboardState, palette: LoomUiPalette) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Track pill (e.g. "T1", "COND") — mirrors FM-1 draw_header()
        Box(
            modifier = Modifier
                .height(30.dp)
                .widthIn(min = 38.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(state.headerTrackBgRgb.toComposeColor())
                .padding(horizontal = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            CapsText(text = state.headerTrackText, color = palette.bg, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.width(7.dp))

        // Outlined section box (e.g. "[SEQ]", "[EDIT]", "[ENV]") — exact mirror of FM-1 draw_header()
        Box(
            modifier = Modifier
                .height(26.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(palette.bg)
                .border(1.dp, palette.dim, RoundedCornerShape(4.dp))
                .padding(horizontal = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            CapsText(text = state.headerSectionText, color = palette.dim, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }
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
            platformStyle = PlatformTextStyle(includeFontPadding = false),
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
    palette: LoomUiPalette,
    onSelectTrack: (Int) -> Unit,
    onToggleTrackMute: (Int) -> Unit,
    onSelectAuxTrack: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        // MUTE as large as the buttons under the tracks, over the last of them, and as far from the edges of its row
        val row = (maxHeight - ROW_GAP * tracks.size) / (tracks.size + 1)
        val button = DpSize((maxWidth - BUTTON_ROOM * 2 - AUX_GAP * 3) / 4, (row - BUTTON_ROOM * 2).coerceAtLeast(20.dp))
        Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
            val patternWidth = plainPatternWidth(tracks)
            for (row in tracks) {
                TrackRowItem(
                    row = row,
                    patternWidth = patternWidth,
                    muteSize = button,
                    palette = palette,
                    onSelectTrack = onSelectTrack,
                    onToggleTrackMute = onToggleTrackMute,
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(BUTTON_ROOM),
                )
            }
        }
    }
}

private val ROW_GAP = 2.dp
private val AUX_GAP = 5.dp
private val BUTTON_ROOM = 5.dp
private val BUTTON_LABELS = listOf("COND", "THROW", "WEAVE", "MOD", "MUTE", "SOLO") // (all in one size)

@Composable
private fun AuxTrackRow(
    auxTracks: List<AuxTrackButtonUi>,
    palette: LoomUiPalette,
    onSelectAuxTrack: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(AUX_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (aux in auxTracks) {
            val bg = if (aux.isSelected) palette.aux else palette.panel2
            val fg = if (aux.isSelected) palette.bg else palette.dim
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(6.dp))
                    .background(bg)
                    .clickable { onSelectAuxTrack(aux.trackId0) },
                contentAlignment = Alignment.Center,
            ) {
                FitText(
                    text = aux.label,
                    sameSizeAs = BUTTON_LABELS,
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
    patternWidth: Dp,
    muteSize: DpSize,
    palette: LoomUiPalette,
    onSelectTrack: (Int) -> Unit,
    onToggleTrackMute: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = row.inkRgb.toComposeColor()
    val numColor = when {
        row.isSelected -> palette.text
        row.isEffectivelyMuted -> palette.faint
        else -> palette.dim
    }
    val (muteLabel, muteBg, muteFg) = when (row.statusKind) {
        TrackStatusKind.SOLO -> Triple("SOLO", palette.text, palette.bg)
        TrackStatusKind.MUTE -> Triple("MUTE", palette.rec, Color.White)
        TrackStatusKind.WET -> Triple("WET", palette.panel2, palette.dim)
        TrackStatusKind.NONE -> Triple("MUTE", palette.panel2, palette.dim)
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (row.isSelected) palette.panel else Color.Transparent)
            .clickable { onSelectTrack(row.trackNumber) }
            .padding(start = 5.dp, end = BUTTON_ROOM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left vertical activity bar (trk_mbar)
        Box(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight(0.62f)
                .clip(RoundedCornerShape(2.dp))
                .background(if (row.meterNormalized > 0f) ink else Color.Transparent),
        )

        Spacer(modifier = Modifier.width(2.dp))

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
                fontSize = 17.sp,
                lineHeight = 18.sp,
                fontWeight = if (row.isSelected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(9.dp),
            ) {
                amountBar(row.meterNormalized, isBipolar = false, track = palette.panel2, fill = ink, height = size.height)
            }
        }

        // Tappable / pulsable MUTE button (shows MUTE in red when muted, SOLO when soloed, WET when wet)
        Box(
            modifier = Modifier
                .size(muteSize)
                .clip(RoundedCornerShape(6.dp))
                .background(muteBg)
                .clickable { onToggleTrackMute(row.trackNumber) },
            contentAlignment = Alignment.Center,
        ) {
            FitText(
                text = muteLabel,
                sameSizeAs = BUTTON_LABELS,
                color = muteFg,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxSize().padding(horizontal = 3.dp),
            )
        }
    }
}

private const val PATTERN_SP = 19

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
    state: LoomDashboardState,
    palette: LoomUiPalette,
    onTapKnob: (KnobCellUi, Rect) -> Unit,
    onFooterClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        KnobRowSection(
            title = state.row1Title,
            crumb = state.row1Crumb,
            titleColor = palette.dim,
            knobs = state.row1Knobs,
            palette = palette,
            compact = true,
            onTapKnob = onTapKnob,
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.62f),
        )

        Spacer(modifier = Modifier.height(3.dp))

        KnobRowSection(
            title = state.row2Title,
            crumb = state.row2Crumb,
            titleColor = palette.dim,
            knobs = state.row2Knobs,
            palette = palette,
            compact = false,
            onTapKnob = onTapKnob,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        Spacer(modifier = Modifier.height(4.dp))

        // Footer hint (left) + relocated status pills: Mode, (VEL), SUS, REC, PLAY (right)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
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
                if (state.fixedVelocity) {
                    StatusPill(
                        pill = HeaderPillUi(
                            text = "VEL",
                            bgRgb = LcpConstants.themeAt(state.themeIx).text,
                            fgRgb = LcpConstants.themeAt(state.themeIx).bg,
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
    title: String,
    crumb: String,
    titleColor: Color,
    knobs: List<KnobCellUi>,
    palette: LoomUiPalette,
    onTapKnob: (KnobCellUi, Rect) -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = titleColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = crumb,
                color = palette.faint,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }

        Spacer(modifier = Modifier.height(1.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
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
                        .fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun KnobCell(
    knob: KnobCellUi,
    rowNames: List<String>,
    palette: LoomUiPalette,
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
        knob.isTouched && knob.available && knob.isLinked -> Color.White
        !knob.isLinked || knob.available -> palette.dim
        else -> palette.faint
    }
    val valColor = when {
        !knob.isLinked -> palette.faint
        knob.isTouched && knob.available -> Color.White
        knob.isLiveLocked -> palette.rec
        else -> palette.text
    }
    if (compact) {
        Column(cell, horizontalAlignment = Alignment.CenterHorizontally) {
            FitText(
                text = knob.name,
                sameSizeAs = rowNames,
                maxSize = 24.dp,
                color = nameColor,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.fillMaxWidth().weight(0.33f),
            )
            Column(Modifier.fillMaxWidth().weight(0.67f)) {
                if (knob.isPages && knob.available && knob.isLinked) {
                    PageDots(knob, palette, placed.fillMaxSize().padding(horizontal = 6.dp))
                    return@Column
                }
                FitText(
                    text = knob.valueText,
                    maxSize = 28.dp,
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
            val labelRoom = (maxHeight - VALUE_HEIGHT) * 0.9f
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
                    maxSize = 36.dp,
                    color = valColor,
                    fontWeight = FontWeight.Bold,
                    modifier = placed.fillMaxWidth().height(VALUE_HEIGHT),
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
    platformStyle = PlatformTextStyle(includeFontPadding = false),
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
    palette: LoomUiPalette,
    modifier: Modifier = Modifier,
) {
    val fillColor = if (knob.isTouched) Color.White else knob.accentRgb.toComposeColor()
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

/** The pages SELECT turns, as the FM-1's header has them: a dot each, this one bright; on two lines when they are many. */
@Composable
private fun PageDots(knob: KnobCellUi, palette: LoomUiPalette, modifier: Modifier = Modifier) {
    val now = if (knob.isTouched) Color.White else knob.accentRgb.toComposeColor()
    Canvas(modifier.semantics { contentDescription = "Page ${knob.valueIndex + 1} of ${knob.optionCount}" }) {
        val n = knob.optionCount
        if (n < 1) return@Canvas
        val gap = 0.4f
        val onOne = ((size.width / BAR.toPx() + gap) / (1 + gap)).toInt().coerceAtLeast(1)
        val lines = if (n > onOne) 2 else 1
        val perLine = (n + lines - 1) / lines
        // (the bar's thickness, unless even two lines need smaller ones)
        val dot = minOf(BAR.toPx(), size.width / (perLine + (perLine - 1) * gap), size.height / (lines + (lines - 1) * gap))
        val step = dot * (1 + gap)
        for (i in 0 until n) {
            val line = i / perLine
            val inLine = minOf(perLine, n - line * perLine)
            drawCircle(
                color = if (i == knob.valueIndex) now else palette.line,
                radius = dot / 2,
                center = Offset(
                    size.width / 2 + (i % perLine - (inLine - 1) / 2f) * step,
                    size.height / 2 + (line - (lines - 1) / 2f) * step,
                ),
            )
        }
    }
}

// -----------------------------------------------------------------------------
// Previews (mirrors docs/img/touchosc-v09-preview.png with Barlow Semi Condensed)
// -----------------------------------------------------------------------------

private fun sampleLinkedState(themeIx: Int = 2): LoomDashboardState {
    val th = LcpConstants.themeAt(themeIx)
    val t2 = th.ink[1]
    return LoomDashboardState(
        themeIx = themeIx,
        linkStatus = LinkStatus.LINKED,
        fwVersion = "v0.43",
        rxCount = 1240,
        headerTrackText = "T2",
        headerTrackBgRgb = t2,
        headerSectionText = "ENV",
        headerPageText = "Amp env",
        headerSoundText = "warm bass *",
        headerEngineText = "knit",
        modePill = HeaderPillUi("SCNS 1", th.panel, th.dim),
        susPill = HeaderPillUi("SUS", th.text, th.bg),
        recPill = HeaderPillUi("REC", th.rec, th.text),
        playPill = HeaderPillUi("▶", th.panel2, th.text),
        sceneText = "Scene 1→4",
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
        row1Title = "FM-1 > Top",
        row1Crumb = "K1–K4",
        row2Title = "ENV > Amp env",
        row2Crumb = "K5–K8",
        shiftActive = false,
        fixedVelocity = true,
        row1Knobs = listOf(
            KnobCellUi(1, "master", "100", true, true, false, false, true, 100f / 127f, null, th.text, optionCount = 128, valueIndex = 100),
            KnobCellUi(2, "select", "2/5", true, true, false, false, true, 0.25f, null, th.text, optionCount = 5, isPages = true, valueIndex = 1),
            KnobCellUi(3, "presets", "warm bass", true, true, false, false, true, 0.4f, null, t2, isList = true, optionCount = 21, valueIndex = 8),
            KnobCellUi(4, "algo", "T2", true, true, false, false, true, 1f / 11f, null, t2, isList = true, optionCount = 12, valueIndex = 1),
        ),
        row2Knobs = listOf(
            KnobCellUi(5, "attack", "1 ms", true, true, false, false, true, 4f / 159f, null, t2),
            KnobCellUi(6, "decay", "331 ms", true, true, true, false, true, 72f / 159f, 52f / 159f, t2),
            KnobCellUi(7, "sustain", "87%", true, true, false, false, true, 110f / 127f, null, t2, isTouched = true),
            KnobCellUi(8, "release", "18 ms", true, true, false, false, true, 24f / 159f, null, t2),
        ),
        footerText = "T2 knit  >  P2  >  S1",
    )
}

@Preview(
    name = "LOOM-8 Dashboard — B/W (Barlow Semi Condensed)",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun LoomDashboardBwPreview() {
    LOOM8ControlTheme {
        LoomDashboardScreen(
            state = sampleLinkedState(themeIx = 2),
            activeTransport = ActiveFm1Transport.USB,
            onOpenDevices = {},
            onOpenSettings = {},
            onOpenGuide = {},
        )
    }
}

@Preview(
    name = "LOOM-8 Dashboard — Tape Deck Theme",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun LoomDashboardTapeDeckPreview() {
    LOOM8ControlTheme {
        LoomDashboardScreen(
            state = sampleLinkedState(themeIx = 0),
            activeTransport = ActiveFm1Transport.BLUETOOTH,
            onOpenDevices = {},
            onOpenSettings = {},
            onOpenGuide = {},
        )
    }
}

@Preview(
    name = "LOOM-8 Dashboard — Blueprint Theme",
    widthDp = 960,
    heightDp = 432,
)
@Composable
fun LoomDashboardBlueprintPreview() {
    LOOM8ControlTheme {
        LoomDashboardScreen(
            state = sampleLinkedState(themeIx = 1),
            activeTransport = ActiveFm1Transport.USB,
            onOpenDevices = {},
            onOpenSettings = {},
            onOpenGuide = {},
        )
    }
}
