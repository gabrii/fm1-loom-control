package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.FakeLoop
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.SessionLine
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.install.FakeFm1
import com.gabrii.spool8.update.install.FirmwareIdentity
import com.gabrii.spool8.update.install.FirmwarePackage
import com.gabrii.spool8.update.install.Installed
import com.gabrii.spool8.update.install.Installer
import com.gabrii.spool8.update.install.TestPackage
import com.gabrii.spool8.update.install.UPGRADE
import com.gabrii.spool8.update.install.WaitingInstall
import com.gabrii.spool8.update.install.findWaitingInstall
import com.gabrii.spool8.update.install.identify
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A full backup of a fake FM-1 ([FakeFm1]), with everything that goes wrong on the way. */
class FullBackupTest {
    private val loop = FakeLoop()
    private val told = mutableListOf<FullBackupProgress>()
    private val backup = FullBackup { told.add(it) }
    private var ended: Result<FullBackupFile>? = null

    private fun fm1(runs: String = SPOOL8) = FakeFm1(loop, runs)

    private fun begin(fm1: FakeFm1): Job {
        ended = null
        told.clear()
        val line = fm1.line(fm1.transport)
        return CoroutineScope(LoopDispatcher(loop)).launch { ended = runCatching { backup.run(line) } }
    }

    private fun save(fm1: FakeFm1): Result<FullBackupFile> {
        begin(fm1)
        loop.run(250_000)
        return ended!!
    }

    private fun Result<FullBackupFile>.problem(): FullBackupProblem? = (exceptionOrNull() as? FullBackupException)?.problem

    private fun checkSaved(fm1: FakeFm1, result: Result<FullBackupFile>, what: String = "") {
        assertTrue("$what: ${result.exceptionOrNull()}", result.isSuccess)
        assertTrue(what, result.getOrThrow().bytes.contentEquals(fm1.memory))
        assertEquals(what, "0102030405060708", result.getOrThrow().unitId)
        assertFalse(what, backup.isAway)
        assertNull(what, fm1.loader)
        checkOnlyAllowedWasSent(fm1)
    }

    /** What could harm an FM-1 is never sent, and the helper's commands only to the helper. */
    private fun checkOnlyAllowedWasSent(fm1: FakeFm1) {
        for (message in fm1.toFm1) {
            val isPlain = message.contentEquals(UPGRADE) || message.contentEquals(LEAVE)
            assertTrue(message.hex(), isPlain || FakeFm1.commandOf(message) in setOf(0x11, 0x12, 0x23, 0x24, 0x30))
        }
    }

    private fun FakeFm1.sent(cmd: Int) = toFm1.count { FakeFm1.commandOf(it) == cmd }
    private fun FakeFm1.sent(message: ByteArray) = toFm1.count { it.contentEquals(message) }

    @Test
    fun allOfTheMemory() {
        val fm1 = fm1()
        checkSaved(fm1, save(fm1))
        assertEquals(1, fm1.sent(UPGRADE))
        assertEquals("the helper is asked once", 1, fm1.sent(0x12))
        assertEquals("nothing is read twice, but the firmware's first sector", FIRST + 2_048, fm1.sent(0x23))
        assertEquals(1, fm1.sent(0x24))
        assertEquals(1, fm1.sent(LEAVE))
        assertEquals("only who is back is asked after it", 0, fm1.toFm1.dropWhile { !it.contentEquals(LEAVE) }.drop(1).count { FakeFm1.commandOf(it) != 0x11 })
        assertEquals("the firmware is as it was", SPOOL8, fm1.runs)

        assertEquals(FullBackupStep.entries.toList(), told.map { it.step }.distinct())
        assertEquals("never back", told.map { it.progress }.sorted(), told.map { it.progress })
        assertEquals(0f, told.first().progress)
        assertEquals(1f, told.last().progress)
        val locked = setOf(FullBackupStep.RESTARTING_TO_READ, FullBackupStep.RETURNING)
        assertTrue(told.all { it.canCancel == it.step !in locked })
    }

