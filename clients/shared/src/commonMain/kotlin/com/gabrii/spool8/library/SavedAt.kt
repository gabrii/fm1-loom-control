package com.gabrii.spool8.library

/** What the clock on the wall says. */
internal data class WallClock(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int) {
    /** "2 Jan 2027": nobody reads it the other way around. */
    val date: String get() = "$day ${MONTHS[month - 1]} $year"
    val time: String get() = "$hour:${minute.toString().padStart(2, '0')}"

    private companion object {
        val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    }
}

/** [ms] since 1970, where this device is. */
internal expect fun wallClock(ms: Long): WallClock
