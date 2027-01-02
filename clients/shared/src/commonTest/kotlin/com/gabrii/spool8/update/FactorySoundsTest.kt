package com.gabrii.spool8.update

import com.gabrii.spool8.FlakyLine
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.card.FakeCard
import com.gabrii.spool8.card.Fm1CardFiles
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.mirror.MirrorEdition.SD_CARD
import com.gabrii.spool8.mirror.MirrorEdition.STANDARD
import com.gabrii.spool8.samples.FakeBank
import com.gabrii.spool8.samples.Fm1SampleBank
import com.gabrii.spool8.samples.SampleVectors
import com.gabrii.spool8.update.install.FirmwareIdentity
import com.gabrii.spool8.update.install.firmwareOf
import kotlin.test.Test

/** LOOM-8's own sounds on an FM-1 after its first install, over the bank's and the card's own messages. */
class FactorySoundsTest {
    private val sounds = FactorySounds(Fm1SampleBank(), Fm1CardFiles())
    private val image = mapOf("bank" to SampleVectors.bank)

    private fun fm1(runs: String, isSpool8: Boolean = false) = firmwareOf(FirmwareIdentity.named(runs), null, isSpool8)!!

    private fun plan(runs: String, edition: MirrorEdition, bank: FakeBank = FakeBank(), isSpool8: Boolean = false) =
        atOnce { sounds.plan(FlakyLine(bank::answer), fm1(runs, isSpool8), edition) }

    private fun toBank(bank: FakeBank, plan: SoundsPlan, files: Map<String, ByteArray> = image) =
        atOnce { sounds.putBack(FlakyLine(bank::answer), STANDARD, plan, files) {} }

    private fun toCard(card: FakeCard, files: Map<String, ByteArray>) =
        atOnce { sounds.putBack(FlakyLine(card::answer), SD_CARD, SoundsPlan.ADD, files) {} }

    @Test
    fun onlyAFirstInstallBringsThem() {
        assertEquals(SoundsPlan.ADD, plan("FM-1_015", STANDARD))
        assertEquals(SoundsPlan.ADD, plan("FM-1_015", SD_CARD))
        assertEquals(SoundsPlan.NONE, plan("FM-1_10004800", STANDARD, isSpool8 = true))
        assertEquals("nobody knows what it had", SoundsPlan.LEAVE, plan("ota-FM-1_900", STANDARD))
        assertEquals("a LOOM-8 without samples", SoundsPlan.ADD, plan("FM-1_10004800", STANDARD))
        assertEquals("one with them", SoundsPlan.LEAVE, plan("FM-1_10004800", STANDARD, FakeBank(SampleVectors.bank)))
        val silent = atOnce { sounds.plan(FlakyLine { emptyList() }, fm1("FM-1_10004800"), STANDARD) }
        assertEquals("one that can't be read", SoundsPlan.LEAVE, silent)
    }

    @Test
    fun anEmptyBankGetsThem() {
        val bank = FakeBank()
        assertNull(toBank(bank, SoundsPlan.ADD))
        assertEquals(SampleVectors.entries.size, bank.count)
    }

    @Test
    fun aBankWithSamplesInItIsNeverWritten() {
        val bank = FakeBank(SampleVectors.bank)
        bank.refuses[11] = 9
        assertNull(toBank(bank, SoundsPlan.ADD))
        assertNull(toBank(bank, SoundsPlan.LEAVE))
        assertNull(toBank(FakeBank().also { it.refuses[11] = 9 }, SoundsPlan.NONE))
    }

    @Test
    fun whatCouldntBeReadBeforeIsLeftAndTold() {
        val bank = FakeBank()
        assertEquals(FactorySounds.BANK_LEFT, toBank(bank, SoundsPlan.LEAVE))
        assertEquals(0, bank.count)
        val silent = atOnce { sounds.putBack(FlakyLine { emptyList() }, STANDARD, SoundsPlan.ADD, image) {} }
        assertEquals(FactorySounds.BANK_LEFT, silent)
    }

    @Test
    fun withoutThemItSaysWhereTheyAre() {
        assertEquals(FactorySounds.ADD_TO_BANK, toBank(FakeBank(), SoundsPlan.ADD, emptyMap()))
        assertEquals(FactorySounds.ADD_TO_BANK, toBank(FakeBank().also { it.refuses[11] = 9 }, SoundsPlan.ADD))
        assertEquals(FactorySounds.ADD_TO_CARD, toCard(FakeCard(), emptyMap()))
        assertEquals(FactorySounds.NO_CARD, toCard(FakeCard().also { it.isIn = false }, mapOf("kick.wav" to ByteArray(9))))
    }

    @Test
    fun theCardGetsThoseItDoesntHave() {
        val card = FakeCard()
        card.put("${FactorySounds.CARD_FOLDER}/KICK.WAV", ByteArray(600) { 1 })
        card.put("${FactorySounds.CARD_FOLDER}/hat.wav", ByteArray(10))
        val files = mapOf("kick.wav" to ByteArray(600), "hat.wav" to ByteArray(20), "orch hit.wav" to ByteArray(700) { 3 })
        assertEquals(FactorySounds.LOAD_THEM, toCard(card, files))
        assertEquals("as it was", 1.toByte(), card.files.getValue("${FactorySounds.CARD_FOLDER}/KICK.WAV")!![0])
        assertTrue(card.files.getValue("${FactorySounds.CARD_FOLDER}/hat.wav")!!.size == 20)
        assertTrue(card.files.getValue("${FactorySounds.CARD_FOLDER}/orch hit.wav")!!.contentEquals(files.getValue("orch hit.wav")))
        assertEquals("on a card that had nothing", FactorySounds.LOAD_THEM, toCard(FakeCard(), files))
    }
}