    @Test
    fun eachFirmwareGetsThePackageItTakes() {
        val listed = HelperPackage.LISTED
        val plain = HelperPackage.PLAIN
        for ((identity, packages) in mapOf(
            "FM-1_10004704" to listOf(listed, plain),
            "FM-1_16004800" to listOf(listed, plain),
            "FM-1_100" to listOf(listed, plain), // (an older LOOM-8, which says no more)
            "FM-1_918" to listOf(listed, plain),
            "FM-1_91061" to listOf(listed, plain),
            "FM-1_0000100" to listOf(plain, listed),
            "FM-1_726" to listOf(plain, listed),
            "FM-1_015" to listOf(plain),
            "FM-1_016" to listOf(plain),
            "FM-1_102" to listOf(plain),
        )) assertEquals(identity, packages, HelperPackage.forFirmware(FirmwareIdentity.named(identity)!!))

        // one that refuses the first goes on as it was, and is given the other
        val refusesPlain = fm1("FM-1_726").apply { takesPackageWith = { 0 in it } }
        checkSaved(refusesPlain, save(refusesPlain))
        assertEquals(2, refusesPlain.sent(UPGRADE))
        // M-VAVE's refuses the one with an empty firmware in it: it isn't asked
        val mvaves = fm1("FM-1_015").apply {
            takesPackageWith = { 0 !in it }
            tellsAllAfter = null
        }
        checkSaved(mvaves, save(mvaves))
        assertEquals(1, mvaves.sent(UPGRADE))
    }

    @Test
    fun aFirmwareThatTakesNeitherPlaysOn() {
        val fm1 = fm1("FM-1_726").apply { takesPackageWith = { false } }
        val result = save(fm1)
        assertEquals(FullBackupProblem.REFUSED, result.problem())
        assertEquals("This FM-1's firmware doesn't let an app copy its memory. Nothing was changed.", result.exceptionOrNull()?.message)
        assertEquals("both were tried", 2, fm1.sent(UPGRADE))
        assertFalse(backup.isAway)
        assertEquals(0, fm1.sent(LEAVE) + fm1.sent(0x12) + fm1.sent(0x23))
        val odd = fm1().apply { asksBeyond = true }
        assertEquals(FullBackupProblem.REFUSED, save(odd).problem())
    }

    @Test
    fun whoIsNeverGivenTheHelper() {
        for ((identity, problem) in mapOf(
            "SMK-37_930" to FullBackupProblem.NOT_AN_FM1, // (starts its own updater at the first message)
            "SMK-37 Pro_900" to FullBackupProblem.NOT_AN_FM1,
            "MiniFM_016" to FullBackupProblem.NOT_AN_FM1,
            "FM1_OFFICIAL_OPEN" to FullBackupProblem.OPEN_FIRMWARE,
            "FM1_COMMUNITY_12" to FullBackupProblem.OPEN_FIRMWARE,
            "FM-1_8000014" to FullBackupProblem.OPEN_FIRMWARE,
        )) {
            val fm1 = fm1(identity).apply { tellsAllAfter = null }
            assertEquals(identity, problem, save(fm1).problem())
            assertTrue("$identity was only asked what it is", fm1.toFm1.all { FakeFm1.commandOf(it) == 0x11 })
        }
        for ((loader, problem) in mapOf(
            "ota-SMK-37_930" to FullBackupProblem.NOT_AN_FM1,
            "ota-FM-1_015" to FullBackupProblem.UPDATE_MODE,
            "ota-FM1C_1a2b3c" to FullBackupProblem.UPDATE_MODE,
            "ota-FM-1_900" to FullBackupProblem.UPDATE_MODE,
        )) {
            val fm1 = fm1().apply { this.loader = loader }
            assertEquals(loader, problem, save(fm1).problem())
            val asked = if (loader == HELPER_IDENTITY) setOf(0x11, 0x12) else setOf(0x11)
            assertTrue("$loader was only asked what it is", fm1.toFm1.all { FakeFm1.commandOf(it) in asked })
            assertEquals("and is left as it is", loader, fm1.loader)
        }
    }

    @Test
    fun nothingThereOrNoCable() {
        val fm1 = fm1().apply { cable = { _, _ -> null } }
        assertEquals(FullBackupProblem.NOT_FOUND, save(fm1).problem())
        fm1.unplug()
        assertEquals(FullBackupProblem.NOT_FOUND, save(fm1).problem())
        val far = fm1().apply { line(ActiveFm1Transport.BLUETOOTH) }
        assertEquals(FullBackupProblem.NEEDS_CABLE, save(far).problem())
        assertEquals(0, far.messages)
    }

