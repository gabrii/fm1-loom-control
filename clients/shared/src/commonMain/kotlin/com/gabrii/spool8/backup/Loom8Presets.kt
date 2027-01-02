package com.gabrii.spool8.backup

import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8

// The presets and kits that a backup holds, counted as the firmware counts them when it loads them (app/project.c:
// presets_load, kits_at, preset_len). Their formats: 19 moved the presets to parts of their own, 32 in each.

/** How many user presets [file] holds. */
internal fun presetsIn(file: Loom8File): Int {
    val old = file.parts.firstOrNull()?.data?.takeIf { it.size >= 4 && it.u32(0) in 6L..18L && kitsIn(it) != null }
    val counted = listOfNotNull(old).map { it to 16 } +
        file.parts.drop(FIRST_PRESETS).map { it.data }.filter { it.size >= 4 && it.u32(0) >= 19L }.map { it to 32 }
    return counted.sumOf { (part, most) ->
        val length = presetLength(part.u32(0).toInt())
        (0 until most).count { k ->
            val at = 4 + k * length
            at + length <= part.size && part[at] != 0.toByte() && part.u8(at + NAME_LENGTH) < ENGINES
        }
    }
}

/** How many user kits [file] holds. */
internal fun kitsIn(file: Loom8File): Int {
    val part = file.parts.firstOrNull()?.data ?: return 0
    val kits = kitsIn(part) ?: return 0
    return (0 until kits.count).count { k ->
        val at = kits.from + k * kits.length
        part[at] != 0.toByte() && part.u8(at + NAME_LENGTH) == DRUM_ENGINE
    }
}

private class Kits(val from: Int, val count: Int, val length: Int)

/** Null for a format that isn't known: its size isn't what it should be. */
private fun kitsIn(part: ByteArray): Kits? {
    if (part.size < 4) return null
    val format = part.u32(0)
    if (format !in 6L..21L) return null
    val from = if (format >= 19) 4 else 4 + 16 * presetLength(format.toInt())
    val length = if (format >= 21) 343 else if (format >= 17) 321 else 315
    val count = if (format < 8) 0 else if (format < 11) 4 else 8
    return Kits(from, count, length).takeIf { part.size == from + count * length }
}

private fun presetLength(format: Int): Int = when {
    format >= 20 -> 93
    format >= 17 -> 79
    format == 16 -> 69
    format == 15 -> 64
    format == 14 -> 63
    format == 13 -> 59
    format == 12 -> 55
    format >= 9 -> 53
    else -> 52
}

private const val FIRST_PRESETS = 22
private const val NAME_LENGTH = 12
private const val ENGINES = 15
private const val DRUM_ENGINE = 8
