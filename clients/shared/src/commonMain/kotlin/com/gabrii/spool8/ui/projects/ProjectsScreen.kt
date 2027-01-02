package com.gabrii.spool8.ui.projects

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrii.spool8.hub.copyOf
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.projects.CopyWork
import com.gabrii.spool8.projects.ProjectOffer
import com.gabrii.spool8.projects.ProjectQuestion
import com.gabrii.spool8.projects.ProjectSlot
import com.gabrii.spool8.projects.ProjectsModel
import com.gabrii.spool8.projects.ProjectsState
import com.gabrii.spool8.projects.inWords
import com.gabrii.spool8.ui.MenuGlyph
import com.gabrii.spool8.ui.MenuGlyphIcon
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.library.AtOwnSize
import com.gabrii.spool8.ui.library.BUTTON_SHAPE
import com.gabrii.spool8.ui.library.ButtonLook
import com.gabrii.spool8.ui.library.DOT
import com.gabrii.spool8.ui.library.EntryQuestion
import com.gabrii.spool8.ui.library.EntryQuestionOver
import com.gabrii.spool8.ui.library.Explained
import com.gabrii.spool8.ui.library.PageButton
import com.gabrii.spool8.ui.library.PageHead
import com.gabrii.spool8.ui.library.Picks
import com.gabrii.spool8.ui.library.Question
import com.gabrii.spool8.ui.library.RowText
import com.gabrii.spool8.ui.library.RowTitle
import com.gabrii.spool8.ui.library.Said
import com.gabrii.spool8.ui.library.Saying
import com.gabrii.spool8.ui.library.Working
import com.gabrii.spool8.ui.library.behindQuestion
import com.gabrii.spool8.ui.library.focusRing
import com.gabrii.spool8.ui.library.madeWith
import com.gabrii.spool8.ui.library.pageRow
import com.gabrii.spool8.ui.library.savedOn
import com.gabrii.spool8.ui.library.scrollBar
import com.gabrii.spool8.ui.library.sizeInWords
import com.gabrii.spool8.ui.library.watchesKeyboard
import com.gabrii.spool8.ui.platformWords

/**
 * The FM-1's projects on the left and this device's on the right, with the two ways between them: what is picked on one side goes
 * to the other, and a project that goes to the FM-1 needs its place picked too, before or after.
 */
@Composable
internal fun ProjectsScreen(
    model: ProjectsModel,
    palette: SpoolUiPalette,
    modifier: Modifier = Modifier,
    /** [com.gabrii.spool8.hub.SpoolHub.asks]. */
    fm1Asks: String? = null,
) {
    val state by model.state.collectAsState()
    DisposableEffect(model) {
        model.setShown(true)
        onDispose { model.setShown(false) }
    }
    var picked by remember { mutableStateOf(Picks()) }
    val picks = picked.among(state.onFm1, state.here)
    var asks by remember { mutableStateOf<EntryQuestion?>(null) }
    // (what was picked stays so until it's done: after a "no", or when something has to be moved first, the person goes on from there)
    var endWhenDone by remember { mutableStateOf<Picks?>(null) }
    LaunchedEffect(state.note) {
        if (state.note == null) return@LaunchedEffect
        if (picked == endWhenDone) picked = Picks()
        endWhenDone = null
    }
    val ways = Ways(state, picks, platformWords.here)
    fun pick(now: Picks) {
        picked = now
        model.dismiss() // (what can be done with it is shown where something was said)
    }

    AtOwnSize {
        BoxWithConstraints(modifier.fillMaxSize().watchesKeyboard()) {
            val isNarrow = maxWidth < 560.dp
            Column(
                Modifier.fillMaxSize().behindQuestion(asks != null || state.question != null || state.offer != null),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(if (isNarrow) 6.dp else 12.dp)) {
                    OnFm1(state, fm1Asks, picks, isNarrow, palette, onPick = { pick(picks.tapPlace(it)) }, model::look, Modifier.weight(1f))
                    Arrows(
                        ways, isNarrow, palette,
                        onCopy = {
                            endWhenDone = picked
                            ways.slots.forEach(model::saveHere)
                        },
                        onMove = {
                            // (a project that waits for the room keeps its place, which is empty then)
                            endWhenDone = picked.takeIf { ways.entry == null }
                            ways.slots.forEach(model::moveHere)
                        },
                        onPut = {
                            endWhenDone = picked
                            model.putOnFm1(ways.entry!!.id, ways.slots.single())
                        },
                    )
                    Here(state, picks, isNarrow, palette, onPick = { pick(picks.tapHere(it)) }, model::take, Modifier.weight(1f))
                }
                Foot(state, ways, isNarrow, palette, model, onAsk = { asks = it })
            }
            state.question?.let {
                PutQuestion(it, palette) { yes ->
                    if (!yes) endWhenDone = null
                    model.answer(yes)
                }
            }
            state.offer?.let { WhichOnes(it, palette, model::bring) }
            asks?.let { EntryQuestionOver(it, palette, model::rename, model::remove) { asks = null } }
        }
    }
}

