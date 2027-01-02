package com.gabrii.spool8.update.install

import com.gabrii.spool8.FakeLoop
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.SessionLine
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.sha256
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.mirror.MirrorEdition
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Where a read is, or what answers one. */
private fun placeOf(message: ByteArray): Long? = Fm1Frame.of(message)?.takeIf { it.cmd == 0x30 }?.body?.u32(1)

/** An install over a fake FM-1 ([FakeFm1]), with everything that goes wrong on the way. */
class InstallerTest {
    private val loop = FakeLoop()
    private val wavetables = TestPackage.resourcesOf(seed = 5)
    private val new = TestPackage("FM-1_10004800", resources = wavetables)
    private val packages = mutableMapOf<TestPackage, FirmwarePackage>()
    private val told = mutableListOf<InstallProgress>()
    private var ended: Result<Installed>? = null

    /** What the app remembers, and the order it did it in among what the FM-1 heard. */
    private val memory = object : BegunInstalls {
        var begun: BegunInstall? = null
        val written = mutableListOf<BegunInstall?>()
        var isBroken = false
        override suspend fun read() = if (isBroken) error("no files") else begun
        override suspend fun write(begun: BegunInstall?) {
            if (isBroken) error("no files")
            this.begun = begun
            written.add(begun)
        }
    }
    private var isChosen = false
    private var onTold: (InstallProgress) -> Unit = {}

    private fun begin(fm1: FakeFm1, file: TestPackage = new, resources: ByteArray? = wavetables, canSendLong: Boolean = true): Job {
        ended = null
        told.clear()
        val firmware = packages.getOrPut(file) { FirmwarePackage.of(file.file) }
        val installer = Installer(firmware, resources?.let(FirmwareResources::of), memory, isChosen, canSendLong) {
            told.add(it)
            onTold(it)
        }
        val line = fm1.line(fm1.transport)
        return CoroutineScope(LoopDispatcher(loop)).launch { ended = runCatching { installer.run(line) } }
    }

    /** Goes on until [isThere], in steps of 10 ms. */
    private fun runUntil(isThere: () -> Boolean) {
        repeat(6_000) { if (isThere()) return else loop.run(10) }
        error("it never was")
    }

    private fun isRestarting() = told.lastOrNull()?.step == InstallStep.RESTARTING_TO_UPDATE

    private fun install(fm1: FakeFm1, file: TestPackage = new, resources: ByteArray? = wavetables, canSendLong: Boolean = true): Result<Installed> {
        begin(fm1, file, resources, canSendLong)
        loop.run(900_000)
        return ended!!
    }

    private fun Result<Installed>.problem(): InstallProblem? = (exceptionOrNull() as? InstallException)?.problem

    private fun isIn(fm1: FakeFm1, file: TestPackage = new) =
        fm1.loader == null && fm1.runs == file.identity &&
            fm1.flash.copyOfRange(0x4000, file.flash.size).contentEquals(file.flash.copyOfRange(0x4000, file.flash.size))

    private fun checkInstalled(fm1: FakeFm1, result: Result<Installed>, file: TestPackage = new) {
        assertEquals(file.identity, result.getOrThrow().identity)
        assertNull(result.getOrThrow().missing)
        assertTrue("the flash is the package's", isIn(fm1, file))
    }

    @Test
    fun aFastInstallSendsOnlyTheSectorsThatDiffer() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        checkInstalled(fm1, install(fm1))
        assertEquals(crc32(wavetables, 32), crc32(fm1.resources!!))
        val sectors = fm1.toFm1.count { it.size > 4_096 }
        assertEquals("the sectors that are this firmware's own", 3, sectors)
        assertTrue(fm1.toFm1.any { FakeFm1.commandOf(it) == 0x31 })

