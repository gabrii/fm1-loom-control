package com.gabrii.spool8.ui.backups

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.gabrii.spool8.backup.BackupWork
import com.gabrii.spool8.backup.BackupsModel
import com.gabrii.spool8.backup.BackupsState
import com.gabrii.spool8.backup.UnfinishedRestore
import com.gabrii.spool8.backup.whyNotRemoved
import com.gabrii.spool8.backup.whyNotRestored
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.ui.BackHandler
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.library.AtOwnSize
import com.gabrii.spool8.ui.library.ButtonLook
import com.gabrii.spool8.ui.library.DOT
import com.gabrii.spool8.ui.library.EntryQuestion
import com.gabrii.spool8.ui.library.EntryQuestionOver
import com.gabrii.spool8.ui.library.Explained
import com.gabrii.spool8.ui.library.PageButton
import com.gabrii.spool8.ui.library.Question
import com.gabrii.spool8.ui.library.ROW_SHAPE
import com.gabrii.spool8.ui.library.RowText
import com.gabrii.spool8.ui.library.RowTitle
import com.gabrii.spool8.ui.library.Said
import com.gabrii.spool8.ui.library.Saying
import com.gabrii.spool8.ui.library.Warning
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
import com.gabrii.spool8.ui.scrollBar
import com.gabrii.spool8.update.InstallNeed
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** A full backup goes back now: until all of it is there, nothing may lead away from its page. */
@Composable
internal fun BackupsModel.mustStay(): Boolean {
    val it by remember(this) { state.map { it.work?.mustNotStop == true }.distinctUntilChanged() }.collectAsState(false)
    return it
}

/** "Back up now", and the backups there are: what can be done with one is in its row, once it's tapped. */
@Composable
internal fun BackupsScreen(model: BackupsModel, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    state.work?.takeIf { it.mustNotStop }?.let {
        PuttingBackFully(it, palette, modifier)
        return
    }
    var picked by remember { mutableStateOf<String?>(null) }
    var asks by remember { mutableStateOf<EntryQuestion?>(null) }
    AtOwnSize {
        BoxWithConstraints(modifier.fillMaxSize().watchesKeyboard()) {
            val isAsked = asks != null || state.question != null
            val list: @Composable (Modifier) -> Unit = { place ->
                Backups(state, picked, palette, model, onPick = { picked = if (picked == it) null else it }, onAsk = { asks = it }, place)
            }
            if (maxWidth < 560.dp) {
                Column(Modifier.fillMaxSize().behindQuestion(isAsked), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // (one that waits for each of several FM-1s is higher than the page)
                    Column(
                        Modifier.heightIn(max = this@BoxWithConstraints.maxHeight * 0.7f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) { Top(state, palette, model) }
                    list(Modifier.fillMaxWidth().weight(1f))
                }
            } else {
                Row(Modifier.fillMaxSize().behindQuestion(isAsked), Arrangement.spacedBy(16.dp)) {
                    Column(
                        Modifier.weight(0.42f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) { Top(state, palette, model) }
                    list(Modifier.fillMaxHeight().weight(0.58f))
                }
            }
            state.question?.let { RestoreQuestion(it, state, palette, model::answer) }
            asks?.let { EntryQuestionOver(it, palette, model::rename, model::remove) { asks = null } }
        }
    }
}

@Composable
private fun Top(state: BackupsState, palette: SpoolUiPalette, model: BackupsModel) {
    val work = state.work
    val said = state.error ?: state.note
    if (said != null) Said(said, isError = state.error != null, palette, model::dismiss)
    if (work != null) {
        Working(work.inWords(), work.progress, work.meanwhile(), palette)
    } else {
        val who = if (state.unfinished.size > 1) "An FM-1" else "Your FM-1"
        state.unfinished.forEach { Unfinished(it, who, palette, { model.restore(it.entry.id) }, { model.forget(it.entry.id) }) }
        // (also while another FM-1 waits, for one that works)
        if (state.unfinished.isEmpty() || state.cannotSave == null) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                PageButton("Back up now", palette, model::save, Modifier.weight(1f), ButtonLook.MAIN, enabled = state.cannotSave == null)
                PageButton("Add a file", palette, model::take, Modifier.weight(1f))
            }
            state.cannotSave?.let { Saying(it, palette) }
        }
    }
    RowText(platformWords.keptHere, palette, maxLines = 4)
}

