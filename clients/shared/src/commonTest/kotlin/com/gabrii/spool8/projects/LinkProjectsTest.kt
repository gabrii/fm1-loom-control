package com.gabrii.spool8.projects

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.samples.BankSample
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** Projects over the link, against an FM-1 that does what 0F-spec says, on lines that do what they shouldn't. */
class LinkProjectsTest {
    private val clock = ProjClock()
    private val simA = ProjParts.simA
    private val simB = ProjParts.simB
    private val markA = projectMark(simA)
    private val markB = projectMark(simB)
    private val samples = listOf("piano", "a kick").mapIndexed { i, name -> BankSample(name, i + 1, 22_050, 200) }

    private fun fm1(isSd: Boolean = false, open: Int = 0) = ProjFm1(isSd) { clock.now }.apply {
        save(0, simA)
        save(2, simA)
        this.open = open
    }

    /** With names of samples on the SD edition. */
    private fun newFor(isSd: Boolean) = if (isSd) simB.take(7) + ProjParts.names else simB

    private fun fileOf(parts: List<ByteArray>, isSd: Boolean = false) = oneProjectFile(0, parts, isSd)

    private fun LinkProjects.put(
        line: Fm1Line,
        file: ByteArray = fileOf(simB),
        slot: Int = 2,
        expected: Long = markA,
        loseChanges: Boolean = false,
        onProgress: (Float) -> Unit = {},
    ) = atOnce { write(line, slot, file, expected, loseChanges, { error("nothing is asked on its screen") }, onProgress) }

    private fun refusal(block: () -> Unit): Pair<ProjectProblem, String?> =
        assertFailsWith<ProjectException> { block() }.let { it.problem to it.message }

    @Test
    fun theListSaysWhatIsInEachSlot() {
        val own = partsIn(Base64.decode(ProjVectors.PAGE_FILE_WITH_A_SAMPLE))
        val fm1 = fm1(open = 2).apply { save(0, own); isUnsaved = true }
        var asked = 0
        val projects = LinkProjects { asked++; samples }
        val slots = atOnce { projects.list(ProjLine(fm1, clock)) }
        assertEquals(listOf(0, 1, 2), slots.map { it.slot })
        assertEquals(ProjectSummary(0, 127.5f, 2, own.sumOf { it.size }, projectMark(own), listOf("a kick")), slots[0].project)
        assertEquals(ProjectSlot(1, null), slots[1])
        assertEquals(listOf(true, true), listOf(slots[2].isOpen, slots[2].isChanged))
        val settings = listOf(own, simA).sumOf { (it[0].size + 191) / 192 }
        assertEquals("patterns aren't needed", settings, fm1.asked.count { it == ProjOp.GET })
        // (again: only what has changed is read)
        fm1.asked.clear()
        assertEquals(slots, atOnce { projects.list(ProjLine(fm1, clock)) })
        assertEquals(listOf(ProjOp.HELLO) + List(3) { ProjOp.STAT }, fm1.asked)
        assertEquals(2, asked)
        fm1.save(0, simB)
        assertEquals(emptyList<String>(), atOnce { projects.list(ProjLine(fm1, clock)) }[0].project!!.samples)
        assertEquals("nothing plays one", 2, asked)
    }

    @Test
    fun theSdEditionsListHasItsFilesAndNothingOfACardThatIsOut() {
        val fm1 = fm1(isSd = true).apply { save(11, newFor(isSd = true)) }
        val slots = atOnce { LinkProjects { error("its files are on the card") }.list(ProjLine(fm1, clock)) }
        assertEquals(16, slots.size)
        assertEquals(listOf("/samples/909 long.wav", "/samples/upright.sfz"), slots[11].project!!.samples)
        fm1.isCardIn = false
        assertEquals(listOf(0), atOnce { newLink().list(ProjLine(fm1, clock)) }.map { it.slot })
    }

