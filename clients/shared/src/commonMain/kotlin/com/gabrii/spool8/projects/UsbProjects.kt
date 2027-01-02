package com.gabrii.spool8.projects

import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.backup.BackupExchange
import com.gabrii.spool8.backup.BankToCard
import com.gabrii.spool8.backup.CardTables
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.Loom8Project
import com.gabrii.spool8.backup.NAME
import com.gabrii.spool8.backup.ProjectSamples
import com.gabrii.spool8.backup.summary
import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.samples.BankSample
import com.gabrii.spool8.samples.SampleBank
import kotlinx.coroutines.CancellationException

/**
 * Projects one by one over the backup protocol, for firmware that has nothing better. It is made for whole backups, and it
 * shows:
 * - It works over USB only, and with projects 1 to 3 only: the SD edition's others stay on its card.
 * - Every list and every read is a whole backup, and the FM-1 plays on meanwhile.
 * - A write is a restore that leaves the rest out. The FM-1 must be stopped, asks the person on its screen each time, for up to a
 *   minute, and reloads everything after: what the open project hadn't saved is gone. It doesn't restart. Nothing else gets an
 *   answer meanwhile, so the line has to be for this alone.
 * - Firmware from before 2026-12-12 doesn't take a write: it refuses what leaves parts out, and nothing changes.
 * - Which project is open, and whether it has changes, isn't told.
 */
class UsbProjects(private val bank: SampleBank, private val card: CardFiles) : Fm1Projects {
    /** Without the slots that the FM-1 couldn't reach, its card being out. */
    override suspend fun list(line: Fm1Line): List<ProjectSlot> = inItsWords {
        val exchange = BackupExchange(line, WORDS)
        val edition = exchange.edition()
        val saved = exchange.save {}
        val projects = (0 until Loom8File.PROJECTS).filter(saved::isProjectKnown).associateWith(saved::project)
        val here = if (edition == MirrorEdition.STANDARD) bankFor(line, projects.values.filterNotNull()) else emptyList()
        projects.map { (slot, project) ->
            val samples = when {
                project == null -> emptyList()
                edition == MirrorEdition.STANDARD -> ProjectSamples.of(project, here).names
                else -> tablesOf(line, slot).paths
            }
            ProjectSlot(slot, project?.summary(samples))
        }
    }

    override suspend fun read(line: Fm1Line, slot: Int, onProgress: (Float) -> Unit): ByteArray = inItsWords {
        requireSlot(slot)
        val exchange = BackupExchange(line, WORDS)
        val edition = exchange.edition()
        val saved = exchange.save(onProgress)
        val project = saved.project(slot) ?: throw ProjectException(
            "Project ${slot + 1} is empty${if (saved.isMissingParts) " or out of reach" else ""}, so there is nothing to save.",
        )
        val sections = if (edition == MirrorEdition.STANDARD) {
            val samples = ProjectSamples.of(project, bankFor(line, listOf(project)))
            listOf(Loom8File.Section(Loom8File.ONE_PROJECT, samples.toSection(slot)))
        } else {
            val tables = tablesOf(line, slot)
            listOf(
                Loom8File.Section(Loom8File.ONE_PROJECT, ProjectSamples.ofFiles(tables.paths).toSection(slot)),
                Loom8File.Section(Loom8File.CARD_TABLES, tables.toSection()),
                Loom8File.Section(Loom8File.FROM_SD, byteArrayOf(1)),
            )
        }
        onProgress(1f)
        Loom8File.join(saved.imageOf(slot), sections)
    }

    override suspend fun write(line: Fm1Line, slot: Int, file: ByteArray, onProgress: (Float) -> Unit) {
        write(line, slot, file, {}, onProgress)
    }