@Composable
private fun OnFm1(
    state: ProjectsState,
    fm1Asks: String?,
    picks: Picks,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    onPick: (Int) -> Unit,
    onLook: () -> Unit,
    modifier: Modifier,
) {
    val slots = state.onFm1
    Side("FM-1", palette, modifier) {
        // (the foot says so for a project of its own)
        val asks = fm1Asks?.takeIf { state.work == null }
        if (slots == null || asks != null) {
            item {
                Saying(asks ?: state.fm1Says ?: "Looking for its projects…", palette, Modifier.padding(vertical = 6.dp), isUrgent = false)
            }
        }
        if (slots != null && slots.isNotEmpty() && slots.all { it.project == null }) {
            item { Saying("The FM-1 has no projects yet.", palette, Modifier.padding(vertical = 6.dp), isQuiet = true) }
        }
        items(slots.orEmpty(), key = { it.slot }) { place ->
            Place(place, state.here, place.slot in picks.places, isOneOnly = picks.here != null, isNarrow, palette) { onPick(place.slot) }
        }
        state.fm1Lacks?.let { why -> item { RowText(why, palette, Modifier.padding(vertical = 4.dp), maxLines = 6) } }
        if (state.canLook) {
            item {
                PageButton(
                    if (state.isLooking) "Looking…" else "Look again", palette, onLook, Modifier.fillMaxWidth(),
                    enabled = !state.isLooking && state.work == null,
                )
            }
        }
    }
}

@Composable
private fun Place(
    place: ProjectSlot,
    here: List<LibraryEntry>,
    isPicked: Boolean,
    isOneOnly: Boolean,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    onPick: () -> Unit,
) {
    val project = place.project
    val source = remember { MutableInteractionSource() }
    val tap = if (isOneOnly) {
        Modifier.selectable(isPicked, source, ripple(), role = Role.RadioButton, onClick = onPick)
    } else {
        Modifier.toggleable(isPicked, source, ripple(), role = Role.Checkbox) { onPick() }
    }
    Column(
        Modifier.pageRow(isPicked, palette).focusRing(source, palette).then(tap).padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
    ) {
        RowTitle("Project ${place.slot + 1}", palette, isPicked = isPicked, isQuiet = project == null && !isPicked)
        if (project == null) {
            RowText("Empty", palette, isPicked = isPicked)
            return@Column
        }
        val lines = project.inWords().inLines(project.bytes.toLong(), isNarrow)
        if (isPicked) lines.forEach { RowText(it, palette, isPicked = true) } else RowText(lines.first(), palette)
        val copy = here.copyOf(project)
        if (place.isChanged) {
            RowText(if (isNarrow && !isPicked) "Unsaved" else "Open, with unsaved changes", palette, isPicked = isPicked)
        } else if (copy != null) {
            RowText(if (isPicked) "Saved here as \"${copy.what.name}\"" else "Saved here", palette, isPicked = isPicked)
        }
    }
}

/** A project's words and its size: what there is the room for on one line, and its samples on one of their own. */
private fun List<String>.inLines(bytes: Long, isNarrow: Boolean): List<String> {
    val (samples, rest) = partition { it.startsWith("Samples") }
    val short = rest + sizeInWords(bytes)
    return (if (isNarrow) short else listOf(short.joinToString(DOT))) + samples
}

@Composable
private fun Here(
    state: ProjectsState,
    picks: Picks,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    onPick: (String) -> Unit,
    onTake: () -> Unit,
    modifier: Modifier,
) {
    val title = platformWords.here.replaceFirstChar { it.uppercase() }
    Side(title, palette, modifier) {
        item { PageButton("Add a file", palette, onTake, Modifier.fillMaxWidth(), enabled = state.work == null) }
        if (state.here.isEmpty()) {
            item { Saying("No projects are saved here yet. Copy or move one here, or add a file.", palette, Modifier.padding(vertical = 6.dp), isQuiet = true) }
        }
        items(state.here, key = { it.id }) { entry ->
            Kept(entry, entry.id == picks.here, isNarrow, palette) { onPick(entry.id) }
        }
    }
}