    @Test
    fun aProjectIsReadAndWrittenInEverySlot() {
        for (isSd in listOf(false, true)) {
            val fm1 = ProjFm1(isSd) { clock.now }.apply { open = 0; save(0, simA) }
            for (slot in 1 until fm1.slots.size) {
                val projects = newLink()
                val steps = mutableListOf<Float>()
                val new = newFor(isSd)
                val written = projects.put(ProjLine(fm1, clock), fileOf(new, isSd), slot, expected = 0) { steps += it }
                assertEquals(WrittenProject(projectMark(new)), written)
                assertEquals(bodyOf(new), bodyOf(fm1.slots[slot]))
                assertEquals(steps.sorted(), steps)
                assertEquals(1f, steps.last())
                steps.clear()
                val read = atOnce { projects.read(ProjLine(fm1, clock), slot) { steps += it } }
                assertArrayEquals(oneProjectFile(slot, fm1.slots[slot], isSd), read)
                assertEquals(bodyOf(new), bodyOf(partsIn(read, isSd)))
                assertEquals(steps.sorted(), steps)
                assertEquals(1f, steps.last())
            }
            assertEquals("the open one wasn't touched", bodyOf(simA), bodyOf(fm1.slots[0]))
            assertEquals(emptyList<Int>(), fm1.loaded)
        }
    }

    /** One message in five is harmed each way: lost, doubled, three bytes short, or so late that it was asked for again. */
    @Test
    fun aBadLinkStillBringsAllOfIt() {
        for (isSd in listOf(false, true)) {
            val new = newFor(isSd)
            val file = fileOf(new, isSd)
            for (seed in 0 until 300) {
                val random = Random(seed)
                val fm1 = fm1(isSd)
                val line = ProjLine(fm1, clock) { message ->
                    when (random.nextInt(100)) {
                        in 0..5 -> emptyList()
                        in 6..10 -> listOf(ProjLine.Late(message), ProjLine.Late(message))
                        in 11..15 -> {
                            val at = 1 + 3 * random.nextInt(message.size / 3 - 1)
                            listOf(ProjLine.Late(message.copyOf(at) + message.copyOfRange(at + 3, message.size)))
                        }
                        in 16..19 -> listOf(ProjLine.Late(message, 1_600))
                        else -> listOf(ProjLine.Late(message))
                    }
                }
                val projects = newLink()
                assertEquals("seed $seed", projectMark(new), projects.put(line, file).checksum)
                assertEquals("seed $seed", bodyOf(new), bodyOf(fm1.slots[2]))
                assertEquals("seed $seed", bodyOf(new), bodyOf(partsIn(atOnce { projects.read(line, 2) {} }, isSd)))
                assertTrue("seed $seed: ${line.sent} messages", line.sent < 400)
            }
        }
    }

