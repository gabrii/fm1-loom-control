package com.gabrii.spool8.mirror

import androidx.compose.runtime.Immutable

/**
 * A part of the FM-1's screen that is drawn as one (a band, a pad): where it is, in the FM-1's pixels, its background
 * (RGB565) and its drawing: [words] from [from] on, as core/gfx_list.h describes them.
 */
@Immutable
class MirrorRegion(val x: Int, val y: Int, val w: Int, val h: Int, val background: Int, internal val words: ShortArray) {
    internal fun covers(o: MirrorRegion): Boolean = x <= o.x && y <= o.y && x + w >= o.x + o.w && y + h >= o.y + o.h
}

/** The screen as it is now: its regions, the later ones over the earlier. */
@Immutable
class MirrorPicture(val regions: List<MirrorRegion> = emptyList()) {

    /** What the FM-1 says in the place of its header just now ("MUTED T1"); null while it says nothing. */
    val message: MirrorRegion? = regions.firstOrNull { it.y == 0 && it.h == PAGE_TOP && it.words.isNotEmpty() }

    /** Where its page ends: at [PAGE_BOTTOM], or further down for one that is taller than the others (Grid). */
    val pageBottom: Int = regions.filter { it.y in PAGE_TOP until HINTS_TOP }.maxOfOrNull { it.y + it.h }?.coerceAtLeast(PAGE_BOTTOM) ?: PAGE_BOTTOM

    /** This picture with a frame's [count] words of [list] drawn over it. */
    fun with(list: ShortArray, count: Int): MirrorPicture {
        val out = regions.toMutableList()
        var i = 0
        while (i + HEAD <= count) {
            val end = i + 2 + (list[i + 1].toInt() and 0xFFFF)
            if (list[i].toInt() != GL_REGION || end > count) break
            val region = MirrorRegion(
                list[i + 2].toInt(), list[i + 3].toInt(), list[i + 4].toInt(), list[i + 5].toInt(),
                list[i + 6].toInt() and 0xFFFF, list.copyOfRange(i + HEAD, end),
            )
            out.removeAll { region.covers(it) }
            out.add(region)
            i = end
        }
        return MirrorPicture(out)
    }

    companion object {
        /** The FM-1's screen: so many pixels each way. */
        const val SIDE = 240

        /** Its page, under its header and over its knobs, which the core leaves to the app (core/plat_mir.h MIR_APP): see [pageBottom]. */
        const val PAGE_TOP = 20
        const val PAGE_BOTTOM = 158

        /** What its buttons do, in one line, wider than the FM-1's two. */
        const val HINTS_TOP = 224
        const val HINTS_WIDTH = 480
        private const val GL_REGION = 1
        private const val HEAD = 7
    }
}