@Composable
private fun Kept(entry: LibraryEntry, isPicked: Boolean, isNarrow: Boolean, palette: SpoolUiPalette, onPick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val what = entry.what
    Column(
        Modifier
            .pageRow(isPicked, palette)
            .focusRing(source, palette)
            .selectable(isPicked, source, ripple(), role = Role.RadioButton, onClick = onPick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
    ) {
        RowTitle(what.name, palette, isPicked = isPicked)
        if (isPicked) {
            what.contents.inLines(entry.size, isNarrow).forEach { RowText(it, palette, isPicked = true) }
            RowText("Saved ${entry.savedOn}", palette, isPicked = true)
            what.madeWith?.let { RowText("From $it", palette, isPicked = true) }
            what.savedBefore?.let { RowText("Saved before $it", palette, isPicked = true) }
        } else {
            RowText(if (isNarrow) what.contents.firstOrNull() ?: sizeInWords(entry.size) else listOfNotNull(what.contents.firstOrNull(), entry.savedOn).joinToString(DOT), palette)
        }
    }
}

/** One side: its name, and its list under it. */
@Composable
internal fun Side(name: String, palette: SpoolUiPalette, modifier: Modifier, content: LazyListScope.() -> Unit) {
    Column(modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PageHead(name, palette)
        val list = rememberLazyListState()
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).scrollBar(list, palette, outside = 5.dp),
            list,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

/** The ways from one side to the other. The one that the picks are for stands out. */
@Composable
private fun Arrows(ways: Ways, isNarrow: Boolean, palette: SpoolUiPalette, onCopy: () -> Unit, onMove: () -> Unit, onPut: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxHeight().width(if (isNarrow) 56.dp else 88.dp), contentAlignment = Alignment.Center) {
        // (with large text on a low screen there is room for the symbols alone, which say it too)
        val label = with(LocalDensity.current) { LABEL.toDp() }
        val isLow = maxHeight < (GLYPH + label + 14.dp).coerceAtLeast(48.dp) * 3 + 26.dp
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Way("Copy", WayGlyph.COPY, toLeft = false, ways.canCopy, isMain = !ways.canPut, isLow, palette, ways.copySays, onCopy)
            Way("Move", WayGlyph.MOVE, toLeft = false, ways.canMove, isMain = false, isLow, palette, ways.moveSays, onMove)
            Spacer(Modifier.height(if (isLow) 0.dp else 8.dp))
            Way(
                if (ways.isReplace) "Replace" else "Copy", if (ways.isReplace) WayGlyph.REPLACE else WayGlyph.COPY, toLeft = true,
                ways.canPut, isMain = true, isLow, palette, ways.putSays, onPut,
            )
        }
    }
}

internal val GLYPH = 17.dp
internal val LABEL = 17.sp

@Composable
internal fun Way(
    label: String,
    glyph: WayGlyph,
    toLeft: Boolean,
    enabled: Boolean,
    isMain: Boolean,
    isLow: Boolean,
    palette: SpoolUiPalette,
    says: String,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val ground = if (!enabled) palette.panel else if (isMain) palette.text else palette.panel2
    val ink = if (!enabled) palette.faint else if (isMain) palette.bg else palette.text
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(BUTTON_SHAPE)
            .background(ground)
            .focusRing(source, palette, if (enabled && isMain) palette.bg else palette.text, BUTTON_SHAPE)
            .clickable(source, ripple(), enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = says }
            .padding(vertical = 5.dp, horizontal = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WayGlyphIcon(glyph, toLeft, ink)
        if (!isLow) {
            BasicText(
                label, Modifier.clearAndSetSemantics {},
                style = LocalTextStyle.current.merge(TextStyle(fontSize = 14.sp, lineHeight = LABEL, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)),
                color = { ink }, maxLines = 1, softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 14.sp, stepSize = 0.5.sp),
            )
        }
    }
}

