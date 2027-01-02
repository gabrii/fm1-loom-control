package com.gabrii.spool8.projects

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.backup.FakeFm1
import com.gabrii.spool8.backup.FakeLine
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.backup.PlainBank
import com.gabrii.spool8.backup.PlainCard
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.backup.vector
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.samples.SamplesException
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** The same FM-1 by its own messages for projects and by the backup protocol: one page shows both. */
class BothWaysTest {
    private val bank = PlainBank(Loom8File.of(vector("standard")).section(Loom8File.BANK)!!)

    private fun sample(path: String, size: Long) =
        path.encodeToByteArray().copyOf(244) + le32(size) + le32(0x5A214C10) + ByteArray(4)

    /** With a path as long as the table has room for. */
    private val tables = CardTables(
        ByteArray(256) + sample("/samples/a.wav", 1) + sample("/samples/" + "n".repeat(226) + ".wav", 48_213),
        "/samples/keys/keys.sfz".encodeToByteArray().copyOf(232),
    )
    private val card = PlainCard(
        "/FM1/FM-1_16/TAB/PROJ2" to tables.samples,
        "/FM1/FM-1_16/INST/PROJ2" to tables.instruments,
        "/samples/a.wav" to ByteArray(1),
    )
    private val usb = UsbProjects(bank, card)
    private val link = LinkProjects(bank::names)

    /** One FM-1, as each of the two ways finds it. */
    private inner class Both(val isSd: Boolean, image: ByteArray = vector(if (isSd) "sd" else "standard")) {
        val old = FakeFm1(Loom8File.of(image).image, if (isSd) FakeFm1.SD_CARD else FakeFm1.STANDARD)
        val new = ProjFm1(isSd).also { fm1 ->
            for (project in Loom8File.of(image).projects) {
                fm1.save(project.slot, project.parts + if (isSd && project.slot == 1) tables.toPart() else EMPTY)
            }
        }
        val ways: List<Pair<Fm1Projects, () -> Fm1Line>> = listOf(usb to { FakeLine(old) }, link to { ProjLine(new) })

        fun lists() = ways.map { (way, line) -> atOnce { way.list(line()) }.take(3) }
        fun files(slot: Int) = ways.map { (way, line) -> atOnce { way.read(line(), slot) {} } }

        fun writes(slot: Int, file: ByteArray, expected: Long) =
            ways.map { (way, line) -> atOnce { way.write(line(), slot, file, expected, true, {}, {}) }.checksum }
    }

    @Test
    fun aProjectHasOneChecksumWhicheverWayItCame() {
        for (isSd in listOf(false, true)) {
            val both = Both(isSd)
            val (overUsb, overLink) = both.lists()
            assertEquals(overUsb.map { it.slot }, overLink.map { it.slot })
            // (a list over the link doesn't read the patterns, which may pick samples too)
            assertEquals(overUsb.map { it.project?.copy(samples = emptyList()) }, overLink.map { it.project?.copy(samples = emptyList()) })
            val there = overUsb.mapNotNull { it.project }
            assertEquals(2, there.size)
            for (project in there) {
                val files = both.files(project.slot)
                val said = files.map { UsbBackup(bank, card).contentsOf(it).projects.single() }
                assertEquals(listOf(project, project), said)
                if (!isSd) assertArrayEquals(files[0], files[1])
                // and goes back by the other one
                for ((n, file) in files.withIndex()) {
                    val (a, b) = Both(isSd).writes(2, file, if (isSd) 0 else there.last().checksum)
                    assertEquals("$isSd ${project.slot} $n", listOf(project.checksum, project.checksum), listOf(a, b))
                }
            }
        }
    }

    /** What stops it is the same problem by both ways, and what the app itself finds has the same words. */
    @Test
    fun theSameCauseIsTheSameProblem() {
        fun check(
            problem: ProjectProblem,
            both: Both = Both(isSd = false),
            isOneText: Boolean = false,
            work: suspend Fm1Projects.(Fm1Line) -> Unit,
        ) {
            val said = both.ways.map { (way, line) -> assertFailsWith<ProjectException> { atOnce { way.work(line()) } } }
            assertEquals("${said.map { it.message }}", listOf(problem, problem), said.map { it.problem })
            if (isOneText) assertEquals(said[0].message, said[1].message)
        }

        suspend fun Fm1Projects.put(
            line: Fm1Line,
            file: ByteArray = vector("one"),
            slot: Int = 1,
            expected: Long = 0,
            loseChanges: Boolean = true,
        ) {
            write(line, slot, file, expected, loseChanges, {}, {})
        }
        check(ProjectProblem.PLAYING, Both(isSd = false).apply { old.isPlaying = true; new.isPlaying = true }) { put(it) }
        check(ProjectProblem.CHANGED) { put(it, expected = 5) }
        check(ProjectProblem.CHANGED) { put(it, slot = 2) }
        val changed = Both(isSd = false).apply { new.open = 2; new.isUnsaved = true }
        val last = changed.lists()[1][2].project!!.checksum
        check(ProjectProblem.UNSAVED, changed) { put(it, slot = 2, expected = last, loseChanges = false) }
        check(ProjectProblem.ROOM, Both(isSd = false).apply { old.answer = 14; new.refuses[ProjOp.BEGIN] = 10 }) { put(it) }
        check(ProjectProblem.CARD, Both(isSd = true, vector("noCard")).apply { new.isCardIn = false }) { put(it, vector("oneSd"), slot = 2) }
        for (bad in listOf(vector("standard"), vector("format19"), ByteArray(3), vector("one").copyOf(900), vector("one").also { it[40]++ })) {
            check(ProjectProblem.NOT_A_PROJECT, isOneText = true) { put(it, bad) }
        }
        check(ProjectProblem.OTHER, isOneText = true) { read(it, 1) {} }
        for (slot in listOf(-1, 3, Proj.SHARED)) {
            check(ProjectProblem.OTHER, isOneText = true) { read(it, slot) {} }
            check(ProjectProblem.OTHER, isOneText = true) { put(it, slot = slot) }
        }
        bank.breaksNamesWith = SamplesException("The FM-1 didn't say which samples it has.")
        check(ProjectProblem.OTHER, isOneText = true) { list(it) }
        check(ProjectProblem.OTHER, isOneText = true) { read(it, 0) {} }
        bank.breaksNamesWith = null

        // the cable out at once, and nobody there
        val lines = listOf<Pair<Fm1Projects, () -> Fm1Line>>(
            usb to { FakeLine(Both(isSd = false).old).apply { outAfter = 1 } },
            usb to { FakeLine(Both(isSd = false).old.apply { lost = (0..999).toSet() }) },
            link to { ProjLine(null) },
        )
        for ((way, line) in lines) {
            val said = listOf<suspend Fm1Projects.(Fm1Line) -> Unit>({ list(it) }, { read(it, 0) {} }, { put(it) })
                .map { work -> assertFailsWith<ProjectException> { atOnce { way.work(line()) } } }
            assertTrue("${said.map { it.message }}", said.all { it.problem == ProjectProblem.LINK })
        }
    }
}
