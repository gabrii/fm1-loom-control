package com.gabrii.spool8.backup

import com.gabrii.spool8.FakeUsb
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le32
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Whole backups, against an FM-1 that says what the firmware's own backup.c says. */
class UsbBackupTest {
    private val standard = vector("standard")
    private val image = Loom8File.of(standard).image
    private val samples = Loom8File.of(standard).section(Loom8File.BANK)!!
    private val nothing = Loom8File.imageOf(List(24) { ByteArray(0) })
    private val words = BackupExchange.Words("press Back up now again", "press Restore again")

    private val bank = PlainBank(samples)
    private val card = PlainCard()
    private val backups = UsbBackup(bank, card)
    private var asked = 0
    private val progress = mutableListOf<Float>()

    private fun save(fm1: FakeFm1, line: FakeLine = FakeLine(fm1)): ByteArray =
        atOnce { backups.save(line) { progress += it } }

    private fun restore(fm1: FakeFm1, file: ByteArray = standard, line: FakeLine = FakeLine(fm1)): String? =
        atOnce { backups.restore(line, file, { asked++ }) { progress += it } }

    /** What the website's page says, with the app's own buttons in it. */
    private fun asThePageSays(what: String): String = BackupVectors.said.getValue(what)
        .replace("Press Back up again", "Press Back up now again")
        .replace("press Back up again", "press Back up now again")
        .replace("update it on the Install page", "press FIRMWARE at the top to update it")

    private fun failure(work: () -> Unit): String = assertFailsWith<BackupException> { work() }.message!!

    private fun assertWentUp() {
        assertEquals(progress.sorted(), progress.toList())
        assertEquals(1f, progress.last())
        assertTrue("from 0 to 1", progress.all { it in 0f..1f })
    }

    private fun sum(messages: List<ByteArray>): Pair<Int, Long> {
        val all = messages.flatMap { it.toList() }.toByteArray()
        return all.size to crc32(all)
    }

    /** Both sides' every byte, as the website's page and the firmware's backup.c said them (tests/host/app_backup.sh). */
    @Test
    fun itSaysWhatThePageAndTheFirmwareSay() {
        val one = Loom8File.of(image).imageOf(0, 1)
        for ((what, real) in BackupVectors.spoken) {
            val fm1 = FakeFm1(if (what == "restore") Loom8File.of(image).imageOf(1) else image)
            fm1.isPlaying = what == "playing"
            fm1.hasNoRoom = what == "no room"
            fm1.answer = mapOf("HOME" to 11, "nobody" to 13)[what] ?: 0
            val exchange = BackupExchange(FakeLine(fm1), words)
            val before = fm1.image
            val result = runCatching {
                atOnce {
                    if (what == "save") {
                        exchange.save {}
                    } else {
                        exchange.restore(Loom8File.of(if (what in listOf("restore", "no room")) image else one), {}, {})
                    }
                }
            }
            assertEquals(what, real.result == 0, result.isSuccess)
            assertEquals("$what, ours", real.ourSize to real.ourSum, sum(fm1.heard))
            assertEquals("$what, the FM-1's", real.fm1Size to real.fm1Sum, sum(fm1.said))
            when (what) {
                "restore", "no room" -> assertArrayEquals(image, fm1.image)
                "restore one" -> assertEquals(listOf(0, 1, 2), Loom8File.of(fm1.image).projects.map { it.slot })
                else -> assertArrayEquals(before, fm1.image)
            }
        }
    }

    @Test
    fun aStandardEditionsBackupHasItsSamples() {
        assertArrayEquals(standard, save(FakeFm1(image)))
        assertWentUp()
    }

    @Test
    fun anSdEditionsBackupIsMarked() {
        val sd = vector("sd")
        assertArrayEquals(sd, save(FakeFm1(Loom8File.of(sd).image, FakeFm1.SD_CARD)))
        assertWentUp()
    }

