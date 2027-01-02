package com.gabrii.spool8.backup

import com.gabrii.spool8.atOnce
import com.gabrii.spool8.card.CardPaths
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.card.FakeCard
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.samples.FakeBank
import kotlin.test.Test

/** [ServicesCheck] on every platform. ServicesOnFirmwareTest does the same with the firmware's own code. */
class ServicesTest {
    private val check = ServicesCheck()

    /** [card]: null for the standard edition, which has a bank. */
    private class Fake(image: ByteArray, private val card: FakeCard? = null) : WholeFm1 {
        private val samples = FakeBank()
        private val fm1 = FakeFm1(image, if (card == null) FakeFm1.STANDARD else FakeFm1.SD_CARD).apply {
            others = { card?.answer(it) ?: samples.answer(it) }
        }
        override val line: Fm1Line = FakeLine(fm1)
        override val image get() = fm1.image
        override val bank get() = samples.image
        override fun close() = Unit
    }

    private val nothing = Loom8File.imageOf(List(24) { ByteArray(0) })

    /** With the files that the SD edition's second project plays. */
    private fun cardWithSamples() = FakeCard().apply {
        folders(CardPaths.LOOM)
        for (path in listOf("/samples/a.wav", "/samples/gone.wav", "/samples/keys/keys.sfz")) put(path, ByteArray(700))
    }

    @Test
    fun aStandardEditionsBackup() {
        check.standardThereAndBack(Fake(nothing), vector("standard"))
        check.anOldBankThereAndBack(Fake(nothing), vector("standard"))
    }

    @Test
    fun aStandardEditionsProject() {
        val from = Fake(nothing).also { check.restore(it, vector("standard")) }
        val into = Fake(nothing).also { check.restore(it, vector("standard")) }
        check.oneProject(from, 0, into, 1, note = null)
    }

    @Test
    fun anSdEditionsProject() {
        val file = Loom8File.of(vector("oneSd"))
        val from = Fake(Loom8File.of(vector("sd")).image, cardWithSamples())
        val into = Fake(nothing, cardWithSamples())
        val tables = CardTables.ofSection(file.section(Loom8File.CARD_TABLES)!!)!!
        atOnce {
            for ((path, table) in listOf(CardPaths.samplesOf(1) to tables.samples, CardPaths.instrumentsOf(1) to tables.instruments)) {
                check.card.makeFolder(from.line, path.substringBeforeLast('/'))
                check.card.write(from.line, path, table) {}
            }
        }
        check.oneProject(from, 1, into, 0, note = "Turn the FM-1 off and on to load its samples.")
    }

    @Test
    fun aStandardEditionsBackupOnAnSdEdition() {
        check.samplesOntoACard(Fake(nothing, cardWithSamples()), vector("standard"))
    }
}
