package com.gabrii.spool8.projects

import kotlin.math.roundToInt

/** What a list says of it: "124 BPM", "4 scenes", "Samples: kick 2, vox". */
internal fun ProjectSummary.inWords(): List<String> = listOfNotNull(
    bpm?.let { tempo ->
        val tenths = (tempo * 10).roundToInt()
        if (tenths % 10 == 0) "${tenths / 10} BPM" else "${tenths / 10}.${tenths % 10} BPM"
    },
    scenes?.let { if (it == 1) "1 scene" else "$it scenes" },
    // (the card's are whole paths)
    samples.takeIf { it.isNotEmpty() }?.joinToString(prefix = "Samples: ") { it.substringAfterLast('/') },
)
