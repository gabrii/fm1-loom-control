package com.gabrii.spool8.ui.update

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.ui.LocalBrowserLinks
import com.gabrii.spool8.ui.LocalScreenEdges
import com.gabrii.spool8.ui.LocalWindowForm
import com.gabrii.spool8.ui.ScreenEdges
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.amountBar
import com.gabrii.spool8.ui.platformWords
import com.gabrii.spool8.ui.screenPadding
import com.gabrii.spool8.ui.scrollBar
import com.gabrii.spool8.update.UpdateModel
import com.gabrii.spool8.update.UpdateQuestion
import com.gabrii.spool8.update.UpdateState
import com.gabrii.spool8.update.UpdateStep
import com.gabrii.spool8.update.UpdateWork

/** What the FM-1 runs, and SPOOL-8 for it: in the whole window on a phone, in a panel on a larger screen. */
@Composable
internal fun UpdateScreen(
    model: UpdateModel,
    palette: SpoolUiPalette,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** [com.gabrii.spool8.hub.SpoolHub.asks]. */
    fm1Asks: String? = null,
) {
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.check() }
    InItsOwnSize {
        Box(
            modifier
                .fillMaxSize()
                .background(palette.bg)
                .pointerInput(Unit) { detectTapGestures { } } // (none goes through to the panel's surroundings)
                .screenPadding(LocalScreenEdges.current),
        ) {
            val work = state.work
            when {
                work == null -> WhatIsThere(state, fm1Asks, model, palette, onDismiss)
                work.question != null -> Asked(work.question, model, palette, onDismiss)
                work.error != null -> Stopped(work, model, palette, onDismiss)
                work.step == UpdateStep.DONE -> Done(work, model, palette, onDismiss)
                else -> Working(work, model, palette, onDismiss)
            }
        }
    }
}

/** An upright phone draws everything smaller, to fit the dashboard's width ([LocalWindowForm]): what is read here has its own size. */
@Composable
internal fun InItsOwnSize(content: @Composable () -> Unit) {
    val scale = LocalWindowForm.current.scale
    if (LocalWindowForm.current.isLarge || scale == 1f) return content()
    val density = LocalDensity.current
    val edges = LocalScreenEdges.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density / scale, density.fontScale),
        LocalScreenEdges provides with(edges) { ScreenEdges(left * scale, top * scale, right * scale, bottom * scale, corner * scale) },
        content = content,
    )
}

// ---- what it says

@Composable
private fun WhatIsThere(state: UpdateState, fm1Asks: String?, model: UpdateModel, palette: SpoolUiPalette, onDismiss: () -> Unit) {
    val fm1 = state.fm1
    val offer = state.offer.takeIf { fm1 != null && (state.whyNot == null || !state.isOnCable) }
    // (an install that was cut off has no edition to begin with: the wrong one could do harm)
    var picked by rememberSaveable(state.editions, state.mustSayEdition) {
        mutableStateOf(if (state.mustSayEdition) null else state.editions.first())
    }
    val canInstall = offer != null && state.whyNot == null
    val edition = picked
    var isAsking by rememberSaveable { mutableStateOf(false) }
    if (isAsking && canInstall && edition != null && state.aboutFullBackup.isNotEmpty()) {
        return BackupFirst(state.aboutFullBackup, palette, onDismiss, onBack = { isAsking = false }) { model.install(edition) }
    }
    Page(
        palette, onDismiss,
        left = {
            when {
                !state.isConnected -> {
                    Title("No FM-1 is connected", palette)
                    Body("Connect it to your ${platformWords.device} with a USB cable that carries data, and switch it on.", palette)
                }

                fm1 == null && state.isLooking -> Title("Looking at your FM-1…", palette)

                fm1 == null -> {
                    Title("Your FM-1 doesn't say what it runs", palette)
                    Body("Switch it off and on. If that doesn't help, try another USB cable or port.", palette)
                }

                else -> {
                    Label("Your FM-1", palette)
                    Title(fm1.title, palette)
                    state.explanation()?.let { Body(it, palette) }
                }
            }
            if (fm1Asks != null) Notice(fm1Asks, palette)
            if (state.whyNot != null) Notice(state.whyNot, palette)
            if (state.error != null) {
                Body((if (offer == null) "The app couldn't look for a newer SPOOL-8. " else "The app couldn't look again. ") + state.error, palette)
            }
        },
        right = if (offer == null) null else {
            {
                Label(if (fm1?.isUpdating == true) "To finish it" else if (state.isPutOff) "Put off until later" else "For your FM-1", palette)
                Title(if (state.editions.size == 1) "${state.editions[0].title} ${offer.version}" else "SPOOL-8 ${offer.version}", palette)
                // (on Bluetooth an earlier SPOOL-8 doesn't tell which it is: the cable does, and it isn't to choose)
                if (canInstall && state.isOnCable && state.editions.size > 1) Editions(state, picked, palette) { picked = it }
                if (canInstall && !state.isOnCable) Body("To install it, connect the FM-1 with the USB cable.", palette)
                if (fm1?.isUpdating != true) {
                    if (edition != null) state.notices[edition]?.let { Body(it, palette) }
                    offer.notes.forEach { Point(it, palette) }
                }
            }
        },
        actions = if (canInstall) {
            listOfNotNull(
                Action("Install", isMain = true, isEnabled = edition != null) {
                    if (state.aboutFullBackup.isNotEmpty()) isAsking = true else if (edition != null) model.install(edition)
                },
                if (state.isPutOff || fm1?.isUpdating == true) null else Action("Later") {
                    model.later()
                    onDismiss()
                },
            )
        } else {
            listOf(Action(if (state.isLooking) "Looking…" else "Look again", isEnabled = !state.isLooking, onClick = model::check))
        },
    )
}

