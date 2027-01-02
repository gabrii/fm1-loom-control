package com.gabrii.spool8.projects

import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.Loom8Project
import com.gabrii.spool8.backup.ProjectSection
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.samples.BankSample
import com.gabrii.spool8.samples.ProjectSounds

/**
 * The project in [slot] as a `.loom8` file with it alone, as the website's page makes them: [parts] are the 8 that go over the
 * link. [bank]: the samples of the FM-1 it comes from (standard edition).
 */
internal fun oneProjectFile(
    slot: Int,
    parts: List<ByteArray>,
    isSd: Boolean,
    wasPlaying: Boolean = false,
    bank: List<BankSample> = emptyList(),
): ByteArray {
    val own = parts.slice(Proj.STORED)
    val image = if (slot < Loom8File.PROJECTS) {
        Loom8File.imageOf(slot, own, wasPlaying)
    } else {
        // (slots 4 to 16 have no place of their own in a file: they share the first one)
        Loom8File.imageOf(0, listOf(Loom8Project.settingsFor(own[0], slot, 0)) + own.drop(1), wasPlaying)
    }
    val sections = if (isSd) {
        val tables = CardTables.ofPart(parts[Proj.NAMES])
        listOf(
            Loom8File.Section(Loom8File.ONE_PROJECT, ProjectSection.of(slot, ProjectSounds.ALL_ON_CARD.onCard(tables))),
            Loom8File.Section(Loom8File.CARD_TABLES, tables.toSection()),
            Loom8File.Section(Loom8File.FROM_SD, byteArrayOf(1)),
        )
    } else {
        listOf(Loom8File.Section(Loom8File.ONE_PROJECT, ProjectSection.of(slot, Loom8Project(slot, own).needs(bank))))
    }
    return Loom8File.join(image, sections)
}

/** [file], which has one project in it. Throws [ProjectException] ([ProjectProblem.NOT_A_PROJECT]) for any other. */
internal fun oneProjectIn(file: ByteArray): Loom8File {
    val from = try {
        Loom8File.of(file)
    } catch (e: BackupException) {
        throw ProjectException(e.message.orEmpty(), ProjectProblem.NOT_A_PROJECT, e)
    }
    if (from.projects.size == 1) return from
    throw ProjectException(
        if (from.projects.isEmpty()) "There is no project in this file." else "There is more than one project in this file.",
        ProjectProblem.NOT_A_PROJECT,
    )
}

/** The 8 parts that its one project goes over the link in, to the slot of any FM-1 of the edition that [isSd] says. */
internal fun Loom8File.partsFor(isSd: Boolean): List<ByteArray> {
    val project = projects.single()
    val settings = Loom8Project.settingsFor(project.parts[0], project.slot, 0)
    val tables = section(Loom8File.CARD_TABLES)?.takeIf { isSd }?.let(CardTables::ofSection)
    return listOf(settings) + project.parts.drop(1) + (tables?.toPart() ?: EMPTY)
}
