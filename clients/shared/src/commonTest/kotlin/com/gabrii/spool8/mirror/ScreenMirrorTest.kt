package com.gabrii.spool8.mirror

import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a picture has of the FM-1's header: only what it says for a moment. */
class MirrorPictureTest {
    private fun header(vararg drawing: Short) = shortArrayOf(1, (5 + drawing.size).toShort(), 0, 0, 240, 20, 0) + drawing
    private fun page(vararg drawing: Short) = shortArrayOf(1, (5 + drawing.size).toShort(), 0, 20, 240, 124, 0) + drawing
    private fun MirrorPicture.and(list: ShortArray) = with(list, list.size)

    @Test
    fun aMessageIsThereUntilTheHeaderIsEmptyAgain() {
        val quiet = MirrorPicture().and(header() + page(7, 0, 0, 0, 0))
        assertEquals(null, quiet.message)
        val says = quiet.and(header(7, 1, 2, 3, 4))
        assertContentEquals(shortArrayOf(7, 1, 2, 3, 4), says.message?.words)
        // (the page goes on under it, and it stays the same one)
        assertTrue(says.message === says.and(page(7, 5, 5, 5, 5)).message)
        assertEquals(null, says.and(header()).message)
    }

    @Test
    fun aPageTallerThanTheOthersIsShownToItsFoot() {
        fun band(y: Int, h: Int) = shortArrayOf(1, 5, 0, y.toShort(), 240, h.toShort(), 0)
        val cleared = shortArrayOf(1, 5, 0, 0, 240, 240, 0)
        val steps = MirrorPicture().and(cleared + header() + band(20, 124) + band(144, 14) + band(224, 16))
        assertEquals(158, steps.pageBottom)
        // (Grid, a melody's: its picture, the line under it, the hints)
        val grid = steps.and(cleared + header() + band(20, 166) + band(186, 13) + band(225, 15))
        assertEquals(199, grid.pageBottom)
        assertEquals(158, grid.and(cleared + header() + band(20, 124) + band(144, 14) + band(224, 16)).pageBottom)
        assertEquals(158, MirrorPicture().pageBottom)
    }
}

/** When the mirror asks, which core it takes, what it says of itself, and when it starts over: with cores that draw one region. */
class ScreenMirrorTest {
    private class FakeCore(private val isOfThisApp: Boolean = true, override val build: Int? = null) : MirrorCore {
        val fed = mutableListOf<Int>()
        val asks = ArrayDeque<ByteArray>()
        var resets = 0
        var words = 0
        var waiting = false
        var closed = 0

        override fun close() {
            closed++
        }

        override fun reset() {
            resets++
        }

        override fun feed(msg: Int, body: ByteArray): MirrorCore.Fed {
            fed.add(msg)
            return if (isOfThisApp) MirrorCore.Fed.RUNNING else MirrorCore.Fed.OTHER_FIRMWARE
        }

        override fun frame(nowMs: Long): Int = words
        override val list = shortArrayOf(1, 6, 0, 28, 240, 100, 5, 7)
        override fun ask(): ByteArray? = asks.removeFirstOrNull()
        val samples = mutableListOf<Int>()
        override fun sample(page: Int, theme: ByteArray): Boolean = samples.add(page)
        override fun isWaiting() = waiting
    }

    private val sent = mutableListOf<List<Int>>()
    private val loads = mutableListOf<MirrorEdition>()
    private var cores: (MirrorEdition) -> MirrorCore? = { null }
    private var later: (() -> Unit)? = null
    private var isLoadedLater = false
    private val mirror = ScreenMirror(
        send = { cmd, args ->
            assertEquals(LcpConstants.CMD_WATCH, cmd)
            sent.add(args.toList())
        },
        load = { edition, then ->
            loads.add(edition)
            if (isLoadedLater) later = { then(cores(edition)) } else then(cores(edition))
        },
    )
    private var now = 1000L

