package com.gabrii.spool8

import android.accessibilityservice.AccessibilityService
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.gabrii.spool8.ui.SpoolApp
import com.gabrii.spool8.ui.SpoolAppState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Android's way back closes the last thing opened and nothing else, and only then the app: all of it, with a [MadeUpFm1]. */
class BackTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val fm1 = MadeUpFm1()

    @Before
    fun open() {
        val app = SpoolAppState().apply { showSplash = false }
        rule.setContent {
            SpoolApp(
                svc = fm1.session, app = app, hasBtPermissions = true,
                onRequestPermissions = {}, onStartBridge = {}, onStopBridge = {}, onKeepScreenOn = {},
            )
        }
    }

    @After
    fun unplug() = fm1.unplug()

    @Test
    fun backClosesThePickerThenTheApp() {
        rule.onNodeWithText("rayon").tapOnceThere()
        rule.onNodeWithText("jacquard").waitFor()
        back()
        rule.onNodeWithText("jacquard").waitFor(isThere = false)
        assertFalse(rule.activity.isFinishing)
        back()
        rule.waitUntil(WAIT_MS) { rule.activityRule.scenario.state == Lifecycle.State.DESTROYED }
    }

    @Test
    fun backClosesThePickerThenItsList() {
        rule.onNodeWithText("rayon").waitFor()
        fm1.opensList()
        rule.onNodeWithContentDescription("DIRECTION: forward").tapOnceThere()
        rule.onNodeWithText("reverse").waitFor()
        back()
        rule.onNodeWithText("reverse").waitFor(isThere = false)
        rule.onNodeWithContentDescription("DIRECTION: forward").waitFor()
        assertEquals("the list was left too", 0, fm1.homes)
        back()
        rule.onNodeWithContentDescription("DIRECTION: forward").waitFor(isThere = false)
        assertEquals(1, fm1.homes)
        rule.onNodeWithText("rayon").waitFor()
        assertFalse(rule.activity.isFinishing)
    }

    /** The system's own, not the app's part of it alone. */
    private fun back() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    private fun SemanticsNodeInteraction.waitFor(isThere: Boolean = true) = rule.waitUntil(WAIT_MS) { isDisplayed() == isThere }

    private fun SemanticsNodeInteraction.tapOnceThere() {
        waitFor()
        performClick()
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
