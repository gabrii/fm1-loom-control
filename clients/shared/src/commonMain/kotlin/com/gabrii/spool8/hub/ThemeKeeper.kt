package com.gabrii.spool8.hub

import com.gabrii.spool8.library.FileExchange
import com.gabrii.spool8.mirror.MirrorPicture
import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.Fm1ThemeAccess
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.ThemeCode
import com.gabrii.spool8.theme.ThemeEdit
import com.gabrii.spool8.theme.ThemeFile
import com.gabrii.spool8.theme.ThemeLibrary
import com.gabrii.spool8.theme.ThemeWork
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.theme.ThemesModel
import com.gabrii.spool8.theme.ThemesState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The [ThemesModel] of the app. [scope] outlives the screens, and runs one thing at a time. */
internal class ThemeKeeper(
    private val scope: CoroutineScope,
    private val fm1: Fm1ThemeAccess,
    private val library: ThemeLibrary,
    private val exchange: FileExchange,
) : ThemesModel {
    private val _state = MutableStateFlow(ThemesState())
    override val state: StateFlow<ThemesState> = _state.asStateFlow()
    private val now get() = _state.value
    private var isShown = false
    private var taking: Job? = null

    init {
        scope.launch { fm1.slots.collect { slots -> _state.update { it.copy(fm1 = slots) } } }
        scope.launch { fm1.display.collect { shown -> _state.update { it.copy(inApp = shown?.id) } } }
        scope.launch { library.themes.collect { all -> if (all != null) _state.update { it.copy(here = all) } } }
        // The theme that the app is colored by, when that one was edited here, or removed
        scope.launch {
            combine(library.themes, fm1.display) { all, shown -> all to shown }.collect { (all, shown) ->
                if (all == null || shown == null) return@collect
                val its = all.firstOrNull { it.id == shown.id }
                if (its?.theme != shown.theme) fm1.setDisplay(its)
            }
        }
    }

    override fun setShown(shown: Boolean) {
        isShown = shown
        if (shown) {
            fm1.look()
            scope.launch { trying { library.open() } }
        }
        showDraft()
    }

    private fun showDraft() = fm1.show(now.edit?.draft.takeIf { isShown })

    override fun saveHere(slot: Int) {
        val theme = now.fm1.slots.getOrNull(slot) ?: return
        scope.launch { trying { keepHere(theme) } }
    }

    override fun add(theme: FmTheme) {
        scope.launch { trying { keepHere(theme) } }
    }

    private suspend fun keepHere(theme: FmTheme) {
        val isHere = now.here.any { it.theme == theme }
        val its = library.add(theme)
        tell(if (isHere) "\"${its.theme.name}\" is here already." else "\"${its.theme.name}\" is saved here.", its)
    }

    override fun putOnFm1(id: String, slot: Int) {
        val its = now.here.firstOrNull { it.id == id } ?: return
        val old = now.fm1.slots.getOrNull(slot) ?: return
        if (now.work != null || now.fm1.status != Fm1Themes.Status.READY) return
        if (old == its.theme) return tell("The FM-1 has \"${its.theme.name}\" there already.")
        _state.update { it.copy(work = ThemeWork(its.theme.name, slot), note = null, error = null) }
        scope.launch {
            trying {
                val isOldHere = now.here.any { it.theme == old }
                if (!isOldHere) library.add(old)
                val isThere = fm1.keep(its.theme, slot)
                _state.update { it.copy(work = null) }
                val saved = if (isOldHere) "" else " \"${old.name}\", which was there, is saved here."
                if (isThere) {
                    val isOnScreen = now.fm1.shown == slot
                    tell("\"${its.theme.name}\" is on the FM-1 now." + saved + if (isOnScreen) "" else " $PICK_THERE")
                } else {
                    fm1.look()
                    fail("\"${its.theme.name}\" didn't get to the FM-1.$saved Keep it connected, and try again.")
                }
            }
            _state.update { it.copy(work = null) }
        }
    }

    override fun edit(id: String) {
        val its = now.here.firstOrNull { it.id == id } ?: return
        if (Themes.original(id) == null) open(ThemeEdit(id, copyOf = null, its.theme)) else openCopy(its.theme, its.theme.name)
    }

    override fun editSlot(slot: Int) {
        val theme = now.fm1.slots.getOrNull(slot) ?: return
        val its = now.here.firstOrNull { it.theme == theme }
        if (its != null) edit(its.id) else openCopy(theme, theme.name)
    }

    private fun openCopy(theme: FmTheme, of: String) =
        open(ThemeEdit(id = null, copyOf = of, theme.named(freeName(theme.name, now.here.map { it.theme.name }))))

    private fun open(edit: ThemeEdit) {
        _state.update { it.copy(edit = edit, note = null, error = null) }
        showDraft()
    }

    override fun draft(theme: FmTheme) {
        _state.update { it.copy(edit = it.edit?.copy(draft = theme)) }
        showDraft()
    }

    override fun saveEdit() {
        val edit = now.edit ?: return
        scope.launch {
            trying {
                val isStillHere = now.here.any { it.id == edit.id }
                val its = if (edit.id != null && isStillHere) library.replace(edit.id, edit.draft) else library.add(edit.draft)
                cancelEdit()
                tell("\"${its.theme.name}\" is saved here.", its)
            }
        }
    }

    override fun cancelEdit() {
        _state.update { it.copy(edit = null, error = null) }
        showDraft()
    }

    override fun remove(id: String) {
        scope.launch { trying { library.remove(id) } }
    }

    override fun useInApp(id: String?) {
        val its = now.here.firstOrNull { it.id == id }
        if (id == null || its != null) fm1.setDisplay(its)
    }

    override fun give(id: String) {
        val its = now.here.firstOrNull { it.id == id } ?: return
        scope.launch { trying { exchange.give(ThemeFile.nameOf(its.theme), ThemeFile.write(its.theme)) } }
    }

    override fun take() {
        if (taking?.isActive == true) return
        // (at once: a browser opens its chooser only as an answer to a click)
        taking = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            trying {
                val taken = exchange.take() ?: return@trying
                // (a mail may have its line of text in a file, too)
                val code = if (taken.bytes.size < LONGEST_TEXT) ThemeCode.read(taken.bytes.decodeToString()) else null
                val theme = ThemeFile.read(taken.name, taken.bytes) ?: (code as? ThemeCode.Read.Theme)?.theme
                if (theme != null) keepHere(theme) else fail("There is no theme in this file.")
            }
        }
    }

    override fun dismiss() = _state.update { it.copy(note = null, error = null) }

    override suspend fun sample(page: Int, theme: FmTheme): MirrorPicture? = fm1.sample(page, theme)

    private fun tell(what: String, its: AppTheme? = null) =
        _state.update { it.copy(note = what, error = null, latest = its?.id ?: it.latest) }

    private fun fail(why: String) = _state.update { it.copy(error = why, note = null) }

    private suspend fun trying(work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) { // (the browser's own errors are no Exceptions)
            fail(e.inWords())
        }
    }

    private companion object {
        const val PICK_THERE = "To see it, pick it on the FM-1: Setup, THEME."
        const val LONGEST_TEXT = 1000
    }
}

/** [name] for one more theme: with a number, if there is one of that name among [taken]. */
internal fun freeName(name: String, taken: List<String>): String {
    if (name !in taken) return name
    val stem = name.replace(Regex(" ?\\d+$"), "").ifEmpty { name }
    return generateSequence(2) { it + 1 }
        .map { number -> stem.take(FmTheme.MOST_LETTERS - 1 - "$number".length).trimEnd() + " $number" }
        .first { it !in taken }
}