/** Before a first install. Read before it, and not on the way: nobody may be looking by then. */
@Composable
private fun BackupFirst(
    about: List<String>,
    palette: SpoolUiPalette,
    onDismiss: () -> Unit,
    onBack: () -> Unit,
    onInstall: () -> Unit,
) = Page(
    palette, onDismiss,
    left = {
        Title("First, a full backup", palette, LiveRegionMode.Assertive)
        about.forEach { Point(it, palette) }
    },
    actions = listOf(Action("Back up and install", isMain = true, onClick = onInstall), Action("Back", onClick = onBack)),
)

@Composable
private fun Editions(state: UpdateState, picked: MirrorEdition?, palette: SpoolUiPalette, onPick: (MirrorEdition) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.mustSayEdition) {
            Text("Which one was being installed?", color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Body("SPOOL-8 SD is for an FM-1 with an SD card board in it. The wrong one could leave your FM-1 unable to start.", palette)
        }
        state.editions.forEach { edition ->
            val isPicked = edition == picked
            val shape = RoundedCornerShape(8.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(palette.panel)
                    .border(if (isPicked) 2.dp else 1.dp, if (isPicked) palette.text else palette.line, shape)
                    .selectable(isPicked, role = Role.RadioButton) { onPick(edition) }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Canvas(Modifier.padding(top = 2.dp).size(16.dp)) {
                    drawCircle(palette.text, size.width / 2f - 1.dp.toPx(), style = Stroke(1.6.dp.toPx()))
                    if (isPicked) drawCircle(palette.text, size.width / 4f)
                }
                Column(Modifier.weight(1f)) {
                    Text(edition.title, color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(edition.isFor, color = palette.dim, fontSize = 14.sp, lineHeight = 19.sp)
                }
            }
        }
    }
}

@Composable
private fun Asked(question: UpdateQuestion, model: UpdateModel, palette: SpoolUiPalette, onDismiss: () -> Unit) = Page(
    palette, onDismiss,
    left = {
        Title("Install without a backup?", palette, LiveRegionMode.Assertive)
        Body(question.why, palette)
        Notice(question.loses, palette)
    },
    actions = listOf(
        Action("Don't install", isMain = true) { model.answer(false) },
        Action("Install without a backup") { model.answer(true) },
    ),
)

@Composable
private fun Working(work: UpdateWork, model: UpdateModel, palette: SpoolUiPalette, onDismiss: () -> Unit) = Page(
    palette, onDismiss,
    left = {
        Title("${work.edition.title} ${work.release.version} for your FM-1", palette)
        if (work.step == UpdateStep.DOWNLOADING) {
            Body("Your FM-1 isn't touched until the download is checked.", palette)
        } else {
            Notice(stayWords(), palette)
        }
        // (not where it could take the person to another app, and the FM-1 from this one)
        if (work.isOnlyCopy && !losesFm1Behind()) Backup(work, model, palette)
    },
    right = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            UpdateStep.entries.filter { it != UpdateStep.DONE }.forEach { step -> key(step) { Step(step, work, palette) } }
        }
    },
    actions = if (work.canCancel) listOf(Action("Cancel", onClick = model::cancel)) else emptyList(),
)

/** What would cut an install off, where the app is. */
@Composable
private fun stayWords(): String = "It takes about a minute. Don't unplug the FM-1 or switch it off until it's done. " + when {
    LocalBrowserLinks.current != null -> "Keep this page open and in view."
    !losesFm1Behind() -> "Keep this app open."
    else -> "Stay in this app: your ${platformWords.device} lets go of the FM-1 when you leave it."
}

/** An iPhone's app loses the FM-1 when another one is in front. */
@Composable
private fun losesFm1Behind(): Boolean = LocalBrowserLinks.current == null && !platformWords.hasBackgroundService

