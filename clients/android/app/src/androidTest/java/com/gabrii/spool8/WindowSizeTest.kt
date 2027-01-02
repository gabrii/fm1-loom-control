package com.gabrii.spool8

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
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
import org.junit.Rule
import org.junit.Test

/** A window that is made large or small, as a foldable's or a browser's is, keeps what was begun on a page. */
class WindowSizeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val fm1 = MadeUpFm1()
    private val app = SpoolAppState().apply { showSplash = false }
    /** Null: the whole screen. */
    private var window by mutableStateOf<DpSize?>(null)

    @After
    fun unplug() = fm1.unplug()

    @Test
    fun whatIsPickedStaysPickedAndAQuestionOpen() {
        open()
        app.activeOverlayTab = ControlCenterTab.BACKUPS
        rule.onNodeWithText("Before the gig", substring = true).waitFor()
        rule.onNodeWithText("Before the gig", substring = true).performClick()
        rule.onNodeWithText("Rename").waitFor()
        for (size in listOf(LARGE, null)) {
            window = size
            rule.waitForIdle()
            rule.onNodeWithText("Rename").assertIsDisplayed()
        }
        rule.onNodeWithText("Rename").performClick()
        rule.onNodeWithContentDescription("New name").waitFor()
        window = LARGE
        rule.waitForIdle()
        rule.onNodeWithContentDescription("New name").assertIsDisplayed()
    }

    private fun open() {
        val hub = SpoolHub(SpoolHub.empty().update, backups = object : BackupsModel by SpoolHub.empty().backups {
            override val state = MutableStateFlow(BackupsState(entries = listOf(BACKUP)))
        })
        rule.setContent {
            val size = window
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // (as many dp as it's to have: the emulator's own window stays as it is)
                val density = LocalDensity.current
                val fits = if (size == null) 1f else minOf(maxWidth / size.width, maxHeight / size.height)
                CompositionLocalProvider(LocalDensity provides Density(density.density * fits, density.fontScale)) {
                    Box(if (size == null) Modifier.fillMaxSize() else Modifier.size(size)) {
                        SpoolApp(
                            svc = fm1.session, app = app, hasBtPermissions = true,
                            onRequestPermissions = {}, onStartBridge = {}, onStopBridge = {}, onKeepScreenOn = {}, hub = hub,
                        )
                    }
                }
            }
        }
    }

    private fun SemanticsNodeInteraction.waitFor() = rule.waitUntil(10_000L) { isDisplayed() }

    private companion object {
        val LARGE = DpSize(930.dp, 620.dp)
        val BACKUP = LibraryEntry("1", NewEntry(EntryKind.BACKUP, "Before the gig", "SPOOL-8", "0.48"), savedAt = 0, size = 1, sha256 = "")
    }
}
