package com.gabrii.spool8.library

import java.time.Instant
import java.time.ZoneId

internal actual fun wallClock(ms: Long): WallClock =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).let { WallClock(it.year, it.monthValue, it.dayOfMonth, it.hour, it.minute) }
