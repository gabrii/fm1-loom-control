package com.gabrii.spool8

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.gabrii.spool8.backup.BackupWork
import com.gabrii.spool8.backup.BackupsModel
import com.gabrii.spool8.backup.BackupsState
import com.gabrii.spool8.hub.SpoolHub
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.ui.ControlCenterTab
import com.gabrii.spool8.ui.SpoolApp
import com.gabrii.spool8.ui.SpoolAppState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** While a full backup goes back, neither Back nor Esc leaves its page or the app, whatever was open before. */
class StayTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val fm1 = MadeUpFm1()
    private val backups = MutableStateFlow(BackupsState())
    private val app = SpoolAppState().apply { showSplash = false }

    @After
    fun unplug() = fm1.unplug()

    @Test
    fun withNothingOpen() {
        open()
        stays()
    }

    @Test
    fun onItsOwnPageUntilItIsDone() {
        open()
        app.activeOverlayTab = ControlCenterTab.BACKUPS
        rule.onNodeWithText("Back up now").waitFor()
        stays()
        backups.value = BackupsState()
        rule.onNodeWithText("Back up now").waitFor()
        back()
        rule.onNodeWithText("Back up now").assertDoesNotExist()
        assertFalse(rule.activity.isFinishing)
    }

    @Test
    fun overAPickerInAList() {
        open()
        fm1.opensList()
        rule.onNodeWithContentDescription("DIRECTION: forward").waitFor()
        rule.onNodeWithContentDescription("DIRECTION: forward").performClick()
        rule.onNodeWithText("reverse").waitFor()
        stays()
    }

    @Test
    fun overTheLicenses() {
        open()
        app.activeOverlayTab = ControlCenterTab.SETTINGS
        rule.onNodeWithText("Licenses").performScrollTo().performClick()
        rule.onNodeWithText("Privacy Policy").assertDoesNotExist()
        stays()
    }

    @Test
    fun overTheGuide() {
        open()
        app.showGuide = true
        stays()
    }

    /** (the app hears a keyboard only where there is room for the APC) */
    @Test
    fun onALargeScreenUntilItIsDone() {
        open(Density(1f))
        stays()
        backups.value = BackupsState()
        rule.onNodeWithText("Back up now").waitFor()
        esc()
        rule.onNodeWithText("Back up now").assertDoesNotExist()
        assertFalse(rule.activity.isFinishing)
    }

    private fun open(density: Density? = null) {
        val hub = SpoolHub(SpoolHub.empty().update, backups = object : BackupsModel by SpoolHub.empty().backups {
            override val state = backups
        })
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides (density ?: LocalDensity.current)) {
                SpoolApp(
                    svc = fm1.session, app = app, hasBtPermissions = true,
                    onRequestPermissions = {}, onStartBridge = {}, onStopBridge = {}, onKeepScreenOn = {}, hub = hub,
                )
            }
        }
        rule.onNodeWithText("rayon").waitFor()
    }

    private fun stays() {
        val page = rule.onNodeWithText("Putting \"All of it\" back…")
        for (progress in listOf(0.1f, 0.2f)) { // (it says how far it is again and again)
            backups.value = BackupsState(work = BackupWork(isRestore = true, progress, entry = WHOLE))
            page.waitFor()
            repeat(2) {
                back()
                page.assertIsDisplayed()
                esc()
                page.assertIsDisplayed()
            }
        }
        assertFalse(rule.activity.isFinishing)
    }

    /** (at once, so that what stays is seen after it) */
    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun esc() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
        rule.waitForIdle()
    }

    private fun SemanticsNodeInteraction.waitFor() = rule.waitUntil(WAIT_MS) { isDisplayed() }

    private companion object {
        const val WAIT_MS = 10_000L
        val WHOLE = LibraryEntry("1", NewEntry(EntryKind.FULL_BACKUP, "All of it", "SPOOL-8", "0.48"), savedAt = 0, size = 1, sha256 = "")
    }
}