    @Test
    fun theHelperFromABackupThatWasCutOffCarriesOn() {
        val fm1 = fm1().apply {
            loader = HELPER_IDENTITY
            isHelper = true
        }
        checkSaved(fm1, save(fm1))
        assertEquals(0, fm1.sent(UPGRADE) + fm1.sent(0x30))
        // m-bootloader's MIDI mode answers alike, and isn't it: no read
        val midi = fm1().apply {
            loader = HELPER_IDENTITY
            isHelper = true
            helpersKind = 1
        }
        assertEquals(FullBackupProblem.UPDATE_MODE, save(midi).problem())
        assertTrue(midi.toFm1.all { FakeFm1.commandOf(it) in setOf(0x11, 0x12) })
    }

    @Test
    fun aHelperThatNeverComes() {
        // (it stays dark)
        val dark = fm1().apply { comesBack = false }
        var result = save(dark)
        assertEquals(FullBackupProblem.NO_HELPER, result.problem())
        assertTrue(backup.isAway && (result.exceptionOrNull() as FullBackupException).isAway)
        assertTrue(result.exceptionOrNull()!!.message!!.endsWith(FullBackup.AWAY))
        // (it's on the cable and says nothing, until its own five minutes are over)
        val silent = fm1().apply { isHelperSilent = true }
        result = save(silent)
        assertEquals(FullBackupProblem.NO_HELPER, result.problem())
        assertTrue(backup.isAway)
        assertEquals(0, silent.sent(0x12) + silent.sent(0x23))
        loop.run(200_000)
        assertNull(silent.loader)
        // (the firmware starts again in its place)
        val same = fm1().apply { cable = { _, m -> m.also { if (isHelper) leaves(this) } } }
        result = save(same)
        assertEquals(FullBackupProblem.NO_HELPER, result.problem())
        assertFalse(backup.isAway)
        assertEquals(FullBackupProblem.NO_HELPER.text, result.exceptionOrNull()?.message)
    }

    private fun leaves(fm1: FakeFm1) {
        fm1.isHelper = false
        fm1.loader = null
    }

    @Test
    fun aCopyThatIsNotTheMemoryIsNotKept() {
        val fm1 = fm1().apply { helpersSumIsOff = true }
        assertEquals(FullBackupProblem.DIFFERENT, save(fm1).problem())
        assertEquals(1, fm1.sent(LEAVE))
        assertFalse(backup.isAway)
        val larger = fm1().apply { helpersCapacity = 0x200000 }
        assertEquals(FullBackupProblem.OTHER_MEMORY, save(larger).problem())
        assertEquals(FIRST, larger.sent(0x23))
        assertEquals(1, larger.sent(LEAVE))
        assertNull(larger.loader)
        val refuses = fm1().apply { memory = FakeFm1.MEMORY.copyOf(0x5000) }
        assertEquals(FullBackupProblem.STOPPED, save(refuses).problem())
        assertEquals("a refusal isn't asked again", FIRST + 41, refuses.sent(0x23))
        assertEquals(1, refuses.sent(LEAVE))
        assertNull(refuses.loader)
    }

    /** The messages of a whole backup to try something at: all but the many reads, of which a few at both ends. */
    private val moments: List<Int> by lazy {
        val fm1 = fm1()
        checkSaved(fm1, save(fm1))
        leaves = fm1.messages - 4 // (then who are you, its name, all of it)
        firstRead = leaves - 2 - 2 * (FIRST + 2_048)
        (1..firstRead + 6).toList() + (firstRead + 2_001) + (leaves - 3..fm1.messages)
    }
    private var firstRead = 0
    private var leaves = 0

    /** A backup that has come to reading is cancelled there, since the rest is long and tried elsewhere. */
    private fun checkReads(fm1: FakeFm1, what: String) {
        val before = fm1.cable
        val readsBefore = fm1.sent(0x23)
        lateinit var job: Job
        fm1.cable = { n, m ->
            if (FakeFm1.commandOf(m) == 0x23 && fm1.sent(0x23) > readsBefore + FIRST + 5) job.cancel()
            before(n, m)
        }
        job = begin(fm1)
        loop.run(250_000)
        assertTrue("$what: ${ended!!.exceptionOrNull()}", ended!!.exceptionOrNull() is CancellationException)
        assertEquals(what, FullBackupStep.READING, told[told.size - 2].step)
        assertFalse(what, backup.isAway)
        assertNull(what, fm1.loader)
        checkOnlyAllowedWasSent(fm1)
        fm1.cable = before
    }

