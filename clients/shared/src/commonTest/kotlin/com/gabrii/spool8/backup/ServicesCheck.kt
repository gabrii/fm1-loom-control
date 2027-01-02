package com.gabrii.spool8.backup

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.card.Fm1CardFiles
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.projects.ProjectSummary
import com.gabrii.spool8.projects.UsbProjects
import com.gabrii.spool8.samples.Fm1SampleBank

/** An FM-1 that answers all that backups and projects ask of it. */
internal interface WholeFm1 : AutoCloseable {
    val line: Fm1Line

    /** What its flash holds, as a backup of it. */
    val image: ByteArray

    /** A standard edition's samples, as a backup has them. */
    val bank: ByteArray
}

/**
 * Backups and projects with their samples, by the services as the app has them, all of them real: over a stand-in for the FM-1
 * ([ServicesTest]), and over the firmware itself.
 */
internal class ServicesCheck {
    val bank = Fm1SampleBank()
    val card = Fm1CardFiles()
    val backups = UsbBackup(bank, card)
    val projects = UsbProjects(bank, card)

    fun save(fm1: WholeFm1): ByteArray = atOnce { backups.save(fm1.line) {} }

    /** Gives back what the person is told. */
    fun restore(fm1: WholeFm1, file: ByteArray): String? {
        var asked = 0
        return atOnce { backups.restore(fm1.line, file, { asked++ }) {} }.also { assertEquals("asked once", 1, asked) }
    }

    fun read(fm1: WholeFm1, slot: Int): ByteArray = atOnce { projects.read(fm1.line, slot) {} }

    fun projectIn(fm1: WholeFm1, slot: Int): ProjectSummary? = atOnce { projects.list(fm1.line) }.single { it.slot == slot }.project

    fun tablesOf(fm1: WholeFm1, slot: Int): CardTables = atOnce { CardTables.read(fm1.line, card, slot) }

    /** A standard edition's whole backup [file] into [fm1], which has something else, and out of it again. */
    fun standardThereAndBack(fm1: WholeFm1, file: ByteArray) {
        val backup = Loom8File.of(file)
        assertNull(restore(fm1, file))
        assertArrayEquals(backup.image, fm1.image)
        assertSameSamples(backup.section(Loom8File.BANK)!!, fm1.bank)
        val back = Loom8File.of(save(fm1))
        assertArrayEquals(backup.image, back.image)
        assertSameSamples(fm1.bank, back.section(Loom8File.BANK)!!)
    }

    /** To the byte, but for what a header has past its samples: an FM-1 has erased flash there, and a file zeros. */
    private fun assertSameSamples(expected: ByteArray, actual: ByteArray) {
        fun used(bank: ByteArray) = bank.copyOf(64 + 40 * bank[6]) + bank.copyOfRange(2048, bank.size)
        assertArrayEquals(used(expected), used(actual))
    }

    /** The same from before 0.19, whose bank was larger: the samples come back in one of today's. */
    fun anOldBankThereAndBack(fm1: WholeFm1, file: ByteArray) {
        val backup = Loom8File.of(file)
        val bank = backup.section(Loom8File.BANK)!!
        val old = bank.copyOf().also { le32(216 * 1024).copyInto(it, 16) }
        assertNull(restore(fm1, Loom8File.join(backup.image, listOf(Loom8File.Section(Loom8File.BANK, old)))))
        assertSameSamples(bank, fm1.bank)
    }

    /** A project of [from] into [into]'s slot [to]: with its tables on the SD edition, and the samples on both. */
    fun oneProject(from: WholeFm1, slot: Int, into: WholeFm1, to: Int, note: String?): ByteArray {
        val there = projectIn(from, slot)!!
        assertTrue("it plays something", there.samples.isNotEmpty())
        val file = read(from, slot)
        assertEquals(there, backups.contentsOf(file).projects.single())
        val before = projectIn(into, to)?.checksum ?: 0
        val written = atOnce { projects.write(into.line, to, file, before, loseChanges = true, {}) {} }
        assertEquals(note, written.note)
        assertEquals(there.checksum, written.checksum)
        assertEquals(there.copy(slot = to), projectIn(into, to))
        Loom8File.of(file).section(Loom8File.CARD_TABLES)?.let { tables ->
            assertArrayEquals(tables, tablesOf(from, slot).toSection())
            assertArrayEquals(tables, tablesOf(into, to).toSection())
        }
        return file
    }

    /** A standard edition's whole backup [file] into [fm1], an SD edition's: its samples are files there, and play the same. */
    fun samplesOntoACard(fm1: WholeFm1, file: ByteArray) {
        val backup = Loom8File.of(file)
        val samples = bank.namesIn(backup.section(Loom8File.BANK)!!).filter { it.place != null }
        assertEquals(
            "Its samples are on the card, in the /samples/LOOM-8 bank folder. Turn the FM-1 off and on to load them.",
            restore(fm1, file),
        )
        assertArrayEquals(backup.image, fm1.image)
        val tables = tablesOf(fm1, 0)
        for (s in samples) {
            val onCard = tables.sample(s.place!!)!!
            assertTrue(onCard.path, onCard.path.contains(s.name))
            assertEquals(onCard.path, onCard.size, atOnce { card.stat(fm1.line, onCard.path) }?.size)
        }
        assertEquals(
            backup.project(0)!!.sounds!!.samples.sorted().map { tables.sample(it)!!.path },
            projectIn(fm1, 0)!!.samples,
        )
    }
}
