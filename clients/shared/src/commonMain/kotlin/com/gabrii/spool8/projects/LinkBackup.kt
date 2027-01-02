package com.gabrii.spool8.projects

import com.gabrii.spool8.link.Fm1Line

/**
 * What a whole backup holds, asked for piece by piece: the only way over Bluetooth, where the FM-1 doesn't send its backups. It may
 * play meanwhile. Putting one back needs the cable, but for its projects, which can be written one by one.
 */
class LinkBackup private constructor(
    /** What the firmware stores, in the order a `.loom8` file has it (app/app.h APP_BACKUP_OBJS). Null for what is left out. */
    val objects: List<ByteArray?>,
    val isFromSd: Boolean,
    val wasPlaying: Boolean,
    private val isCardOut: Boolean,
    private val unsaved: Int?,
) {
    /**
     * What it lacks, for the person. [hasSamples]: the caller has read the sample bank besides (standard edition), and puts it into
     * the file, where section LSMP is for it.
     */
    fun lacks(hasSamples: Boolean = false): List<String> = buildList {
        if (isCardOut) {
            add(
                "The card wasn't in the FM-1, so the projects on it were left out. This backup has the project in the FM-1's memory, " +
                    "your presets and your kits.",
            )
        }
        if (isFromSd) {
            add("It has projects 1 to 3. Projects 4 to 16 stay on the card: save them one by one.")
            add("Your samples are files on the card, and aren't in it.")
        } else if (!hasSamples) {
            add("Your samples aren't in it. To save them too, back up with a cable.")
        }
        if (unsaved != null) add("Project ${unsaved + 1} has changes that weren't saved on the FM-1. They aren't in it.")
    }

    companion object {
        /** For the person, before one is put back over Bluetooth. */
        const val NEEDS_CABLE = "Restoring a whole backup needs a cable. Over Bluetooth you can put back its projects one by one."

        private val SLOTS = 0 until OneProjectFiles.PLACES

        /** As the FM-1 has all of it at one moment: what is saved there meanwhile is read again. Throws [ProjectException]. */
        suspend fun read(line: Fm1Line, onProgress: (Float) -> Unit): LinkBackup {
            val have = HashMap<PartSum, ByteArray>()
            return ProjTalk.about(line) {
                repeat(READS) {
                    val stats = (SLOTS + Proj.SHARED).map { stat(it) }
                    val all = stats.sumOf { stat -> Proj.STORED.sumOf { stat.sums[it].length } }
                    var before = 0
                    for (stat in stats) {
                        for (part in Proj.STORED) {
                            fetch(stat.slot, part, stat.sums[part], have) { onProgress((before + it).toFloat() / all) }
                            before += stat.sums[part].length
                        }
                    }
                    val isSame = stats.all { it.sums == stat(it.slot).sums }
                    val parts = stats.map { stat -> Proj.STORED.map { partOf(stat, it, have) } }
                    // (only the SD edition's projects are ever out of reach)
                    if (isSame && stats.indices.all { stats[it].isAway || null !in parts[it] }) {
                        val shared = parts.last()
                        return@about LinkBackup(
                            objects = listOf(shared[0]) + parts.dropLast(1).flatten() + shared.slice(1..2),
                            isFromSd = fm1.isSd,
                            wasPlaying = fm1.isPlaying,
                            isCardOut = stats.any { it.isAway },
                            unsaved = stats.find { it.isUnsaved }?.slot,
                        )
                    }
                }
                throw ProjRefusal(ProjOp.GET, ProjCode.BUSY)
            }
        }

        private const val READS = 4

        private fun partOf(stat: ProjStat, part: Int, have: Map<PartSum, ByteArray>): ByteArray? = when {
            stat.isAway -> null
            stat.sums[part].length == 0 -> EMPTY
            else -> have[stat.sums[part]]
        }
    }
}