    @Test
    fun aBackupMadeWithoutTheCardSaysSo() {
        val noCard = vector("noCard")
        val file = save(FakeFm1(Loom8File.of(noCard).image, FakeFm1.SD_CARD))
        assertArrayEquals(noCard, file)
        val notes = UsbBackup.notesOnSaved(Loom8File.of(file))
        assertEquals(2, notes.size)
        assertTrue(notes[0], notes[0].startsWith("The card wasn't in the FM-1"))
        assertEquals(emptyList<String>(), UsbBackup.notesOnSaved(Loom8File.of(standard)))
    }

    @Test
    fun aRestorePutsEverythingBackAndAsksOnce() {
        val fm1 = FakeFm1(nothing)
        bank.image = ByteArray(0)
        assertNull(restore(fm1))
        assertArrayEquals(image, fm1.image)
        assertArrayEquals(samples, bank.image)
        assertEquals(1, asked)
        assertWentUp()
    }

    @Test
    fun anOlderBackupIsRestoredWithoutItsPresets() {
        val old = vector("version1")
        val fm1 = FakeFm1(image)
        bank.image = byteArrayOf(1)
        assertNull(restore(fm1, old))
        val now = Loom8File.of(fm1.image)
        assertEquals(0 to 2, presetsIn(now) to kitsIn(now))
        assertEquals("its samples aren't touched", 1, bank.image.size)
    }

    @Test
    fun aLostOrDoubledMessageOfARestoreIsNoHarm() {
        val whole = FakeFm1(nothing).also { restore(it) }
        for (k in 0 until whole.said.size) {
            for (bad in listOf("lost", "doubled", "unheard")) {
                val fm1 = FakeFm1(nothing)
                when (bad) {
                    "lost" -> fm1.lost = setOf(k)
                    "doubled" -> fm1.doubled = setOf(k)
                    else -> fm1.unheard = setOf(k + 1)
                }
                asked = 0
                val isLast = k == whole.said.size - 1
                try {
                    restore(fm1)
                } catch (e: BackupException) {
                    // (the last one says that it's done, and the FM-1 says it again when it got no answer)
                    throw AssertionError("$bad ${k + 1} of ${whole.said.size}: ${e.message}")
                }
                assertEquals("$bad $k", 1, asked)
                if (!isLast) assertArrayEquals(image, fm1.image)
            }
        }
    }

    @Test
    fun aRestoreThatTheFm1DoesNotHearHasNoAnswer() {
        val fm1 = FakeFm1(nothing).apply { unheard = setOf(0) }
        assertEquals(asThePageSays("restore, no answer"), failure { restore(fm1) })
        assertArrayEquals(nothing, fm1.image)
    }

    @Test
    fun aDoubledMessageOfABackupIsNoHarmAndALostOneIsSaid() {
        val last = image.size / 128 + 1
        for (k in 0..last) {
            assertArrayEquals(standard, save(FakeFm1(image).apply { doubled = setOf(k) }))
            val said = failure { save(FakeFm1(image).apply { lost = setOf(k) }) }
            val expected = when (k) {
                0, last - 1 -> "save, damaged"
                last -> "save, stopped"
                else -> "save, a piece lost"
            }
            assertEquals("message $k", asThePageSays(expected), said)
        }
        val all = FakeFm1(image).apply { lost = (0..last).toSet() }
        assertEquals(asThePageSays("save, no answer"), failure { save(all) })
    }

    @Test
    fun whatAnEarlierBackupStillSendsIsNotTaken() {
        val fm1 = FakeFm1(image)
        val line = FakeLine(fm1)
        line.send(Fm1Frame(0x42, "LM8B".encodeToByteArray()).toSysEx())
        val late = fm1.coming.drop(40).take(3).map { (_, m) -> 0L to m }
        // (they come after the next request was sent)
        val again = object : com.gabrii.spool8.link.Fm1Line by line {
            override fun send(message: ByteArray) {
                line.send(message)
                if (Fm1Frame.of(message)?.cmd == 0x42) fm1.coming.addAll(0, late)
            }
        }
        assertArrayEquals(image, atOnce { BackupExchange(again, words).save {} }.image)
    }