    @Test
    fun eachRefusalHasItsWordsAndItsNextStep() {
        val poor = "The connection is too poor. Move closer and try again."
        val no = "The FM-1 didn't accept this."
        val busy = "The FM-1 is busy. Try again in a moment."
        val stop = "Stop the music on the FM-1 first."
        val open = "Project 3 is open and has changes that aren't saved. Replace it anyway?"
        val cases = listOf(
            Triple(ProjOp.STAT, 2, ProjectProblem.OTHER to no),
            Triple(ProjOp.BEGIN, 2, ProjectProblem.OTHER to no),
            Triple(ProjOp.DATA, 5, ProjectProblem.LINK to poor),
            Triple(ProjOp.STAT, 6, ProjectProblem.BUSY to busy),
            Triple(ProjOp.BEGIN, 6, ProjectProblem.BUSY to busy),
            Triple(ProjOp.END, 6, ProjectProblem.BUSY to busy),
            Triple(ProjOp.BEGIN, 7, ProjectProblem.PLAYING to stop),
            Triple(ProjOp.DATA, 7, ProjectProblem.PLAYING to stop),
            Triple(ProjOp.END, 7, ProjectProblem.PLAYING to stop),
            Triple(ProjOp.END, 8, ProjectProblem.UNSAVED to open),
            Triple(ProjOp.BEGIN, 9, ProjectProblem.CHANGED to "Project 3 was saved again on the FM-1 in the meantime."),
            Triple(ProjOp.END, 9, ProjectProblem.CHANGED to "Project 3 was saved again on the FM-1 in the meantime."),
            Triple(ProjOp.BEGIN, 10, ProjectProblem.ROOM to "The FM-1's memory is full. Delete a project you don't need first."),
            Triple(ProjOp.BEGIN, 11, ProjectProblem.CARD to "Put the card back in the FM-1."),
            Triple(ProjOp.DATA, 12, ProjectProblem.NEWER_FORMAT to "This project needs a newer SPOOL-8. Update the FM-1 first."),
            Triple(ProjOp.DATA, 13, ProjectProblem.NOT_A_PROJECT to "This file isn't a complete project."),
            Triple(ProjOp.END, 14, ProjectProblem.OTHER to "The FM-1 couldn't save it. The old project is still there."),
            Triple(ProjOp.BEGIN, 15, ProjectProblem.NOT_ALLOWED to "The FM-1 doesn't allow changes over Bluetooth. Use a cable."),
            Triple(ProjOp.BEGIN, 99, ProjectProblem.OTHER to no),
            // (never the right one, and never another: it answers and gets nowhere)
            Triple(ProjOp.DATA, 4, ProjectProblem.LINK to poor),
            Triple(ProjOp.END, 4, ProjectProblem.LINK to poor),
            Triple(ProjOp.DATA, 3, ProjectProblem.LINK to poor),
            Triple(ProjOp.END, 3, ProjectProblem.LINK to poor),
            Triple(ProjOp.END, 1, ProjectProblem.LINK to poor),
        )
        for ((op, code, said) in cases) {
            val fm1 = fm1().apply { refuses[op] = code }
            val projects = newLink()
            val began = clock.now
            assertEquals("$op $code", said, refusal { projects.put(ProjLine(fm1, clock)) })
            assertEquals("$op $code", bodyOf(simA), bodyOf(fm1.slots[2]))
            val tries = fm1.asked.count { it == op }
            when (code) {
                5 -> assertEquals("a part goes again three times, then it forgets", 4 to 1, tries to fm1.asked.count { it == ProjOp.DROP })
                6 -> assertTrue("$tries times, for ten seconds", tries in 20..21 && clock.now - began in 10_000..12_000)
                14 -> assertEquals("once more", 2, tries)
                7, 8, 9 -> assertEquals("$op $code", 1, tries)
            }
            assertTrue("$op $code: ${clock.now - began} ms", clock.now - began < 400_000)
            // (what was in the way is gone: the same call does it)
            fm1.refuses.clear()
            clock.now += 3_000
            val isOwn = projects.put(ProjLine(fm1, clock))
            assertEquals("$op $code", markB, isOwn.checksum)
        }
    }

    @Test
    fun storedAndNotFinishedIsDoneWithANote() {
        val fm1 = fm1().apply { refuses[ProjOp.END] = 16 }
        assertEquals(WrittenProject(markB, "Turn the FM-1 off and on to finish."), newLink().put(ProjLine(fm1, clock)))
    }

    @Test
    fun whilePlayingItIsReadAndSaidSoOverItsCard() {
        val fm1 = fm1(isSd = true).apply { isPlaying = true }
        assertEquals(true, Loom8File.of(atOnce { newLink().read(ProjLine(fm1, clock), 2) {} }).wasPlaying)
        assertEquals(ProjectProblem.PLAYING, refusal { newLink().put(ProjLine(fm1, clock)) }.first)
        fm1.refuses[ProjOp.GET] = 6
        val said = refusal { atOnce { newLink().read(ProjLine(fm1, clock), 2) {} } }
        assertEquals(ProjectProblem.BUSY to "The FM-1 is busy playing from its card. Stop the music and try again.", said)
    }

