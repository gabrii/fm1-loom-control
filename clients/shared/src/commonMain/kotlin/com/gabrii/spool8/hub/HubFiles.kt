package com.gabrii.spool8.hub

import com.gabrii.spool8.backup.BackupContents
import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.backup.Fm1Backup
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.ProjectSection
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.backup.needsOf
import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.partsFor
import com.gabrii.spool8.projects.projectsOwn
import com.gabrii.spool8.samples.BankSample
import com.gabrii.spool8.samples.MissingSample
import com.gabrii.spool8.samples.SampleBank
import com.gabrii.spool8.samples.missingFrom

/** What the pages ask of a file: one they have, or one from outside. */
interface HubFiles {
    /** As [Fm1Backup.contentsOf]. */
    fun contentsOf(file: ByteArray): BackupContents

    /** What the person should know of a whole backup that was just made. */
    fun notesOnSaved(file: ByteArray): List<String>

    /** The project in [slot] of the whole backup [file], as a file with that one alone. */
    fun oneProject(file: ByteArray, slot: Int): ByteArray

    /**
     * What [file]'s project plays that the FM-1 at [line] doesn't have, or not as the project knows it. Null when that can't be seen:
     * the FM-1 tells what is on its card over USB only.
     */
    suspend fun missingSamples(line: Fm1Line, edition: MirrorEdition, file: ByteArray): List<MissingSample>?

    /** Whether [one] and [other], files with one project each, have the very same one: byte for byte, and with the same samples. */
    fun isSameProject(one: ByteArray, other: ByteArray): Boolean

    /** What the library says of a full backup called [name], or null when [file] isn't one. */
    fun fullBackup(name: String, file: ByteArray): NewEntry?
}

/** `.loom8` files, as the app has them. [fullBackupOf]: as [HubFiles.fullBackup]. */
class Loom8Files(
    private val backup: Fm1Backup,
    private val bank: SampleBank,
    private val card: CardFiles,
    private val fullBackupOf: (name: String, file: ByteArray) -> NewEntry? = { _, _ -> null },
) : HubFiles {
    override fun contentsOf(file: ByteArray) = backup.contentsOf(file)
    override fun notesOnSaved(file: ByteArray) = UsbBackup.notesOnSaved(Loom8File.of(file))
    override fun fullBackup(name: String, file: ByteArray) = fullBackupOf(name, file)

    override fun oneProject(file: ByteArray, slot: Int): ByteArray {
        val whole = Loom8File.of(file)
        val project = whole.project(slot) ?: throw BackupException("Project ${slot + 1} isn't in this file.")
        val sections = listOfNotNull(
            Loom8File.Section(Loom8File.ONE_PROJECT, ProjectSection.of(slot, whole.needsOf(project, whole.bank()))),
            // (which of the card's files it plays isn't in a whole backup)
            whole.section(Loom8File.FROM_SD)?.let { Loom8File.Section(Loom8File.FROM_SD, it) },
        )
        return Loom8File.join(whole.imageOf(slot), sections)
    }

    override fun isSameProject(one: ByteArray, other: ByteArray): Boolean {
        if (one.contentEquals(other)) return true
        // (saved from another place, or with another clock on the FM-1, it is the same project)
        val files = listOf(Loom8File.of(one), Loom8File.of(other))
        val isFromSd = files.map { it.section(Loom8File.FROM_SD) != null }
        val (a, b) = files.zip(isFromSd) { file, isSd -> file.partsFor(isSd).let { listOf(projectsOwn(it[0])) + it.drop(1) } }
        val (samples, others) = files.map { it.needsOf(it.projects.single(), it.bank()) }
        return isFromSd[0] == isFromSd[1] && samples == others && a.zip(b).all { (x, y) -> x.contentEquals(y) }
    }

    override suspend fun missingSamples(line: Fm1Line, edition: MirrorEdition, file: ByteArray): List<MissingSample>? {
        val from = Loom8File.of(file)
        val needs = from.needsOf(from.projects.single(), from.bank())
        val isFromSd = from.section(Loom8File.FROM_SD) != null
        return when {
            needs.isEmpty() -> emptyList()
            // (one edition's are files on a card, and the other's are in its memory)
            isFromSd != (edition == MirrorEdition.SD_CARD) -> needs.map { MissingSample(it, MissingSample.Why.GONE) }
            isFromSd && line.transport == ActiveFm1Transport.BLUETOOTH -> null
            isFromSd -> missingFrom(line, card, needs)
            else -> missingFrom(bank.names(line), needs)
        }
    }

    /** The user's samples in a standard edition's backup. */
    private fun Loom8File.bank(): List<BankSample> = section(Loom8File.BANK)?.let(bank::namesIn).orEmpty()
}