    @Test
    fun aMessageThatIsLostOrComesTwice() {
        for (at in moments) {
            val doubled = fm1().apply { isDoubled = { it == at } }
            val lost = fm1().apply { cable = { n, m -> m.takeIf { n != at } } }
            if (at > firstRead + 6) {
                checkSaved(doubled, save(doubled), "message $at twice")
                checkSaved(lost, save(lost), "message $at lost")
            } else {
                checkReads(doubled, "message $at twice")
                checkReads(lost, "message $at lost")
            }
        }
        val all = fm1().apply { isDoubled = { true } }
        checkSaved(all, save(all))
    }

    @Test
    fun theOneOfTwoFm1sIsNotGuessed() {
        val fm1 = fm1().apply { fm1s = 2 }
        assertEquals(FullBackupProblem.MORE_THAN_ONE, save(fm1).problem())
        assertEquals(0, fm1.messages)
        // (the other is plugged in while this one restarts)
        val joined = fm1()
        begin(joined)
        while (joined.loader == null && ended == null) loop.run(50)
        joined.fm1s = 2
        loop.run(250_000)
        assertEquals(FullBackupProblem.MORE_THAN_ONE, ended!!.problem())
        assertEquals("only whether it has a firmware to go back to", FIRST, joined.sent(0x23))
    }

    /** An install doesn't take the helper for an install that was cut off: the firmware is still there. */
    @Test
    fun anInstallSendsALeftOverHelperAway() {
        val new = TestPackage(SPOOL8)
        val fm1 = fm1("FM-1_10004700").apply {
            loader = HELPER_IDENTITY
            isHelper = true
        }
        val line = fm1.line()
        var found: Result<WaitingInstall?>? = null
        var installed: Result<Installed>? = null
        CoroutineScope(LoopDispatcher(loop)).launch {
            found = runCatching { findWaitingInstall(line) }
            installed = runCatching { Installer(FirmwarePackage.of(new.file)).run(line) }
        }
        loop.run(300_000)
        assertNull(found!!.getOrThrow())
        assertEquals(SPOOL8, installed!!.getOrThrow().identity)
        assertEquals(1, fm1.sent(LEAVE))
        assertEquals("the firmware's start, and its loader's, which is first asked where it ends", 4, fm1.sent(UPGRADE))
    }

    @Test
    fun theCablePulledAtAnyMessage() {
        for (at in moments) {
            val fm1 = fm1().apply { cable = { n, m -> if (n == at) null.also { unplug() } else m } }
            val error = save(fm1).exceptionOrNull()
            if (error == null) {
                assertTrue("message $at: all was read", at >= leaves)
                assertTrue("message $at", backup.isAway)
            } else {
                assertTrue("message $at: $error", error is FullBackupException && error.message!!.isNotEmpty())
                if (fm1.loader != null) assertTrue("message $at: ${error.message}", backup.isAway)
            }
            // plugged in again, it's all there, from a helper that waits if it has one
            fm1.cable = { _, m -> m }
            val hadHelper = fm1.isHelper
            fm1.toFm1.clear()
            fm1.plug()
            checkReads(fm1, "after message $at")
            assertEquals("message $at", if (hadHelper) 0 else 1, fm1.sent(UPGRADE))
        }
    }

    /**
     * The helper waits there with no firmware, or half of one, since something else that wrote it was cut off. M-VAVE's bootloader
     * starts nothing then, so the helper may not be sent away: it's the last thing that can still write one.
     */
    @Test
    fun aHelperWithNoFirmwareToGoBackToStays() {
        val blank = FakeFm1.MEMORY.copyOf().also { it.fill(-1, 0x4000, 0x5000) }
        val half = FakeFm1.MEMORY.copyOf().also { it.fill(-1, 0x4800, 0x5000) }
        for ((what, memory) in listOf("blank" to blank, "half" to half)) {
            val fm1 = fm1().apply {
                loader = HELPER_IDENTITY
                isHelper = true
                this.memory = memory
            }
            begin(fm1)
            loop.run(100_000)
            val error = ended!!.exceptionOrNull() as FullBackupException
            assertEquals(what, FullBackupProblem.HALF_WRITTEN, error.problem)
            assertEquals(what, FullBackupProblem.HALF_WRITTEN.text, error.message)
            assertTrue(what, backup.isAway && fm1.isHelper)
            assertEquals(what, 0, fm1.sent(LEAVE))

            // and an install gives it a firmware instead
            val new = TestPackage(SPOOL8, flash = TestFlash.of(TestPackage.noise(0x4E00, 5), savesAt = 0x9000).copyOf(0x9000))
            val line = fm1.line()
            var installed: Result<Installed>? = null
            CoroutineScope(LoopDispatcher(loop)).launch { installed = runCatching { Installer(FirmwarePackage.of(new.file)).run(line) } }
            loop.run(300_000)
            assertEquals(what, SPOOL8, installed!!.getOrThrow().identity)
            assertEquals(what, 0, fm1.sent(LEAVE))
            assertTrue(what, (0x4000 until 0x9000).all { fm1.memory[it] == new.flash[it] })
            assertTrue("$what: and no other byte", (0x9000 until FLASH_SIZE).all { fm1.memory[it] == memory[it] })
        }
    }

