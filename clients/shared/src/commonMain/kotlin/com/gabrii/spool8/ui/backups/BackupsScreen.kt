package com.gabrii.spool8.ui.backups

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.gabrii.spool8.backup.whyNotRestored
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.mirror.MirrorEdition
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

/** "Back up now", and the backups there are: what can be done with one is in its row, once it's tapped. */
@Composable
internal fun BackupsScreen(model: BackupsModel, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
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
                    Top(state, palette, model)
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
    val unfinished = state.unfinished
    if (said != null) Said(said, isError = state.error != null, palette, model::dismiss)
    when {
        work != null -> Working(work.inWords(), work.progress, work.meanwhile(), palette)

        unfinished != null -> Unfinished(unfinished, palette, { model.restore(unfinished.entry.id) }, model::dismiss.takeIf { said == null })

        else -> {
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
    entry?.what?.kind == EntryKind.FULL_BACKUP -> "It takes a minute or more. Keep the app open and the cable in."
    isRestore -> "Keep the cable in and the FM-1 switched on."
    else -> "Keep the cable in."
}

/** A full backup that the FM-1 has only a part of. */
@Composable
private fun Unfinished(unfinished: UnfinishedRestore, palette: SpoolUiPalette, onGoOn: () -> Unit, onClose: (() -> Unit)?) {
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
        RowTitle("Your FM-1 waits for the rest of its backup", palette, isPicked = true)
        val name = unfinished.entry.what.name
        when {
            unfinished.isOver -> {
                RowText("The FM-1 that is connected works. If it's the one \"$name\" went to, there is nothing left to do.", palette, isPicked = true)
                if (onClose != null) PageButton("Close", palette, onClose, Modifier.fillMaxWidth())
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
                val whyNot = if (state.unfinished?.entry?.id == entry.id) null else state.whyNotRestored(entry)
                if (whyNot == null) {
                    PageButton("Restore", palette, { model.restore(entry.id) }, Modifier.fillMaxWidth(), enabled = isFree)
                } else {
                    Saying(whyNot, palette)
                    if (isFull && state.needsBootloader) {
                        val links = LocalUriHandler.current
                        PageButton("Open M-Flasher", palette, { links.openUri(M_FLASHER) }, Modifier.fillMaxWidth())
                    }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    PageButton("Download", palette, { model.give(entry.id) }, Modifier.weight(1f))
                    PageButton("Rename", palette, { onAsk(EntryQuestion.Rename(entry)) }, Modifier.weight(1f))
                    PageButton("Delete", palette, { onAsk(EntryQuestion.Delete(entry)) }, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun RestoreQuestion(entry: LibraryEntry, state: BackupsState, palette: SpoolUiPalette, onAnswer: (Boolean) -> Unit) {
    val name = entry.what.name
    if (entry.what.kind == EntryKind.FULL_BACKUP) {
        Question(
            "Replace everything on the FM-1 with \"$name\"?", yes = "Replace everything", palette,
            onYes = { onAnswer(true) }, onNo = { onAnswer(false) },
        ) {
            Explained("Everything on it now is gone then, its firmware too. What you want to keep, back up first.", palette)
            Explained("It takes a minute or more. Keep the app open and the cable in.", palette)
            Explained("If it's cut off, the FM-1 doesn't start until it has the rest: the app can go on with it at any time.", palette)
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
