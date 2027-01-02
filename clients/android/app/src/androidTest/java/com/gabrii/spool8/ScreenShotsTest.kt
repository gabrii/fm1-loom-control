package com.gabrii.spool8

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.gabrii.spool8.ui.DevicesStoppedPreview
import com.gabrii.spool8.ui.DevicesTabPreview
import com.gabrii.spool8.ui.SpoolDashboardBlueprintPreview
import com.gabrii.spool8.ui.SpoolDashboardBwPreview
import com.gabrii.spool8.ui.SpoolDashboardTapeDeckPreview
import com.gabrii.spool8.ui.SpoolGuideOverlay
import com.gabrii.spool8.ui.MenuScreenPreview
import com.gabrii.spool8.ui.PickerSliderPreview
import com.gabrii.spool8.ui.SettingsTabPreview
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.ui.theme.Spool8Theme
import java.io.File
import org.junit.Rule
import org.junit.Test

/**
 * The app's screens, with made-up states, saved as PNGs in the app's files (`shots/`): to compare one build with another.
 * Always the same size and density, whatever the device; the clock is stopped, so that an animation is always at the same place.
 */
class ScreenShotsTest {
    @get:Rule
    val rule = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                Box(Modifier.requiredSize(915.dp, 412.dp).background(Color.Black).testTag("shot")) { content() }
            }
        }
        rule.mainClock.advanceTimeBy(2_000L)
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "shots").apply { mkdirs() }
        val image = rule.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun dashboardBw() = shot("dashboard-bw") { SpoolDashboardBwPreview() }
    @Test fun dashboardTape() = shot("dashboard-tape") { SpoolDashboardTapeDeckPreview() }
    @Test fun dashboardBlueprint() = shot("dashboard-blueprint") { SpoolDashboardBlueprintPreview() }
    @Test fun devices() = shot("devices") { DevicesTabPreview() }
    @Test fun devicesStopped() = shot("devices-stopped") { DevicesStoppedPreview() }
    @Test fun settings() = shot("settings") { SettingsTabPreview() }
    @Test fun menu() = shot("menu") { MenuScreenPreview() }
    @Test fun picker() = shot("picker") { PickerSliderPreview() }

    @Test fun guideFirst() = shot("guide-0") { Spool8Theme { SpoolGuideOverlay(Themes.BW.theme, onDismiss = {}) } }

    @Test fun guideThird() = shot("guide-2") {
        Spool8Theme { SpoolGuideOverlay(Themes.TAPE_DECK.theme, initialTabIndex = 2, initialActionIndex = 1, onDismiss = {}) }
    }
}