    /** This one's helper answers while another FM-1 was away, and then that one is back. */
    @Test
    fun anotherFm1ThatComesWhileItReadsStopsIt() {
        val fm1 = fm1()
        fm1.cable = { _, m -> m.also { if (fm1.sent(0x23) == 200) fm1.fm1s = 2 } }
        assertEquals(FullBackupProblem.MORE_THAN_ONE, save(fm1).problem())
        assertTrue(fm1.sent(0x23) < 220)
    }

    @Test
    fun aCableThatIsBackAtOnceStillBringsTheFm1Back() {
        var pulled = 0
        val fm1 = fm1()
        fm1.cable = { _, m ->
            if (FakeFm1.commandOf(m) == 0x23 && ++pulled == 9) {
                fm1.unplug()
                loop.post { fm1.plug() }
                null
            } else {
                m
            }
        }
        assertEquals(FullBackupProblem.LOST, save(fm1).problem())
        assertFalse(backup.isAway)
        assertNull(fm1.loader)
        assertEquals(1, fm1.sent(LEAVE))
    }

    @Test
    fun cancelledAtAnyMessage() {
        for (at in moments) {
            lateinit var job: Job
            val fm1 = fm1().apply { cable = { n, m -> m.also { if (n == at) job.cancel() } } }
            job = begin(fm1)
            loop.run(250_000)
            val isCancelled = ended!!.exceptionOrNull() is CancellationException
            assertTrue("message $at", if (at < leaves) isCancelled else ended!!.isSuccess)
            assertNull("message $at: the firmware is back", fm1.loader)
            assertFalse("message $at", backup.isAway)
            assertEquals("message $at: it was told to leave if it came", fm1.sent(0x12).coerceAtMost(1), fm1.sent(LEAVE))
            checkOnlyAllowedWasSent(fm1)
            fm1.cable = { _, m -> m }
            checkReads(fm1, "after message $at")
        }
    }

    @Test
    fun aHelperThatStopsAnswering() {
        val fm1 = fm1()
        fm1.cable = { _, m -> m.also { if (fm1.sent(0x23) == 100) fm1.isHelperSilent = true } }
        assertEquals(FullBackupProblem.STOPPED, save(fm1).problem())
        // (asked now whether there is a firmware to go back to, it's the same silence, until its own five minutes are over)
        assertEquals("and it's sent away all the same", 1, fm1.sent(LEAVE))
        assertNull(fm1.loader)
        assertFalse(backup.isAway)
    }