private fun BackupWork.inWords(): String {
    val name = entry?.what?.name
    return when {
        isLooking -> "Looking at \"$name\" and the FM-1…"
        isAsking -> "The FM-1 asks: press SEL on it."
        isRestore -> "Putting \"$name\" back…"
        else -> "Saving everything on the FM-1…"
    }
}

private fun BackupWork.meanwhile(): String = when {
    isLooking -> "Nothing changes on the FM-1 yet."
    isRestore -> "Keep the cable in and the FM-1 switched on."
    else -> "Keep the FM-1 connected."
}

/** All that there is while it goes on: nothing to tap, and no way back. */
@Composable
private fun PuttingBackFully(work: BackupWork, palette: SpoolUiPalette, modifier: Modifier) {
    BackHandler {}
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AtOwnSize {
        val scroll = rememberScrollState()
        Column(
            modifier
                .fillMaxSize()
                .focusProperties { onExit = { cancelFocusChange() } } // (nor does the keyboard get to what is behind the page)
                .focusGroup()
                .scrollBar(scroll, palette, outside = 8.dp)
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 620.dp).focusRequester(focus).focusable(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Working(work.inWords(), work.progress, null, palette)
                Warning(platformWords.stay, MUST_NOT, palette, isNow = true)
                Explained("$HOW_LONG $IF_CUT_OFF", palette)
            }
        }
    }
}

private val MUST_NOT = "${platformWords.howToLeave} Don't unplug the cable or switch the FM-1 off."
private const val CUT_OFF_INSTALL = "It was saved before an install that was cut off. Delete it only if that FM-1 works again."
private const val HOW_LONG = "It takes a minute or more."
private const val IF_CUT_OFF = "If it's cut off, the FM-1 doesn't start until it has the rest: the app can go on with it at any time."

/** A full backup that an FM-1 has only a part of. */
@Composable
private fun Unfinished(unfinished: UnfinishedRestore, who: String, palette: SpoolUiPalette, onGoOn: () -> Unit, onClose: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(ROW_SHAPE)
            .background(palette.panel)
            .border(2.dp, palette.warn, ROW_SHAPE)
            .padding(12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RowTitle("$who waits for the rest of its backup", palette, isPicked = true)
        val name = unfinished.entry.what.name
        when {
            unfinished.isOver -> {
                RowText("The FM-1 that is connected works. If it's the one \"$name\" went to, there is nothing left to do.", palette, isPicked = true)
                PageButton("Close", palette, onClose, Modifier.fillMaxWidth())
            }

            unfinished.canGoOn -> {
                RowText("Putting back \"$name\" was cut off. The FM-1 starts again once it has all of it.", palette, isPicked = true)
                PageButton("Go on", palette, onGoOn, Modifier.fillMaxWidth(), ButtonLook.MAIN)
            }

            else -> {
                RowText("Connect it with the USB cable and switch it on: it says FM-1 Update on its own. Then go on with \"$name\" here.", palette, isPicked = true)
                PageButton("Go on", palette, onGoOn, Modifier.fillMaxWidth(), enabled = false)
            }
        }
    }
}

@Composable
private fun Backups(
    state: BackupsState,
    picked: String?,
    palette: SpoolUiPalette,
    model: BackupsModel,
    onPick: (String) -> Unit,
    onAsk: (EntryQuestion) -> Unit,
    modifier: Modifier,
) {
    val list = rememberLazyListState()
    LazyColumn(modifier.scrollBar(list, palette, outside = 8.dp), list, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.entries.isEmpty()) {
            item { Saying("No backups yet. A backup has all your projects, presets, kits and samples.", palette, isQuiet = true) }
        }
        items(state.entries, key = { it.id }) { entry ->
            Backup(entry, entry.id == picked, state, palette, model, { onPick(entry.id) }, onAsk)
        }
    }
}

