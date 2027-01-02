package com.gabrii.spool8.backup

import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.ProjectException
import com.gabrii.spool8.projects.ProjectSummary
import com.gabrii.spool8.projects.UsbProjects
import com.gabrii.spool8.samples.BankHeader
import com.gabrii.spool8.samples.BankSample
import com.gabrii.spool8.samples.ProjectSample
import com.gabrii.spool8.samples.SampleBank
import kotlinx.coroutines.CancellationException

/**
 * Whole backups as the website's backup page makes and restores them (base/web/backup/index.html with app/web/backup's
 * sections), over the cable: the firmware answers this on USB only.
 */
class UsbBackup(private val bank: SampleBank, private val card: CardFiles) : Fm1Backup {
    override suspend fun save(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray {
        val exchange = BackupExchange(line, WORDS)
        val isStandard = exchange.edition() == MirrorEdition.STANDARD
        val share = if (isStandard) BEFORE_SAMPLES else 1f
        val saved = exchange.save { onProgress(it * share) }
        // (the SD edition's samples are files on its card: a mark says that they aren't in it)
        val section = if (isStandard) {
            Loom8File.Section(Loom8File.BANK, samplesOn(line) { onProgress(share + it * (1 - share)) })
        } else {
            Loom8File.Section(Loom8File.FROM_SD, byteArrayOf(1))
        }
        onProgress(1f)
        return Loom8File.join(saved.image, listOf(section))
    }

    override suspend fun restore(
        line: Fm1Line,
        file: ByteArray,
        onAsked: () -> Unit,
        onProgress: (Float) -> Unit,
    ): String? {
        val backup = Loom8File.of(file)
        if (backup.isOneProject) {
            val project = backup.projects.first()
            return try {
                UsbProjects(bank, card).replace(line, project.slot, file, onAsked, onProgress)
            } catch (e: ProjectException) {
                throw BackupException(e.message.orEmpty(), e)
            }
        }
        val samples = backup.section(Loom8File.BANK)
        val own = samples?.let(::namesIn).orEmpty()
        val exchange = BackupExchange(line, WORDS)
        val isStandard = exchange.edition() == MirrorEdition.STANDARD
        val isTooMuch = isStandard && samples != null && samples.size > BankHeader.BANK
        val share = if (samples == null || isTooMuch) 1f else BEFORE_SAMPLES
        exchange.restore(backup, onAsked) { onProgress(it * share) }

        val said = when {
            isStandard && backup.section(Loom8File.FROM_SD) != null -> FROM_SD_TO_STANDARD
            isTooMuch -> tooMuch(samples.size)
            samples == null -> null
            else -> try {
                if (isStandard) {
                    bank.write(line, samples) { onProgress(share + it * (1 - share)) }
                    null
                } else {
                    val isFirst = BankToCard(card).write(line, samples) { onProgress(share + it * (1 - share)) }
                    if (own.isEmpty()) null else if (isFirst) ON_THE_CARD else ON_A_USED_CARD
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = if (e is LineLostException) "The FM-1 was disconnected." else e.message ?: "$NAME didn't take them."
                throw BackupException("$NAME restored the backup, but not the samples: $why Restore again to send them.", e)
            }
        }
        onProgress(1f)
        return said
    }

    override fun contentsOf(file: ByteArray): BackupContents {
        val backup = Loom8File.of(file)
        val samples = backup.section(Loom8File.BANK)?.let(::namesIn)
        return BackupContents(
            firmware = NAME,
            version = null, // (the file doesn't say)
            edition = when {
                backup.section(Loom8File.FROM_SD) != null -> MirrorEdition.SD_CARD
                samples != null || backup.section(Loom8File.ONE_PROJECT) != null -> MirrorEdition.STANDARD
                else -> null
            },
            projects = backup.summaries(samples.orEmpty()),
            presets = presetsIn(backup),
            kits = kitsIn(backup),
            samples = samples?.map { it.name },
            isOneProject = backup.isOneProject,
            notes = listOfNotNull(
                "It was made without the card in the FM-1, so it doesn't have every project. Restoring leaves the others as they are."
                    .takeIf { backup.isMissingParts && !backup.isOneProject },
                "It was saved while $NAME was playing, so changes it hadn't saved yet aren't in it.".takeIf { backup.wasPlaying },
            ),
            format = backup.projects.mapNotNull { it.format }.maxOrNull(),
        )
    }

    private suspend fun samplesOn(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray = try {
        bank.read(line, onProgress)
    } catch (e: CancellationException) {
        throw e
    } catch (e: LineLostException) {
        throw BackupException("The FM-1 was disconnected. Plug it in and ${WORDS.saveAgain}.", e)
    } catch (e: Exception) {
        throw BackupException(e.message ?: "$NAME couldn't read its samples.", e)
    }

    /** The user's own, by their places. */
    private fun namesIn(samples: ByteArray): List<BankSample> = try {
        bank.namesIn(samples).filter { it.place != null }
    } catch (e: Exception) {
        throw BackupException(e.message ?: "The samples in this backup are damaged.", e)
    }

    companion object {
        private val WORDS = BackupExchange.Words(saveAgain = "press Back up now again", restoreAgain = "press Restore again")

        /** The projects are some 20 to 90 KB, the samples up to 200, and slower. */
        internal const val BEFORE_SAMPLES = 0.25f

        private const val FROM_SD_TO_STANDARD =
            "The backup comes from $NAME SD, so its samples aren't in it: they are files on the card. Its sample tracks play what " +
                "the FM-1 has in its sample bank, and its multi tracks stay silent until you choose another engine."
        private const val ON_THE_CARD =
            "Its samples are on the card, in the /samples/LOOM-8 bank folder. Turn the FM-1 off and on to load them."
        private const val ON_A_USED_CARD =
            "Its samples are on the card, in the /samples/LOOM-8 bank folder. The card had other samples in use already, which " +
                "stay: if a track plays the wrong one, choose it again there."

        private fun tooMuch(size: Int): String {
            fun kb(bytes: Int) = (bytes - BankHeader.SIZE + 512) / 1024
            return "The samples in the backup take ${kb(size)} KB, and this $NAME's sample bank holds ${kb(BankHeader.BANK)} KB, so the " +
                "samples on the FM-1 stay as they are. To choose which of them to bring back, open the website's Samples page and " +
                "add this backup file there."
        }

        /** What the person should know of [file] when it was just saved. */
        fun notesOnSaved(file: Loom8File): List<String> = listOfNotNull(
            (
                "The card wasn't in the FM-1, so the projects on it were left out. This backup has the project in the FM-1's " +
                    "memory, your presets and your kits. To back up every project, put the card in, turn the FM-1 off and on, " +
                    "and back up again. If your card is a USB drive, plug the drive into your computer and copy its FM1 folder."
                ).takeIf { file.isMissingParts && !file.isOneProject },
            "Your samples are files on the card, so they aren't in it."
                .takeIf { file.section(Loom8File.FROM_SD) != null && !file.isOneProject },
            "The FM-1 was playing, so changes it hadn't saved yet aren't in it. To include them, stop it and back up again."
                .takeIf { file.wasPlaying },
        )
    }
}

/** Saved by itself, with what it plays. */
internal val Loom8File.isOneProject: Boolean
    get() = section(Loom8File.ONE_PROJECT) != null && projects.isNotEmpty()

/** The projects in it. [bank]: the samples of the FM-1 it comes from, or of the file. */
internal fun Loom8File.summaries(bank: List<BankSample>): List<ProjectSummary> {
    val slot = section(Loom8File.ONE_PROJECT)?.let(ProjectSection::slotIn)
    return projects.map { it.summary(needsOf(it, bank)).copy(slot = slot ?: it.slot) }
}

/** What [project], one of its own, needs on an FM-1, by what the file says of it or else by [bank]. */
internal fun Loom8File.needsOf(project: Loom8Project, bank: List<BankSample>): List<ProjectSample> =
    section(Loom8File.ONE_PROJECT)?.takeIf { section(Loom8File.CARD_TABLES) == null }?.let(ProjectSection::samplesIn)
        ?: project.needs(bank)