@Composable
private fun Step(step: UpdateStep, work: UpdateWork, palette: SpoolUiPalette) {
    val isNow = step == work.step
    val isLeftOut = step == UpdateStep.SAVING && work.isWithoutBackup
    val isDone = step < work.step && !isLeftOut
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = work.spoken(step)
            if (isNow) {
                liveRegion = LiveRegionMode.Polite
                work.progress?.let { progressBarRangeInfo = ProgressBarRangeInfo((it * 100).toInt() / 100f, 0f..1f) }
            }
        },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Canvas(Modifier.padding(top = 3.dp).size(16.dp)) {
            val line = 2.dp.toPx()
            when {
                isDone -> {
                    val corner = Offset(size.width * 0.38f, size.height * 0.82f)
                    drawLine(palette.ok, Offset(size.width * 0.06f, size.height * 0.5f), corner, line, StrokeCap.Round)
                    drawLine(palette.ok, corner, Offset(size.width * 0.94f, size.height * 0.16f), line, StrokeCap.Round)
                }
                isNow -> drawCircle(palette.text, size.width * 0.36f)
                isLeftOut -> drawLine(
                    palette.dim, Offset(size.width * 0.2f, size.height / 2f), Offset(size.width * 0.8f, size.height / 2f), line, StrokeCap.Round,
                )
                else -> drawCircle(palette.faint, size.width * 0.3f, style = Stroke(1.4.dp.toPx()))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                work.titleOf(step),
                color = if (isNow) palette.text else palette.dim,
                fontSize = 16.sp,
                lineHeight = 21.sp,
                fontWeight = if (isNow) FontWeight.Bold else FontWeight.Normal,
            )
            if (isNow) {
                work.progress?.let { Bar(it, palette) }
                work.detail?.let { Text(it, color = palette.dim, fontSize = 14.sp, lineHeight = 19.sp) }
            }
        }
    }
}

@Composable
private fun Bar(progress: Float, palette: SpoolUiPalette) {
    val percent = (progress * 100).toInt()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.weight(1f).height(10.dp)) {
            amountBar(progress, isBipolar = false, track = palette.panel2, fill = palette.text, height = size.height)
        }
        Text("$percent%", color = palette.text, fontSize = 14.sp, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 40.dp))
    }
}

@Composable
private fun Stopped(work: UpdateWork, model: UpdateModel, palette: SpoolUiPalette, onDismiss: () -> Unit) = Page(
    palette, onDismiss,
    left = {
        Title(work.stoppedAt(), palette, LiveRegionMode.Assertive)
        work.error?.let { Body(it, palette) }
        work.leaves?.let { Boxed(it, palette) }
        Backup(work, model, palette)
    },
    actions = listOf(
        Action("Install", isMain = true) { model.install(work.edition) },
        Action("Close") {
            model.dismiss()
            onDismiss()
        },
    ),
)

@Composable
private fun Done(work: UpdateWork, model: UpdateModel, palette: SpoolUiPalette, onDismiss: () -> Unit) = Page(
    palette,
    onDismiss = {
        model.dismiss()
        onDismiss()
    },
    left = {
        Title("${work.edition.title} ${work.release.version} is on your FM-1", palette, LiveRegionMode.Assertive)
        work.notes.forEach { Boxed(it, palette) }
        Backup(work, model, palette)
        if (work.notes.isEmpty()) Body("It plays with this app now.", palette)
    },
    actions = listOfNotNull(
        if (work.isPartMissing) Action("Install", isMain = true) { model.install(work.edition) } else null,
        Action("Done", isMain = !work.isPartMissing) {
            model.dismiss()
            onDismiss()
        },
    ),
)