    @Test
    fun aDamagedOrUnreadableBackupIsSaid() {
        assertEquals(asThePageSays("save, unreadable"), failure { save(FakeFm1(image).apply { status = 1 }) })
        val changed = image.copyOf().also { it[300]++ }
        val said = failure { save(FakeFm1(changed)) }
        assertEquals("The backup arrived damaged (This backup is damaged (part 1: a byte changed).). Press Back up now again.", said)
    }

    @Test
    fun aSlowCardIsWaitedFor() {
        assertArrayEquals(standard, save(FakeFm1(image).apply { slowMs = 2_900 }))
        val fm1 = FakeFm1(nothing).apply { slowMs = 2_900 }
        assertNull(restore(fm1))
        assertArrayEquals(image, fm1.image)
    }

    @Test
    fun thePersonHasAMinute() {
        val fm1 = FakeFm1(nothing).apply { answersAfterMs = 60_000 }
        assertNull(restore(fm1))
        assertArrayEquals(image, fm1.image)
    }

    @Test
    fun whyItWasNotRestoredIsSaid() {
        fun said(setUp: FakeFm1.() -> Unit, file: ByteArray = standard): String {
            val fm1 = FakeFm1(nothing).apply(setUp)
            bank.image = ByteArray(0)
            val said = failure { restore(fm1, file) }
            assertArrayEquals(nothing, fm1.image)
            assertEquals("the samples stay too", 0, bank.image.size)
            return said
        }
        assertEquals("Not restored. HOME was pressed on the FM-1. Nothing changed.", said({ answer = 11 }))
        assertEquals(
            "Not restored. Nobody answered on the FM-1 within a minute. Nothing changed. Press Restore again, then press SEL on the FM-1.",
            said({ answer = 13 }),
        )
        assertEquals(
            "STOP FIRST. SPOOL-8 is playing. Press PLAY on the FM-1 to stop it, then press Restore again. Nothing changed.",
            said({ isPlaying = true }),
        )
        assertEquals(
            "Not restored. This SPOOL-8 can't take a backup that leaves parts out. Press FIRMWARE at the top to update " +
                "it, then restore again. Nothing changed.",
            said({ isOld = true }, vector("noCard")),
        )
        for ((code, problem) in BackupVectors.problems) {
            if (code in listOf(10, 11, 13)) continue
            val after = if (code == 12) "" else " Nothing changed. Try again."
            assertEquals("Not restored. There was a problem with $problem.$after", said({ answer = code }))
        }
        assertEquals("Not restored. There was a problem with code 77. Nothing changed. Try again.", said({ answer = 77 }))
    }

    @Test
    fun theCableOutAtEveryStepOfABackup() {
        val count = image.size / 128 + 1 + 1 + 2 // (its frames, its end, who it is twice)
        for (k in 0 until count) {
            val fm1 = FakeFm1(image)
            val line = FakeLine(fm1).apply { outAfter = k }
            assertEquals("after $k", asThePageSays("save, unplugged"), failure { save(fm1, line) })
        }
        bank.breaksWith = LineLostException()
        assertEquals(asThePageSays("save, unplugged"), failure { save(FakeFm1(image)) })
    }

    @Test
    fun theCableOutAtEveryStepOfARestore() {
        val count = 2 + FakeFm1(nothing).also { restore(it) }.said.size
        for (k in 2 until count) {
            val fm1 = FakeFm1(nothing)
            val line = FakeLine(fm1).apply { outAfter = k }
            assertEquals("after $k", asThePageSays("restore, unplugged"), failure { restore(fm1, standard, line) })
            // (it's asked before the last one, which says that it's done)
            if (k < count - 1) assertArrayEquals(nothing, fm1.image)
        }
    }

