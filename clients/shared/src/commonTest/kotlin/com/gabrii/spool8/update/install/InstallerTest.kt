package com.gabrii.spool8.update.install

import com.gabrii.spool8.FakeLoop
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.sha256
import com.gabrii.spool8.mirror.MirrorEdition
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** An install over a fake FM-1 ([FakeFm1]), with everything that goes wrong on the way. */
class InstallerTest {
    private val loop = FakeLoop()
    private val wavetables = TestPackage.resourcesOf(seed = 5)
    private val new = TestPackage("FM-1_10004800", resources = wavetables)
    private val packages = mutableMapOf<TestPackage, FirmwarePackage>()
    private val told = mutableListOf<InstallProgress>()
    private var ended: Result<Installed>? = null

    private fun begin(fm1: FakeFm1, file: TestPackage = new, resources: ByteArray? = wavetables, canSendLong: Boolean = true): Job {
        ended = null
        told.clear()
        val installer = Installer(packages.getOrPut(file) { FirmwarePackage.of(file.file) }, resources?.let(FirmwareResources::of), canSendLong) { told.add(it) }
        val line = fm1.line(fm1.transport)
        return CoroutineScope(LoopDispatcher(loop)).launch { ended = runCatching { installer.run(line) } }
    }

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
        assertEquals(1, fm1.toFm1.count { FakeFm1.commandOf(it) == 0x31 })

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
            assertEquals(if (isLoaderOld) 1 else 0, fm1.toFm1.count { FakeFm1.commandOf(it) == 0x31 })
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
            fm1.tellsAllAfter = null
            assertEquals(InstallProblem.FOREIGN_LOADER, install(fm1).problem())
            assertTrue("only asked what it runs", fm1.toFm1.all { it.contentEquals(FakeFm1.HS) })
            val stock = TestPackage("FM-1_017", loader = TestPackage.updateLoader("M-VAVE"))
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
        assertFalse(fm1.toFm1.any { it.contentEquals(UPGRADE) })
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
        while (told.lastOrNull()?.step != InstallStep.RESTARTING_TO_UPDATE) loop.run(10)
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
