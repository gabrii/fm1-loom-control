package com.gabrii.spool8.backup

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.card.Fm1CardFiles
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.samples.Fm1SampleBank
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** The file without an FM-1, against what the website's own code makes of the same files (tests/host/app_backup.sh). */
class Loom8FileTest {
    private val backups = UsbBackup(Fm1SampleBank(), Fm1CardFiles())

    private fun sayOf(file: ByteArray): String = try {
        Loom8File.of(file)
        ""
    } catch (e: BackupException) {
        e.message!!
    }

    @Test
    fun everyFileIsReadAndMadeAgainAsItWas() {
        for (name in BackupVectors.files.keys) {
            val bytes = vector(name)
            val file = Loom8File.of(bytes)
            assertArrayEquals(bytes, Loom8File.join(file.image, file.sections))
            if (file.parts.size == 24) {
                val parts = file.parts.map { part -> part.data.takeIf { !part.isLeftOut } }
                assertArrayEquals(file.image, Loom8File.imageOf(parts, file.wasPlaying))
            }
        }
    }

    @Test
    fun theProjectsInAFileAreThePages() {
        for ((name, listed) in BackupVectors.projects) {
            val said = Loom8File.of(vector(name)).projects.joinToString("; ") {
                val bpm = it.bpm.toString().removeSuffix(".0")
                "${it.slot + 1}: $bpm BPM, ${it.scenes} scene${if (it.scenes == 1) "" else "s"}"
            }
            assertEquals(name, listed, said)
        }
    }

    @Test
    fun oneCutShortAnywhereIsRefusedInTheSameWords() {
        for ((name, runs) in BackupVectors.cut) {
            val file = vector(name)
            assertEquals(name, file.size - 1, runs.last().to)
            for (run in runs) {
                for (n in listOf(run.from, (run.from + run.to) / 2, run.to)) assertEquals("$name, $n bytes", run.said, sayOf(file.copyOf(n)))
            }
        }
    }

    @Test
    fun oneWithAByteChangedAnywhereIsRefusedInTheSameWords() {
        for ((name, runs) in BackupVectors.changed) {
            val file = vector(name)
            assertEquals(name, file.size - 1, runs.last().to)
            for (run in runs) {
                for (at in listOf(run.from, (run.from + run.to) / 2, run.to)) {
                    val changed = file.copyOf()
                    changed[at] = (changed.u8(at) xor 4).toByte()
                    assertEquals("$name, byte $at", run.said, sayOf(changed))
                }
            }
        }
    }

    @Test
    fun whatIsNotABackupIsRefusedInTheSameWords() {
        for ((said, hex) in BackupVectors.refused) {
            assertEquals(said, sayOf(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()))
        }
    }

    @Test
    fun aProjectAloneIsTheSameImageAsThePages() {
        for (m in BackupVectors.moved) {
            val image = Loom8File.of(vector(m.file)).imageOf(m.from, m.to)
            val what = "${m.file} ${m.from} to ${m.to}"
            assertEquals(what, m.size, image.size)
            assertEquals(what, m.sum, crc32(image, 0, image.size - 4))
            val alone = Loom8File.of(image)
            assertEquals(what, listOf(m.to), alone.projects.map { it.slot }.ifEmpty { listOf(m.to) })
            assertEquals(what, 17, alone.parts.count { it.isLeftOut })
        }
    }

    /** The SD edition writes a project's slot into it, and takes no other slot's in slot 1. */
    @Test
    fun aProjectThatMovesForgetsItsSlot() {
        val file = Loom8File.of(vector("sd"))
        assertEquals(0x10, file.project(1)!!.parts[0].u8(32))
        val moved = Loom8File.of(file.imageOf(1, 0)).project(0)!!
        assertEquals(0, moved.parts[0].u8(32))
        assertEquals(file.project(1)!!.parts.drop(1).map { it.toList() }, moved.parts.drop(1).map { it.toList() })
        assertEquals(0x10, Loom8File.of(file.imageOf(1)).project(1)!!.parts[0].u8(32))
    }

    @Test
    fun aChecksumIsTheProjectsWhereverItIs() {
        val file = Loom8File.of(vector("sd"))
        val project = file.project(1)!!
        assertEquals(project.checksum, Loom8File.of(file.imageOf(1, 0)).project(0)!!.checksum)
        assertTrue(project.checksum != file.project(0)!!.checksum)
        // (saved once more: the FM-1 counts it)
        val again = project.parts[0].copyOf().also { it[36]++ }
        assertEquals(project.checksum, Loom8Project(1, listOf(again) + project.parts.drop(1)).checksum)
        val faster = project.parts[0].copyOf().also { it[20]++ }
        assertTrue(project.checksum != Loom8Project(1, listOf(faster) + project.parts.drop(1)).checksum)
    }

    @Test
    fun theSamplesThatAProjectPlays() {
        val file = Loom8File.of(vector("standard"))
        assertEquals(setOf(1, 2), file.project(0)!!.sounds!!.samples)
        assertEquals("none", true, Loom8File.of(vector("sd")).project(0)!!.sounds!!.isOwnOnly)
        assertEquals("an older one's", true, Loom8File.of(vector("format38")).project(0)!!.sounds!!.isOwnOnly)
        // one that is cut short, or damaged where its tracks are packed
        val parts = file.project(0)!!.parts
        assertNull(Loom8Project(0, listOf(parts[0].copyOf(200)) + parts.drop(1)).sounds)
        assertNull(Loom8Project(0, listOf(parts[0].copyOf(67)) + parts.drop(1)).sounds)
    }