        assertEquals(InstallStep.entries.toList(), told.map { it.step }.distinct())
        val firmware = told.filter { it.step != InstallStep.RESOURCES }.map { it.progress }
        assertEquals("never back", firmware.sorted(), firmware)
        assertEquals(0f, firmware.first())
        assertEquals(0.99f, firmware.last())
        assertEquals(1f, told.last().progress)
        assertEquals(listOf(InstallStep.CHECKING), told.filter { it.canCancel }.map { it.step }.distinct())
        assertTrue(told.filter { it.step == InstallStep.CHECKING }.all { it.canCancel })
    }

    @Test
    fun anOlderLoaderAndAPlatformWithoutLongMessagesGetTheClassicInstall() {
        for (isLoaderOld in listOf(true, false)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            fm1.isLoaderFast = !isLoaderOld
            checkInstalled(fm1, install(fm1, canSendLong = isLoaderOld))
            assertTrue("no message is long", fm1.toFm1.all { it.size < 620 })
            assertEquals(isLoaderOld, fm1.toFm1.any { FakeFm1.commandOf(it) == 0x31 })
            val firmware = told.filter { it.step != InstallStep.RESOURCES }.map { it.progress }
            assertEquals(firmware.sorted(), firmware)
            assertTrue("in many steps", firmware.distinct().size > 60)
        }
    }

    @Test
    fun anInstallOverMvavesAndBackToIt() {
        val fm1 = FakeFm1(loop, runs = "FM-1_015")
        fm1.tellsAllAfter = null
        begin(fm1)
        loop.run(7_000)
        fm1.tellsAllAfter = 0 // (the new one's)
        loop.run(900_000)
        checkInstalled(fm1, ended!!)

        // M-VAVE's own loader is never asked for a fast install, and its firmware has no resources
        val stock = TestPackage("FM-1_017", loader = TestPackage.updateLoader("M-VAVE"))
        fm1.loadersName = "ota-FM-1_017"
        fm1.isLoaderForeign = true
        fm1.tellsAllAfter = null
        fm1.toFm1.clear()
        checkInstalled(fm1, install(fm1, stock, resources = null), stock)
        assertEquals(0, fm1.toFm1.count { FakeFm1.commandOf(it) == 0x31 || FakeFm1.commandOf(it) == 0x44 })
    }

    @Test
    fun theOpenFirmwareTakesOnlyMvaves() {
        for (open in listOf("FM1_OFFICIAL_OPEN", "FM1_COMMUNITY_12", "FM-1_8000014")) {
            val fm1 = FakeFm1(loop, runs = open)
            fm1.tellsAllAfter = null
            assertEquals(InstallProblem.OPEN_FIRMWARE, install(fm1).problem())
            assertTrue("only asked what it runs", fm1.toFm1.all { it.contentEquals(FakeFm1.HS) })

            // told of the package first, by its length and the sum of the file
            val stock = TestPackage("FM-1_017", loader = TestPackage.updateLoader("M-VAVE"))
            fm1.sha256OfServed = sha256(stock.file).toList()
            checkInstalled(fm1, install(fm1, stock, resources = null), stock)
        }
    }

    @Test
    fun aLoaderLeftWaitingGetsTheRest() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        fm1.loader = "ota-FM-1_900"
        checkInstalled(fm1, install(fm1))
        assertEquals(InstallStep.WRITING, told.first().step)
        assertFalse(told.any { it.canCancel })
    }

    @Test
    fun mvavesLoaderGetsOnlyMvaves() {
        for (name in listOf("ota-FM-1_015", "ota-FM1C_1a2b3c")) {
            val fm1 = FakeFm1(loop, runs = "FM-1_015")
            fm1.loader = name
            fm1.isLoaderFast = false
            fm1.isLoaderForeign = true
            fm1.tellsAllAfter = null
            isChosen = false
            assertEquals(InstallProblem.FOREIGN_LOADER, install(fm1).problem())
            val stock = TestPackage("FM-1_017", loader = TestPackage.updateLoader("M-VAVE"))
            assertEquals("nobody knows which", InstallProblem.WHICH_CUT_OFF, install(fm1, stock, resources = null).problem())
            assertTrue("only asked what it runs", fm1.toFm1.all { it.contentEquals(FakeFm1.HS) })
            isChosen = true
            checkInstalled(fm1, install(fm1, stock, resources = null), stock)
        }
    }

    /** What it says must be so, and plugged in again the next install must do all of it. */
    private fun cutShort(what: String, fm1: FakeFm1, canSendLong: Boolean = true) {
        val result = install(fm1, canSendLong = canSendLong)
        val error = result.exceptionOrNull()
        if (error == null) {
            assertTrue("$what: it's in", isIn(fm1))
        } else {
            assertTrue("$what: $error", error is InstallException)
            // (unplugged just as it was told to restart, it can't be asked whether it did)
            val isUnknown = (error as InstallException).problem.let { it == InstallProblem.NO_LOADER || it == InstallProblem.NO_RETURN } &&
                fm1.transport == ActiveFm1Transport.NONE
            if (!isUnknown) assertEquals("$what: ${error.message}", fm1.loader != null, error.isInUpdateMode)
            if (fm1.loader == null) assertTrue("$what: as it was or done", fm1.runs == "FM-1_10004700" || isIn(fm1))
        }
        fm1.cable = { _, m -> m }
        if (fm1.transport == ActiveFm1Transport.NONE) fm1.plug()
        checkInstalled(fm1, install(fm1, canSendLong = canSendLong))
    }

    private fun pulledAt(canSendLong: Boolean, every: Int) {
        val whole = FakeFm1(loop, runs = "FM-1_10004700").also { install(it, canSendLong = canSendLong) }.messages
        assertTrue(whole > 40)
        for (at in 1..whole step every) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            fm1.cable = { n, m -> if (n == at) null.also { fm1.unplug() } else m }
            cutShort("pulled at message $at of $whole", fm1, canSendLong)
        }
    }

    @Test
    fun theCablePulledAtEveryMessage() = pulledAt(canSendLong = true, every = 1)

    /** (A classic install's are many and alike.) */
    @Test
    fun theCablePulledOutOfAClassicInstall() = pulledAt(canSendLong = false, every = 11)

    @Test
    fun anyMessageLostOrDamaged() {
        val whole = FakeFm1(loop, runs = "FM-1_10004700").also { install(it) }.messages
        for (at in 1..whole) {
            val lost = FakeFm1(loop, runs = "FM-1_10004700")
            lost.cable = { n, m -> m.takeIf { n != at } }
            cutShort("lost message $at of $whole", lost)
            val damaged = FakeFm1(loop, runs = "FM-1_10004700")
            damaged.cable = { n, m -> if (n == at) m.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 4).toByte() } else m }
            cutShort("damaged message $at of $whole", damaged)
        }
    }

    /** A loader that is still at the message before doesn't hear it. That's no reason for the slow way, which reads it all twice. */
    @Test
    fun aFastInstallThoughOneWordForItIsLost() {
        var words = 0
        var longest = 0
        fun installWithout(lost: Int) {
            words = 0
            longest = 0
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            fm1.cable = { _, m ->
                longest = maxOf(longest, m.size)
                m.takeIf { Fm1Frame.of(m)?.cmd != 0x31 || ++words != lost }
            }
            checkInstalled(fm1, install(fm1))
            assertTrue("word $lost lost", longest > SECTOR)
        }
        installWithout(0)
        val all = words
        assertTrue("$all", all >= 4)
        for (lost in 1..all) installWithout(lost)
    }

    @Test
    fun aRestartThatNeverEnds() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        fm1.comesBack = false
        var result = install(fm1)
        assertEquals(InstallProblem.NO_LOADER, result.problem())
        assertTrue((result.exceptionOrNull() as InstallException).isInUpdateMode)
        fm1.unplug()
        fm1.plug()
        result = install(fm1)
        assertEquals(InstallProblem.NO_RETURN, result.problem())
        fm1.comesBack = true
        fm1.unplug()
        fm1.plug()
        assertTrue(isIn(fm1))
    }

    @Test
    fun anFm1ThatStopsAskingAndOneThatAsksForTooMuch() {
        val silent = FakeFm1(loop, runs = "FM-1_10004700")
        silent.takesAnUpdate = false
        val stopped = install(silent)
        assertEquals(InstallProblem.STOPPED, stopped.problem())
        assertFalse((stopped.exceptionOrNull() as InstallException).isInUpdateMode)
        assertEquals("FM-1_10004700", silent.runs)
        val odd = FakeFm1(loop, runs = "FM-1_10004700")
        odd.asksBeyond = true
        assertEquals(InstallProblem.BAD_REQUEST, install(odd).problem())
    }

    @Test
    fun nothingThere() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        fm1.cable = { _, _ -> null }
        assertEquals(InstallProblem.NOT_FOUND, install(fm1).problem())
        fm1.cable = { _, m -> m }
        fm1.unplug()
        assertEquals(InstallProblem.NOT_FOUND, install(fm1).problem())
    }

    @Test
    fun anotherModel() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700", model = "FM-2")
        assertEquals(InstallProblem.NOT_AN_FM1, install(fm1).problem())
        for (loader in listOf("ota-SMC-PAD_012", "ota-SMC-PAD_900", "OTA-XX1_015", "ota-LOOM_1")) {
            fm1.loader = loader
            assertEquals(loader, InstallProblem.NOT_AN_FM1, install(fm1).problem())
        }
        assertFalse(fm1.toFm1.any { it.contentEquals(UPGRADE) })
        val shouting = waiting(new).apply { loader = "OTA-FM-1_900" }
        checkInstalled(shouting, install(shouting))
    }

    // An install that was cut off, and another firmware than that one

    /** As the two editions': this one's app ends later, and its loader writes as far. */
    private val longer = TestPackage("FM-1_16004800", flash = TestPackage.flashOf("FM-1_16004800", sectors = 11), resources = wavetables)

    private fun waiting(end: TestPackage, isFast: Boolean = true) = FakeFm1(loop, runs = "FM-1_10004700").apply {
        loader = "ota-FM-1_900"
        loadersEnd = end.flash.size
        isLoaderFast = isFast
    }

    @Test
    fun whereAWaitingLoaderEndsIsFoundWithoutAWrite() {
        for (isFast in listOf(true, false)) for (end in listOf(0x5000, 0x93000, 0x97000, 0xA9000, 0xAD000, 0xFF000, 0x100000)) {
            val fm1 = waiting(new, isFast)
            fm1.loadersEnd = end
            var found: Result<WaitingInstall?>? = null
            val line = fm1.line()
            val began = loop.nowMs()
            var took = 0L
            CoroutineScope(LoopDispatcher(loop)).launch {
                found = runCatching { findWaitingInstall(line, memory) }
                took = loop.nowMs() - began
            }
            loop.run(300_000)
            assertEquals("fast $isFast", end, found!!.getOrThrow()?.appEnd)
            assertTrue("in $took ms", took < if (isFast) 2_500 else 10_000)
            assertEquals("nothing was written", emptyList<Int>(), fm1.written)
            val served = fm1.toFm1.filter { FakeFm1.commandOf(it) == 0x30 }
            assertTrue("no more than the header and one wrong piece of 32 bytes", served.size <= 11 * 3 && served.all { it.size < 620 })
        }
        // (and none that waits for nothing)
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        var found: Result<WaitingInstall?>? = null
        val line = fm1.line()
        CoroutineScope(LoopDispatcher(loop)).launch { found = runCatching { findWaitingInstall(line, memory) } }
        loop.run(30_000)
        assertNull(found!!.getOrThrow())
        assertFalse(fm1.toFm1.any { it.contentEquals(UPGRADE) })
    }

    /** One message of that, and then the next, lost, said twice or late. */
    @Test
    fun whereAWaitingLoaderEndsIsNeverFoundWrong() {
        for (isFast in listOf(true, false)) for (how in listOf("lost", "twice", "late")) for (at in 1..90 step 7) {
            val fm1 = waiting(new, isFast)
            fm1.loadersEnd = 0x97000
            val line = fm1.line()
            fm1.cable = { n, m ->
                val isToFm1 = fm1.toFm1.lastOrNull() === m
                fun again() = if (isToFm1) fm1.hear(m) else line.hear(m)
                when {
                    n != at -> m
                    how == "twice" -> m.also { loop.post { again() } }
                    else -> null.also { if (how == "late") loop.postDelayed(LoopTask { again() }, 700) }
                }
            }
            var found: Result<WaitingInstall?>? = null
            CoroutineScope(LoopDispatcher(loop)).launch { found = runCatching { findWaitingInstall(line) } }
            loop.run(120_000)
            assertEquals("$how message $at, fast $isFast", 0x97000, found!!.getOrThrow()?.appEnd)
        }
    }

    @Test
    fun anotherEditionsPackageIsRefusedByAWaitingLoaderAndTheRightOneFinishes() {
        for (isFast in listOf(true, false)) for ((its, other) in listOf(new to longer, longer to new)) {
            val fm1 = waiting(its, isFast)
            val result = install(fm1, other)
            assertEquals(InstallProblem.OTHER_CUT_OFF, result.problem())
            assertTrue((result.exceptionOrNull() as InstallException).isInUpdateMode)
            assertEquals("nothing was written", emptyList<Int>(), fm1.written)
            assertEquals("ota-FM-1_900", fm1.loader)
            assertEquals("and nothing is remembered of it", emptyList<BegunInstall?>(), memory.written)
            checkInstalled(fm1, install(fm1, its), its)
            memory.written.clear()
        }
    }

    @Test
    fun theOneToInstallInsteadIsNamed() {
        for ((end, edition) in listOf(0x97000 to MirrorEdition.STANDARD, 0xAD000 to MirrorEdition.SD_CARD, 0x93000 to null)) {
            val error = install(waiting(new).apply { loadersEnd = end }).exceptionOrNull() as InstallException
            assertEquals(edition, error.edition)
            val its = when (edition) {
                MirrorEdition.STANDARD -> "Only the standard SPOOL-8 can finish it"
                MirrorEdition.SD_CARD -> "Only SPOOL-8 SD can finish it"
                null -> "of another firmware"
            }
            assertTrue(error.message!!, its in error.message!!)
        }
    }

    /** If that question is ever answered wrong: the fast install's own number stops it, and no harm is done. */
    @Test
    fun aLoaderThatComparesAnotherNumberOfSectorsIsStopped() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        begin(fm1, longer)
        runUntil { told.lastOrNull()?.step == InstallStep.WRITING }
        fm1.loadersEnd = new.flash.size
        loop.run(900_000)
        assertEquals(InstallProblem.OTHER_CUT_OFF, ended!!.problem())
        assertEquals("ota-FM-1_900", fm1.loader)
        checkInstalled(fm1, install(fm1))
    }

    @Test
    fun whatWasBegunIsRememberedFromJustBeforeTheLoaderUntilTheNewFirmwareRuns() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        val firmware = FirmwarePackage.of(new.file)
        val its = BegunInstall("FM-1_10004800", MirrorEdition.STANDARD, "0.48", new.flash.size, firmware.sha256)
        fm1.cable = { _, m ->
            val isStaged = placeOf(m) == STAGED
            if (isStaged && FakeFm1.commandOf(m) == 0x30 && m.size > 25) assertEquals("before the answer to it", its, memory.begun)
            if (FakeFm1.commandOf(m) == 0x30 && !isStaged && fm1.loader == null) assertNull("not earlier", memory.begun)
            m
        }
        checkInstalled(fm1, install(fm1))
        assertEquals(listOf(its, null), memory.written)

        // cut off: it stays. And an app without its files installs all the same
        val cut = FakeFm1(loop, runs = "FM-1_10004700")
        cut.cable = { _, m -> if (cut.loader != null && m.size > 4_096) null.also { cut.unplug() } else m }
        assertEquals(InstallProblem.LOST, install(cut).problem())
        assertEquals(its, memory.begun)
        memory.isBroken = true
        cut.cable = { _, m -> m }
        cut.plug()
        checkInstalled(cut, install(cut))
        checkInstalled(FakeFm1(loop, runs = "FM-1_10004700").also { ended = install(it) }, ended!!)
    }

    @Test
    fun aLoaderThatCantBeAskedGetsWhatWasBegun() {
        fun strange() = waiting(new).apply { isLoaderForeign = true }
        assertEquals(InstallProblem.WHICH_CUT_OFF, install(strange()).problem())
        memory.begun = BegunInstall("FM-1_16004800", MirrorEdition.SD_CARD, "0.48", longer.flash.size, "")
        assertEquals(InstallProblem.OTHER_CUT_OFF, install(strange()).problem())
        memory.begun = BegunInstall("FM-1_10004700", MirrorEdition.STANDARD, "0.47", new.flash.size, "")
        strange().let { checkInstalled(it, install(it)) }
        memory.begun = null
        isChosen = true
        strange().let { checkInstalled(it, install(it)) }
        // (the person knows better than an old memory, and the FM-1 than either)
        memory.begun = BegunInstall("FM-1_16004800", MirrorEdition.SD_CARD, "0.48", longer.flash.size, "")
        strange().let { checkInstalled(it, install(it)) }
        memory.begun = BegunInstall("FM-1_10004700", MirrorEdition.STANDARD, "0.47", new.flash.size, "")
        assertEquals(InstallProblem.OTHER_CUT_OFF, install(waiting(longer)).problem())
    }

    /** What is remembered is SPOOL-8's, finished elsewhere since, and no loader of M-VAVE's waits for that. */
    @Test
    fun anOldMemoryDoesNotKeepMvavesLoaderFromItsFirmware() {
        val stock = TestPackage("FM-1_017", loader = TestPackage.updateLoader("M-VAVE"))
        fun waits() = FakeFm1(loop, runs = "FM-1_017").apply {
            loader = "ota-FM-1_017"
            isLoaderFast = false
            isLoaderForeign = true
            tellsAllAfter = null
        }
        memory.begun = BegunInstall("FM-1_16004800", MirrorEdition.SD_CARD, "0.48", 0xAD000, "")
        assertEquals(InstallProblem.WHICH_CUT_OFF, install(waits(), stock, resources = null).problem())
        isChosen = true
        waits().let { checkInstalled(it, install(it, stock, resources = null), stock) }
        // (and its own counts)
        isChosen = false
        memory.begun = BegunInstall("FM-1_017", null, "V17", stock.flash.size, "")
        waits().let { checkInstalled(it, install(it, stock, resources = null), stock) }
    }

    /** One lost answer, or one lost request, looks like a loader that gave up: twice, it must not make an end. */
    @Test
    fun twoLostMessagesMakeNoWrongEnd() {
        for (isFast in listOf(true, false)) for (first in 1..30 step 4) for (second in first + 1..first + 9 step 4) {
            val fm1 = waiting(new, isFast)
            fm1.loadersEnd = 0x97000
            var asked = 0
            fm1.cable = { _, m -> m.takeUnless { m === fm1.toApp.lastOrNull() && ReadRequest.of(m) != null && ++asked in setOf(first, second) } }
            val line = fm1.line()
            var found: Result<WaitingInstall?>? = null
            CoroutineScope(LoopDispatcher(loop)).launch { found = runCatching { findWaitingInstall(line) } }
            loop.run(300_000)
            assertEquals("requests $first and $second lost, fast $isFast", 0x97000, found!!.getOrThrow()?.appEnd)
        }
    }

    @Test
    fun aPlatformWithoutLongMessagesNeverAsksForThem() {
        val fm1 = waiting(new)
        var starts = 0
        fm1.cable = { _, m -> m.takeUnless { it.contentEquals(UPGRADE) && ++starts <= 4 } }
        isChosen = true
        checkInstalled(fm1, install(fm1, canSendLong = false))
        assertEquals(0, fm1.toFm1.count { FakeFm1.commandOf(it) == 0x31 })
        assertTrue(fm1.toFm1.all { it.size < 620 })
    }

    // More than one FM-1, an app that sleeps, words that get lost

    @Test
    fun withTwoFm1sNothingBegins() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        fm1.fm1s = 2
        assertEquals(InstallProblem.MORE_THAN_ONE, install(fm1).problem())
        assertEquals(0, fm1.messages)
        // and one that is plugged in on the way isn't taken for the first
        fm1.fm1s = 1
        begin(fm1)
        runUntil(::isRestarting)
        fm1.fm1s = 2
        loop.run(900_000)
        assertEquals(InstallProblem.MORE_THAN_ONE, ended!!.problem())
        assertTrue((ended!!.exceptionOrNull() as InstallException).isInUpdateMode)
        fm1.fm1s = 1
        checkInstalled(fm1, install(fm1))
    }

    /** The other waits for the rest of the other edition, and is plugged in while the first one is away. */
    @Test
    fun anotherFm1sLoaderIsNotGivenWhatTheFirstWasToGet() {
        for (isFast in listOf(true, false)) for ((its, others) in listOf(longer to new, new to longer)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            begin(fm1, its)
            runUntil(::isRestarting)
            fm1.loadersEnd = others.flash.size
            fm1.isLoaderFast = isFast
            loop.run(900_000)
            assertEquals("nothing was written", emptyList<Int>(), fm1.written)
            assertEquals(InstallProblem.ANOTHER_FM1, ended!!.problem())
            assertTrue((ended!!.exceptionOrNull() as InstallException).isInUpdateMode)
            assertEquals("the first still waits for it", its.identity, memory.begun?.identity)
            checkInstalled(fm1, install(fm1, others), others)
        }
        // M-VAVE's loader can't be asked, but it isn't the one that was given
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700").apply { loadersName = "ota-FM-1_017" }
        assertEquals(InstallProblem.ANOTHER_FM1, install(fm1).problem())
        assertEquals("only the firmware was told to update", 1, fm1.toFm1.count { it.contentEquals(UPGRADE) })
        assertEquals("nothing was written", emptyList<Int>(), fm1.written)
    }

    /** An app that is older than the release it installs must not leave the FM-1 in its update mode for that. */
    @Test
    fun aLoaderThatIsMadeDifferentlyOneDayGetsItsPackage() {
        for (wantsAll in listOf(true, false)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            fm1.wantsAllParts = wantsAll
            fm1.readsHeadWhole = !wantsAll
            checkInstalled(fm1, install(fm1))
        }
    }

    /** The first one is back after the other was taken for it. */
    @Test
    fun withTwoFm1sNothingGoesOn() {
        val stock = TestPackage("FM-1_017", loader = TestPackage.updateLoader("M-VAVE"))
        for (file in listOf(new, stock)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700").apply {
                tellsAllAfter = null
                isLoaderForeign = file === stock
                if (file === stock) loadersName = "ota-FM-1_017"
            }
            begin(fm1, file, resources = null)
            runUntil { fm1.loader != null && fm1.toApp.any { FirmwareIdentity.of(it)?.isLoader == true } }
            fm1.fm1s = 2
            loop.run(900_000)
            assertEquals(InstallProblem.MORE_THAN_ONE, ended!!.problem())
            assertEquals("nothing was written", emptyList<Int>(), fm1.written)
        }
    }

    /** An app with a clock of its own, which stops with it, as on a phone. */
    private inner class Phone(private val fm1s: FakeLoop, private val fm1: FakeFm1) {
        private val clock = FakeLoop()
        private val line = SessionLine(clock, LineUse.ALONE, { fm1.transport }, fm1::hear)
        var isAsleep = false
        var result: Result<Installed>? = null

        /** Messages that come meanwhile are there when it wakes up, or lost. */
        var isKept = false

        fun begin() {
            fm1.onSaid = { if (!isAsleep || isKept) line.hear(it) }
            fm1.onLinkChanged = line::onLinkChanged
            val installer = Installer(FirmwarePackage.of(new.file), FirmwareResources.of(wavetables), memory, canSendLong = true)
            CoroutineScope(LoopDispatcher(clock)).launch { result = runCatching { installer.run(line) } }
        }

        fun runUntil(isThere: () -> Boolean) {
            repeat(12_000) {
                if (isThere()) return
                clock.run(10)
                fm1s.run(10)
            }
            error("it never was")
        }
    }

    @Test
    fun anAppThatWasSuspendedWhileItWroteGoesOn() {
        for (isKept in listOf(true, false)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            val phone = Phone(loop, fm1)
            phone.isKept = isKept
            phone.begin()
            fm1.cable = { _, m -> m.also { if (m.size > 4_096) phone.isAsleep = true }.takeIf { !phone.isAsleep } }
            phone.runUntil { phone.isAsleep }
            fm1.cable = { _, m -> m }
            loop.run(600_000)
            assertEquals("ota-FM-1_900", fm1.loader)
            phone.isAsleep = false
            phone.runUntil { phone.result != null }
            checkInstalled(fm1, phone.result!!)
        }
    }

    /** The FM-1 still asks for the bytes that the closed app was to give it. */
    @Test
    fun anAppThatWasClosedAndOpenedAtOnceGoesOn() {
        for (ms in listOf(10L, 3_000L, 14_000L)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            val closed = Phone(loop, fm1)
            closed.begin()
            fm1.cable = { _, m -> m.takeIf { m.size < 4_096 } }
            closed.runUntil { fm1.toFm1.any { it.size > 4_096 } }
            closed.isAsleep = true
            fm1.cable = { _, m -> m }
            loop.run(ms)
            checkInstalled(fm1, install(fm1))
        }
    }

    /** Everything is written, and [phone] is gone as the loader asks its last question. */
    private fun sleepsAtTheEnd(fm1: FakeFm1, phone: Phone) {
        phone.begin()
        fm1.cable = { _, m ->
            if (m === fm1.toApp.lastOrNull() && placeOf(m) == WRITTEN) phone.isAsleep = true
            m.takeUnless { phone.isAsleep }
        }
        phone.runUntil { phone.isAsleep }
        fm1.cable = { _, m -> m }
    }

    @Test
    fun anAppThatSleptThroughTheEndFindsTheNewFirmware() {
        for (asleep in listOf(30_000L, 90_000L, 600_000L)) for (seesIt in listOf(true, false)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            val phone = Phone(loop, fm1)
            sleepsAtTheEnd(fm1, phone)
            // (a phone that slept may not be told that the cable's other end was away)
            if (!seesIt) fm1.onLinkChanged = {}
            loop.run(asleep)
            assertEquals(if (asleep < 60_000) "ota-FM-1_900" else null, fm1.loader)
            phone.isAsleep = false
            phone.runUntil { phone.result != null }
            checkInstalled(fm1, phone.result!!)
            assertNull("nothing waits", memory.begun)
        }
    }

    @Test
    fun aLoaderThatOnlyWaitsToHearThatItIsDoneIsToldSo() {
        for (isFast in listOf(true, false)) {
            fun waits() = FakeFm1(loop, runs = "FM-1_10004700").also { fm1 ->
                fm1.isLoaderFast = isFast
                sleepsAtTheEnd(fm1, Phone(loop, fm1))
                memory.begun = null
                loop.run(1_000)
                fm1.onSaid = {}
                fm1.onLinkChanged = {}
            }
            waits().let { checkInstalled(it, install(it)) }

            // (the one that was to come after it has to be asked for again: it isn't the one the person was told about)
            val other = waits()
            val error = install(other, longer).exceptionOrNull() as InstallException
            assertEquals(InstallProblem.ANOTHER_FINISHED, error.problem)
            assertFalse(error.isInUpdateMode)
            assertEquals(error.problem.unchanged, error.message)
            assertTrue(isIn(other))
            checkInstalled(other, install(other, longer), longer)

            // and nothing waits any more for who only asked
            val asked = waits()
            memory.begun = BegunInstall(new.identity, MirrorEdition.STANDARD, "0.48", new.flash.size, "")
            val line = asked.line()
            var found: Result<WaitingInstall?>? = null
            CoroutineScope(LoopDispatcher(loop)).launch { found = runCatching { findWaitingInstall(line, memory) } }
            loop.run(20_000)
            assertNull(found!!.getOrThrow())
            assertNull(memory.begun)
            assertTrue(isIn(asked))
        }
    }

    @Test
    fun anAppThatSleptWhileItWroteGoesOn() {
        for (canSendLong in listOf(true, false)) for (asleep in listOf(4_000L, 21_000L)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            val large = if (canSendLong) 4_096 else 512
            var since = Long.MAX_VALUE
            var progress = 0f
            fm1.cable = { _, m ->
                if (since == Long.MAX_VALUE && fm1.loader != null && fm1.toFm1.takeLast(3).count { it.size > large } >= 2) {
                    since = loop.nowMs()
                    progress = told.last().progress
                }
                m.takeIf { loop.nowMs() < since || loop.nowMs() - since > asleep }
            }
            begin(fm1, canSendLong = canSendLong)
            runUntil { since != Long.MAX_VALUE }
            var back = 0L
            onTold = { if (back == 0L) back = loop.nowMs() }
            loop.run(900_000)
            onTold = {}
            checkInstalled(fm1, ended!!)
            assertTrue("$asleep: after ${back - since} ms", back - since < asleep + 26_000)
            val writing = told.filter { it.step == InstallStep.WRITING }.map { it.progress }
            assertTrue(writing.max() >= progress)
            assertEquals("never back", writing.sorted(), writing)
        }
    }

    @Test
    fun aLoaderThatBeginsAgainAndAgainGetsNoFurther() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        fm1.cable = { _, m -> m.takeIf { it.size < 4_096 } }
        val began = loop.nowMs()
        var took = 0L
        begin(fm1).invokeOnCompletion { took = loop.nowMs() - began }
        loop.run(900_000)
        assertEquals(InstallProblem.STOPPED, ended!!.problem())
        assertTrue("$took ms", took < 130_000)
        fm1.cable = { _, m -> m }
        checkInstalled(fm1, install(fm1))
    }

    @Test
    fun theAnswerToItsLastQuestionLost() {
        for (last in listOf(STAGED, WRITTEN)) for (times in 1..12) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            var left = times
            fm1.cable = { _, m -> if (left > 0 && m.size in 26..40 && placeOf(m) == last && m === fm1.toFm1.last()) null.also { left-- } else m }
            val result = install(fm1)
            if (last == STAGED && times == 12) {
                // (it asked four times three times, gave up and plays on)
                assertEquals(InstallProblem.NO_LOADER, result.problem())
                assertEquals(InstallProblem.NO_LOADER.unchanged, result.exceptionOrNull()?.message)
                assertEquals("FM-1_10004700", fm1.runs)
                assertNull("nothing waits", memory.begun)
            } else {
                checkInstalled(fm1, result)
            }
        }
    }

    @Test
    fun theBuildTellsTwoOfOneVersionApart() {
        val numbered = TestPackage("FM-1_10004800", flash = TestPackage.flashOf("FM-1_10004800", build = 148), resources = wavetables)
        val firmware = FirmwarePackage.of(numbered.file)
        assertEquals(148, firmware.build)
        assertNull(FirmwarePackage.of(new.file).build)
        firmware.requireToBe(MirrorEdition.STANDARD, "0.48-1", build = 148)
        for ((file, build) in listOf(firmware to 149, FirmwarePackage.of(new.file) to 48)) {
            val error = runCatching { file.requireToBe(MirrorEdition.STANDARD, "0.48", build = build) }.exceptionOrNull()
            assertEquals(InstallProblem.WRONG_PACKAGE, (error as? InstallException)?.problem)
        }

        fun installed(says: (() -> ByteArray)?): Pair<FakeFm1, Result<Installed>> {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            fm1.ownWords = says
            return fm1 to install(fm1, numbered)
        }
        installed { FakeFm1.versionMessage("0.48-1", 148) }.let { (fm1, result) -> checkInstalled(fm1, result, numbered) }
        for (other in listOf(FakeFm1.versionMessage("0.48", 48), FakeFm1.VERSION_REFUSED)) {
            assertEquals(InstallProblem.OTHER_IDENTITY, installed { other }.second.problem())
        }
        // (its identity is right, and it may be busy)
        installed(null).let { (fm1, result) -> checkInstalled(fm1, result, numbered) }
    }

    /** What SPOOL-8 says to the app beside an install comes on the same cable. */
    @Test
    fun theWordsOfItsOwnLinkDoNotDisturb() {
        for (canSendLong in listOf(true, false)) {
            val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
            fm1.chatter = FakeFm1.versionMessage("0.47", 47)
            checkInstalled(fm1, install(fm1, canSendLong = canSendLong))
            val waits = waiting(new, isFast = canSendLong)
            waits.chatter = fm1.chatter
            checkInstalled(waits, install(waits))
        }
    }

    @Test
    fun whatShowsTheProgressMayFail() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        onTold = { error("no screen") }
        checkInstalled(fm1, install(fm1))
    }

    @Test
    fun mvavesAnotherVersionIsNotTheOneInstalled() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        val odd = TestPackage("FM-1_017", flash = TestPackage.flashOf("FM-1_015"), loader = TestPackage.updateLoader("M-VAVE"))
        fm1.loadersName = "ota-FM-1_017"
        fm1.isLoaderForeign = true
        assertEquals(InstallProblem.OTHER_IDENTITY, install(fm1, odd, resources = null).problem())
    }

    @Test
    fun theTextsSayWhetherAnythingWasChanged() {
        val silent = FakeFm1(loop, runs = "FM-1_10004700").apply { takesAnUpdate = false }
        assertTrue("Nothing was changed on it" in install(silent).exceptionOrNull()!!.message!!)
        val pulled = FakeFm1(loop, runs = "FM-1_10004700")
        pulled.cable = { n, m -> if (n == 9) null.also { pulled.unplug() } else m }
        assertTrue("Nothing was changed on it" in install(pulled).exceptionOrNull()!!.message!!)
        // (the loader's own screen takes the silence after it was asked for a lost cable)
        for (problem in listOf(InstallProblem.OTHER_CUT_OFF, InstallProblem.WHICH_CUT_OFF)) assertTrue(LEAVE_THE_CABLE in problem.text)
        assertTrue(LEAVE_THE_CABLE in install(waiting(longer)).exceptionOrNull()!!.message!!)
        val dark = waiting(new).apply { comesBack = false }
        assertTrue("Switch it off and on" in install(dark).exceptionOrNull()!!.message!!)
        for (problem in InstallProblem.entries) assertTrue(problem.name, problem.text.endsWith('.') && problem.unchanged.endsWith('.'))
    }

    @Test
    fun overBluetoothNothingIsSent() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        fm1.line(ActiveFm1Transport.BLUETOOTH)
        assertEquals(InstallProblem.NEEDS_CABLE, install(fm1).problem())
        assertEquals(0, fm1.messages)
    }

    @Test
    fun cancelledWhileItChecksTheFm1PlaysOn() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        val job = begin(fm1)
        loop.run(2_020)
        assertTrue(told.last().canCancel)
        assertTrue("in the middle of it", told.last().progress > 0f)
        job.cancel()
        loop.run()
        assertTrue(ended!!.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        loop.run(16_000)
        assertNull(fm1.loader)
        assertEquals("FM-1_10004700", fm1.runs)
        checkInstalled(fm1, install(fm1))
    }

    @Test
    fun cancelledRightAfterTheNextInstallCarriesOn() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        begin(fm1).also { loop.run(2_020) }.cancel()
        loop.run()
        // (the FM-1 is still asking for the rest of the first one)
        checkInstalled(fm1, install(fm1))
    }

    @Test
    fun cancelledOnceItHasTheLoaderItGoesOnToTheEnd() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        val job = begin(fm1)
        runUntil(::isRestarting)
        assertFalse(told.last().canCancel)
        job.cancel()
        loop.run(900_000)
        assertTrue(isIn(fm1))
        assertEquals(crc32(wavetables, 32), crc32(fm1.resources!!))
    }

    @Test
    fun anFm1BackWithAnotherFirmware() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        val odd = TestPackage("FM-1_10004800", flash = TestPackage.flashOf("FM-1_16004800"), resources = wavetables)
        val result = install(fm1, odd)
        assertEquals(InstallProblem.OTHER_IDENTITY, result.problem())
        assertEquals("FM-1_16004800", (result.exceptionOrNull() as InstallException).detail)
    }

    @Test
    fun aSlowFirstStartIsGivenTimeToSayAllOfItsName() {
        val fm1 = FakeFm1(loop, runs = "FM-1_6010000")
        fm1.tellsAllAfter = 9_000
        checkInstalled(fm1, install(fm1))
        // an older build never does: what it says is the start of it, and that will do. Its resources need all of it
        val old = FakeFm1(loop, runs = "FM-1_6010000")
        old.tellsAllAfter = 3_600_000
        begin(old)
        while (told.lastOrNull()?.step != InstallStep.CHECKING) loop.run(10)
        loop.run(900_000)
        assertEquals(InstallProblem.STOPPED, ended!!.getOrThrow().missing?.problem)
    }

    @Test
    fun withoutItsResourcesItIsInstalledAllTheSame() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        fm1.ownResources = 1
        val result = install(fm1).getOrThrow()
        assertEquals("code 20", result.missing?.detail)
        assertEquals("SPOOL-8 is installed, but without jacquard's wavetables. Tap Install to try again.", result.missing?.message)
        assertTrue(isIn(fm1))
    }

    @Test
    fun resourcesThatAreThereAlreadyAreNotSentAgain() {
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        fm1.resources = wavetables.copyOfRange(32, wavetables.size)
        install(fm1)
        val after = fm1.toFm1.dropWhile { FakeFm1.commandOf(it) != 0x44 }
        assertEquals("the request, and the word that it was heard", 2, after.size)
    }

    @Test
    fun whatIsNotThePackageAskedFor() {
        val firmware = FirmwarePackage.of(new.file)
        val resources = FirmwareResources.of(wavetables)
        firmware.requireToBe(MirrorEdition.STANDARD, "0.48", resources)
        firmware.requireToBe(MirrorEdition.STANDARD, "0.48-2", resources)
        for (ask in listOf<() -> Unit>(
            { firmware.requireToBe(MirrorEdition.SD_CARD, "0.48") },
            { firmware.requireToBe(MirrorEdition.STANDARD, "0.49") },
            { firmware.requireToBe(MirrorEdition.STANDARD, "new") },
            { firmware.requireToBe(MirrorEdition.STANDARD, "0.48", FirmwareResources.of(TestPackage.resourcesOf(6))) },
        )) assertEquals(InstallProblem.WRONG_PACKAGE, (runCatching(ask).exceptionOrNull() as? InstallException)?.problem)

        // and an install looks at the resources by itself
        val fm1 = FakeFm1(loop, runs = "FM-1_10004700")
        assertEquals(InstallProblem.WRONG_PACKAGE, install(fm1, resources = TestPackage.resourcesOf(6)).problem())
        assertEquals(0, fm1.messages)
    }
}