    @Test
    fun theOpenOnesChangesAreAskedAboutFirst() {
        val fm1 = fm1(open = 2).apply { isUnsaved = true }
        val projects = newLink()
        assertEquals(ProjectProblem.UNSAVED, refusal { projects.put(ProjLine(fm1, clock)) }.first)
        assertFalse("before anything is sent", ProjOp.BEGIN in fm1.asked)
        fm1.tidies = true
        val written = projects.put(ProjLine(fm1, clock), loseChanges = true)
        assertEquals(listOf(2), fm1.loaded)
        assertEquals("what it is there, not what was sent", projectMark(fm1.slots[2]), written.checksum)
        assertTrue(written.checksum != markB)
        // (the same over itself takes back what was played into it)
        fm1.isUnsaved = true
        fm1.tidies = false
        val file = atOnce { projects.read(ProjLine(fm1, clock), 2) {} }
        projects.put(ProjLine(fm1, clock), file, expected = written.checksum, loseChanges = true)
        assertEquals(listOf(2, 2), fm1.loaded)
    }

    /** The link goes at every request there is, before it or before its answer. */
    @Test
    fun aLinkThatGoesAtAnyRequestIsGoneOnFrom() {
        for (isSd in listOf(false, true)) {
            val new = newFor(isSd)
            val file = fileOf(new, isSd)
            val all = ProjLine(fm1(isSd), clock).also { newLink().put(it, file) }.sent
            for (cut in 1..all) {
                for (isHeard in listOf(false, true)) {
                    // it comes back on the same line
                    val fm1 = fm1(isSd)
                    var atCut = emptyList<PartSum>()
                    fun lineFor(use: LineUse) = ProjLine(fm1, clock, use = use).apply {
                        cutAt = cut
                        this.isHeard = isHeard
                        onCut = { atCut = bodyOf(fm1.slots[2]) }
                    }
                    val alone = lineFor(LineUse.ALONE)
                    assertEquals(projectMark(new), newLink().put(alone, file).checksum)
                    assertEquals(bodyOf(new), bodyOf(fm1.slots[2]))
                    assertTrue("$cut: ${alone.sent} of $all", alone.sent <= all + 5)
                    assertEquals("$cut", if (cut == all && isHeard) bodyOf(new) else bodyOf(simA), atCut)

                    // or on a new one, for the same call
                    fm1.save(2, simA)
                    fm1.restart()
                    val projects = newLink()
                    val said = refusal { projects.put(lineFor(LineUse.BESIDE), file) }
                    assertEquals(ProjectProblem.LINK to "The FM-1 was disconnected. Connect it and try again.", said)
                    val again = ProjLine(fm1, clock, use = LineUse.BESIDE)
                    assertEquals(projectMark(new), projects.put(again, file).checksum)
                    assertEquals(bodyOf(new), bodyOf(fm1.slots[2]))
                    assertTrue("$cut: ${again.sent} of $all", again.sent <= all - cut + 5)
                }
            }
        }
    }

    @Test
    fun aLinkThatStaysAwayIsGivenUpOn() {
        val line = ProjLine(null, clock)
        val began = clock.now
        assertEquals(ProjectProblem.LINK, refusal { newLink().put(line) }.first)
        assertTrue("${clock.now - began} ms", clock.now - began in 10_000..12_000)
        val fm1 = fm1()
        var isDeaf = false
        val dying = ProjLine(fm1, clock) { if (isDeaf) emptyList() else listOf(ProjLine.Late(it)) }
        var since = 0L
        val said = refusal {
            newLink().put(dying) { if (it > 0.5f && !isDeaf) { isDeaf = true; since = clock.now } }
        }
        assertEquals(ProjectProblem.LINK, said.first)
        assertTrue("${clock.now - since} ms", clock.now - since in 60_000..70_000)
        assertEquals(bodyOf(simA), bodyOf(fm1.slots[2]))
    }

    /** An FM-1 that loses END's answer, and perhaps its power after. */
    private fun withoutEndsAnswer(fm1: ProjFm1, before: () -> Unit = {}, after: () -> Unit): ProjLine {
        lateinit var line: ProjLine
        var isDone = false
        line = ProjLine(fm1, clock) { message ->
            if (ProjFrame.of(message)?.op == ProjOp.END.ordinal && !isDone) before()
            if (ProjFrame.of(message)?.op == (ProjOp.END.ordinal or 0x40) && !isDone) {
                isDone = true
                after()
                emptyList()
            } else {
                listOf(ProjLine.Late(message))
            }
        }
        return line
    }