    private fun info(edition: MirrorEdition = MirrorEdition.STANDARD, slots: Int = 96) = mirror.onMessage(
        LcpConstants.MSG_MIRROR_INFO,
        byteArrayOf(1, 2, slots.toByte(), 0, 0, 0, 0, if (edition == MirrorEdition.SD_CARD) 0x10 else 0),
        now,
    )

    private fun tick(ms: Long = 16) {
        now += ms
        mirror.tick(now)
    }

    /** What was sent since the last time. */
    private fun sent(): List<List<Int>> = sent.toList().also { sent.clear() }

    private fun start(core: FakeCore) {
        cores = { core }
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR)
        tick()
        info()
        tick()
        info()
        assertEquals(listOf(listOf(1), listOf(1)), sent())
    }

    @Test
    fun nothingIsSentUntilSomeoneLooks() {
        mirror.onLinked(LcpConstants.CAP_MIRROR)
        repeat(100) { tick(100) }
        assertEquals(MirrorStatus.OFF, mirror.status.value)
        assertEquals(emptyList(), sent())
        mirror.show(true)
        assertEquals(MirrorStatus.WAITING, mirror.status.value)
        tick()
        assertEquals(listOf(listOf(1)), sent())
    }

    @Test
    fun aThemesPreviewIsNeverDrawnByTheCoreOfTheFm1sScreen() {
        val own = MirrorEdition.entries.associateWith { FakeCore().apply { words = 8 } }
        val pictures = mutableListOf<MirrorPicture?>()
        fun preview() = mirror.sample(2, ByteArray(48)) { pictures += it }
        for (edition in MirrorEdition.entries) {
            cores = { own[it] }
            mirror.show(true)
            mirror.onLinked(LcpConstants.CAP_MIRROR)
            tick()
            info(edition)
            tick()
            info(edition)
            preview()
            val (live, other) = own.getValue(edition) to own.getValue(MirrorEdition.entries.first { it != edition })
            assertEquals(emptyList(), live.samples)
            assertEquals(listOf(2), other.samples)
            assertTrue(pictures.last()!!.regions.isNotEmpty())
            other.samples.clear()
            mirror.onUnlinked()
        }
        // a build of the app without cores
        val bare = ScreenMirror(send = { _, _ -> }, load = { _, then -> then(null) })
        bare.sample(0, ByteArray(48)) { pictures += it }
        assertEquals(null, pictures.last())
        assertEquals(3, pictures.size)
    }

    @Test
    fun anEarlierFirmwareIsNotAsked() {
        mirror.show(true)
        assertEquals(MirrorStatus.WAITING, mirror.status.value)
        mirror.onLinked(0x5F)
        assertEquals(MirrorStatus.NOT_IN_FIRMWARE, mirror.status.value)
        repeat(100) { tick(100) }
        mirror.show(false)
        assertEquals(emptyList(), sent())
        assertEquals(MirrorStatus.OFF, mirror.status.value)
    }

    @Test
    fun withoutAnAnswerItIsAskedAgain() {
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR)
        repeat(8) { tick(100) }
        assertEquals(listOf(listOf(1), listOf(1)), sent())
    }

    @Test
    fun itRunsAndDraws() {
        val core = FakeCore()
        start(core)
        assertEquals(listOf(MirrorEdition.STANDARD), loads)
        assertEquals(MirrorStatus.WAITING, mirror.status.value)
        core.words = 8
        core.asks.addAll(listOf(byteArrayOf(0, 5, 0, 0), byteArrayOf(5, 1, 0x7F, 3)))
        mirror.onMessage(LcpConstants.MSG_CHUNK, byteArrayOf(0, 0, 0), now)
        tick()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        assertEquals(LcpConstants.MSG_CHUNK, core.fed.last())
        assertEquals(listOf(listOf(0, 5, 0, 0), listOf(5, 1, 0x7F, 3)), sent())
        assertEquals(1, mirror.picture.value.regions.size)
        // not looked at any more: the FM-1 is told, and its answer starts nothing
        mirror.show(false)
        assertEquals(listOf(listOf(0)), sent())
        info(slots = 0)
        tick()
        assertEquals(MirrorStatus.OFF, mirror.status.value)
        assertEquals(0, mirror.picture.value.regions.size)
        assertEquals(emptyList(), sent())
    }

    @Test
    fun theCardEditionHasItsOwnPages() {
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR)
        tick()
        info(MirrorEdition.SD_CARD)
        assertEquals(listOf(MirrorEdition.SD_CARD), loads)
        tick()
        info(MirrorEdition.SD_CARD)
        assertEquals(MirrorStatus.NOT_IN_APP, mirror.status.value)
        sent()
        repeat(100) { tick(100) }
        assertEquals(emptyList(), sent())
    }

    @Test
    fun aCoreThatDidNotLoadIsTriedAgainWhenTheMirrorIsOpenedAgain() {
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR)
        tick()
        info()
        info()
        assertEquals(MirrorStatus.NOT_IN_APP, mirror.status.value)
        mirror.show(false)
        mirror.show(true)
        answered()
        assertEquals(2, loads.size)
        assertEquals(MirrorStatus.NOT_IN_APP, mirror.status.value)
        // or when the person says so
        cores = { FakeCore().apply { words = 8 } }
        mirror.tryAgain()
        answered()
        assertEquals(3, loads.size)
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        mirror.tryAgain()
        answered()
        assertEquals(3, loads.size, "it runs")
    }

    @Test
    fun aCoreThatTakesLongIsFetchedOnce() {
        isLoadedLater = true
        cores = { FakeCore() }
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR)
        tick()
        info()
        info()
        repeat(100) { tick(100) }
        assertEquals(1, loads.size)
        assertEquals(1, sent().size)
        later!!()
        tick()
        assertEquals(listOf(listOf(1)), sent())
    }

    @Test
    fun anotherVersionIsSaid() {
        cores = { FakeCore(isOfThisApp = false) }
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR)
        tick()
        info()
        tick()
        info()
        sent()
        assertEquals(MirrorStatus.NOT_IN_FIRMWARE, mirror.status.value)
        repeat(100) { tick(100) }
        assertEquals(emptyList(), sent())
        // another FM-1, or this one after an update
        mirror.onUnlinked()
        assertEquals(MirrorStatus.WAITING, mirror.status.value)
    }

    // ---- other firmware than the app's own

    /** Where the releases' cores come from: what is said of each search is up to the test. */
    private class FakeSite : HostedCores {
        val asked = mutableListOf<Pair<Int?, MirrorEdition>>()
        lateinit var tell: (MirrorStatus, MirrorCore?) -> Unit
        override fun find(firmware: Fm1Firmware, edition: MirrorEdition, told: (MirrorStatus, MirrorCore?) -> Unit) {
            asked += firmware.build to edition
            tell = told
        }
    }

    private val site = FakeSite()

    private fun spool8(build: Int?) = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.$build", build, 1)

    /** An FM-1 that runs [build] is there, with the app's [own] core. */
    private fun link(build: Int, own: FakeCore?) {
        cores = { own }
        mirror.hosted = site
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR or LcpConstants.CAP_VERSION)
        mirror.onFirmware(spool8(build))
        answered()
    }

    /** The FM-1 answers all that it's asked, for a few ticks. */
    private fun answered(edition: MirrorEdition = MirrorEdition.STANDARD) = repeat(3) {
        tick()
        if (sent().any { it == listOf(1) }) info(edition)
    }

    private fun drawing(build: Int? = null) = FakeCore(build = build).apply { words = 8 }

    @Test
    fun theAppsOwnVersionNeedsNoSite() {
        link(48, drawing(48))
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        assertEquals(emptyList(), site.asked)
        assertEquals(false, mirror.facts().isHosted)
    }

    @Test
    fun itWaitsForWhatTheFm1Runs() {
        val own = drawing(48)
        cores = { own }
        mirror.hosted = site
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR or LcpConstants.CAP_VERSION)
        answered()
        assertEquals(MirrorStatus.WAITING, mirror.status.value)
        assertEquals(0, own.resets)
        mirror.onFirmware(spool8(48))
        answered()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
    }

    @Test
    fun anotherReleasesPagesComeBeforeTheAppsOwn() {
        val own = drawing(48)
        val its = drawing()
        link(49, own)
        assertEquals(listOf<Pair<Int?, MirrorEdition>>(49 to MirrorEdition.STANDARD), site.asked)
        assertEquals(MirrorStatus.WAITING, mirror.status.value) // (a moment: it may be on this device)
        assertEquals(0, own.resets)
        site.tell(MirrorStatus.RUNNING, its)
        answered()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        assertEquals(true, mirror.facts().isHosted)
        // the link breaks off and comes back: it's still there
        mirror.onUnlinked()
        mirror.onLinked(LcpConstants.CAP_MIRROR or LcpConstants.CAP_VERSION)
        mirror.onFirmware(spool8(49))
        answered()
        assertEquals(listOf(1, 2, 0), listOf(site.asked.size, its.resets, its.closed))
    }

    @Test
    fun theAppsOwnDrawsWhileTheOtherIsFetchedIfItFits() {
        val own = drawing(48)
        val its = drawing()
        link(49, own)
        site.tell(MirrorStatus.FETCHING, null)
        answered()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        assertEquals(1, own.resets)
        site.tell(MirrorStatus.RUNNING, its)
        assertTrue(mirror.picture.value.regions.isNotEmpty(), "the picture stays meanwhile")
        answered()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        assertEquals(listOf(1, 1, 0), listOf(own.resets, its.resets, own.closed))
    }

    @Test
    fun withoutANetworkItTriesAgainByItselfAndWhenAsked() {
        link(49, FakeCore(isOfThisApp = false, build = 48))
        site.tell(MirrorStatus.FETCHING, null)
        answered()
        assertEquals(MirrorStatus.FETCHING, mirror.status.value)
        val waits = mutableListOf<Int>()
        repeat(7) { nth ->
            site.tell(MirrorStatus.NOT_FETCHED, null)
            answered()
            assertEquals(MirrorStatus.NOT_FETCHED, mirror.status.value)
            var seconds = 0
            while (site.asked.size == nth + 1) {
                tick(1000)
                info()
                seconds++
            }
            waits += seconds
        }
        assertEquals(listOf(5, 15, 30, 60, 120, 300, 300), waits)
        // (on its way: asking changes nothing)
        site.tell(MirrorStatus.FETCHING, null)
        answered()
        mirror.tryAgain()
        answered()
        assertEquals(8, site.asked.size)
        site.tell(MirrorStatus.NOT_FETCHED, null)
        answered()
        mirror.tryAgain()
        answered()
        assertEquals(9, site.asked.size)
        // and when it's opened again
        site.tell(MirrorStatus.NOT_FETCHED, null)
        mirror.show(false)
        repeat(10) { tick(1000) }
        assertEquals(9, site.asked.size)
        mirror.show(true)
        answered()
        assertEquals(10, site.asked.size)
        site.tell(MirrorStatus.RUNNING, drawing())
        answered()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
    }

    @Test
    fun whyThereAreNonePagesIsSaid() {
        link(49, null)
        for (why in listOf(MirrorStatus.APP_TOO_OLD, MirrorStatus.UNKNOWN_FIRMWARE, MirrorStatus.FAILED, MirrorStatus.NOT_IN_FIRMWARE)) {
            site.tell(why, null)
            answered()
            assertEquals(why, mirror.status.value)
            repeat(100) { tick(1000) }
            assertEquals(emptyList(), sent())
        }
        assertEquals(1, site.asked.size)
    }

    @Test
    fun firmwareBuiltFromOtherSourcesThanItsReleaseIsUnknown() {
        val own = FakeCore(isOfThisApp = false, build = 48)
        val its = FakeCore(isOfThisApp = false)
        link(48, own)
        assertEquals(1, site.asked.size)
        site.tell(MirrorStatus.RUNNING, its)
        answered()
        assertEquals(MirrorStatus.UNKNOWN_FIRMWARE, mirror.status.value)
        assertEquals(1, its.closed)
    }

    @Test
    fun anUnreleasedBuildWhoseValuesFitIsDrawnWithTheAppsOwn() {
        link(50, drawing(48))
        site.tell(MirrorStatus.UNKNOWN_FIRMWARE, null)
        answered()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
    }

    @Test
    fun firmwareThatDoesntTellItsBuildHasTheAppsOwnPagesOrNone() {
        mirror.hosted = site
        mirror.show(true)
        var fits = true
        cores = { FakeCore(isOfThisApp = fits, build = 48).apply { words = 8 } }
        for (edition in MirrorEdition.entries) { // (each edition's core is loaded once)
            fits = edition == MirrorEdition.STANDARD
            mirror.onLinked(LcpConstants.CAP_MIRROR)
            mirror.onFirmware(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.47"))
            answered(edition)
            assertEquals(if (fits) MirrorStatus.RUNNING else MirrorStatus.NOT_IN_FIRMWARE, mirror.status.value)
            mirror.onUnlinked()
        }
        assertEquals(emptyList(), site.asked)
    }

    @Test
    fun aCoreThatFailsIsClosedAndTheNextTakesItsPlace() {
        val own = drawing(48)
        val its = drawing()
        link(49, own)
        site.tell(MirrorStatus.RUNNING, its)
        answered()
        assertEquals(true, mirror.facts().isHosted)
        its.words = -1
        answered()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        assertEquals(listOf(1, 1), listOf(its.closed, own.resets))
        assertEquals(listOf(false, 1), mirror.facts().let { listOf(it.isHosted, it.failed) })
        // the app's own too: nothing is left, and the engine goes on
        own.words = -1
        repeat(100) { answered() }
        assertEquals(MirrorStatus.FAILED, mirror.status.value)
        assertEquals(listOf(1, 1, 1), listOf(its.closed, own.closed, site.asked.size))
        assertEquals(2, mirror.facts().failed)
    }

    @Test
    fun aCoreThatAlwaysAsksDoesntHoldTheEngineUp() {
        val core = object : MirrorCore by FakeCore() {
            override fun ask() = byteArrayOf(0, 1, 0, 0)
        }
        cores = { core }
        mirror.show(true)
        mirror.onLinked(LcpConstants.CAP_MIRROR)
        answered()
        sent()
        tick()
        assertEquals(128, sent().size)
    }

    @Test
    fun anotherEditionOrFirmwareOnTheSameFm1HasOtherPages() {
        val first = drawing()
        val second = drawing()
        link(49, null)
        site.tell(MirrorStatus.RUNNING, first)
        answered()
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        // installed over it: the same build with the SD card
        mirror.onUnlinked()
        mirror.onLinked(LcpConstants.CAP_MIRROR or LcpConstants.CAP_VERSION)
        mirror.onFirmware(spool8(49))
        answered(MirrorEdition.SD_CARD)
        assertEquals(49 to MirrorEdition.SD_CARD, site.asked.last())
        assertEquals(1, first.closed)
        val late = site.tell
        // and another build before that one came: what comes late is closed
        mirror.onUnlinked()
        mirror.onLinked(LcpConstants.CAP_MIRROR or LcpConstants.CAP_VERSION)
        mirror.onFirmware(spool8(50))
        answered(MirrorEdition.SD_CARD)
        assertEquals(50 to MirrorEdition.SD_CARD, site.asked.last())
        late(MirrorStatus.RUNNING, second)
        assertEquals(1, second.closed)
        answered(MirrorEdition.SD_CARD)
        assertEquals(MirrorStatus.WAITING, mirror.status.value)
    }

    @Test
    fun theFramesOfTheLastMinuteAreCounted() {
        val times = FrameTimes()
        assertEquals(0, times.ofLastMinute(0).size)
        for (i in 1..10_000) times.add(i * 16L, i)
        val its = times.ofLastMinute(160_000)
        assertEquals(listOf(3750, 6251, 10_000), listOf(its.size, its.first(), its.last()))
        times.clear()
        assertEquals(0, times.ofLastMinute(160_000).size)
    }

    // ----

    @Test
    fun theCoresOwnQuestionIsPassedOnAndItsAnswerDoesNotStartItOver() {
        val core = FakeCore()
        start(core)
        core.words = 8
        // (the clock and what a lost message left wrong: the core asks for those by itself, not this class)
        repeat(600) { tick(1000) }
        assertEquals(emptyList(), sent())
        core.asks.add(byteArrayOf(5))
        tick()
        assertEquals(listOf(listOf(5)), sent())
        info()
        tick()
        assertEquals(1, core.resets)
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        assertEquals(emptyList(), sent())
    }

    @Test
    fun valuesThatNeverComeStartItOver() {
        val core = FakeCore()
        start(core)
        core.words = 8
        core.waiting = true
        repeat(45) { tick(100) }
        assertEquals(emptyList(), sent())
        repeat(10) { tick(100) }
        assertEquals(listOf(listOf(1)), sent())
        assertTrue(mirror.picture.value.regions.isNotEmpty(), "the last picture stays meanwhile")
    }

    @Test
    fun anFm1ThatForgotOnASilentLinkIsAskedAgain() {
        val core = FakeCore()
        start(core)
        core.words = 8
        tick()
        // still on there: nothing else happens
        mirror.onHelloAgain()
        assertEquals(listOf(listOf(10)), sent())
        info()
        tick()
        assertEquals(1, core.resets)
        assertEquals(emptyList(), sent())
        // off there, though the core waits for nothing
        mirror.onHelloAgain()
        info(slots = 0)
        assertEquals(MirrorStatus.WAITING, mirror.status.value)
        assertTrue(mirror.picture.value.regions.isNotEmpty(), "the last picture stays meanwhile")
        tick()
        assertEquals(listOf(listOf(10), listOf(1)), sent())
        info()
        tick()
        assertEquals(2, core.resets)
        assertEquals(MirrorStatus.RUNNING, mirror.status.value)
        // not looked at, or not running: nothing to ask
        mirror.show(false)
        sent()
        mirror.onHelloAgain()
        assertEquals(emptyList(), sent())
    }

    @Test
    fun aPictureKeepsWhatIsNotDrawnOver() {
        fun region(x: Int, y: Int, w: Int, h: Int, vararg words: Int) =
            (listOf(1, 5 + words.size, x, y, w, h, 0xFFFF) + words.toList()).map { it.toShort() }

        val first = (region(0, 0, 240, 28, 9) + region(0, 28, 240, 100) + region(4, 40, 20, 20, 3, 4)).toShortArray()
        val picture = MirrorPicture().with(first, first.size)
        assertEquals(listOf(0, 28, 40), picture.regions.map { it.y })
        assertEquals(0xFFFF, picture.regions[0].background)
        assertContentEquals(shortArrayOf(3, 4), picture.regions[2].words)
        // the page's band again: what was in it goes, the header stays
        val then = region(0, 28, 240, 100, 5).toShortArray()
        assertEquals(listOf(0, 28), picture.with(then, then.size).regions.map { it.y })
        // a list cut short, or something else in it: what is whole counts
        assertEquals(2, MirrorPicture().with(first, first.size - 1).regions.size)
        assertEquals(0, MirrorPicture().with(ShortArray(20), 20).regions.size)
    }
}