    @Test
    fun whatAStandardBackupHolds() {
        val all = backups.contentsOf(vector("standard"))
        assertEquals(MirrorEdition.STANDARD, all.edition)
        assertEquals(listOf(0 to 91f, 2 to 122.5f), all.projects.map { it.slot to it.bpm })
        assertEquals(listOf<Int?>(1, 2), all.projects.map { it.scenes })
        assertEquals(listOf("piano", "a.b-c d"), all.projects[0].samples)
        assertEquals(listOf("piano", "a.b-c d"), all.projects[1].samples)
        assertEquals(1079 + 1743, all.projects[0].bytes)
        assertEquals(3, all.presets)
        assertEquals(1, all.kits)
        assertEquals(listOf("piano", "a.b-c d"), all.samples)
        assertEquals(false, all.isOneProject)
        assertEquals(emptyList<String>(), all.notes)
    }

    @Test
    fun whatTheOtherBackupsHold() {
        val sd = backups.contentsOf(vector("sd"))
        assertEquals(MirrorEdition.SD_CARD, sd.edition)
        assertEquals(listOf(0, 1), sd.projects.map { it.slot })
        assertNull(sd.samples)

        val noCard = backups.contentsOf(vector("noCard"))
        assertEquals(listOf(1), noCard.projects.map { it.slot })
        assertEquals(listOf(BackupVectors.said["no card"]), noCard.notes)

        val one = backups.contentsOf(vector("one"))
        assertEquals(true, one.isOneProject)
        assertEquals(MirrorEdition.STANDARD, one.edition)
        assertEquals(listOf("piano", "a.b-c d"), one.projects.single().samples)
        assertEquals(emptyList<String>(), one.notes)

        val oneSd = backups.contentsOf(vector("oneSd"))
        assertEquals(MirrorEdition.SD_CARD, oneSd.edition)
        // (its table has one more, which no track plays)
        assertEquals(listOf("/samples/a.wav", "/samples/gone.wav", "/samples/keys/keys.sfz"), oneSd.projects.single().samples)

        // files from before (their kits: tests/fixtures/make_presets_v10.py)
        val old = backups.contentsOf(vector("version1"))
        assertNull(old.edition)
        assertEquals(0 to 2, old.presets to old.kits)
        assertEquals(emptyList<Any>(), old.projects)
        val format19 = backups.contentsOf(vector("format19"))
        assertEquals(1 to 1, format19.presets to format19.kits)
        assertEquals(121f, backups.contentsOf(vector("format38")).projects.single().bpm)
        assertEquals(38, backups.contentsOf(vector("format38")).format)
        assertNull(old.format)
    }

    /** Before format 19 the presets were sixteen, before the kits in the same part. */
    @Test
    fun presetsAndKitsOfOlderFormatsAreCounted() {
        for ((format, length) in listOf(6 to 52, 8 to 52, 9 to 53, 11 to 53, 12 to 55, 13 to 59, 14 to 63, 15 to 64, 16 to 69, 18 to 79)) {
            val kits = if (format < 8) 0 else if (format < 11) 4 else 8
            val kit = if (format < 17) 315 else 321
            val part = ByteArray(4 + 16 * length + kits * kit)
            part[0] = format.toByte()
            for (k in listOf(0, 15)) part[4 + k * length] = 'p'.code.toByte()
            part[4 + 3 * length] = 'x'.code.toByte() // (no engine of this number: the firmware drops it)
            part[4 + 3 * length + 12] = 99
            if (kits > 0) {
                part[4 + 16 * length + (kits - 1) * kit] = 'k'.code.toByte()
                part[4 + 16 * length + (kits - 1) * kit + 12] = 8
            }
            val file = Loom8File.of(Loom8File.imageOf(listOf(part) + List(23) { ByteArray(0) }))
            assertEquals("format $format", 2, presetsIn(file))
            assertEquals("format $format", if (kits > 0) 1 else 0, kitsIn(file))
            val longer = Loom8File.of(Loom8File.imageOf(listOf(part + 0) + List(23) { ByteArray(0) }))
            assertEquals("format $format, not its size", 0 to 0, presetsIn(longer) to kitsIn(longer))
        }
    }

    @Test
    fun damagedSamplesAreRefused() {
        val file = Loom8File.of(vector("standard"))
        val bank = file.section(Loom8File.BANK)!!.copyOf().also { it[2100]++ }
        val bad = Loom8File.join(file.image, listOf(Loom8File.Section(Loom8File.BANK, bank)))
        assertEquals(
            "The samples in this backup are damaged (a byte changed).",
            assertFailsWith<BackupException> { backups.contentsOf(bad) }.message,
        )
    }

    @Test
    fun aSectionThatIsNotKnownIsKept() {
        val file = Loom8File.of(vector("sd"))
        val more = Loom8File.join(file.image, file.sections + Loom8File.Section("NEW1", byteArrayOf(1, 2, 3)))
        val read = Loom8File.of(more)
        assertEquals(listOf("LSD1", "NEW1"), read.sections.map { it.tag })
        assertEquals(3, read.section("NEW1")!!.u16(1) shr 8)
        assertEquals(MirrorEdition.SD_CARD, backups.contentsOf(more).edition)
    }
}
