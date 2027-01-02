package com.gabrii.spool8.ui

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.LinkStatus
import com.gabrii.spool8.mirror.MirrorFacts
import com.gabrii.spool8.mirror.MirrorStatus
import com.gabrii.spool8.update.UpdateSign
import kotlin.test.Test

/** What stands in the place of the FM-1's screen while there is none. */
class MirrorWordsTest {
    // (each platform has its own, and Android's ask the phone)
    private val words = PlatformWords(
        device = "phone", here = "this phone", hasBackgroundService = true, noPower = "", securityTitle = "", securityBody = "",
        portsReversed = "", newerApp = "Update the app.", getNewerApp = "Get it",
    )

    private fun says(case: MirrorCase) = mirrorSays(case, words)

    private fun linked(status: MirrorStatus, sign: UpdateSign? = null, hasPicture: Boolean = false) =
        says(MirrorCase(status, LinkStatus.LINKED, isConnected = true, sign = sign, hasPicture = hasPicture))

    private val none = MirrorCase(MirrorStatus.WAITING, LinkStatus.OFFLINE, isConnected = false)

    @Test
    fun everyStateSaysWhatToDoOrWaitsInAWord() {
        for (status in MirrorStatus.entries) {
            val says = linked(status)
            when (status) {
                MirrorStatus.RUNNING -> assertNull(says)
                MirrorStatus.OFF, MirrorStatus.WAITING, MirrorStatus.FETCHING ->
                    assertTrue("$status passes: $says", says!!.afterMs > 0 && says.action == null && says.body == null)
                MirrorStatus.UNKNOWN_FIRMWARE -> assertTrue("$status", says!!.body != null)
                else -> assertTrue("$status: $says", says!!.afterMs == 0L && says.action != null && says.button.isNotEmpty())
            }
        }
    }

    @Test
    fun eachHasTheActionThatHelps() {
        assertEquals(MirrorAction.FIRMWARE, linked(MirrorStatus.NOT_IN_FIRMWARE)?.action)
        assertEquals(MirrorAction.NEWER_APP, linked(MirrorStatus.APP_TOO_OLD)?.action)
        assertEquals("Get it", linked(MirrorStatus.APP_TOO_OLD)?.button)
        assertEquals(MirrorAction.TRY_AGAIN, linked(MirrorStatus.NOT_FETCHED)?.action)
        assertEquals(MirrorAction.TRY_AGAIN, linked(MirrorStatus.FAILED)?.action)
        // (an unreleased one that is the newest has nothing to be updated to)
        assertNull(linked(MirrorStatus.UNKNOWN_FIRMWARE)?.action)
        assertEquals(MirrorAction.FIRMWARE, linked(MirrorStatus.UNKNOWN_FIRMWARE, UpdateSign.NEWER)?.action)
        // a newer firmware is no reason to hide the screen of the one that runs
        assertNull(linked(MirrorStatus.RUNNING, UpdateSign.NEWER))
    }

    @Test
    fun withoutALinkItSaysHowToGetOne() {
        assertEquals(MirrorAction.DEVICES, says(none)?.action)
        assertNull(says(none.copy(link = LinkStatus.LINKING, isConnected = true))?.action)
        assertEquals("The bridge is stopped", says(none.copy(isStopped = true))?.title)
        assertEquals("Your FM-1 doesn't have SPOOL-8", says(none.copy(isConnected = true, sign = UpdateSign.NO_SPOOL8))?.title)
        assertEquals(MirrorAction.FIRMWARE, says(none.copy(isConnected = true, sign = UpdateSign.CUT_OFF))?.action)
        assertEquals("SPOOL-8 is being installed", says(none.copy(isBusy = true, sign = UpdateSign.WORKING))?.title)
        assertEquals("Your FM-1 is busy", says(none.copy(isBusy = true))?.title)
        // (one in its update mode, which takes its time to answer: nothing is installed yet)
        assertEquals(FM1_ASKED, says(none.copy(isBusy = true, isOnlyAsked = true, sign = UpdateSign.CUT_OFF))?.title)
    }

    @Test
    fun theLastScreenStaysWhileTheLinkComesBack() {
        assertNull(linked(MirrorStatus.WAITING, hasPicture = true))
        val lost = says(none.copy(hasPicture = true))!!
        assertTrue("$lost", lost.afterMs > says(none)!!.afterMs)
        // and not over a reason that won't pass
        assertEquals(0L, linked(MirrorStatus.APP_TOO_OLD, hasPicture = true)?.afterMs)
    }

    @Test
    fun theDrawingTimesAreOneLine() {
        assertNull(MirrorFacts(isHosted = false, frames = 0, meanUs = 0, p95Us = 0, failed = 0).line)
        assertEquals(
            "FM-1's screen: 0.2 ms a frame, 19 of 20 within 1.0 ms, pages from the site",
            MirrorFacts(isHosted = true, frames = 900, meanUs = 183, p95Us = 951, failed = 0).line,
        )
        assertEquals(
            "FM-1's screen: 12.3 ms a frame, 19 of 20 within 20.0 ms, the app's own pages, stopped 2 times",
            MirrorFacts(isHosted = false, frames = 9, meanUs = 12_345, p95Us = 20_000, failed = 2).line,
        )
        assertEquals("FM-1's screen: stopped once", MirrorFacts(isHosted = false, frames = 0, meanUs = 0, p95Us = 0, failed = 1).line)
    }
}