    @Test
    fun whatMayBeSentAndToWhom() {
        val sent = mutableListOf<ByteArray>()
        val inner = SessionLine(loop, LineUse.ALONE, { ActiveFm1Transport.USB }, { sent.add(it) })
        fun read(cmd: Int, at: Long, size: Int, first: Byte = 0) = Fm1Frame(cmd, byteArrayOf(first) + le32(at) + le32(size.toLong()).copyOf(3)).toSysEx()
        fun hears(line: ReadOnlyLine, message: ByteArray) {
            inner.hear(message)
            CoroutineScope(LoopDispatcher(loop)).launch { line.next(10) }
            loop.run(20)
        }
        fun line(vararg heard: ByteArray) = ReadOnlyLine(inner).also { line -> heard.forEach { hears(line, it) } }

        /** Asked for the firmware's first sector, it has [memory]. */
        fun ReadOnlyLine.readsFirst(memory: ByteArray) = also { line ->
            CoroutineScope(LoopDispatcher(loop)).launch { line.hasFirmware() }
            for (at in 0x4000 until 0x5000 step 512) {
                loop.run(20)
                inner.hear(Fm1Frame(0x23, byteArrayOf(0) + le32(at.toLong()) + byteArrayOf(0, 2, 0) + memory.copyOfRange(at, at + 512)).toSysEx())
            }
            loop.run(20)
            inner.forget()
        }
        fun info(kind: Byte) =
            Fm1Frame(0x12, "MBOOT".encodeToByteArray() + 1 + kind + 1 + le16(0x980F) + ByteArray(18) + "3\u0000".encodeToByteArray()).toSysEx()

        val image = HelperPackage.LISTED.image
        val asked = Fm1Frame(0x11, ByteArray(0)).toSysEx()
        val info = Fm1Frame(0x12, ByteArray(0)).toSysEx()
        val part = Fm1Frame(0x30, byteArrayOf(0) + le32(64) + byteArrayOf(16, 0, 0) + image.copyOfRange(64, 80)).toSysEx()
        val stored = Fm1Frame(0x30, byteArrayOf(0) + le32(0xE0000000) + byteArrayOf(8, 0, 0) + "success\u0000".encodeToByteArray()).toSysEx()
        val loader = FakeFm1.identityMessage(HELPER_IDENTITY)
        val good = listOf(read(0x23, 0, 512), read(0x23, 0xFFE00, 512), read(0x24, 0, 0x100000))
        // (each with what of these may be sent to it)
        val whos = mapOf(
            "nobody yet" to (line() to listOf(asked)),
            "a firmware" to (line(FakeFm1.identityMessage(SPOOL8)) to listOf(asked)),
            "a firmware that gets the helper" to
                (line(FakeFm1.identityMessage(SPOOL8)).also { it.offer(HelperPackage.LISTED) } to listOf(asked, UPGRADE, part, stored)),
            "a firmware that refuses this one" to (line(FakeFm1.identityMessage("FM-1_015")).also { it.offer(HelperPackage.LISTED) } to listOf(asked)),
            "the Open firmware" to (line(FakeFm1.identityMessage("FM1_OFFICIAL_OPEN")).also { it.offer(HelperPackage.PLAIN) } to listOf(asked)),
            "an SMK-37" to (line(FakeFm1.identityMessage("SMK-37_930")).also { it.offer(HelperPackage.PLAIN) } to listOf(asked)),
            "its loader" to (line(FakeFm1.identityMessage("ota-SMK-37_930"), info(2)) to listOf(asked)),
            "a loader" to (line(loader).also { it.offer(HelperPackage.LISTED) } to listOf(asked, info)),
            "MIDI mode" to (line(loader, info(1)) to listOf(asked, info)),
            "the helper" to (line(loader, info(2)) to listOf(asked, info) + good),
            "the helper with no firmware" to (line(loader, info(2)).readsFirst(ByteArray(0x5000) { -1 }) to listOf(asked, info) + good),
            "the helper with a firmware" to (line(loader, info(2)).readsFirst(FakeFm1.MEMORY) to listOf(asked, info, LEAVE) + good),
            "a firmware after the helper" to (line(loader, info(2), FakeFm1.identityMessage(SPOOL8)) to listOf(asked)),
        )
        val never = listOf(
            read(0x21, 0, 4_096), // (erases a sector)
            read(0x22, 0, 16),
            read(0x23, 0, 0), read(0x23, 0, 513), read(0x23, 0xFFFFF, 2), read(0x23, 0, 16, first = 1), read(0x24, 1, 0x100000),
            read(0x23, 0xFFFFFFFF, 1),
            Fm1Frame(0x23, ByteArray(7)).toSysEx(),
            Fm1Frame(0x11, byteArrayOf(2)).toSysEx(),
            Fm1Frame(0x12, byteArrayOf(1)).toSysEx(),
            Fm1Frame(0x25, "RUN\u0000".encodeToByteArray() + le32(64)).toSysEx(),
            Fm1Frame(0x30, byteArrayOf(0) + le32(64) + byteArrayOf(16, 0, 0) + ByteArray(16)).toSysEx(),
            Fm1Frame(0x30, byteArrayOf(0) + le32(64) + byteArrayOf(8, 0, 0) + image.copyOfRange(64, 80)).toSysEx(),
            Fm1Frame(0x30, byteArrayOf(0) + le32(0xF0000000) + byteArrayOf(8, 0, 0) + "success\u0000".encodeToByteArray()).toSysEx(),
            Fm1Frame(0x31, byteArrayOf(1, 0, 0x10)).toSysEx(),
            Fm1Frame(0x40, ByteArray(0)).toSysEx(),
            Fm1Frame(0x41, ByteArray(8)).toSysEx(),
            Fm1Frame(0x42, "LM8B".encodeToByteArray()).toSysEx(),
            Fm1Frame(0x44, ByteArray(8)).toSysEx(),
            UPGRADE.copyOf().also { it[4] = 0x7D }, // (the chip's own update mode)
            byteArrayOf(0xF0.toByte(), 0x7D, 0x46, 0x4C, 0x0E, 0xF7.toByte()),
            byteArrayOf(0x90.toByte(), 60, 100),
        )
        for ((who, its) in whos) {
            val (line, may) = its
            // (those that end it last)
            for (message in (never + good + listOf(asked, info, part, UPGRADE, stored, LEAVE)).sortedBy { m -> may.any { it.contentEquals(m) } }) {
                sent.clear()
                val isSent = runCatching { line.send(message) }.isSuccess
                assertEquals("$who: ${message.hex()}", may.any { it.contentEquals(message) }, isSent)
                assertEquals("$who: ${message.hex()}", if (isSent) 1 else 0, sent.size)
            }
        }
        // and who it was is forgotten with a restart
        val gone = line(loader, info(2)).readsFirst(FakeFm1.MEMORY).also { it.send(LEAVE) }
        assertTrue(runCatching { gone.send(LEAVE) }.isFailure)
        assertTrue(runCatching { gone.send(good[0]) }.isFailure)
    }

