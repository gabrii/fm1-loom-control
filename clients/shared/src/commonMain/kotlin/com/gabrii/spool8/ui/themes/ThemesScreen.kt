package com.gabrii.spool8.ui.themes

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.theme.ThemesModel
import com.gabrii.spool8.theme.ThemesState
import com.gabrii.spool8.ui.SpoolUiPalette
import com.gabrii.spool8.ui.library.AtOwnSize
import com.gabrii.spool8.ui.library.ButtonLook
import com.gabrii.spool8.ui.library.Explained
import com.gabrii.spool8.ui.library.PageButton
import com.gabrii.spool8.ui.library.Question
import com.gabrii.spool8.ui.library.RowText
import com.gabrii.spool8.ui.library.RowTitle
import com.gabrii.spool8.ui.library.Said
import com.gabrii.spool8.ui.library.Saying
import com.gabrii.spool8.ui.library.behindQuestion
import com.gabrii.spool8.ui.library.focusRing
import com.gabrii.spool8.ui.library.pageRow
import com.gabrii.spool8.ui.library.watchesKeyboard
import com.gabrii.spool8.ui.platformWords
import com.gabrii.spool8.ui.projects.GLYPH
import com.gabrii.spool8.ui.projects.LABEL
import com.gabrii.spool8.ui.projects.Side
import com.gabrii.spool8.ui.projects.Way
import com.gabrii.spool8.ui.projects.WayGlyph

/** What the page itself asks, before its model is told. */
private sealed interface Asks {
    data object ToAdd : Asks
    class ToShare(val its: AppTheme) : Asks
    class ToDelete(val its: AppTheme) : Asks
}

/**
 * The FM-1's three themes on the left and this device's on the right, with the two ways between them, and the editor in the place
 * of both while it's open.
 */
@Composable
internal fun ThemesScreen(model: ThemesModel, palette: SpoolUiPalette, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    DisposableEffect(model) {
        model.setShown(true)
        onDispose { model.setShown(false) }
    }
    var slot by remember { mutableStateOf<Int?>(null) }
    var id by remember { mutableStateOf<String?>(null) }
    var asks by remember { mutableStateOf<Asks?>(null) }
    // (what came here last is what the person goes on with)
    LaunchedEffect(state.latest) { state.latest?.let { id = it } }

    AtOwnSize {
        BoxWithConstraints(modifier.fillMaxSize().watchesKeyboard()) {
            val isNarrow = maxWidth < 560.dp
            val isFootNarrow = maxWidth < 680.dp
            val edit = state.edit
            if (edit != null) {
                ThemeEditor(edit, state, model, palette)
                return@BoxWithConstraints
            }
            val themes = state.fm1.slots
            val picks = ThemePicks(state, slot?.takeIf { it in themes.indices }, state.here.firstOrNull { it.id == id })
            fun pick(nowSlot: Int?, nowId: String?) {
                slot = nowSlot
                id = nowId
                model.dismiss() // (what can be done with it is shown where something was said)
            }
            Column(Modifier.fillMaxSize().behindQuestion(asks != null), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(if (isNarrow) 6.dp else 12.dp)) {
                    Side("FM-1", palette, Modifier.weight(1f)) {
                        if (themes.isEmpty()) item { Saying(state.fm1.whyEmpty(), palette, Modifier.padding(vertical = 6.dp)) }
                        itemsIndexed(themes, key = { i, _ -> i }) { i, theme ->
                            ThemeRow(theme, state.aboutSlot(i), state.spokenSlot(i), isPicked = i == picks.slot, palette) {
                                pick(if (i == picks.slot) null else i, id)
                            }
                        }
                        if (state.fm1.status == Fm1Themes.Status.OLD_FIRMWARE) {
                            item { RowText("To change them, update the FM-1's firmware.", palette, Modifier.padding(vertical = 4.dp), maxLines = 6) }
                        }
                    }
                    if (picks.hasWays) {
                        ThemeWays(
                            picks, isNarrow, palette,
                            onSave = { model.saveHere(picks.slot!!) },
                            onPut = { model.putOnFm1(picks.its!!.id, picks.slot!!) },
                        )
                    }
                    Side(platformWords.here.replaceFirstChar { it.uppercase() }, palette, Modifier.weight(1f)) {
                        item {
                            PageButton("Add a theme", palette, { model.dismiss(); asks = Asks.ToAdd }, Modifier.fillMaxWidth(), enabled = state.work == null)
                        }
                        items(state.here, key = { it.id }) { its ->
                            ThemeRow(its.theme, state.aboutHere(its), state.spokenHere(its), its.id == picks.its?.id, palette) {
                                pick(slot, its.id.takeIf { it != id })
                            }
                        }
                    }
                }
                Foot(state, picks, isFootNarrow, palette, model, onAsk = { asks = it })
            }
            when (val now = asks) {
                null -> Unit
                Asks.ToAdd -> AddTheme(palette, onAdd = { asks = null; model.add(it) }, onFile = { asks = null; model.take() }, onNo = { asks = null })
                is Asks.ToShare -> ShareTheme(now.its.theme, palette, onFile = { model.give(now.its.id) }, onDone = { asks = null })
                is Asks.ToDelete -> Question(
                    "Delete \"${now.its.theme.name}\"?", "Delete", palette, look = ButtonLook.DELETES, no = "Keep it",
                    onYes = { asks = null; model.remove(now.its.id) }, onNo = { asks = null },
                ) {
                    val isOnFm1 = state.fm1.slots.any { it == now.its.theme }
                    Explained(if (isOnFm1) "It stays on the FM-1, and is gone here." else "It's gone for good then.", palette)
                }
            }
        }
    }
}

