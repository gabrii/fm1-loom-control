package com.gabrii.spool8.backup

import com.gabrii.spool8.Simulator
import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.mirror.MirrorEdition
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test

/**
 * [ServicesCheck] with the firmware's own backup.c, samples.c and card files, and the website's page on the same FM-1: what one
 * of them saves the other one restores.
 *
 *   tests/host/app_samples.sh && node tests/host/app_samples.mjs && tests/host/app_whole.sh
 *   APP_SAMPLES=$PWD/app/build/host clients/android/gradlew -p clients/android :shared:testAndroidHostTest --tests '*OnFirmware*'
 */
class ServicesOnFirmwareTest {
    private val builds get() = Simulator.file("APP_SAMPLES")
    private val folder = kotlin.io.path.createTempDirectory("services").toFile()
    private val check = ServicesCheck()
    private val open = mutableListOf<AutoCloseable>()

    @AfterTest
    fun end() {
        open.forEach { it.close() }
        folder.deleteRecursively()
    }

    private fun fm1(edition: MirrorEdition, image: ByteArray? = null, card: String = "app_whole_new.img") =
        Firmware(edition, if (edition == MirrorEdition.SD_CARD) File(builds, card).copyTo(File.createTempFile("card", ".img", folder), true) else null)
            .also { fm1 -> open += fm1; image?.let { fm1.load(it) } }

    /** One FM-1 of the firmware's parts: each message goes to the one that it is for. [cardImage]: an SD edition's card. */
    private inner class Firmware(val edition: MirrorEdition, val cardImage: File?) : WholeFm1, Fm1Line {
        private val flash = Simulator(File(builds, if (cardImage == null) "app_whole_flash" else "app_whole_flash_sd")).also { assertEquals("ok", it.line()) }
        private val samples = if (cardImage == null) Simulator(File(builds, "app_samples")).also { assertEquals("ready", it.line()) } else null
        private val card = cardImage?.let { Simulator(File(builds, "loom-card_host"), "FM1B_SD_IMAGE" to it.path) }?.also { it.untilOk("run 600") }
        private val heard = ArrayDeque<ByteArray>()
        private var now = 0L

        private fun Simulator.untilOk(line: String): List<ByteArray> {
            say(line)
            return generateSequence { line() }.takeWhile { !it.startsWith("ok") }.filter { it.startsWith("sx ") }
                .map { it.drop(3).trim().hexToByteArray() }.toList()
        }

        override val line: Fm1Line get() = this
        override val transport get() = ActiveFm1Transport.USB
        override fun nowMs() = now

        override fun send(message: ByteArray) {
            val isForSamples = message[1] == 0x7D.toByte()
            val isForCard = Fm1Frame.of(message)?.cmd in 0x70..0x78
            heard += when {
                isForSamples -> samples?.ask("sx " + message.toHexString())?.takeIf { it != "-" }?.let { listOf(it.hexToByteArray()) }.orEmpty()
                isForCard -> card?.run { say("sx " + message.toHexString(HexFormat.UpperCase)); untilOk("run 1") }.orEmpty()
                else -> flash.untilOk("sx " + message.toHexString())
            }
        }

        override suspend fun next(timeoutMs: Long): ByteArray? {
            val end = now + timeoutMs
            while (heard.isEmpty() && now < end) {
                val ms = minOf(20, end - now)
                heard += flash.untilOk("run $ms")
                now += ms
            }
            return heard.removeFirstOrNull()
        }

        override fun forget() = heard.clear()

        override suspend fun pause(ms: Long) {
            now += ms
        }

        override suspend fun awaitRestart(timeoutMs: Long): Boolean = error("nothing here restarts it")

        fun load(image: ByteArray) {
            val file = File(folder, "has.loom8").apply { writeBytes(image) }
            flash.untilOk("load ${file.path}")
        }

        override val image: ByteArray get() {
            val file = File(folder, "has.loom8")
            flash.untilOk("dump ${file.path}")
            return file.readBytes()
        }

        override val bank: ByteArray get() {
            val all = samples!!.ask("image").hexToByteArray()
            return all.copyOf(2048 + all.u32(8).toInt())
        }

        override fun close() {
            listOfNotNull(flash, samples, card).forEach { it.close() }
        }

        /** The website's page does [what] to it, and says something after. */
        fun byThePage(what: String, file: File, vararg slots: Int): String {
            val identity = if (edition == MirrorEdition.STANDARD) FakeFm1.STANDARD else FakeFm1.SD_CARD
            val page = ProcessBuilder("node", "tests/host/app_page.mjs", what, identity, file.path, *slots.map { "$it" }.toTypedArray())
                .directory(File(builds, "../../..").canonicalFile).redirectErrorStream(true).start()
            val answers = page.outputStream.bufferedWriter()
            val said = StringBuilder()
            page.inputStream.bufferedReader().forEachLine { line ->
                val (word, rest) = "$line ".split(' ', limit = 2)
                when (word) {
                    "send" -> send(rest.trim().hexToByteArray())
                    "forget" -> forget()
                    "next" -> {
                        answers.write((atOnce { next(rest.trim().toLong()) }?.toHexString() ?: "-") + "\n")
                        answers.flush()
                    }
                    "done" -> said.append(rest.trim())
                    else -> said.append("failed: $line\n")
                }
            }
            assertEquals(said.toString(), 0, page.waitFor())
            return said.toString()
        }

        fun savedByThePage(vararg slots: Int): ByteArray =
            File(folder, "page.loom8").also { byThePage("save", it, *slots) }.readBytes()

        fun restoredByThePage(file: ByteArray, vararg slots: Int): String =
            byThePage("restore", File(folder, "app.loom8").apply { writeBytes(file) }, *slots)
    }

