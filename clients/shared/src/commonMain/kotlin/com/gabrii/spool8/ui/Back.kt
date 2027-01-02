package com.gabrii.spool8.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

/** The system's way back (Android's back button or gesture, the iPhone's swipe from the edge) does [onBack]: the last one on screen first. */
@Composable
internal fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = enabled,
        onBackCompleted = onBack,
    )
}

/** The same way back from the app itself, for a key: what the last [BackHandler] does. With none, nothing: it never leaves the app. */
@Composable
internal fun rememberGoBack(): () -> Unit {
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val input = remember { GoBack() }
    DisposableEffect(dispatcher) {
        dispatcher?.addInput(input)
        onDispose { dispatcher?.removeInput(input) }
    }
    return input::goBack
}

private class GoBack : NavigationEventInput() {
    private var isAnyOpen = false

    override fun onHasEnabledHandlersChanged(hasEnabledHandlers: Boolean) {
        isAnyOpen = hasEnabledHandlers
    }

    fun goBack() {
        if (isAnyOpen) dispatchOnBackCompleted()
    }
}
