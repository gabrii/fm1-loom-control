package com.gabrii.spool8.hub

import com.gabrii.spool8.FakeLoop
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.update.SessionSays
import com.gabrii.spool8.update.FakeAccess
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class HubFm1Test {
    private val loop = FakeLoop()
    private val scope = CoroutineScope(SupervisorJob() + LoopDispatcher(loop))
    private val hub = HubFm1(scope)

    private fun session(on: ActiveFm1Transport) = FakeAccess(loop, onTaken = {}).also { it.transport.value = on }

    private fun failureOf(use: suspend () -> Unit): Throwable? {
        var failure: Throwable? = null
        scope.launch { failure = runCatching { use() }.exceptionOrNull() }
        loop.run(10_000)
        return failure
    }

    @Test
    fun withoutASessionThereIsNoFm1() {
        assertEquals(ActiveFm1Transport.NONE, hub.transport.value)
        assertTrue(failureOf { hub.use(LineUse.BESIDE) { } } is LineLostException)
    }

    /** What asks right after its own work finds it free: nothing of this waits for a turn of the loop. */
    @Test
    fun whatTheSessionSaysIsSaidAtOnce() {
        val session = session(ActiveFm1Transport.USB)
        hub.follow(session) { MutableStateFlow(SessionSays(usbName = "FM-1")) }
        assertEquals(ActiveFm1Transport.USB, hub.transport.value)
        assertEquals("FM-1", hub.says.value.usbName)
        val taken = mutableListOf<Boolean>()
        assertEquals(null, failureOf {
            hub.use(LineUse.ALONE) { taken += hub.isTaken.value }
            taken += hub.isTaken.value
        })
        assertEquals(listOf(true, false), taken)
    }

    @Test
    fun theNextSessionTakesItsPlace() {
        val first = session(ActiveFm1Transport.USB)
        hub.follow(first) { MutableStateFlow(SessionSays(onCable = 1)) }
        first.isTaken.value = true
        hub.onSession(null)
        assertEquals(ActiveFm1Transport.NONE, hub.transport.value)
        assertFalse(hub.isTaken.value)
        assertEquals(0, hub.says.value.onCable)

        val second = session(ActiveFm1Transport.BLUETOOTH)
        hub.follow(second) { MutableStateFlow(SessionSays()) }
        first.transport.value = ActiveFm1Transport.NONE
        assertEquals("the first one has no say any more", ActiveFm1Transport.BLUETOOTH, hub.transport.value)
        assertEquals(null, failureOf { hub.use(LineUse.BESIDE) { } })
        assertEquals(listOf(LineUse.BESIDE) to 0, second.uses to first.uses.size)
    }

    @Test
    fun aRealSessionThatEndsInTheMiddleOfWork() {
        val rig = SessionRig().start()
        hub.onSession(rig.session)
        assertEquals(ActiveFm1Transport.NONE, hub.transport.value)
        rig.session.destroy()
        rig.loop.run(1_000)
        hub.onSession(null)
        assertTrue(failureOf { hub.use(LineUse.ALONE) { } } is LineLostException)
    }
}