/** Where what the FM-1 had is now, and a way out of the app for the only copies of it. */
@Composable
private fun Backup(work: UpdateWork, model: UpdateModel, palette: SpoolUiPalette) {
    if (work.backups.isEmpty()) return
    if (!work.isOnlyCopy) {
        val holds = work.backups.flatMap { it.what.contents }.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = ": ").orEmpty()
        return Body("What it had before is saved$holds. It's in the app, under Backups.", palette)
    }
    Body("What it had before is saved in the app, under Backups. Save a copy of it too: the app's own goes if the app is removed.", palette)
    work.backups.forEach { entry ->
        key(entry.id) {
            Text(entry.saves(work.backups), color = palette.text, fontSize = 14.sp, lineHeight = 19.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton(Action("Save a copy") { model.saveCopy(entry.id) }, palette, Modifier)
                Text(
                    work.copies[entry.id].orEmpty(), color = palette.text, fontSize = 14.sp, lineHeight = 19.sp,
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
    work.notSaved?.let { Text(it, color = palette.dim, fontSize = 14.sp, lineHeight = 19.sp) }
}

// ---- and how it looks

/**
 * Its name and a way out at the top, what can be done at the bottom, and between them what it says, which scrolls: [right]
 * beside [left] where there is room, else under it.
 */
@Composable
private fun Page(
    palette: SpoolUiPalette,
    onDismiss: () -> Unit,
    left: @Composable ColumnScope.() -> Unit,
    right: (@Composable ColumnScope.() -> Unit)? = null,
    actions: List<Action>,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val isWide = maxWidth >= 600.dp
    val isInLine = maxWidth >= 440.dp
    val side = if (isWide) 20.dp else 14.dp
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = side, end = side - 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Firmware", color = palette.dim, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .semantics { contentDescription = "Close" },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(14.dp)) {
                    drawLine(palette.text, Offset.Zero, Offset(size.width, size.height), 2.dp.toPx(), StrokeCap.Round)
                    drawLine(palette.text, Offset(size.width, 0f), Offset(0f, size.height), 2.dp.toPx(), StrokeCap.Round)
                }
            }
        }
        val scroll = rememberScrollState()
        Box(Modifier.weight(1f).fillMaxWidth().scrollBar(scroll, palette)) {
            val inside = Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = side).padding(top = 4.dp, bottom = 16.dp)
            val between = Arrangement.spacedBy(10.dp)
            if (isWide && right != null) {
                Row(inside, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = between, content = left)
                    Column(Modifier.weight(1f), verticalArrangement = between, content = right)
                }
            } else {
                Column(inside, verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.widthIn(max = 560.dp), verticalArrangement = between, content = left)
                    if (right != null) Column(Modifier.widthIn(max = 560.dp), verticalArrangement = between, content = right)
                }
            }
        }
        // (the first one is the main one: on top of the others, or last in the line)
        if (isInLine) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = side, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) { actions.asReversed().forEach { ActionButton(it, palette, Modifier.widthIn(min = 140.dp)) } }
        } else {
            Column(Modifier.fillMaxWidth().padding(horizontal = side, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                actions.forEach { ActionButton(it, palette, Modifier.fillMaxWidth()) }
            }
        }
    }
}

/** What can be done at the bottom of a page. One is [isMain], and stands out. */
internal class Action(val text: String, val isMain: Boolean = false, val isEnabled: Boolean = true, val onClick: () -> Unit)

@Composable
internal fun ActionButton(action: Action, palette: SpoolUiPalette, modifier: Modifier) {
    val isLit = action.isMain && action.isEnabled
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (isLit) palette.text else palette.panel2)
            .clickable(enabled = action.isEnabled, role = Role.Button, onClick = action.onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        val ink = if (!action.isEnabled) palette.dim else if (isLit) palette.bg else palette.text
        Text(action.text, color = ink, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Label(text: String, palette: SpoolUiPalette) =
    Text(text, color = palette.dim, fontSize = 14.sp, fontWeight = FontWeight.Bold)

@Composable
private fun Title(text: String, palette: SpoolUiPalette, says: LiveRegionMode? = null) = Text(
    text,
    color = palette.text,
    fontSize = 22.sp,
    lineHeight = 27.sp,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.semantics {
        heading()
        if (says != null) liveRegion = says
    },
)

@Composable
private fun Body(text: String, palette: SpoolUiPalette) = Text(text, color = palette.text, fontSize = 16.sp, lineHeight = 22.sp)

@Composable
private fun Point(text: String, palette: SpoolUiPalette) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Canvas(Modifier.padding(top = 9.dp).size(5.dp)) { drawCircle(palette.dim) }
    Body(text, palette)
}

/** What must be read before anything is tapped. */
@Composable
private fun Notice(text: String, palette: SpoolUiPalette) = Boxed(text, palette) {
    Canvas(Modifier.padding(top = 2.dp).size(18.dp)) {
        drawCircle(palette.warn, size.width / 2f - 1.dp.toPx(), style = Stroke(1.8.dp.toPx()))
        val x = size.width / 2f
        drawLine(palette.warn, Offset(x, size.height * 0.27f), Offset(x, size.height * 0.56f), 2.dp.toPx(), StrokeCap.Round)
        drawLine(palette.warn, Offset(x, size.height * 0.73f), Offset(x, size.height * 0.74f), 2.2.dp.toPx(), StrokeCap.Round)
    }
}

/** What stands out from the rest: how the FM-1 is, or what there is still to do. */
@Composable
private fun Boxed(text: String, palette: SpoolUiPalette, icon: @Composable () -> Unit = {}) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(palette.panel).border(1.dp, palette.line, shape).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        icon()
        Text(text, color = palette.text, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.weight(1f))
    }
}