    /** A whole SPOOL-8 SD with [fm1]'s flash and card, turned off and on: [expected] are lines of its simulator's scripts. */
    private fun whatItPlays(fm1: Firmware, vararg expected: String) {
        val backup = File(folder, "restored.loom8").apply { writeBytes(fm1.image) }
        val before = listOf("sd ${fm1.cardImage!!.path}", "cardin", "restore ${backup.path}", "expect restore_rc 0", "reboot", "wait 3000")
        val script = File(folder, "plays.xy").apply { writeText((before + expected).joinToString("\n", postfix = "\n")) }
        val run = ProcessBuilder(File(builds, "loom-card_host").path, script.path, folder.path).redirectErrorStream(true).start()
        val said = run.inputStream.bufferedReader().readText()
        assertEquals(said, 0, run.waitFor())
        assertEquals(said, 1 + expected.size, said.lines().count { it.startsWith("  ok") })
    }

    private val standard = vector("standard")
    private val sd by lazy { File(builds, "app_whole_sd.loom8").readBytes() }

    @Test
    fun aStandardEditionsBackup() {
        val ours = fm1(MirrorEdition.STANDARD)
        check.standardThereAndBack(ours, standard)
        val file = check.save(ours)
        assertArrayEquals(ours.savedByThePage(), file)
        val pages = fm1(MirrorEdition.STANDARD)
        assertEquals("", pages.restoredByThePage(file))
        assertArrayEquals(ours.image, pages.image)
        assertArrayEquals(ours.bank, pages.bank)
        check.standardThereAndBack(fm1(MirrorEdition.STANDARD), pages.savedByThePage())
        check.anOldBankThereAndBack(fm1(MirrorEdition.STANDARD), standard)
    }

    @Test
    fun theLargestBanks() {
        val image = Loom8File.of(standard).image
        for (bank in File(builds, "app_samples_banks").listFiles()!!.sorted()) {
            val samples = Loom8File.Section(Loom8File.BANK, bank.readBytes())
            check.standardThereAndBack(fm1(MirrorEdition.STANDARD), Loom8File.join(image, listOf(samples)))
        }
    }

    @Test
    fun aStandardEditionsProject() {
        val from = fm1(MirrorEdition.STANDARD).also { check.restore(it, standard) }
        val into = fm1(MirrorEdition.STANDARD).also { check.restore(it, standard) }
        val file = check.oneProject(from, 0, into, 1, note = null)
        assertArrayEquals(from.savedByThePage(0), file)
        val pages = fm1(MirrorEdition.STANDARD).also { check.restore(it, standard) }
        assertEquals("", pages.restoredByThePage(file, 0, 1))
        assertArrayEquals(into.image, pages.image)
    }

    @Test
    fun anSdEditionsBackup() {
        val from = fm1(MirrorEdition.SD_CARD, sd, "app_whole_sd.img")
        val card = from.cardImage!!.readBytes()
        val file = check.save(from)
        assertArrayEquals(file, from.savedByThePage())
        from.load(Loom8File.imageOf(List(24) { ByteArray(0) }))
        assertNull(check.restore(from, file))
        assertArrayEquals(sd, from.image)
        assertArrayEquals(card, from.cardImage.readBytes())
        assertEquals("", from.restoredByThePage(file))
        assertArrayEquals(sd, from.image)
    }

    @Test
    fun anSdEditionsProject() {
        val loads = "Turn the FM-1 off and on to load its samples."
        val from = fm1(MirrorEdition.SD_CARD, sd, "app_whole_sd.img")
        assertEquals(listOf("/samples/pad.wav", "/samples/blip.wav", "/samples/Inst/tone.sfz").sorted(), check.projectIn(from, 1)!!.samples.sorted())
        val into = fm1(MirrorEdition.SD_CARD)
        val file = check.oneProject(from, 1, into, 0, note = loads)
        assertArrayEquals(from.savedByThePage(1), file)
        val plays = arrayOf("expect cardval 3 1 pad", "expect cardval 4 1 blip", "expect msregs 1 4", "expect slot 1 1020 1")
        whatItPlays(into, *plays)
        // the page puts it in the slot it was in: its PB.only leaves the old slot's number in it
        val pages = fm1(MirrorEdition.SD_CARD)
        assertEquals(loads, pages.restoredByThePage(file, 1, 1))
        assertArrayEquals(check.tablesOf(into, 0).toSection(), check.tablesOf(pages, 1).toSection())
        assertEquals(check.projectIn(into, 0)!!.copy(slot = 1), check.projectIn(pages, 1))
    }

    @Test
    fun aStandardEditionsBackupOnAnSdEdition() {
        val ours = fm1(MirrorEdition.SD_CARD)
        check.samplesOntoACard(ours, standard)
        val pages = fm1(MirrorEdition.SD_CARD)
        pages.restoredByThePage(standard)
        for (slot in 0..2) assertArrayEquals(check.tablesOf(ours, slot).toSection(), check.tablesOf(pages, slot).toSection())
        val folder = "/samples/LOOM-8 bank"
        val files = atOnce { check.card.list(ours, folder) }.map { it.name }
        assertEquals(files.toSet(), atOnce { check.card.list(pages, folder) }.map { it.name }.toSet())
        for (name in files) {
            assertArrayEquals(atOnce { check.card.read(ours, "$folder/$name") {} }, atOnce { check.card.read(pages, "$folder/$name") {} })
        }
        whatItPlays(ours, "expect slot 1 910 1", "expect cardentries 2")
    }
}