/** What goes on, what there is to know of it, or what can be done with what is picked. */
@Composable
private fun Foot(
    state: ProjectsState,
    ways: Ways,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    model: ProjectsModel,
    onAsk: (EntryQuestion) -> Unit,
) {
    val said = state.error ?: state.note
    val work = state.work
    when {
        work != null -> Working(work.inWords(), work.progress, if ((work.isToFm1 && !work.isPreparing) || work.isMove) KEEP_IN else KEEP_ON, palette)
        said != null -> Said(
            said, isError = state.error != null, palette, model::dismiss, isNarrow = isNarrow,
            onAgain = if (state.canTryAgain) model::tryAgain else null,
        )
        else -> {
            val entry = ways.entry
            val hint: @Composable (Modifier) -> Unit = { Saying(ways.hint, palette, it, isQuiet = true) }
            val buttons: @Composable (Modifier) -> Unit = { modifier ->
                if (entry != null) {
                    Row(modifier, Arrangement.spacedBy(8.dp)) {
                        val share = if (isNarrow) Modifier.weight(1f) else Modifier
                        PageButton("Download", palette, { model.give(entry.id) }, share)
                        PageButton("Rename", palette, { onAsk(EntryQuestion.Rename(entry)) }, share)
                        PageButton("Delete", palette, { onAsk(EntryQuestion.Delete(entry)) }, share)
                    }
                }
            }
            if (isNarrow) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    hint(Modifier.fillMaxWidth())
                    buttons(Modifier.fillMaxWidth())
                }
            } else {
                // (as high with the buttons as without: the lists don't jump as something is picked)
                Row(Modifier.heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    hint(Modifier.weight(1f))
                    buttons(Modifier)
                }
            }
        }
    }
}

private fun CopyWork.inWords(): String = when {
    isPreparing -> "Saving a copy of project ${slot + 1} first, and looking for the samples…"
    isAsking -> "The FM-1 asks: press SEL on it."
    isToFm1 -> "Putting it on the FM-1 as project ${slot + 1}…"
    isRemoving -> "Project ${slot + 1} is saved here. Taking it off the FM-1…"
    else -> "${if (isMove) "Moving" else "Copying"} project ${slot + 1} here${if (of > 1) ", $number of $of" else ""}…"
}

private const val KEEP_IN = "Keep the FM-1 connected and switched on."
private const val KEEP_ON = "Keep the FM-1 connected."
private const val CANNOT_SEE_SAMPLES =
    "Over Bluetooth the app can't see whether the card has its samples. Where one isn't there, another may sound in its place, or none."

@Composable
private fun PutQuestion(question: ProjectQuestion, palette: SpoolUiPalette, onAnswer: (Boolean) -> Unit) {
    val place = question.slot + 1
    val there = question.replaces
    Question(
        if (there != null) "Replace project $place with \"${question.entry.what.name}\"?" else "Copy \"${question.entry.what.name}\" to place $place?",
        yes = if (there != null) "Replace" else "Copy", palette, onYes = { onAnswer(true) }, onNo = { onAnswer(false) },
    ) {
        if (question.hasChanged) Explained("What is on the FM-1 has changed since you were asked, so please look again.", palette)
        if (there != null) {
            val words = there.inWords().filterNot { "Samples" in it }
            val which = if (words.isEmpty()) "" else " (${words.joinToString()})"
            Explained("What is there now$which is saved here, so you can put it back.", palette)
        }
        if (question.losesChanges) {
            Explained("Changes that weren't saved on the FM-1 are lost. To keep them, cancel and save the open project there first.", palette)
        }
        val missing = question.missingSamples
        if (missing == null) Explained(CANNOT_SEE_SAMPLES, palette) else missing.inWords().forEach { Explained(it, palette) }
        if (question.asksOnFm1) Explained("The FM-1 asks too: press SEL on it then.", palette)
    }
}

/** Which projects of a whole backup come in. */
@Composable
private fun WhichOnes(offer: ProjectOffer, palette: SpoolUiPalette, onBring: (Set<Int>) -> Unit) {
    var wanted by remember(offer) { mutableStateOf(emptySet<Int>()) }
    val all = offer.projects.map { it.slot }.toSet()
    Question(
        "Which projects of \"${offer.name}\"?",
        yes = if (wanted.size > 1) "Add ${wanted.size}" else "Add", palette,
        onYes = { onBring(wanted) }, onNo = { onBring(emptySet()) }, isYesEnabled = wanted.isNotEmpty(),
    ) {
        if (all.size > 1) Choice("All of them", null, wanted == all, palette) { wanted = if (wanted == all) emptySet() else all }
        offer.projects.forEach { project ->
            val isWanted = project.slot in wanted
            Choice("Project ${project.slot + 1}", project.inWords().joinToString(DOT), isWanted, palette) {
                wanted = if (isWanted) wanted - project.slot else wanted + project.slot
            }
        }
    }
}

@Composable
private fun Choice(name: String, more: String?, isWanted: Boolean, palette: SpoolUiPalette, onTap: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(BUTTON_SHAPE)
            .background(palette.panel2)
            .focusRing(source, palette)
            .toggleable(isWanted, source, ripple(), role = Role.Checkbox) { onTap() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            RowTitle(name, palette)
            if (more != null) RowText(more, palette, isPicked = true)
        }
        Box { MenuGlyphIcon(if (isWanted) MenuGlyph.ON else MenuGlyph.OFF, palette.text, pixel = 2.dp) }
    }
}
