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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGuide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = remember(state.themeIx) { loomPaletteFor(state.themeIx) }

    BoxWithConstraints(
        modifier = modifier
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
            .height(36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Track pill (e.g. "T1", "COND") — mirrors FM-1 draw_header()
        Box(
            modifier = Modifier
                .height(32.dp)
                .widthIn(min = 50.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(state.headerTrackBgRgb.toComposeColor())
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = state.headerTrackText,
                color = palette.bg,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
        }

        Spacer(modifier = Modifier.width(7.dp))

        // Outlined section box (e.g. "[SEQ]", "[EDIT]", "[ENV]") — exact mirror of FM-1 draw_header()
        Box(
            modifier = Modifier
                .height(24.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(palette.bg)
                .border(1.dp, palette.dim, RoundedCornerShape(4.dp))
                .padding(horizontal = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = state.headerSectionText,
                color = palette.dim,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp,
                maxLines = 1,
                softWrap = false,
            )
        }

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
            )
            if (state.headerSoundText.isNotEmpty()) {
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = state.headerSoundText,
                    color = palette.dim,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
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
                .padding(horizontal = 4.dp, vertical = 2.dp),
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
            )

            Text(
                text = state.bpmText,
                color = palette.text,
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 44.dp),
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
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(palette.panel)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (row in tracks) {
            TrackRowItem(
                row = row,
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
                    .weight(0.85f),
            )
        }
    }
}

@Composable
private fun AuxTrackRow(
    auxTracks: List<AuxTrackButtonUi>,
    palette: LoomUiPalette,
    onSelectAuxTrack: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (aux in auxTracks) {
            val bg = if (aux.isSelected) palette.aux else palette.panel2
            val fg = if (aux.isSelected) palette.bg else palette.dim
            val shape = RoundedCornerShape(5.dp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(bg)
                    .then(
                        if (!aux.isSelected) Modifier.border(1.dp, palette.line, shape) else Modifier,
                    )
                    .clickable { onSelectAuxTrack(aux.trackId0) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = aux.label,
                    color = fg,
                    fontSize = 13.sp,
                    fontWeight = if (aux.isSelected) FontWeight.Bold else FontWeight.SemiBold,
                    letterSpacing = 0.2.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun TrackRowItem(
    row: TrackRowUi,
    palette: LoomUiPalette,
    onSelectTrack: (Int) -> Unit,
    onToggleTrackMute: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = row.inkRgb.toComposeColor()
    val rowBg = if (row.isSelected) palette.panel2 else palette.panel
    val meterBg = if (row.isSelected) palette.bg else palette.panel2
    val numColor = when {
        row.isSelected -> palette.text
        row.isEffectivelyMuted -> palette.faint
        else -> palette.dim
    }
    val muteShape = RoundedCornerShape(5.dp)
    val (muteLabel, muteBg, muteFg, muteBorder) = when (row.statusKind) {
        TrackStatusKind.SOLO -> Quad("SOLO", palette.text, palette.bg, null)
        TrackStatusKind.MUTE -> Quad("MUTE", palette.rec, Color.White, null)
        TrackStatusKind.WET -> Quad("WET", meterBg, palette.dim, palette.line)
        TrackStatusKind.NONE -> Quad("MUTE", meterBg, palette.faint, palette.line)
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(rowBg)
            .clickable { onSelectTrack(row.trackNumber) }
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left vertical activity bar (trk_mbar)
        Box(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight(0.68f)
                .clip(RoundedCornerShape(2.dp))
                .background(if (row.meterNormalized > 0f) ink else Color.Transparent),
        )

        Spacer(modifier = Modifier.width(5.dp))

        // Track number (1..8)
        Text(
            text = row.trackNumber.toString(),
            color = numColor,
            fontSize = 22.sp,
            fontWeight = if (row.isSelected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.width(16.dp),
        )

        Spacer(modifier = Modifier.width(4.dp))

        // Pattern label (P1 / P2→3)
        Text(
            text = row.patternText,
            color = ink,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(52.dp),
        )

        Spacer(modifier = Modifier.width(4.dp))

        // Track name + horizontal level meter bar
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 5.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = row.name,
                color = numColor,
                fontSize = 17.sp,
                lineHeight = 18.sp,
                fontWeight = if (row.isSelected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            ) {
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(
                    color = meterBg,
                    topLeft = Offset.Zero,
                    size = size,
                    cornerRadius = radius,
                )
                if (row.meterNormalized > 0f) {
                    val fillW = max(size.height * 0.6f, size.width * row.meterNormalized).coerceAtMost(size.width)
                    drawRoundRect(
                        color = ink,
                        topLeft = Offset.Zero,
                        size = Size(fillW, size.height),
                        cornerRadius = radius,
                    )
                }
            }
        }

        // Tappable / pulsable MUTE button (shows MUTE in red when muted, SOLO when soloed, WET when wet)
        Box(
            modifier = Modifier
                .height(28.dp)
                .widthIn(min = 40.dp)
                .clip(muteShape)
                .background(muteBg)
                .then(if (muteBorder != null) Modifier.border(1.dp, muteBorder, muteShape) else Modifier)
                .clickable { onToggleTrackMute(row.trackNumber) }
                .padding(horizontal = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = muteLabel,
                color = muteFg,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun KnobArea(
    state: LoomDashboardState,
    palette: LoomUiPalette,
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
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.46f),
        )

        Spacer(modifier = Modifier.height(3.dp))

        KnobRowSection(
            title = state.row2Title,
            crumb = state.row2Crumb,
            titleColor = palette.dim,
            knobs = state.row2Knobs,
            palette = palette,
            compact = false,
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
                .padding(vertical = if (compact) 1.dp else 5.dp),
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
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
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
    Column(
        modifier = modifier.padding(horizontal = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = if (compact) Arrangement.Center else Arrangement.SpaceBetween,
    ) {
        // The two things to be read at a distance: each as large as its cell allows
        FitText(
            text = knob.name,
            sameSizeAs = rowNames,
            color = nameColor,
            fontWeight = if (knob.isTouched) FontWeight.Bold else FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().weight(if (compact) 0.42f else 0.33f),
        )
        FitText(
            text = knob.valueText,
            color = valColor,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth().weight(if (compact) 0.58f else 0.67f),
        )

        if (!compact) {
            KnobValueBar(
                knob = knob,
                palette = palette,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp)
                    .height(22.dp),
            )
        }
    }
}

/**
 * One line of text in the largest size that fits its place; past the smallest one, cut with "…". With [sameSizeAs], in
 * the size that every one of those would fit in, so that neighbors match.
 */
@Composable
private fun FitText(
    text: String,
    color: Color,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier,
    sameSizeAs: List<String> = listOf(text),
) {
    val measurer = rememberTextMeasurer()
    // (measured bold: the size stays when a touched knob's name turns bold)
    val style = LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val size = remember(sameSizeAs, style, constraints) {
            val probe = style.copy(fontSize = 100.sp, lineHeight = 1.05.em)
            val fit = sameSizeAs.minOf {
                val full = measurer.measure(it, probe, maxLines = 1, softWrap = false).size
                min(
                    constraints.maxWidth / full.width.coerceAtLeast(1).toFloat(),
                    constraints.maxHeight / full.height.coerceAtLeast(1).toFloat(),
                )
            }
            (98f * fit).coerceIn(12f, 54f)
        }
        Text(
            text = text,
            color = color,
            fontSize = size.sp,
            lineHeight = 1.05.em,
            fontWeight = fontWeight,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun KnobValueBar(
    knob: KnobCellUi,
    palette: LoomUiPalette,
    modifier: Modifier = Modifier,
) {
    val fillColor = if (knob.isTouched) Color.White else knob.accentRgb.toComposeColor()

    Canvas(modifier = modifier) {
        val barH = size.height * 0.64f
        val barTop = (size.height - barH) / 2f
        val radius = CornerRadius(barH / 2f, barH / 2f)

        if (knob.isList && knob.showBar && knob.available && knob.isLinked) {
            // Switch-style outlined same-sized track (1.5:6 border proportion, transparent interior)
            val strokeW = barH * 0.25f
            val halfS = strokeW / 2f
            val innerH = (barH - strokeW).coerceAtLeast(1f)
            drawRoundRect(
                color = palette.line,
                topLeft = Offset(halfS, barTop + halfS),
                size = Size((size.width - strokeW).coerceAtLeast(1f), innerH),
                cornerRadius = CornerRadius(innerH / 2f, innerH / 2f),
                style = Stroke(width = strokeW),
            )
            // Hard-coded threshold N=5: <=5 proportional pill (shared radius overlap); >5 fixed 2:1 pill
            val n = knob.optionCount.coerceAtLeast(2)
            val minPillW = (barH * 2f).coerceAtMost(size.width)
            val pillW = if (n > 5) {
                minPillW
            } else {
                ((size.width - barH) / n + barH).coerceIn(minPillW, size.width)
            }
            val pillX = (knob.normalizedValue * (size.width - pillW)).coerceIn(0f, size.width - pillW)
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(pillX, barTop),
                size = Size(pillW, barH),
                cornerRadius = radius,
            )
        } else {
            drawRoundRect(
                color = palette.line,
                topLeft = Offset(0f, barTop),
                size = Size(size.width, barH),
                cornerRadius = radius,
            )

            if (knob.showBar && knob.available && knob.isLinked) {
                if (knob.isBipolar) {
                    val mid = size.width / 2f
                    val halfH = barH / 2f
                    val at = (knob.normalizedValue * size.width).coerceIn(0f, size.width)
                    val (fillX, fillW) = when {
                        at < mid - halfH -> at to (mid - at)
                        at > mid + halfH -> mid to (at - mid)
                        else -> (mid - halfH) to barH
                    }
                    drawRoundRect(
                        color = fillColor,
                        topLeft = Offset(fillX, barTop),
                        size = Size(fillW, barH),
                        cornerRadius = radius,
                    )
                } else {
                    if (knob.normalizedValue > 0f) {
                        val fillW = max(barH, knob.normalizedValue * size.width).coerceAtMost(size.width)
                        drawRoundRect(
                            color = fillColor,
                            topLeft = Offset(0f, barTop),
                            size = Size(fillW, barH),
                            cornerRadius = radius,
                        )
                    }
                }
            }
        }

        val liveNorm = knob.liveNormalizedValue
        if (knob.isLiveLocked && liveNorm != null && knob.showBar && knob.isLinked) {
            val markerW = 7.dp.toPx()
            val markerH = size.height
            val markerX = (liveNorm * (size.width - markerW)).coerceIn(0f, size.width - markerW)
            drawRoundRect(
                color = palette.rec,
                topLeft = Offset(markerX, 0f),
                size = Size(markerW, markerH),
                cornerRadius = CornerRadius(markerW / 2f, markerW / 2f),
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
            KnobCellUi(1, "master", "100", true, true, false, false, false, 0f, null, th.text),
            KnobCellUi(2, "select", "1/5", true, true, false, false, false, 0f, null, th.text),
            KnobCellUi(3, "presets", "warm bass", true, true, false, false, false, 0f, null, th.text),
            KnobCellUi(4, "algo", "T2", true, true, false, false, false, 0f, null, th.text),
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
