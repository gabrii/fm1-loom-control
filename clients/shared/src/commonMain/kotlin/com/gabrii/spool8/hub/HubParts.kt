package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.card.Fm1CardFiles
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.projects.LinkProjects
import com.gabrii.spool8.projects.UsbProjects
import com.gabrii.spool8.samples.Fm1SampleBank
import com.gabrii.spool8.session.SpoolSession
import com.gabrii.spool8.update.FactorySounds
import com.gabrii.spool8.update.ReleaseFeed
import com.gabrii.spool8.update.Updater
import com.gabrii.spool8.update.fullbackup.FullCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The [SpoolHub] of the app, and what its pages work with: one of each for as long as the app runs, whichever session has the FM-1
 * ([onSession]). The platform's main makes it as it starts, and waits for nothing of it.
 */
class HubParts(
    private val platform: HubPlatform,
    /** On the screen's thread. */
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
) {
    private val fm1 = HubFm1(scope)
    private val feed = ReleaseFeed(platform.fetcher, platform.files)
    private val library = FileLibrary(platform.files, platform.now)
    private val bank = Fm1SampleBank()
    private val card = Fm1CardFiles()
    private val backup = UsbBackup(bank, card)

    /** The ways to an FM-1's projects: [com.gabrii.spool8.projects.projectsOn] says which one it has. */
    private val linkProjects = LinkProjects(bank::names)
    private val usbProjects = UsbProjects(bank, card)

    private val updater = Updater(
        scope, fm1, fm1.says, feed, library, platform.files, platform.exchange, backup, FactorySounds(bank, card),
        FullCopy { fm1.transport.value },
    )

    val hub = SpoolHub(updater)

    /** Something goes on that an app that is closed would cut off. */
    val isWorking: StateFlow<Boolean> =
        combine(fm1.isTaken, updater.state) { isTaken, update -> isTaken || update.work?.isRunning == true }
            .stateIn(scope, SharingStarted.Eagerly, false)

    init {
        // (what fails here is tried again, and told, when somebody needs the library)
        scope.launch(Dispatchers.Default) { runCatching { library.open() } }
    }

    /** The session that has the FM-1 from now on, or null when it has ended. */
    fun onSession(session: SpoolSession?) {
        session?.setReleases(feed, platform.files)
        fm1.onSession(session)
    }
}
