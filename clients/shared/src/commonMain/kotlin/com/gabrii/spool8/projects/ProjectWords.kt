package com.gabrii.spool8.projects

import com.gabrii.spool8.samples.MissingSample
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

/** What an FM-1 doesn't have for a project that is to go there. */
internal fun List<MissingSample>.inWords(): List<String> {
    fun names(why: MissingSample.Why) = filter { it.why == why }.map { it.sample.name }.distinct().ifEmpty { null }?.let(::listed)
    return listOfNotNull(
        names(MissingSample.Why.GONE)?.let { "This FM-1 doesn't have these samples that it plays: $it. Another one may sound in their place, or none." },
        names(MissingSample.Why.ELSEWHERE)?.let { "This FM-1 has these in another place, where the project doesn't look for them: $it. Choose them again on its tracks." },
        names(MissingSample.Why.CHANGED)?.let { "This FM-1 has other samples with these names: $it. They may sound different." },
    )
}

/** "vox, kick 2 and 3 more". */
internal fun listed(names: List<String>, most: Int = 6): String = when {
    names.size > most -> names.take(most - 1).joinToString() + " and ${names.size - most + 1} more"
    names.size < 2 -> names.joinToString()
    else -> names.dropLast(1).joinToString() + " and " + names.last()
}
