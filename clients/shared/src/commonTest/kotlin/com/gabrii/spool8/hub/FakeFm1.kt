package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.BackupContents
import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileExchange
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.ProjectSummary
import com.gabrii.spool8.samples.MissingSample
import com.gabrii.spool8.samples.ProjectSample
import com.gabrii.spool8.samples.SoundKind
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.yield

internal val SPOOL8 = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48", edition = MirrorEdition.STANDARD)
internal val SPOOL8_SD = SPOOL8.copy(edition = MirrorEdition.SD_CARD)
internal val FELUCCA = Fm1Firmware(FirmwareMaker.MVAVE, "Felucca", "1.0.3")

/** The way to an FM-1, and whether its cable is in. [line]: a new one for each use, or none that anything is sent on. */
internal class FakeAccess(private val line: ((LineUse) -> Fm1Line)? = null) : Fm1Access {
    override val transport = MutableStateFlow(ActiveFm1Transport.USB)
    override val isTaken = MutableStateFlow(false)
    val firmware = MutableStateFlow<Fm1Firmware?>(SPOOL8)
    val uses = ArrayList<LineUse>()

    override suspend fun <T> use(use: LineUse, work: suspend Fm1Line.() -> T): T {
        yield()
        if (isTaken.value) throw LineBusyException()
        if (transport.value == ActiveFm1Transport.NONE) throw LineLostException()
        uses += use
        if (use == LineUse.ALONE) isTaken.value = true
        try {
            return (line?.invoke(use) ?: NoLine(transport.value)).work()
        } finally {
            if (use == LineUse.ALONE) isTaken.value = false
        }
    }

    fun unplug() {
        transport.value = ActiveFm1Transport.NONE
        firmware.value = null
    }

    fun plugIn(runs: Fm1Firmware? = SPOOL8, on: ActiveFm1Transport = ActiveFm1Transport.USB) {
        transport.value = on
        firmware.value = runs
    }

    /** What the line does when somebody talks on it. */
    suspend fun talk() {
        yield()
        if (transport.value == ActiveFm1Transport.NONE) throw LineLostException()
    }
}

private class NoLine(override val transport: ActiveFm1Transport) : Fm1Line {
    override fun nowMs() = 0L
    override fun send(message: ByteArray) = error("nothing is sent here")
    override suspend fun next(timeoutMs: Long): ByteArray? = null
    override fun forget() = Unit
    override suspend fun pause(ms: Long) = Unit
    override suspend fun awaitRestart(timeoutMs: Long) = false
}

internal fun project(slot: Int, checksum: Long, bpm: Float = 120f, samples: List<String> = emptyList()) =
    ProjectSummary(slot, bpm, scenes = 4, bytes = 1000, checksum, samples)

/** A file for [FakeFiles]: its projects in words. */
internal fun fileOf(vararg projects: ProjectSummary, isOne: Boolean = projects.size == 1, firmware: String = "SPOOL-8"): ByteArray =
    (listOf("${if (isOne) "one" else "all"}|$firmware") + projects.map { "${it.slot}|${it.checksum}|${it.bpm}|${it.samples.joinToString(",")}" })
        .joinToString("\n").encodeToByteArray()

internal val FULL = "full".encodeToByteArray()

internal class FakeFiles : HubFiles {
    /** What the FM-1 has. */
    val samples = mutableSetOf("kick")
    var notes = emptyList<String>()
    var savedNotes = emptyList<String>()
    var seesSamples = true

    /** How the projects in every file are written. */
    var format: Int? = 40

    /** Copies that have this in them didn't come out right. */
    var badCopy: String? = null

    override fun contentsOf(file: ByteArray): BackupContents {
        val lines = file.decodeToString().lines()
        val (kind, firmware) = lines.first().split("|").takeIf { it.size == 2 } ?: throw BackupException("This isn't a backup.")
        val projects = lines.drop(1).map { line ->
            val (slot, checksum, bpm, samples) = line.split("|")
            project(slot.toInt(), checksum.toLong(), bpm.toFloat(), samples.split(",").filter { it.isNotEmpty() })
        }
        return BackupContents(firmware, "0.47", MirrorEdition.STANDARD, projects, presets = 2, kits = 0, samples = null, kind == "one", notes, format)
    }

    override fun oneProject(file: ByteArray, slot: Int) = fileOf(contentsOf(file).projects.single { it.slot == slot })

    override fun notesOnSaved(file: ByteArray) = savedNotes

    override suspend fun missingSamples(line: Fm1Line, edition: MirrorEdition, file: ByteArray) =
        contentsOf(file).projects.single().samples.filterNot { it in samples }
            .map { MissingSample(ProjectSample(SoundKind.USER, 1, it), MissingSample.Why.GONE) }.takeIf { seesSamples }

    override fun isSameProject(one: ByteArray, other: ByteArray): Boolean =
        one.contentEquals(other) && badCopy?.let { it in one.decodeToString() } != true

    override fun fullBackup(name: String, file: ByteArray): NewEntry? = if (file.decodeToString().startsWith("full")) fullEntry(name) else null
}

internal fun fullEntry(name: String) = NewEntry(EntryKind.FULL_BACKUP, name, firmware = "", version = null, edition = null, contents = listOf("1 MB"))

internal class FakeExchange : FileExchange {
    val given = ArrayList<String>()
    var toTake: TakenFile? = null

    override suspend fun give(name: String, bytes: ByteArray): Boolean {
        given += name
        return true
    }

    override suspend fun take(): TakenFile? = toTake
}

/** Lets everything go on until nothing does. */
internal suspend fun settle() = repeat(300) { yield() }