    @Test
    fun withNoRoomToKeepTheOldOneACableOutAfterSelIsSaid() {
        val whole = FakeFm1(image).apply { hasNoRoom = true }
        restore(whole)
        assertArrayEquals(image, whole.image)
        val beforeSel = whole.said.indexOfFirst { Fm1Frame.of(it)!!.body[4] == 0xC1.toByte() } + 1
        for (k in beforeSel..whole.said.size) {
            val fm1 = FakeFm1(image).apply { hasNoRoom = true }
            val said = failure { restore(fm1, standard, FakeLine(fm1).apply { outAfter = 2 + k }) }
            val isWriting = k in beforeSel + 1 until whole.said.size // (the last one says that it's done)
            assertEquals(
                "after $k",
                if (isWriting) "The FM-1 was disconnected. SPOOL-8 has only a part of it now. Restore it again to finish it."
                else asThePageSays("restore, unplugged"),
                said,
            )
        }
    }

    @Test
    fun onlySpool8OverUsbIsAsked() {
        val other = FakeFm1(image, "FM-1_3110")
        assertEquals("The FM-1 runs other firmware (FM-1_3110), not SPOOL-8. Install SPOOL-8 first.", failure { save(other) })
        assertEquals("nothing else is sent to it", 0, other.heard.size)
        val silent = object : com.gabrii.spool8.link.Fm1Line by FakeLine(FakeFm1(image)) {
            override fun send(message: ByteArray) = Unit
        }
        assertTrue(failure { atOnce { backups.save(silent) {} } }.startsWith("SPOOL-8 not found."))
        val fm1 = FakeFm1(image)
        val said = failure { save(fm1, FakeLine(fm1, ActiveFm1Transport.BLUETOOTH)) }
        assertEquals("This works over USB only. Connect the FM-1 with a USB data cable.", said)
    }

    @Test
    fun aDamagedFileIsNotSent() {
        val fm1 = FakeFm1(nothing)
        assertEquals("This backup is damaged (the whole file's check).", failure { restore(fm1, image.copyOf().also { it[it.size - 1]++ }) })
        assertEquals(0, fm1.heard.size)
        assertEquals(0, asked)
    }

    @Test
    fun samplesThatFailAfterTheRestoreAreSaid() {
        bank.breaksWith = IllegalStateException("LOOM-8 stopped answering.")
        val fm1 = FakeFm1(nothing)
        assertEquals(
            "SPOOL-8 restored the backup, but not the samples: LOOM-8 stopped answering. Restore again to send them.",
            failure { restore(fm1) },
        )
        assertArrayEquals(image, fm1.image)
        bank.breaksWith = LineLostException()
        val said = failure { restore(FakeFm1(nothing)) }
        assertEquals(
            "SPOOL-8 restored the backup, but not the samples: The FM-1 was disconnected. Restore again to send them.",
            said,
        )
    }

    /** From before 0.19, whose bank was larger. */
    @Test
    fun moreSamplesThanTheBankHoldsStayInTheFile() {
        val file = Loom8File.join(image, listOf(Loom8File.Section(Loom8File.BANK, PlainBank.imageOf(216 * 1024))))
        val fm1 = FakeFm1(nothing)
        val said = restore(fm1, file)!!
        assertTrue(said, said.startsWith("The samples in the backup take 214 KB, and this SPOOL-8's sample bank holds 198 KB, so"))
        assertArrayEquals(image, fm1.image)
        assertArrayEquals(samples, bank.image)
        assertWentUp()
    }

    @Test
    fun anSdBackupOnAStandardEditionSaysWhatItLacks() {
        val fm1 = FakeFm1(nothing)
        val said = restore(fm1, vector("sd"))!!
        assertTrue(said, said.startsWith("The backup comes from SPOOL-8 SD, so its samples aren't in it"))
        assertEquals(listOf(0, 1), Loom8File.of(fm1.image).projects.map { it.slot })
        assertNull("and on an SD one nothing", restore(FakeFm1(nothing, FakeFm1.SD_CARD), vector("sd")))
    }

