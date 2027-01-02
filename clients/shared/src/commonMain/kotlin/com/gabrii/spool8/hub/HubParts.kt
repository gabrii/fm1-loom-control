package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.BackupKeeper
import com.gabrii.spool8.backup.BackupsModel
import com.gabrii.spool8.backup.BackupsState
import com.gabrii.spool8.backup.Fm1Backup
import com.gabrii.spool8.backup.Fm1FullRestore
import com.gabrii.spool8.backup.FullRestoreLook
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.card.Fm1CardFiles
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.projects.LinkBackup
import com.gabrii.spool8.projects.LinkProjects
import com.gabrii.spool8.projects.ProjTalk
import com.gabrii.spool8.projects.ProjectMover
import com.gabrii.spool8.projects.ProjectsLink
import com.gabrii.spool8.projects.UsbProjects
import com.gabrii.spool8.samples.Fm1SampleBank
import com.gabrii.spool8.session.SpoolSession
import com.gabrii.spool8.theme.ThemeLibrary
import com.gabrii.spool8.update.FactorySounds
import com.gabrii.spool8.update.InstallTools
import com.gabrii.spool8.update.ReleaseFeed
import com.gabrii.spool8.update.Updater
import com.gabrii.spool8.update.fullbackup.FullCopy
import com.gabrii.spool8.update.fullbackup.fullBackupOf
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The [SpoolHub] of the app, and what its pages work with: one of each for as long as the app runs, whichever session has the FM-1
 * ([onSession]). The platform's main makes it as it starts, and waits for nothing of it.
 */
class HubParts internal constructor(
    private val platform: HubPlatform,
    /** On the screen's thread. */
    scope: CoroutineScope,
    private val feed: ReleaseFeed,
    library: FileLibrary,
    backupOver: (Fm1Backup) -> Fm1Backup,
    /** For what takes long: not where the screen is drawn, nor where the pads are played. */
    elsewhere: CoroutineContext,
    pause: suspend (Long) -> Unit,
) {
    constructor(platform: HubPlatform) : this(
        platform, CoroutineScope(SupervisorJob() + Dispatchers.Main), ReleaseFeed(platform.fetcher, platform.files),
        FileLibrary(platform.files, platform.now), { it }, Dispatchers.Default, { delay(it) },
    )

    private val fm1 = HubFm1(scope, pause)
    private val bank = Fm1SampleBank()
    private val card = Fm1CardFiles()
    private val backup = backupOver(UsbBackup(bank, card))

    private val updater = Updater(
        scope, fm1, fm1.says, feed, library, platform.files, platform.exchange, backup, FactorySounds(bank, card),
        FullCopy { fm1.transport.value }, InstallTools(), elsewhere, pause,
    )

    // The pages. What runs on the FM-1 is the updater's to find out: the session speaks for SPOOL-8 only
    private val work = Fm1Work(fm1.forPages, updater.state.map { it.fm1 }.stateIn(scope, SharingStarted.Eagerly, null), scope)
    private val files = Loom8Files(backup, bank, card, ::fullBackupOf)

    /** The two ways to an FM-1's projects. The first remembers what was cut off. */
    private val linkProjects = LinkProjects(bank::names)
    private val usbProjects = UsbProjects(bank, card)
    private val projects = ProjectMover(
        scope, work, library, platform.exchange, files, { ProjectsLink.on(it, linkProjects, usbProjects) }, platform.now,
    )

    /** Null until the app can put a full backup back. */
    private val fullRestore: Fm1FullRestore? = null
    private val keeper = BackupKeeper(
        scope, work, library, platform.exchange, files, backup, { line, onProgress -> LinkBackup.save(line, bank, onProgress) },
        fullRestore ?: NoFullRestore, platform.files, platform.now, updater.state, ProjTalk::newestFormat,
    )

    private val fm1Themes = HubThemes(scope)
    private val themes = ThemeKeeper(scope, fm1Themes, ThemeLibrary(platform.files, platform.now), platform.exchange)

    val hub = SpoolHub(updater, projects, if (fullRestore != null) keeper else WithoutFullRestore(keeper, scope), themes)

    /** Something goes on that an app that is closed would cut off. */
    val isWorking: StateFlow<Boolean> =
        combine(fm1.isTaken, updater.state, projects.state, keeper.state) { isTaken, update, projects, backups ->
            isTaken || update.work?.isRunning == true || projects.work != null || backups.work != null
        }.stateIn(scope, SharingStarted.Eagerly, false)

    init {
        scope.launch { updater.state.collect { fm1.installing(it.work?.isRunning == true) } }
        // (what fails here is tried again, and told, when somebody needs the library)
        scope.launch(elsewhere) { runCatching { library.open() } }
    }

    /** The session that has the FM-1 from now on, or null when it has ended. */
    fun onSession(session: SpoolSession?) {
        session?.setReleases(feed, platform.files)
        fm1.onSession(session)
        fm1Themes.follow(session?.themes)
    }
}

/** The backups' page says so, instead of a button that could do nothing. */
private class WithoutFullRestore(private val all: BackupsModel, scope: CoroutineScope) : BackupsModel by all {
    override val state: StateFlow<BackupsState> =
        all.state.map(::without).stateIn(scope, SharingStarted.Eagerly, without(all.state.value))

    private fun without(state: BackupsState) = state.copy(canRestoreFully = false)
}

private object NoFullRestore : Fm1FullRestore {
    override suspend fun look(line: Fm1Line, entry: LibraryEntry, file: ByteArray): FullRestoreLook = error("There is none")
    override suspend fun restore(line: Fm1Line, entry: LibraryEntry, file: ByteArray, onProgress: (Float) -> Unit) = error("There is none")
}
