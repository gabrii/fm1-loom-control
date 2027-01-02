package com.gabrii.spool8.link

import com.gabrii.spool8.engine.EngineLoop
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/** Runs coroutines on the engine's loop. It has no clock: waiting there is [Fm1Line.pause]. */
internal class LoopDispatcher(private val loop: EngineLoop) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = loop.post(block::run)
}
