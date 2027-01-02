package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.BackupWork
import com.gabrii.spool8.backup.BackupsModel
import com.gabrii.spool8.backup.BackupsState
import com.gabrii.spool8.library.FileExchange
import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.mirror.MirrorPicture
import com.gabrii.spool8.net.Fetcher
import com.gabrii.spool8.projects.CopyWork
import com.gabrii.spool8.projects.ProjectsModel
import com.gabrii.spool8.projects.ProjectsState
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.ThemesModel
import com.gabrii.spool8.theme.ThemesState
import com.gabrii.spool8.update.UpdateModel
import com.gabrii.spool8.update.UpdateState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** What the app does with an FM-1 besides playing on it. Its screens are there when the platform gives the app one. */
class SpoolHub(
    val update: UpdateModel,
    val projects: ProjectsModel = NoProjects,
    val backups: BackupsModel = NoBackups,
    val themes: ThemesModel = NoThemes,
) {
    /** What the FM-1 asks on its own screen and waits for, up to a minute ([whatItAsks]). Nothing else gets an answer from it then. */
    val asks: Flow<String?> = combine(projects.state, backups.state) { projects, backups -> whatItAsks(projects.work, backups.work) }
        .distinctUntilChanged()

    companion object {
        /** The screens with nothing behind them. */
        fun empty() = SpoolHub(NoUpdate)
    }
}

/** For the pages that wait for it meanwhile: null when the FM-1 asks nothing. */
internal fun whatItAsks(projects: CopyWork?, backups: BackupWork?): String? {
    val what = when {
        backups?.isAsking == true -> "to put ${backups.entry?.let { "\"${it.what.name}\"" } ?: "a backup"} back"
        projects?.isAsking == true -> "to replace project ${projects.slot + 1}"
        else -> return null
    }
    return "The FM-1 asks whether $what. Press SEL on it for yes, or HOME for no."
}

/** What the platform has for a [SpoolHub]. */
class HubPlatform(
    val fetcher: Fetcher,
    val files: FileStore,
    val exchange: FileExchange,
    /** Milliseconds since 1970. */
    val now: () -> Long,
)

private object NoUpdate : UpdateModel {
    override val state = MutableStateFlow(UpdateState())
    override fun check() = Unit
    override fun install(edition: MirrorEdition) = Unit
    override fun answer(yes: Boolean) = Unit
    override fun saveCopy(id: String) = Unit
    override fun cancel() = Unit
    override fun later() = Unit
    override fun dismiss() = Unit
}

private object NoProjects : ProjectsModel {
    override val state = MutableStateFlow(ProjectsState())
    override fun setShown(shown: Boolean) = Unit
    override fun look() = Unit
    override fun saveHere(slot: Int) = Unit
    override fun moveHere(slot: Int) = Unit
    override fun putOnFm1(id: String, slot: Int) = Unit
    override fun answer(yes: Boolean) = Unit
    override fun rename(id: String, name: String) = Unit
    override fun remove(id: String) = Unit
    override fun give(id: String) = Unit
    override fun take() = Unit
    override fun bring(slots: Set<Int>) = Unit
    override fun tryAgain() = Unit
    override fun dismiss() = Unit
}

private object NoBackups : BackupsModel {
    override val state = MutableStateFlow(BackupsState())
    override fun save() = Unit
    override fun restore(id: String) = Unit
    override fun answer(yes: Boolean) = Unit
    override fun forget(id: String) = Unit
    override fun rename(id: String, name: String) = Unit
    override fun remove(id: String) = Unit
    override fun give(id: String) = Unit
    override fun take() = Unit
    override fun dismiss() = Unit
}

private object NoThemes : ThemesModel {
    override val state = MutableStateFlow(ThemesState())
    override fun setShown(shown: Boolean) = Unit
    override fun saveHere(slot: Int) = Unit
    override fun putOnFm1(id: String, slot: Int) = Unit
    override fun edit(id: String) = Unit
    override fun editSlot(slot: Int) = Unit
    override fun draft(theme: FmTheme) = Unit
    override fun saveEdit() = Unit
    override fun cancelEdit() = Unit
    override fun remove(id: String) = Unit
    override fun useInApp(id: String?) = Unit
    override fun add(theme: FmTheme) = Unit
    override fun give(id: String) = Unit
    override fun take() = Unit
    override fun dismiss() = Unit
    override suspend fun sample(page: Int, theme: FmTheme): MirrorPicture? = null
}
