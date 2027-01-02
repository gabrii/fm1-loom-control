package com.gabrii.spool8.ui.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import com.gabrii.spool8.projects.listed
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
internal fun ProjectsScreen(model: ProjectsModel, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    DisposableEffect(model) {
        model.setShown(true)
        onDispose { model.setShown(false) }
    }
    var picked by remember { mutableStateOf(Picks()) }
    val picks = picked.among(state.onFm1, state.here)
    var asks by remember { mutableStateOf<EntryQuestion?>(null) }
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
                    OnFm1(state, picks, isNarrow, palette, onPick = { pick(picks.tapPlace(it)) }, model::look, Modifier.weight(1f))
                    Arrows(
                        state, picks, isNarrow, palette,
                        onSave = { slots ->
                            slots.sorted().forEach(model::saveHere)
                            picked = Picks()
                        },
                        onPut = { id, slot ->
                            model.putOnFm1(id, slot)
                            picked = Picks()
                        },
                    )
                    Here(state, picks, isNarrow, palette, onPick = { pick(picks.tapHere(it)) }, model::take, Modifier.weight(1f))
                }
                Foot(state, picks, isNarrow, palette, model, onAsk = { asks = it })
            }
            state.question?.let { PutQuestion(it, palette, model::answer) }
            state.offer?.let { WhichOnes(it, palette, model::bring) }
            asks?.let { EntryQuestionOver(it, palette, model::rename, model::remove) { asks = null } }
        }
    }
}

@Composable
private fun OnFm1(
    state: ProjectsState,
    picks: Picks,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    onPick: (Int) -> Unit,
    onLook: () -> Unit,
    modifier: Modifier,
) {
    val slots = state.onFm1
    Side("FM-1", palette, modifier) {
        if (slots == null) {
            item {
                Saying(state.fm1Says ?: "Looking for its projects…", palette, Modifier.padding(vertical = 6.dp), isUrgent = false)
            }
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
            item { Saying("No projects are saved here yet.", palette, Modifier.padding(vertical = 6.dp), isQuiet = true) }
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
private fun Side(name: String, palette: SpoolUiPalette, modifier: Modifier, content: LazyListScope.() -> Unit) {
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
private fun Arrows(
    state: ProjectsState,
    picks: Picks,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    onSave: (Set<Int>) -> Unit,
    onPut: (id: String, slot: Int) -> Unit,
) {
    val isFree = state.work == null && !state.isLooking
    val filled = state.onFm1.orEmpty().filter { it.slot in picks.places && it.project != null }.map { it.slot }.toSet()
    val entry = state.here.firstOrNull { it.id == picks.here }
    val place = picks.places.singleOrNull()
    val canPut = isFree && entry != null && place != null
    val canSave = isFree && filled.isNotEmpty() && filled.size == picks.places.size
    Column(
        Modifier.fillMaxHeight().width(if (isNarrow) 48.dp else 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Arrow(
            "Save here", isToFm1 = false, isMain = canSave && !canPut, canSave, isNarrow, palette,
            says = when (filled.size) {
                0 -> "Save here"
                1 -> "Save project ${filled.single() + 1} here"
                else -> "Save projects ${listed(filled.sorted().map { "${it + 1}" }, most = 16)} here"
            },
        ) { onSave(filled) }
        Arrow(
            "Put on FM-1", isToFm1 = true, isMain = canPut, canPut, isNarrow, palette,
            says = if (entry == null || place == null) "Put on the FM-1" else "Put \"${entry.what.name}\" on the FM-1 as project ${place + 1}",
        ) { if (entry != null && place != null) onPut(entry.id, place) }
    }
}

@Composable
private fun Arrow(
    label: String,
    isToFm1: Boolean,
    isMain: Boolean,
    enabled: Boolean,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    says: String,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val ink = if (!enabled) palette.faint else if (isMain) palette.bg else palette.text
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(BUTTON_SHAPE)
            .background(if (isMain) palette.text else if (enabled) palette.panel2 else palette.panel)
            .focusRing(source, palette, if (isMain) palette.bg else palette.text, BUTTON_SHAPE)
            .clickable(source, ripple(), enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = says }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MenuGlyphIcon(MenuGlyph.OPENS, ink, if (isToFm1) Modifier.scale(-1f, 1f) else Modifier, pixel = 2.dp)
        if (!isNarrow) {
            Text(
                label, Modifier.clearAndSetSemantics {}, color = ink, fontSize = 14.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** What goes on, what there is to know of it, or what can be done with what is picked. */
@Composable
private fun Foot(
    state: ProjectsState,
    picks: Picks,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    model: ProjectsModel,
    onAsk: (EntryQuestion) -> Unit,
) {
    val said = state.error ?: state.note
    val work = state.work
    when {
        work != null -> Working(work.inWords(), work.progress, if (work.isToFm1 && !work.isPreparing) KEEP_IN else KEEP_ON, palette)
        said != null -> Said(
            said, isError = state.error != null, palette, model::dismiss, isNarrow = isNarrow,
            onAgain = if (state.canTryAgain) model::tryAgain else null,
        )
        else -> {
            val entry = state.here.firstOrNull { it.id == picks.here }
            val hint: @Composable (Modifier) -> Unit = { Saying(hint(state, picks, entry), palette, it, isQuiet = true) }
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
    of > 1 -> "Saving project ${slot + 1} here, $number of $of…"
    else -> "Saving project ${slot + 1} here…"
}

private const val KEEP_IN = "Keep the FM-1 connected and switched on."
private const val KEEP_ON = "Keep the FM-1 connected."
private const val CANNOT_SEE_SAMPLES =
    "Over Bluetooth the app can't see whether the card has its samples. Where one isn't there, another may sound in its place, or none."

private fun hint(state: ProjectsState, picks: Picks, entry: LibraryEntry?): String {
    val place = picks.places.singleOrNull()
    val there = state.onFm1?.firstOrNull { it.slot == place }?.project
    return when {
        entry != null && state.onFm1 == null -> "To put it on the FM-1, connect one."
        entry != null && place == null -> "Now pick its place on the FM-1."
        entry != null && there == null -> "It goes to place ${place!! + 1}, which is empty."
        entry != null && state.here.copyOf(there!!) != null -> "It replaces project ${place!! + 1}, which is saved here."
        entry != null -> "It replaces project ${place!! + 1}, which is saved here first."
        picks.places.size > 1 && state.onFm1.orEmpty().any { it.slot in picks.places && it.project == null } -> "One of them is empty: pick only projects to save them here."
        picks.places.size > 1 -> "${picks.places.size} projects to save here."
        place != null && there == null -> "Place ${place + 1} is empty. Pick a project to put there."
        place != null && state.here.isEmpty() -> "Save it here with the arrow."
        place != null -> "Save it here, or pick a project to put in its place."
        state.onFm1 != null -> "Pick a project to copy it to the other side."
        state.here.isNotEmpty() -> "Pick a project to download, rename or delete it."
        else -> "A project that you download from here can be added again with \"Add a file\"."
    }
}

@Composable
private fun PutQuestion(question: ProjectQuestion, palette: SpoolUiPalette, onAnswer: (Boolean) -> Unit) {
    val place = question.slot + 1
    val there = question.replaces
    Question(
        if (there != null) "Replace project $place with \"${question.entry.what.name}\"?" else "Put \"${question.entry.what.name}\" in place $place?",
        yes = if (there != null) "Replace" else "Put it there", palette, onYes = { onAnswer(true) }, onNo = { onAnswer(false) },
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
