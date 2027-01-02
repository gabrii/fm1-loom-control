package com.gabrii.spool8.mirror

import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

/** [MirrorReplayTest] without a test runner: on Android, with the app's own classes and libraries (tests/mirror/on_android.py). */
fun main(): Unit = runBlocking {
    var differ = 0
    for (edition in MirrorEdition.entries) {
        val played = replays(edition)
        if (played.isEmpty()) differ++
        for (said in played) {
            println(said)
            differ += said.otherLists + said.otherAsks + if (said.frames > 1000) 0 else 1
        }
    }
    println(if (differ == 0) "mirror on Android: ok" else "mirror on Android: FAILED")
    exitProcess(if (differ == 0) 0 else 1)
}
