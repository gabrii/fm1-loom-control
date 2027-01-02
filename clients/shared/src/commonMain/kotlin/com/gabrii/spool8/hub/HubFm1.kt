package com.gabrii.spool8.hub

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.session.SpoolSession
import com.gabrii.spool8.update.SessionSays
import com.gabrii.spool8.update.says
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The FM-1 by way of whichever session there is, and none without one: the hub is there for as long as the app, and Android's
 * service makes a session each time it starts.
 */
internal class HubFm1(private val scope: CoroutineScope) : Fm1Access {
    private val _transport = MutableStateFlow(ActiveFm1Transport.NONE)
    override val transport: StateFlow<ActiveFm1Transport> = _transport.asStateFlow()
    private val _isTaken = MutableStateFlow(false)
    override val isTaken: StateFlow<Boolean> = _isTaken.asStateFlow()
    private val _says = MutableStateFlow(SessionSays())
    val says: StateFlow<SessionSays> = _says.asStateFlow()

    private var access: Fm1Access? = null
    private var following: Job? = null

    /** Null once it has ended. */
    fun onSession(session: SpoolSession?) = follow(session?.fm1) { session!!.says(it) }

    fun follow(access: Fm1Access?, says: (CoroutineScope) -> StateFlow<SessionSays>) {
        following?.cancel()
        this.access = access
        if (access == null) {
            _transport.value = ActiveFm1Transport.NONE
            _isTaken.value = false
            _says.value = SessionSays()
            return
        }
        // (at once, on the thread that says it: work that is done finds the FM-1 free, as the session's own flows have it)
        following = scope.launch(Dispatchers.Unconfined) {
            launch { says(this).collect { _says.value = it } }
            launch { access.isTaken.collect { _isTaken.value = it } }
            launch { access.transport.collect { _transport.value = it } }
        }
    }

    override suspend fun <T> use(use: LineUse, work: suspend Fm1Line.() -> T): T =
        (access ?: throw LineLostException()).use(use, work)
}
