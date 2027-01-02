package com.gabrii.spool8

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.gabrii.spool8.hub.SpoolHub
import com.gabrii.spool8.theme.ThemeEdit
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.theme.ThemesModel
import com.gabrii.spool8.theme.ThemesState
import com.gabrii.spool8.ui.ControlCenterTab
import com.gabrii.spool8.ui.SpoolApp
import com.gabrii.spool8.ui.SpoolAppState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** Back and Esc close the Themes page one thing at a time: a question, the editor, the page. */
class ThemesBackTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val fm1 = MadeUpFm1()
    private val themes = MutableStateFlow(ThemesState())
    private val app = SpoolAppState().apply { showSplash = false }

    @After
    fun unplug() = fm1.unplug()

    @Test
    fun back() = oneAtATime(null) {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
    }

    /** (the app hears a keyboard only where there is room for the APC) */
    @Test
    fun esc() = oneAtATime(Density(1f)) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
    }

    private fun oneAtATime(density: Density?, goBack: () -> Unit) {
        open(density)
        val page = rule.onNodeWithText("Add a theme")
        val editor = rule.onNodeWithText("Cancel")
        val asks = rule.onNodeWithText("Leave without saving?")
        page.waitFor()

        // the editor with a change in it: it asks first, and a no keeps it open
        themes.value = ThemesState(edit = ThemeEdit(null, "b/w", Themes.BW.theme, Themes.POUNAMU.theme))
        editor.waitFor()
        goBack()
        asks.waitFor()
        goBack()
        asks.waitFor(isThere = false)
        editor.waitFor()

        // with none, only the editor goes
        themes.value = ThemesState(edit = ThemeEdit(null, "b/w", Themes.BW.theme))
        rule.waitForIdle()
        goBack()
        page.waitFor()

        // a question on the page itself
        page.performClick()
        rule.onNodeWithText("Paste").waitFor()
        goBack()
        rule.onNodeWithText("Paste").waitFor(isThere = false)
        page.waitFor()

        goBack()
        page.waitFor(isThere = false)
        assertFalse(rule.activity.isFinishing)
    }

    private fun open(density: Density?) {
        val hub = SpoolHub(SpoolHub.empty().update, themes = object : ThemesModel by SpoolHub.empty().themes {
            override val state = themes
            override fun cancelEdit() {
                themes.value = ThemesState()
            }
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
        app.activeOverlayTab = ControlCenterTab.THEMES
    }

    private fun SemanticsNodeInteraction.waitFor(isThere: Boolean = true) = rule.waitUntil(WAIT_MS) { isDisplayed() == isThere }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
