package com.gabrii.spool8.projects

import com.gabrii.spool8.FlakyLine
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.Simulator
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.samples.Fm1SampleBank
import com.gabrii.spool8.samples.SampleVectors
import java.io.File
import kotlin.test.Test

/** SPOOL-8 itself on this computer, which hears and answers as over the computer's Bluetooth. Its time goes on with the link's. */
private class FarFirmware(program: File) : FarEnd, AutoCloseable {
    private val folder = kotlin.io.path.createTempDirectory("far").toFile()

    // (it holds back what it prints, unless it's told not to)
    private val process = ProcessBuilder("stdbuf", "-oL", program.path, "/dev/stdin", folder.path).redirectErrorStream(true).start()
    private val script = process.outputStream.bufferedWriter()
    private val lines = process.inputStream.bufferedReader()

    init {
        tell("wait 1500")
    }

    /** What it prints at [commands] of its scripts. */
    fun tell(vararg commands: String): List<String> {
        script.write((commands.toList() + "expect store_tries >-7777").joinToString("\n", postfix = "\n"))
        script.flush()
        val said = generateSequence { checkNotNull(lines.readLine()) { "The simulator ended" } }.takeWhile { "(>-7777)" !in it }.toList()
        check(said.none { "FAIL" in it }) { said.joinToString("\n") }
        return said
    }

    private fun heard(command: String) =
        tell(command, "sysex_out").filter { it.startsWith("  sysex<") }.map { it.substringAfter('<').replace(" ", "").hexToByteArray() }

    override fun onLink(isUp: Boolean) {
        if (isUp) tell("ble connect", "wait 1500", "sysex_out") else tell("ble disconnect")
    }

    override fun take(message: ByteArray) {
        if (message[0] == 0xF0.toByte()) tell("sysex_ble " + message.toHexString())
    }

    override fun says(ms: Long, waiting: Int) = heard("wait $ms")

    /** What a cable gives of project [slot]. */
    fun overTheCable(slot: Int): List<ByteArray> {
        var tag = 0
        fun ask(op: ProjOp, args: ByteArray, data: Int = 0): ProjAnswer {
            val message = ProjFrame(op.ordinal, ++tag and 127, args).toSysEx()
            val said = generateSequence(heard("sysex " + message.toHexString())) { heard("wait 5") }.take(100).flatten()
            return said.firstNotNullOf { Proj.answer(it, op, tag and 127, data) }
        }
        val stat = ProjStat.of(ask(ProjOp.STAT, byteArrayOf(slot.toByte())))
        return stat.sums.mapIndexed { part, sum ->
            (0 until sum.length step 192).map { at ->
                val n = minOf(192, sum.length - at)
                unpacked(ask(ProjOp.GET, Proj.get(slot, part, at, n), n).body, 1)
            }.fold(ByteArray(0), ByteArray::plus)
        }
    }

    /** As the page for samples puts them there, over the cable. */
    fun takesSamples(bank: ByteArray) = atOnce {
        Fm1SampleBank().write(FlakyLine { m -> generateSequence(heard("sysex " + m.toHexString())) { heard("wait 5") }.take(50).firstOrNull { it.isNotEmpty() }.orEmpty() }, bank) {}
    }

    /** The backup it makes itself. */
    fun itsBackup(): ByteArray = File(folder, "its.loom8").also { tell("backup ${it.path}") }.readBytes()

    override fun close() {
        process.destroy()
        folder.deleteRecursively()
    }
}

/**
 * The projects page over Bluetooth against SPOOL-8's own code for its messages and its store, with its controller's messages between
 * them:
 *
 *   ./build.sh --host
 *   APP_SAMPLES=$PWD/app/build/host clients/android/gradlew -p clients/android :shared:testAndroidHostTest --tests '*OnFirmware*'
 */
class ProjectsOnFirmwareTest {
    private class Rig(val fm1: FarFirmware, mtu: Int, turnMs: Long) {
        private val rig = SessionRig().start()
        val far = FarLink(rig, fm1, mtu, turnMs)
        val its = FarPage(rig, far, rig.session.firmware, Fm1SampleBank())
        val state get() = its.state
        private val loop = rig.loop

