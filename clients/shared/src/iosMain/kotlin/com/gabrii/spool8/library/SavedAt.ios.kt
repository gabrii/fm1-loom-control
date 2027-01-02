package com.gabrii.spool8.library

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSince1970

internal actual fun wallClock(ms: Long): WallClock {
    // (not the person's own calendar, whose year may be another)
    val calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian!!)
    val units = NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or NSCalendarUnitHour or NSCalendarUnitMinute
    val at = calendar.components(units, fromDate = NSDate.dateWithTimeIntervalSince1970(ms / 1000.0))
    return WallClock(at.year.toInt(), at.month.toInt(), at.day.toInt(), at.hour.toInt(), at.minute.toInt())
}