@Composable
private fun Backup(
    entry: LibraryEntry,
    isPicked: Boolean,
    state: BackupsState,
    palette: SpoolUiPalette,
    model: BackupsModel,
    onPick: () -> Unit,
    onAsk: (EntryQuestion) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val what = entry.what
    val isFull = what.kind == EntryKind.FULL_BACKUP
    Column(Modifier.pageRow(isPicked, palette)) {
        Column(
            Modifier
                .fillMaxWidth()
                .focusRing(source, palette)
                .selectable(isPicked, source, ripple(), role = Role.Button, onClick = onPick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            RowTitle(what.name, palette, isPicked = isPicked)
            val from = listOfNotNull(if (isFull) "Full backup" else null, what.madeWith).joinToString(DOT)
            RowText(listOf(from, entry.savedOn, sizeInWords(entry.size)).filter { it.isNotEmpty() }.joinToString(DOT), palette, isPicked = isPicked)
            what.savedBefore?.let { RowText("Saved before $it", palette, isPicked = isPicked) }
            if (isPicked) {
                if (isFull) RowText("Everything on the FM-1, its firmware too.", palette, isPicked = true)
                if (what.contents.isNotEmpty() && !isFull) RowText(what.contents.joinToString(DOT), palette, isPicked = true)
            }
        }
        if (isPicked) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp, top = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val isFree = state.work == null
                val whyNot = if (state.unfinished.any { it.entry.id == entry.id }) null else state.whyNotRestored(entry)
                if (whyNot == null) {
                    PageButton("Restore", palette, { model.restore(entry.id) }, Modifier.fillMaxWidth(), enabled = isFree)
                } else {
                    Saying(whyNot, palette)
                    if (isFull && state.needsBootloader) {
                        val links = LocalUriHandler.current
                        PageButton("Open M-Flasher", palette, { links.openUri(M_FLASHER) }, Modifier.fillMaxWidth())
                    }
                }
                val whyKept = state.whyNotRemoved(entry.id)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    PageButton("Download", palette, { model.give(entry.id) }, Modifier.weight(1f))
                    PageButton("Rename", palette, { onAsk(EntryQuestion.Rename(entry)) }, Modifier.weight(1f))
                    val warning = CUT_OFF_INSTALL.takeIf { state.installNeeds[entry.id] == InstallNeed.MAY_BE_OVER }
                    PageButton("Delete", palette, { onAsk(EntryQuestion.Delete(entry, warning)) }, Modifier.weight(1f), enabled = whyKept == null)
                }
                if (whyKept != null) RowText(whyKept, palette, isPicked = true)
            }
        }
    }
}

@Composable
private fun RestoreQuestion(entry: LibraryEntry, state: BackupsState, palette: SpoolUiPalette, onAnswer: (Boolean) -> Unit) {
    val name = entry.what.name
    if (entry.what.kind == EntryKind.FULL_BACKUP) {
        Question(
            "Replace everything on the FM-1?", yes = "Replace all", palette,
            onYes = { onAnswer(true) }, onNo = { onAnswer(false) },
        ) {
            Warning(platformWords.stay, MUST_NOT, palette)
            Explained("\"$name\" takes the place of all that is on it, its firmware too. What you want to keep, back up first.", palette)
            Explained("$HOW_LONG $IF_CUT_OFF", palette)
            state.questionNotes.forEach { Explained(it, palette, isQuiet = true) }
        }
    } else {
        Question("Put \"$name\" back on the FM-1?", yes = "Restore", palette, onYes = { onAnswer(true) }, onNo = { onAnswer(false) }) {
            Explained("It replaces your projects, presets, kits and samples on the FM-1. What you want to keep, back up first.", palette)
            if (entry.what.edition == MirrorEdition.SD_CARD && state.fm1.firmware?.edition == MirrorEdition.STANDARD) {
                Explained(
                    "It was made with the SD edition, whose samples are files on the card, so they aren't in it. Tracks that play " +
                        "them will play what this FM-1 has.",
                    palette,
                )
            }
            state.questionNotes.forEach { Explained(it, palette, isQuiet = true) }
            Explained("The FM-1 asks too: press SEL on it then.", palette)
        }
    }
}

private const val M_FLASHER = "https://jvitkauskas.github.io/m-apps/flasher/web/"
