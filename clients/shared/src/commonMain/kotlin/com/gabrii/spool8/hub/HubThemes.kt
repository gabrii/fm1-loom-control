package com.gabrii.spool8.hub

import com.gabrii.spool8.mirror.MirrorPicture
import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.Fm1ThemeAccess
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.FmTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The FM-1's themes by way of whichever session there is, as [HubFm1] is for all else. */
internal class HubThemes(private val scope: CoroutineScope) : Fm1ThemeAccess {
    private val _slots = MutableStateFlow(Fm1Themes())
    override val slots: StateFlow<Fm1Themes> = _slots.asStateFlow()
    private val _display = MutableStateFlow<AppTheme?>(null)
    override val display: StateFlow<AppTheme?> = _display.asStateFlow()

    private var access: Fm1ThemeAccess? = null
    private var following: Job? = null
    private var draft: FmTheme? = null

    /** Null once the session has ended. */
    fun follow(access: Fm1ThemeAccess?) {
        following?.cancel()
        this.access = access
        _slots.value = Fm1Themes()
        if (access == null) return
        following = scope.launch {
            launch { access.slots.collect { _slots.value = it } }
            launch { access.display.collect { _display.value = it } }
        }
        draft?.let(access::show)
    }

    override fun look() = access?.look() ?: Unit

    override fun show(draft: FmTheme?) {
        this.draft = draft
        access?.show(draft)
    }

    override suspend fun keep(theme: FmTheme, slot: Int): Boolean = access?.keep(theme, slot) ?: false

    override suspend fun sample(page: Int, theme: FmTheme): MirrorPicture? = access?.sample(page, theme)

    override fun setDisplay(theme: AppTheme?) = access?.setDisplay(theme) ?: Unit
}
