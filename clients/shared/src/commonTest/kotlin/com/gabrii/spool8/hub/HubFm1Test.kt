package com.gabrii.spool8.hub

import com.gabrii.spool8.FakeLoop
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.update.FakeAccess
import com.gabrii.spool8.update.SessionSays
import com.gabrii.spool8.update.sleep
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class HubFm1Test {
    private val loop = FakeLoop()
    private val scope = CoroutineScope(SupervisorJob() + LoopDispatcher(loop))
    private val hub = HubFm1(scope, pause = { loop.sleep(it) })

    private fun session(on: ActiveFm1Transport) = FakeAccess(loop, onTaken = {}).also { it.transport.value = on }

    private fun failureOf(use: suspend () -> Unit): Throwable? {
        var failure: Throwable? = null
        scope.launch { failure = runCatching { use() }.exceptionOrNull() }
        loop.run(11_000)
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

    /** The updater looks by itself, and nobody sees that: no work of the pages fails for it, and an install is never cut into. */
    @Test
    fun thePagesWaitForALookAndNotForAnInstall() {
        val session = session(ActiveFm1Transport.USB)
        hub.follow(session) { MutableStateFlow(SessionSays()) }
        val at = loop.nowMs()
        var began = 0L
        session.isBusy = true
        loop.postDelayed(LoopTask { session.isBusy = false }, 1_500)
        assertEquals(null, failureOf { hub.forPages.use(LineUse.ALONE) { began = loop.nowMs() - at } })
        assertEquals(1_500L, began)

        // one that never ends isn't waited for
        session.isBusy = true
        assertTrue(failureOf { hub.forPages.use(LineUse.BESIDE) { } } is LineBusyException)
        session.isBusy = false
        session.uses.clear()

        for (isIt in listOf(
            { on: Boolean -> session.isTaken.value = on }, // (it has the FM-1)
            { on: Boolean -> hub.installing(on) }, // (and not now: it downloads)
        )) {
            isIt(true)
            session.isBusy = hub.isTaken.value
            assertTrue(hub.forPages.isTaken.value)
            var failure: Throwable? = null
            scope.launch { failure = runCatching { hub.forPages.use(LineUse.BESIDE) { } }.exceptionOrNull() }
            loop.run()
            assertTrue("at once: $failure", failure is LineBusyException)
            isIt(false)
            session.isBusy = false
            assertFalse(hub.forPages.isTaken.value)
        }
        assertEquals(emptyList<LineUse>(), session.uses)
        hub.installing(true)
        assertEquals("the install's own", null, failureOf { hub.use(LineUse.ALONE) { } })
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