    @Test
    fun endsAnswerLostIsAskedForAgain() {
        val fm1 = fm1()
        assertEquals(markB, newLink().put(withoutEndsAnswer(fm1) {}).checksum)
        assertEquals(2, fm1.asked.count { it == ProjOp.END })
    }

    @Test
    fun endsAnswerLostAndARestartIsLookedInto() {
        // it was done
        val done = fm1()
        assertEquals(markB, newLink().put(withoutEndsAnswer(done) { done.restart() }).checksum)
        assertEquals(1, done.asked.count { it == ProjOp.BEGIN })
        // it wasn't: all of it again
        val not = fm1()
        assertEquals(markB, newLink().put(withoutEndsAnswer(not) { not.save(2, simA); not.restart() }).checksum)
        assertEquals(2, not.asked.count { it == ProjOp.BEGIN })
        assertEquals(bodyOf(simB), bodyOf(not.slots[2]))
        // it was, and the open project was tidied as it was loaded
        val tidied = fm1(open = 2).apply { tidies = true }
        val written = newLink().put(withoutEndsAnswer(tidied) { tidied.restart() })
        assertEquals(projectMark(tidied.slots[2]), written.checksum)
        assertTrue(written.checksum != markB)
        assertEquals(1, tidied.asked.count { it == ProjOp.BEGIN })
        // and somebody saved another there since
        val other = fm1()
        val said = refusal { newLink().put(withoutEndsAnswer(other) { other.save(2, ProjParts.tiny); other.restart() }) }
        assertEquals(ProjectProblem.CHANGED, said.first)
        assertEquals(bodyOf(ProjParts.tiny), bodyOf(other.slots[2]))
        // the same patterns as before and other settings: whose they are can't be told, so nobody's are lost
        val settings = simA[0].copyOf().also { it[60] = 1 }
        val alike = fm1(open = 2).apply { tidies = true }
        val unsure = refusal {
            newLink().put(withoutEndsAnswer(alike) { alike.restart() }, fileOf(listOf(settings) + simA.drop(1)))
        }
        assertEquals(ProjectProblem.CHANGED, unsure.first)
    }

    @Test
    fun anFm1ThatForgetsEachTimeIsNotAskedForEver() {
        val fm1 = fm1()
        val line = ProjLine(fm1, clock) {
            if (ProjFrame.of(it)?.op == ProjOp.END.ordinal) fm1.restart()
            listOf(ProjLine.Late(it))
        }
        assertEquals(ProjectProblem.LINK, refusal { newLink().put(line) }.first)
        assertEquals(6, fm1.asked.count { it == ProjOp.BEGIN })
        assertEquals(bodyOf(simA), bodyOf(fm1.slots[2]))
    }

    @Test
    fun savedOnTheFm1Meanwhile() {
        // while it is read: what is there then
        val read = fm1()
        var gets = 0
        val reading = ProjLine(read, clock) {
            if (ProjFrame.of(it)?.op == ProjOp.GET.ordinal && ++gets == 8) read.save(2, simB)
            listOf(ProjLine.Late(it))
        }
        assertEquals(bodyOf(simB), bodyOf(partsIn(atOnce { newLink().read(reading, 2) {} })))
        // again and again: it isn't read for ever
        val never = fm1()
        val restless = ProjLine(never, clock) {
            if (ProjFrame.of(it)?.op == ProjOp.GET.ordinal) never.save(2, if (gets++ % 2 == 0) simA else simB)
            listOf(ProjLine.Late(it))
        }
        assertEquals(ProjectProblem.BUSY, refusal { atOnce { newLink().read(restless, 2) {} } }.first)
        // between reading and writing
        val between = fm1().apply { save(2, ProjParts.tiny) }
        assertEquals(ProjectProblem.CHANGED, refusal { newLink().put(ProjLine(between, clock)) }.first)
        assertFalse(ProjOp.BEGIN in between.asked)
        // while it is written: theirs stays
        val during = fm1()
        var pieces = 0
        val writing = ProjLine(during, clock) {
            if (ProjFrame.of(it)?.op == ProjOp.DATA.ordinal && ++pieces == 20) during.save(2, ProjParts.tiny)
            listOf(ProjLine.Late(it))
        }
        assertEquals(ProjectProblem.CHANGED, refusal { newLink().put(writing) }.first)
        assertEquals(bodyOf(ProjParts.tiny), bodyOf(during.slots[2]))
    }

