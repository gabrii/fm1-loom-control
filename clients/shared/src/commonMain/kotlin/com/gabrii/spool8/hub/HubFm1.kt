package com.gabrii.spool8.hub

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.session.SpoolSession
import com.gabrii.spool8.update.SessionSays
import com.gabrii.spool8.update.says
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The FM-1 by way of whichever session there is, and none without one: the hub is there for as long as the app, and Android's
 * service makes a session each time it starts.
 */
internal class HubFm1(
    private val scope: CoroutineScope,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : Fm1Access {
    private val _transport = MutableStateFlow(ActiveFm1Transport.NONE)
    override val transport: StateFlow<ActiveFm1Transport> = _transport.asStateFlow()
    private val _isTaken = MutableStateFlow(false)
    override val isTaken: StateFlow<Boolean> = _isTaken.asStateFlow()
    private val _says = MutableStateFlow(SessionSays())
    val says: StateFlow<SessionSays> = _says.asStateFlow()

    /** All through an install, also while it downloads or asks, and has the FM-1 not yet or not any more. */
    private val isInstalling = MutableStateFlow(false)
    private val isTakenForPages = MutableStateFlow(false)

    private var access: Fm1Access? = null
    private var following: Job? = null

    /** Null once it has ended. */
    fun onSession(session: SpoolSession?) = follow(session?.fm1) { session!!.says(it) }

    fun follow(access: Fm1Access?, says: (CoroutineScope) -> StateFlow<SessionSays>) {
        following?.cancel()
        this.access = access
        if (access == null) {
            _transport.value = ActiveFm1Transport.NONE
            taken(false)
            _says.value = SessionSays()
            return
        }
        // (at once, on the thread that says it: work that is done finds the FM-1 free, as the session's own flows have it)
        following = scope.launch(Dispatchers.Unconfined) {
            launch { says(this).collect { _says.value = it } }
            launch { access.isTaken.collect(::taken) }
            launch { access.transport.collect { _transport.value = it } }
        }
    }

    private fun taken(isTaken: Boolean) {
        _isTaken.value = isTaken
        tellPages()
    }

    fun installing(isInstalling: Boolean) {
        this.isInstalling.value = isInstalling
        tellPages()
    }

    /** (the two are told on two threads: whichever comes last has both) */
    private fun tellPages() = isTakenForPages.update { _isTaken.value || isInstalling.value }

    override suspend fun <T> use(use: LineUse, work: suspend Fm1Line.() -> T): T =
        (access ?: throw LineLostException()).use(use, work)

    /**
     * The same one for the pages of the projects and the backups. Their work waits while the updater looks at what the FM-1 runs,
     * which it does by itself and is soon done with, and finds it taken all through an install.
     */
    val forPages: Fm1Access = object : Fm1Access {
        override val transport: StateFlow<ActiveFm1Transport> get() = this@HubFm1.transport
        override val isTaken: StateFlow<Boolean> = isTakenForPages.asStateFlow()

        override suspend fun <T> use(use: LineUse, work: suspend Fm1Line.() -> T): T {
            repeat(LOOKS_LAST / AGAIN_AFTER) {
                if (isInstalling.value) throw LineBusyException()
                try {
                    return this@HubFm1.use(use, work)
                } catch (e: LineBusyException) {
                    if (_isTaken.value) throw e
                }
                pause(AGAIN_AFTER.toLong())
            }
            throw LineBusyException()
        }
    }

    private companion object {
        /** In milliseconds, and more than that: an FM-1 that runs something else answers none of some questions. */
        const val LOOKS_LAST = 10_000
        const val AGAIN_AFTER = 100
    }
}
