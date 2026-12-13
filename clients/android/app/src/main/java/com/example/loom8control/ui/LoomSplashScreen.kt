package com.example.loom8control.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.loom8control.R
import com.example.loom8control.ui.theme.LOOM8ControlTheme
import kotlinx.coroutines.delay

/**
 * Brief (~2 s) dark boot splash displaying the edge-aligned LOOM-8 CONTROL vector mark
 * while the MIDI bridge initializes underneath. Tap anywhere to skip immediately.
 */
@Composable
fun LoomSplashScreen(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val logoAlpha = remember { Animatable(0f) }
    val overlayAlpha = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        logoAlpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        )
        delay(1_450L)
        overlayAlpha.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
        )
        onFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = overlayAlpha.value }
            .background(Color(0xFF101014))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onFinished,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_launcher_foreground),
            contentDescription = "LOOM-8 Control",
            modifier = Modifier
                .size(340.dp)
                .graphicsLayer { alpha = logoAlpha.value },
        )
    }
}

@Preview(
    name = "LOOM-8 Splash Screen — Full-Width CONTROL",
    device = "spec:width=854dp,height=390dp,dpi=320",
)
@Composable
private fun LoomSplashScreenPreview() {
    LOOM8ControlTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF101014)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_launcher_foreground),
                contentDescription = "LOOM-8 Control",
                modifier = Modifier.size(340.dp),
            )
        }
    }
}