        fun open() {
            its.open()
            assertEquals(ActiveFm1Transport.BLUETOOTH, rig.session.fm1.transport.value)
            untilListed()
            assertNull(state.error)
        }

        /** The session meets the FM-1 first, after a link that went too. */
        private fun untilListed() {
            val until = loop.nowMs() + 10_000
            while (state.onFm1 == null && loop.nowMs() < until) loop.run(20)
            its.settle()
        }

        fun put(name: String, parts: List<ByteArray>, slot: Int) {
            val entry = its.library.entries.value.firstOrNull { it.what.name == name } ?: its.take(name, parts)
            its.ask(entry, slot)
            its.page.answer(true)
            its.settle()
            untilListed()
        }

        fun holds(parts: List<ByteArray>, slot: Int) = bodyOf(fm1.overTheCable(slot)) == bodyOf(parts)
    }

    private fun atFirmware(mtu: Int, turnMs: Long, test: Rig.() -> Unit) =
        FarFirmware(File(Simulator.file("APP_SAMPLES"), "loom_host")).use { Rig(it, mtu, turnMs).test() }

    @Test
    fun aProjectIsReplacedAndReadInPacketsOfEverySize() {
        for ((mtu, turnMs) in listOf(23 to 11L, 128 to 15L, 185 to 30L, 247 to 30L)) atFirmware(mtu, turnMs) {
            val at = "in packets of $mtu"
            open()
            for ((name, parts) in listOf("A" to ProjParts.simA, "B" to ProjParts.simB)) {
                put(name, parts, 1)
                assertNull(at, state.error)
                assertTrue(at, holds(parts, 1))
                assertEquals(at, projectMark(parts), state.onFm1!![1].project?.checksum)
            }
            its.page.saveHere(1)
            its.settle()
            assertNull(at, state.error)
            // (what came is what was put there: no second one in the library)
            assertEquals(at, "Project 2 is here already: \"B\".", state.note)
        }
    }

    /** At many places of a replacement the link goes and comes back by itself: it goes on where the FM-1 is. */
    @Test
    fun aLinkThatComesBackGoesOnWithIt() = atFirmware(247, 15) {
        open()
        put("A", ProjParts.simA, 1)
        fun packets(of: () -> Unit) = far.packets.let { before -> of().let { far.packets - before } }
        val all = listOf(packets { put("B", ProjParts.simB, 1) }, packets { put("A", ProjParts.simA, 1) })
        far.awayMs = 2_000
        for (k in 0 until 24) {
            val (name, parts) = if (k % 2 == 0) "B" to ProjParts.simB else "A" to ProjParts.simA
            far.cutAt = far.packets + 1 + k * (all[k % 2] - 10) / 24
            put(name, parts, 1)
            val at = "cut ${k + 1} of 24"
            assertTrue("$at didn't happen", far.packets > far.cutAt)
            assertNull(at, state.error)
            assertTrue(at, holds(parts, 1))
            assertEquals("$at: ${state.note}", projectMark(parts), state.onFm1?.get(1)?.project?.checksum)
        }
    }

    /** All that is in the one it makes itself for a cable, and the samples: also when the link goes as it reads the one or the other. */
    @Test
    fun aWholeBackup() = atFirmware(247, 15) {
        fm1.takesSamples(SampleVectors.bank)
        open()
        put("A", ProjParts.simA, 1)
        put("B", ProjParts.simB, 2)
        val own = Loom8File.of(fm1.itsBackup())
        far.awayMs = 2_000
        for (cut in listOf(Int.MAX_VALUE, 1, 20, 90, 150)) {
            if (cut < Int.MAX_VALUE) far.cutAt = far.packets + cut
            val at = "cut at $cut"
            val ours = Loom8File.of(its.backup().getOrThrow().file)
            if (cut < Int.MAX_VALUE) assertTrue(at, far.packets > far.cutAt)
            assertEquals(at, own.projects.map { bodyOf(it.parts) }, ours.projects.map { bodyOf(it.parts) })
            assertEquals(at, crc32(SampleVectors.bank, 2048), crc32(ours.section(Loom8File.BANK)!!, 2048))
        }
    }
}