    /**
     * As [Fm1Projects.write]. [onAsked]: the FM-1 asks the person on its screen now, where SEL is yes. Gives back what they should
     * know after, such as the samples it doesn't find here.
     */
    suspend fun write(
        line: Fm1Line,
        slot: Int,
        file: ByteArray,
        onAsked: () -> Unit,
        onProgress: (Float) -> Unit,
    ): String? = inItsWords {
        requireSlot(slot)
        val from = Loom8File.of(file)
        val project = from.projects.singleOrNull() ?: throw ProjectException(
            if (from.projects.isEmpty()) "There is no project in this file." else "There is more than one project in this file.",
        )
        val exchange = BackupExchange(line, WORDS)
        val edition = exchange.edition()
        exchange.restore(Loom8File.of(from.imageOf(project.slot, slot)), onAsked, onProgress)
        try {
            if (edition == MirrorEdition.STANDARD) lookInTheBank(line, project, from) else putTables(line, slot, project, from)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val why = if (e is LineLostException) "The FM-1 was disconnected." else e.message ?: "$NAME didn't answer."
            throw ProjectException("Project ${slot + 1} is on the FM-1, but its samples couldn't be looked up: $why Try again.", e)
        }
    }

    private suspend fun lookInTheBank(line: Fm1Line, project: Loom8Project, from: Loom8File): String? {
        if (from.section(Loom8File.FROM_SD) != null) {
            return "It comes from $NAME SD, whose samples are files on its card. Choose samples for its tracks again."
        }
        val samples = from.section(Loom8File.ONE_PROJECT)?.let(ProjectSamples::read)
            ?: ProjectSamples.of(project, from.section(Loom8File.BANK)?.let(bank::namesIn).orEmpty())
        if (samples.names.isEmpty()) return null
        val missing = samples.missingIn(bank.names(line))
        if (missing.isEmpty()) return null
        return "It plays samples that aren't in the same place on this FM-1: ${listed(missing)}. " +
            "Choose them again on its tracks, or add them on the samples page first."
    }

    private suspend fun putTables(line: Fm1Line, slot: Int, project: Loom8Project, from: Loom8File): String? {
        val tables = from.section(Loom8File.CARD_TABLES)?.let(CardTables::read)
        if (tables == null) {
            return "Its samples aren't in the file. If its tracks play the wrong ones, choose them again."
                .takeIf { project.samples?.isEmpty() != true }
        }
        card.makeFolder(line, "${BankToCard.CARD_FOLDER}/$TAB")
        card.write(line, tablePath(TAB, slot), tables.tab) {}
        card.makeFolder(line, "${BankToCard.CARD_FOLDER}/$INST")
        card.write(line, tablePath(INST, slot), tables.inst) {}
        val missing = tables.paths.filter { card.stat(line, it) == null }
        return "Turn the FM-1 off and on to load its samples." +
            if (missing.isEmpty()) "" else " These aren't on the card: ${listed(missing.map { it.substringAfterLast('/') })}."
    }

    private suspend fun tablesOf(line: Fm1Line, slot: Int): CardTables {
        suspend fun file(what: String): ByteArray {
            val path = tablePath(what, slot)
            return if (card.stat(line, path) == null) ByteArray(0) else card.read(line, path) {}
        }
        return CardTables(file(TAB), file(INST))
    }

    /** The samples on the FM-1, when any of [projects] plays one. */
    private suspend fun bankFor(line: Fm1Line, projects: List<Loom8Project>): List<BankSample> =
        if (projects.any { !it.samples.isNullOrEmpty() }) bank.names(line) else emptyList()

    private fun requireSlot(slot: Int) {
        if (slot !in 0 until Loom8File.PROJECTS) {
            throw ProjectException("This $NAME can only save and load projects 1 to ${Loom8File.PROJECTS} from here.")
        }
    }

    private companion object {
        val WORDS = BackupExchange.Words(saveAgain = "try again", restoreAgain = "try again")

        const val TAB = "TAB"
        const val INST = "INST"

        fun tablePath(what: String, slot: Int) = "${BankToCard.CARD_FOLDER}/$what/PROJ${slot + 1}"

        fun listed(names: List<String>): String =
            if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()

        suspend fun <T> inItsWords(work: suspend () -> T): T = try {
            work()
        } catch (e: BackupException) {
            throw ProjectException(e.message.orEmpty(), e)
        } catch (e: LineLostException) {
            throw ProjectException("The FM-1 was disconnected. Plug it in and try again.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProjectException) {
            throw e
        } catch (e: Exception) { // (the samples' and the card's own)
            throw ProjectException(e.message ?: "$NAME couldn't read its samples. Try again.", e)
        }
    }
}