    @Test
    fun theHelperIsNoInstallThatWasCutOff() {
        val fm1 = fm1().apply { loader = HELPER_IDENTITY }
        fun found(): Fm1Firmware {
            var found: Fm1Firmware? = null
            val line = fm1.line()
            CoroutineScope(LoopDispatcher(loop)).launch { found = identify(line) }
            loop.run(10_000)
            return found!!
        }
        assertTrue(found().isUpdating)
        assertEquals(FullBackupProblem.UPDATE_MODE, FullBackup.whyNot(found(), ActiveFm1Transport.USB))
        fm1.isHelper = true
        assertFalse(found().isUpdating)
        assertNull(FullBackup.whyNot(found(), ActiveFm1Transport.USB))
    }

    @Test
    fun whatIsSaidBefore() {
        val spool8 = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48", edition = MirrorEdition.STANDARD, identity = "FM-1_10004800")
        val card = spool8.copy(edition = MirrorEdition.SD_CARD, identity = "FM-1_16004800")
        val stock = Fm1Firmware(FirmwareMaker.MVAVE, "M-VAVE's firmware", "V15", identity = "FM-1_015")
        val always = listOf(FullBackupNotice.WHAT, FullBackupNotice.PAUSES, FullBackupNotice.PRIVATE)
        assertEquals(always + FullBackupNotice.CRASHES, FullBackupNotice.of(spool8))
        assertEquals(always + FullBackupNotice.CARD + FullBackupNotice.CRASHES + FullBackupNotice.UNTRIED, FullBackupNotice.of(card))
        assertEquals(always, FullBackupNotice.of(stock))
        assertEquals(always + FullBackupNotice.UNTRIED, FullBackupNotice.of(stock.copy(identity = "FM-1_017")))

        assertNull(FullBackup.whyNot(spool8, ActiveFm1Transport.USB))
        assertNull(FullBackup.whyNot(stock, ActiveFm1Transport.USB))
        assertEquals(FullBackupProblem.NEEDS_CABLE, FullBackup.whyNot(spool8, ActiveFm1Transport.BLUETOOTH))
        assertEquals(FullBackupProblem.NOT_FOUND, FullBackup.whyNot(null, ActiveFm1Transport.USB))
        assertEquals(FullBackupProblem.OPEN_FIRMWARE, FullBackup.whyNot(stock.copy(identity = "FM1_COMMUNITY_12"), ActiveFm1Transport.USB))
    }

    private fun ByteArray.hex() = take(24).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private companion object {
        const val SPOOL8 = "FM-1_10004704"

        /** The reads of the firmware's first sector: whether there is one to go back to. */
        const val FIRST = 8
    }
}