    private object Older : Fm1Projects {
        override suspend fun list(line: Fm1Line) = error("not asked")
        override suspend fun read(line: Fm1Line, slot: Int, onProgress: (Float) -> Unit) = error("not asked")
        override suspend fun write(
            line: Fm1Line,
            slot: Int,
            file: ByteArray,
            expected: Long,
            loseChanges: Boolean,
            onAsked: () -> Unit,
            onProgress: (Float) -> Unit,
        ) = error("not asked")
        override suspend fun clear(line: Fm1Line, slot: Int, expected: Long) = error("not asked")
    }

    @Test
    fun anOlderFirmwareHasTheOlderWayOverUsbOnly() {
        val link = newLink()
        for ((transport, way) in listOf(ActiveFm1Transport.USB to Older, ActiveFm1Transport.BLUETOOTH to null)) {
            val began = clock.now
            val line = ProjLine(null, clock, transport)
            assertEquals(way, atOnce { projectsOn(line, link, Older) })
            assertEquals(2 to 1_400L, line.sent to clock.now - began)
            assertEquals(link, atOnce { projectsOn(ProjLine(fm1(), clock, transport), link, Older) })
        }
        val gone = ProjLine(fm1(), clock).apply { cutAt = 1 }
        assertEquals(ProjectProblem.LINK, refusal { atOnce { projectsOn(gone, link, Older) } }.first)
    }

    @Test
    fun aNewerVersionIsReadAndNeverWrittenTo() {
        val fm1 = fm1().apply { version = 2 }
        val link = newLink()
        val line = ProjLine(fm1, clock)
        assertEquals(link, atOnce { projectsOn(line, link, Older) })
        assertEquals(3, atOnce { link.list(line) }.size)
        assertEquals(bodyOf(simA), bodyOf(partsIn(atOnce { link.read(line, 2) {} })))
        fm1.asked.clear()
        assertEquals(ProjectProblem.OTHER to "This SPOOL-8 is newer than the app. Update the app first.", refusal { link.put(line) })
        assertEquals(listOf(ProjOp.HELLO), fm1.asked)
    }

    @Test
    fun whatTheFm1WouldRefuseIsNotSent() {
        val newer = listOf(simB[0].copyOf().also { it[4] = 41 }) + simB.drop(1)
        val fm1 = fm1()
        val line = ProjLine(fm1, clock)
        assertEquals(ProjectProblem.NEWER_FORMAT, refusal { newLink().put(line, fileOf(newer)) }.first)
        assertEquals(listOf(ProjOp.HELLO), fm1.asked)
        fm1.asked.clear()
        assertEquals(ProjectProblem.NOT_A_PROJECT, refusal { newLink().put(line, ByteArray(50)) }.first)
        assertEquals(emptyList<ProjOp>(), fm1.asked)
        fm1.isDenied = true
        assertEquals(ProjectProblem.NOT_ALLOWED, refusal { newLink().put(line) }.first)
        assertEquals(listOf(ProjOp.HELLO), fm1.asked)
    }

