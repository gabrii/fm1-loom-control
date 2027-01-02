package com.gabrii.spool8.library

internal actual fun wallClock(ms: Long): WallClock {
    val at = dateOf(ms.toDouble())
    return WallClock(at.getFullYear(), at.getMonth() + 1, at.getDate(), at.getHours(), at.getMinutes())
}

private external interface JsDate : JsAny {
    fun getFullYear(): Int
    fun getMonth(): Int
    fun getDate(): Int
    fun getHours(): Int
    fun getMinutes(): Int
}

private fun dateOf(ms: Double): JsDate = js("new Date(ms)")