private fun Fm1Themes.whyEmpty(): String = when (status) {
    Fm1Themes.Status.NO_FM1 -> "Connect the FM-1 to see its three themes. You can make new ones without it."
    else -> "Looking at its themes…"
}

@Composable
private fun ThemeRow(theme: FmTheme, about: String?, spoken: String, isPicked: Boolean, palette: SpoolUiPalette, onPick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Column(
        Modifier
            .pageRow(isPicked, palette)
            .focusRing(source, palette)
            .selectable(isPicked, source, ripple(), role = Role.RadioButton, onClick = onPick)
            .semantics { contentDescription = spoken }
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .clearAndSetSemantics {},
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        RowTitle(theme.name, palette, isPicked = isPicked)
        ThemeStrip(theme, palette)
        if (about != null) RowText(about, palette, isPicked = isPicked, maxLines = 2)
    }
}

/** The two ways between the sides. The one that the picks are for stands out. */
@Composable
private fun ThemeWays(picks: ThemePicks, isNarrow: Boolean, palette: SpoolUiPalette, onSave: () -> Unit, onPut: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxHeight().width(if (isNarrow) 56.dp else 88.dp), contentAlignment = Alignment.Center) {
        // (with large text on a low screen there is room for the symbols alone, which say it too)
        val label = with(LocalDensity.current) { LABEL.toDp() }
        val isLow = maxHeight < (GLYPH + label + 14.dp).coerceAtLeast(48.dp) * 2 + 20.dp
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Way("Copy", WayGlyph.COPY, toLeft = false, picks.canSave, isMain = !picks.canPut, isLow, palette, picks.saveSays, onSave)
            Way("Replace", WayGlyph.REPLACE, toLeft = true, picks.canPut, isMain = true, isLow, palette, picks.putSays, onPut)
        }
    }
}

/** What goes on, what there is to know of it, or what can be done with what is picked. */
@Composable
private fun Foot(
    state: ThemesState,
    picks: ThemePicks,
    isNarrow: Boolean,
    palette: SpoolUiPalette,
    model: ThemesModel,
    onAsk: (Asks) -> Unit,
) {
    val said = state.error ?: state.note
    val work = state.work
    when {
        work != null -> Saying("Putting \"${work.name}\" on the FM-1… Keep it connected.", palette, Modifier.heightIn(min = 48.dp))
        said != null -> Said(said, isError = state.error != null, palette, model::dismiss, isNarrow = isNarrow)
        else -> {
            val its = picks.its
            val slot = picks.slot
            val isOriginal = its != null && Themes.original(its.id) != null
            val hint: @Composable (Modifier) -> Unit = { Saying(picks.hint, palette, it, isQuiet = true) }
            val buttons: @Composable (Modifier) -> Unit = { modifier ->
                Row(modifier, Arrangement.spacedBy(8.dp)) {
                    val share = if (isNarrow) Modifier.weight(1f) else Modifier
                    if (its != null) {
                        PageButton(if (isOriginal) "Edit a copy" else "Edit", palette, { model.edit(its.id) }, share)
                        PageButton("Share", palette, { onAsk(Asks.ToShare(its)) }, share)
                        if (!isOriginal) PageButton("Delete", palette, { onAsk(Asks.ToDelete(its)) }, share)
                    } else if (slot != null) {
                        PageButton("Edit a copy", palette, { model.editSlot(slot) }, share)
                    }
                }
            }
            val inApp: @Composable (Modifier) -> Unit = { modifier ->
                picks.forApp?.let { PageButton("Use in this app", palette, { model.useInApp(it.id) }, modifier) }
                if (picks.canFollow) PageButton("Follow the FM-1", palette, { model.useInApp(null) }, modifier)
            }
            if (isNarrow) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    hint(Modifier.fillMaxWidth())
                    inApp(Modifier.fillMaxWidth())
                    if (its != null || slot != null) buttons(Modifier.fillMaxWidth())
                }
            } else {
                // (as high with the buttons as without: the lists don't jump as something is picked)
                Row(Modifier.heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    hint(Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        inApp(Modifier)
                        if (its != null || slot != null) buttons(Modifier)
                    }
                }
            }
        }
    }
}
