package com.gabrii.spool8.projects

import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.SavedBackup
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.samples.SampleBank
import com.gabrii.spool8.samples.SamplesException

/**
 * What a whole backup holds, asked for piece by piece: the only way over Bluetooth, where the FM-1 doesn't send its backups. It may
 * play meanwhile. Putting one back needs the cable, but for its projects, which can be written one by one.
 */
class LinkBackup private constructor(
    /** What the firmware stores, in the order of [Loom8File.parts]. Null for what is left out. */
    private val objects: List<ByteArray?>,
    private val isFromSd: Boolean,
    private val wasPlaying: Boolean,
    private val unsaved: Int?,
) {
    /** The `.loom8` file. [samples]: a standard edition's bank ([com.gabrii.spool8.samples.SampleBank.read]), if it was read too. */
    fun toFile(samples: ByteArray? = null): ByteArray {
        val section = when {
            isFromSd -> Loom8File.Section(Loom8File.FROM_SD, byteArrayOf(1))
            samples != null -> Loom8File.Section(Loom8File.BANK, samples)
            else -> null
        }
        return Loom8File.join(Loom8File.imageOf(objects, wasPlaying), listOfNotNull(section))
    }

    /** What the person should know of [file], which [toFile] made: what it lacks. */
    fun notesOn(file: Loom8File): List<String> = UsbBackup.notesOnSaved(file) + listOfNotNull(
        "It has projects 1 to 3. Projects 4 to 16 stay on the card: save them one by one.".takeIf { isFromSd },
        "Your samples aren't in it. To save them too, back up with a cable."
            .takeIf { !isFromSd && file.section(Loom8File.BANK) == null },
        unsaved?.let { "Project ${it + 1} has changes that weren't saved on the FM-1. They aren't in it." }.takeIf { !wasPlaying },
    )

    companion object {
        /** For the person, before one is put back over Bluetooth. */
        const val NEEDS_CABLE = "Restoring a whole backup needs the USB cable. Over Bluetooth you can put back its projects one by one: " +
            "download it, and add the file on the Projects page."

        /** For an older firmware: it tells nothing of this over Bluetooth. */
        const val OLDER = "Update SPOOL-8 on the FM-1 to back it up over Bluetooth. Or connect it with the USB cable."

        /**
         * All that a backup over the cable has, a standard edition's samples too. [line] is for this alone: a link that goes is waited
         * for, and the rest is read then. Throws [BackupException].
         */
        suspend fun save(line: Fm1Line, bank: SampleBank, onProgress: (Float) -> Unit): SavedBackup = try {
            if (!ProjTalk.isKnown(PatientLine(line))) throw BackupException(OLDER)
            val isSd = ProjTalk.about(line) { fm1.isSd }
            val share = if (isSd) 1f else UsbBackup.BEFORE_SAMPLES
            val backup = read(line) { onProgress(it * share) }
            val samples = if (isSd) null else bank.read(PatientLine(line)) { onProgress(share + it * (1 - share)) }
            val file = backup.toFile(samples)
            SavedBackup(file, backup.notesOn(Loom8File.of(file)))
        } catch (e: ProjectException) {
            throw BackupException(e.message.orEmpty(), e)
        } catch (e: SamplesException) {
            throw BackupException(e.message.orEmpty(), e)
        } catch (e: LineLostException) {
            throw BackupException("The FM-1 was disconnected. Connect it and try again.", e)
        }

        private val SLOTS = 0 until Loom8File.PROJECTS

        /** As the FM-1 has all of it at one moment: what is saved there meanwhile is read again. Throws [ProjectException]. */
        suspend fun read(line: Fm1Line, onProgress: (Float) -> Unit): LinkBackup {
            val have = HashMap<PartSum, ByteArray>()
            return ProjTalk.about(line) {
                repeat(READS) {
                    val stats = (SLOTS + Proj.SHARED).map { stat(it) }
                    val all = stats.sumOf { stat -> Proj.STORED.sumOf { stat.sums[it].length } }
                    val wanted = stats.flatMap { stat -> Proj.STORED.map { PartAt(stat.slot, it, stat.sums[it]) } }
                    fetchAhead(wanted, have) { onProgress(it.toFloat() / all) }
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

/** [line] for questions that may be asked twice: a link that went looks like an answer that got lost, once it is back. */
private class PatientLine(private val line: Fm1Line) : Fm1Line by line {
    override fun send(message: ByteArray) {
        try {
            line.send(message)
        } catch (_: LineLostException) {
            // ([next] finds out too, and waits)
        }
    }

    override suspend fun next(timeoutMs: Long): ByteArray? = try {
        line.next(timeoutMs)
    } catch (e: LineLostException) {
        if (!line.awaitRestart(PATIENCE_MS)) throw e
        null
    }

    private companion object {
        const val PATIENCE_MS = 60_000L
    }
}
