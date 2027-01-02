package com.gabrii.spool8.theme

import com.gabrii.spool8.protocol.LcpConstants.Rgb8

/** A theme that the app has, by an [id] of its own: a name can change, and two themes can have the same. */
data class AppTheme(
    val id: String,
    val theme: FmTheme,
    val label: String = theme.name,
    /** Who made it, when that wasn't the FM-1's makers or the app's user. */
    val by: String? = null,
)

/** The themes that come with the app. */
object Themes {
    val TAPE_DECK = AppTheme(
        id = "tape_deck",
        label = "Tape Deck",
        theme = theme(
            "tape deck", tint = 6, mid = 9,
            "24,18,14 44,34,26 70,56,42 74,60,46 120,100,80 190,170,140 244,230,200 150,130,104 230,70,40 150,250,40",
            "230,180,50 214,96,48 160,170,70 70,170,160 110,150,200 180,110,150 210,170,120 150,190,150",
        ),
    )
    val BLUEPRINT = AppTheme(
        id = "blueprint",
        label = "Blueprint",
        theme = theme(
            "blueprint", tint = 7, mid = 11,
            "16,48,104 24,62,128 40,84,156 60,100,170 110,140,200 170,195,235 240,246,255 130,160,215 255,110,90 240,110,255",
            "255,150,190 120,240,230 255,200,80 180,240,120 255,170,110 210,180,255 240,120,120 200,230,200",
        ),
    )

    /** The default. */
    val BW = AppTheme(
        id = "bw",
        label = "B/W",
        theme = theme(
            "b/w", tint = 6, mid = 9,
            "0,0,0 30,30,34 58,58,64 60,60,66 96,96,102 150,150,156 235,235,238 130,130,138 232,44,38 150,250,40",
            "255,92,170 40,204,192 244,200,60 104,152,255 255,136,64 40,175,80 178,136,255 214,176,136",
        ),
    )

    /** samfleury's, with five colors lighter and the lines darker, so that all of it can be read. */
    val POUNAMU = AppTheme(
        id = "pounamu",
        by = "samfleury",
        theme = theme(
            "pounamu", tint = 8, mid = 4,
            "39,49,28 50,62,36 26,31,22 96,92,72 217,199,174 217,199,174 228,215,197 217,199,174 240,88,80 232,100,24",
            "216,124,112 172,216,92 107,167,216 194,137,86 176,155,55 40,160,200 184,132,176 168,185,203",
        ),
    )

    /** The FM-1's own three, in the order of its slots. They stay as they are: editing one makes a copy. */
    val originals: List<AppTheme> = listOf(TAPE_DECK, BLUEPRINT, BW)

    /** What the app has from the start. Not all of it stays as it is ([originals]). */
    val shipped: List<AppTheme> = originals + POUNAMU

    fun original(id: String?): AppTheme? = originals.firstOrNull { it.id == id }

    /** The APC's colors picked by hand for the originals' inks, or null for other inks. */
    internal fun pickedPads(theme: FmTheme): List<Int>? = PICKED_PADS[theme.ink]

    private val PICKED_PADS: Map<List<Rgb8>, List<Int>> = mapOf(
        TAPE_DECK.theme.ink to listOf(13, 9, 16, 36, 40, 56, 8, 20),
        BLUEPRINT.theme.ink to listOf(56, 32, 12, 16, 9, 48, 4, 28),
        BW.theme.ink to listOf(56, 36, 13, 41, 9, 21, 48, 8),
    )

    private fun theme(name: String, tint: Int, mid: Int, colors: String, inks: String): FmTheme =
        FmTheme.make(name, "$colors $inks".split(' ').map(::rgb), tint, mid)

    private fun rgb(text: String): Rgb8 = text.split(',').map { it.toInt() }.let { (r, g, b) -> Rgb8(r, g, b) }
}