    @Test
    fun aStandardBackupsSamplesGoOnTheCard() {
        val table = "/FM1/FM-1_16/TAB/CUR"
        card.files[table] = ByteArray(8192)
        val said = restore(FakeFm1(nothing, FakeFm1.SD_CARD))!!
        assertTrue(said, said.contains("Turn the FM-1 off and on"))
        for (file in BackupVectors.onCard) {
            val written = card.files.getValue(file.path)
            assertEquals(file.path, file.size to file.sum, written.size to crc32(written))
        }
        assertEquals(BackupVectors.onCard.size, card.files.size)
        assertWentUp()

        // what its projects use there already stays
        card.files[table] = ByteArray(8192).also { it[256] = 'x'.code.toByte() }
        val other = card.files.getValue("/FM1/FM-1_16/TAB/PROJ1").copyOf(300)
        card.files["/FM1/FM-1_16/TAB/PROJ1"] = other
        assertTrue(restore(FakeFm1(nothing, FakeFm1.SD_CARD))!!.contains("had other samples in use"))
        assertArrayEquals(other, card.files.getValue("/FM1/FM-1_16/TAB/PROJ1"))
    }

    @Test
    fun aFileOfOneProjectLeavesTheRest() {
        val fm1 = FakeFm1(nothing)
        assertNull(restore(fm1, vector("one")))
        assertEquals(listOf(0), Loom8File.of(fm1.image).projects.map { it.slot })
        val gone = failure { restore(FakeFm1(nothing).apply { answer = 11 }, vector("one")) }
        assertEquals("Not restored. HOME was pressed on the FM-1. Nothing changed.", gone)
    }

    /** Over the session's own line, with the app's other talk with the FM-1 stopped. */
    @Test
    fun overTheRealLine() {
        val rig = SessionRig().start()
        rig.usb.plug(FakeUsb.FM1)
        val fm1 = FakeFm1(image)
        var saved: Result<ByteArray>? = null
        var restored: Result<String?>? = null
        CoroutineScope(LoopDispatcher(rig.loop)).launch {
            saved = runCatching { rig.session.fm1.use(LineUse.ALONE) { backups.save(this) {} } }
            fm1.image = nothing
            restored = runCatching { rig.session.fm1.use(LineUse.ALONE) { backups.restore(this, standard, { asked++ }) {} } }
        }
        rig.loop.run()
        fun exchange(isDone: () -> Boolean) {
            repeat(20_000) {
                if (isDone()) return
                val ours = rig.wire.log.filter { it.first == "usb" }.map { it.second }
                rig.wire.log.clear()
                for (m in ours) fm1.hear(m, rig.loop.nowMs())
                fm1.coming.removeFirstOrNull()?.let { rig.usb.says(FakeUsb.FM1, 0, it.second) }
                rig.loop.run(1)
            }
        }
        exchange { restored != null }
        assertArrayEquals(standard, saved!!.getOrThrow())
        assertNull(restored!!.getOrThrow())
        assertArrayEquals(image, fm1.image)
        assertEquals(1, asked)

        // and the cable out in the middle
        saved = null
        CoroutineScope(LoopDispatcher(rig.loop)).launch {
            saved = runCatching { rig.session.fm1.use(LineUse.ALONE) { backups.save(this) {} } }
        }
        rig.loop.run()
        var steps = 0
        exchange { steps++ > 50 }
        rig.usb.unplug(FakeUsb.FM1)
        rig.loop.run(10)
        assertEquals(asThePageSays("save, unplugged"), saved!!.exceptionOrNull()!!.message)
    }

    @Test
    fun aRequestOutsideTheFileIsRefused() {
        val line = object : com.gabrii.spool8.link.Fm1Line by FakeLine(FakeFm1(image)) {
            override suspend fun next(timeoutMs: Long): ByteArray =
                Fm1Frame(0x30, byteArrayOf(0) + le32(0x100000) + le32(16).copyOf(3)).toSysEx()
        }
        val said = failure { atOnce { BackupExchange(line, words).restore(Loom8File.of(image), {}, {}) } }
        assertEquals(asThePageSays("restore, outside"), said)
    }
}
