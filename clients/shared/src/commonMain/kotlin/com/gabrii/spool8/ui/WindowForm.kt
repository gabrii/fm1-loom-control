package com.gabrii.spool8.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentWithReceiverOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min

/**
 * What the window is like. On a phone everything has its own size ([scale] 1); on a tablet or in a computer's window
 * ([isLarge]) there is room for the APC too, and everything grows with it: a screen of 930 x 620 dp, [scale] times as large.
 */
@Immutable
internal data class WindowForm(val isLarge: Boolean = false, val isUpright: Boolean = false, val scale: Float = 1f)

internal val LocalWindowForm = staticCompositionLocalOf { WindowForm() }

private val LARGE_LONG = 930.dp
private val LARGE_SHORT = 620.dp

/** The header and the knobs side by side take this much: a narrower window (a third of an iPad) has them smaller. */
private val NARROWEST = 560.dp

internal fun windowForm(width: Dp, height: Dp): WindowForm {
    val isUpright = height > width
    val long = max(width, height)
    val short = min(width, height)
    // (no phone is as high as this on its side, whatever its text and display sizes are set to)
    if (short >= 560.dp && long >= 800.dp) {
        return WindowForm(isLarge = true, isUpright, scale = minOf(long / LARGE_LONG, short / LARGE_SHORT).coerceAtMost(2f))
    }
    val scale = if (isUpright) (width / NARROWEST).coerceIn(0.6f, 1f) else 1f
    return WindowForm(isLarge = false, isUpright, scale)
}

/** [content] in the whole window, everything in it as large as the window asks for. */
@Composable
internal fun InWindow(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val form = remember(maxWidth, maxHeight) { windowForm(maxWidth, maxHeight) }
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalWindowForm provides form,
            LocalDensity provides if (form.scale == 1f) density else Density(density.density * form.scale, density.fontScale),
            content = content,
        )
    }
}

/** A tap that nothing in here took. (To a screen reader a clickable is one button, and all that's in it only that button's name) */
internal fun Modifier.onBareTap(onTap: () -> Unit): Modifier = pointerInput(onTap) { detectTapGestures { onTap() } }

/** With something else over all of it while it [isCovered]: a screen reader would go through both. */
internal fun Modifier.silentWhen(isCovered: Boolean): Modifier = if (isCovered) clearAndSetSemantics {} else this

/**
 * Where the menus are: on a phone all of the window is theirs; on a large screen they are a panel in its middle, with the
 * dashboard around it, and a tap there is [onDismiss].
 */
@Composable
internal fun MenuPanel(palette: SpoolUiPalette, onDismiss: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val now by rememberUpdatedState(content)
    // (moved, and not made anew: or a window made larger or smaller would lose what is picked and typed in it)
    val kept = remember { movableContentWithReceiverOf<BoxScope> { now() } }
    if (!LocalWindowForm.current.isLarge) {
        Box(Modifier.fillMaxSize()) { kept() }
        return
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .onBareTap(onDismiss)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        // (the screen's own edges and corners are out of reach there)
        CompositionLocalProvider(LocalScreenEdges provides ScreenEdges(left = 12.dp, top = 8.dp, right = 12.dp, bottom = 8.dp)) {
            val shape = RoundedCornerShape(12.dp)
            Box(
                Modifier.sizeIn(maxWidth = 840.dp, maxHeight = 540.dp).fillMaxSize().clip(shape).border(1.dp, palette.line, shape),
            ) { kept() }
        }
    }
}