    @Test
    fun theOldOneIsKeptBeforeItIsReplaced() {
        val fm1 = fm1()
        val projects = newLink()
        val now = atOnce { projects.list(ProjLine(fm1, clock)) }[2]
        fm1.asked.clear()
        suspend fun replace(slot: ProjectSlot, steps: MutableList<Float>, keep: suspend (ByteArray) -> Unit) =
            projects.replace(ProjLine(fm1, clock), slot, fileOf(simB), loseChanges = false, keep, {}, { steps += it })
        assertFailsWith<IllegalArgumentException> {
            atOnce { replace(now, mutableListOf()) { throw IllegalArgumentException("no space left") } }
        }
        assertFalse(ProjOp.BEGIN in fm1.asked)
        fm1.refuses[ProjOp.GET] = 2
        assertFailsWith<ProjectException> { atOnce { replace(now, mutableListOf()) { error("there is none") } } }
        assertFalse(ProjOp.BEGIN in fm1.asked)
        fm1.refuses.clear()

        val steps = mutableListOf<Float>()
        var kept = EMPTY
        val written = atOnce { replace(now, steps) { kept = it } }
        assertEquals(markB, written.checksum)
        assertEquals(bodyOf(simA), bodyOf(partsIn(kept)))
        assertEquals(steps.sorted(), steps)
        assertEquals(1f, steps.last())
        // (an empty slot has nothing to keep)
        atOnce { replace(ProjectSlot(1, null), steps) { error("nothing to keep") } }
        assertEquals(bodyOf(simB), bodyOf(fm1.slots[1]))
    }

    @Test
    fun withoutRoomTheSlotIsEmptiedFirst() {
        val big = { n: Int ->
            val patterns = le32(2) + le32(9) + le32(9) + le32((3_840L - 4) * (n - 1) - 12) + ByteArray(3_840 - 16)
            listOf(simB[0], patterns) + List(n - 2) { le32(2) + ByteArray(3_836) } + List(8 - n) { EMPTY }
        }
        val fm1 = ProjFm1(isSd = false) { clock.now }.apply { save(0, big(7)); save(1, big(6)); save(2, big(4)) }
        val projects = newLink()
        val line = ProjLine(fm1, clock)
        val old = projectMark(big(6))
        assertEquals(ProjectProblem.ROOM, refusal { projects.put(line, fileOf(big(7)), 1, old) }.first)
        assertEquals(bodyOf(big(6)), bodyOf(fm1.slots[1]))
        atOnce { projects.clear(line, 1, old) }
        assertNull(atOnce { projects.list(line) }[1].project)
        assertEquals(projectMark(big(7)), projects.put(line, fileOf(big(7)), 1, expected = 0).checksum)
        fm1.asked.clear()
        val open = refusal { atOnce { projects.clear(line, 0, projectMark(big(7))) } }
        assertEquals(ProjectProblem.NOT_ALLOWED to "Project 1 is open. Open another one on the FM-1 first.", open)
        assertEquals("nothing is begun", listOf(ProjOp.HELLO, ProjOp.STAT), fm1.asked)
    }

    @Test
    fun aProjectOfTheOtherEditionGoesWithoutItsFilesAndSaysSo() {
        val withASample = Base64.decode(ProjVectors.PAGE_FILE_WITH_A_SAMPLE)
        val own = partsIn(withASample)
        val settings = own[0].copyOf().also { it[32] = (it[32].toInt() and 15 or 0x50).toByte() } // (from slot 6)
        val sdParts = listOf(settings) + own.slice(1..6) + ProjParts.names
        val standard = fm1()
        val toStandard = newLink().put(ProjLine(standard, clock), fileOf(sdParts, isSd = true))
        assertEquals("It comes from SPOOL-8 SD, whose samples are files on its card. Choose samples for its tracks again.", toStandard.note)
        assertEquals(own[0][32].toInt() and 15, standard.slots[2][0][32].toInt())
        assertEquals(0, standard.slots[2][Proj.NAMES].size)
        val sd = fm1(isSd = true)
        val toSd = newLink().put(ProjLine(sd, clock), withASample)
        assertEquals("Its samples aren't in the file. If its tracks play the wrong ones, choose them again.", toSd.note)
        sd.save(2, simA)
        assertNull("it plays none", newLink().put(ProjLine(sd, clock), fileOf(simB)).note)
    }

    @Test
    fun anEmptySlotIsNoFile() {
        val said = refusal { atOnce { newLink().read(ProjLine(fm1(), clock), 1) {} } }
        assertEquals("Project 2 is empty, so there is nothing to save.", said.second)
        val cardless = fm1(isSd = true).apply { isCardIn = false }
        assertEquals(ProjectProblem.CARD, refusal { atOnce { newLink().read(ProjLine(cardless, clock), 2) {} } }.first)
    }
}
