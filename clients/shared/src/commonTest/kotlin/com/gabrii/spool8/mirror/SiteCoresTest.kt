package com.gabrii.spool8.mirror

import com.gabrii.spool8.AsyncTest
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.asyncTest
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.net.FetchException
import com.gabrii.spool8.net.Fetcher
import com.gabrii.spool8.update.AppInterface
import com.gabrii.spool8.update.EditionFiles
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.HostedFile
import com.gabrii.spool8.update.Release
import com.gabrii.spool8.update.ReleaseFeed
import com.gabrii.spool8.update.ReleaseList
import com.gabrii.spool8.protocol.LcpConstants
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json

/** The releases' cores from a site and a disk that are only here: what is fetched, kept and opened, and what never is. */
class SiteCoresTest {
    private val site = HashMap<String, ByteArray>()
    private val fetched = mutableListOf<String>()
    private var isOffline = false
    private val fetcher = Fetcher { url, onPart ->
        fetched += url.removePrefix(AT)
        if (isOffline) throw FetchException(null, "The site can't be reached.")
        val file = site[url.removePrefix(AT)] ?: throw FetchException(404, "The site doesn't have this file (404).")
        onPart(file.size.toLong())
        file
    }
    private val disk = MemoryStore()
    private var opened = 0
    private val told = mutableListOf<MirrorStatus>()

    private fun hosted(core: ByteArray, path: String) = HostedFile(path, core.size.toLong(), sha256Hex(core))

    private fun release(build: Int, core: ByteArray, card: ByteArray = core, interfaceNumber: Int = AppInterface.NEWEST): Release {
        fun files(name: String, its: ByteArray) = EditionFiles(
            hosted(byteArrayOf(1), "0.$build/$name.fwsc"), hosted(byteArrayOf(2), "0.$build/$name-res.bin"), hosted(its, "0.$build/$name.wasm"),
        )
        site["0.$build/std.wasm"] = core
        site["0.$build/card.wasm"] = card
        return Release("0.$build", build, interfaceNumber, "2027-01-31", emptyList(), files("std", core), files("card", card))
    }

    private fun publish(serial: Int, vararg releases: Release, format: Int = ReleaseList.FORMAT) {
        site["releases.json"] = Json.encodeToString(ReleaseList(format, serial, releases.toList())).encodeToByteArray()
    }

    private fun runs(build: Int, interfaceNumber: Int = 1) =
        Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.$build", build, interfaceNumber)

    /** As the app is when it's opened: with what is on [disk], and nothing else from before. */
    private fun app(scope: CoroutineScope) = SiteCores(ReleaseFeed(fetcher, disk, AT, emptyList()), disk, scope) { file ->
        opened++
        if (file.size < 10) null else object : MirrorCore {
            override fun reset() = Unit
            override fun feed(msg: Int, body: ByteArray) = MirrorCore.Fed.RUNNING
            override fun frame(nowMs: Long) = file[0].toInt()
            override val list = ShortArray(0)
            override fun ask(): ByteArray? = null
            override fun isWaiting() = false
        }
    }

    /** How the search ends: why, or "core N" with its first byte. What was told and fetched on the way is in [told] and [fetched]. */
    private suspend fun SiteCores.search(runs: Fm1Firmware, edition: MirrorEdition = MirrorEdition.STANDARD): String {
        told.clear()
        fetched.clear()
        val end = CompletableDeferred<String>()
        find(runs, edition) { status, core ->
            told += status
            if (status != MirrorStatus.FETCHING) end.complete(core?.let { "core ${it.frame(0)}" } ?: status.name)
        }
        return withTimeout(10_000) { end.await() }
    }

    private fun core(first: Int) = ByteArray(1000) { (it * 7 + first).toByte() }.also { it[0] = first.toByte() }

    private fun test(work: suspend CoroutineScope.() -> Unit): AsyncTest = asyncTest(work)

    private fun keptCores() = disk.files.keys.filter { it.startsWith("mirror-core-") }

    @Test
    fun aCoreIsFetchedOnceAndIsThereWithoutANetworkAfterThat() = test {
        publish(1, release(49, core(1), core(2)))
        assertEquals("core 1", app(this).search(runs(49)))
        assertEquals(listOf("releases.json", "0.49/std.wasm"), fetched)
        assertEquals(listOf(MirrorStatus.FETCHING, MirrorStatus.FETCHING, MirrorStatus.RUNNING), told)
        // the other edition of the same one
        assertEquals("core 2", app(this).search(runs(49), MirrorEdition.SD_CARD))
        assertEquals(listOf("0.49/card.wasm"), fetched)
        // the app is opened with no network
        isOffline = true
        assertEquals("core 1", app(this).search(runs(49)))
        assertEquals("core 2", app(this).search(runs(49), MirrorEdition.SD_CARD))
        assertEquals(emptyList<String>(), fetched)
        assertEquals(listOf(MirrorStatus.RUNNING), told)
        // what was never here can't be
        assertEquals("NOT_FETCHED", app(this).search(runs(50)))
    }

    @Test
    fun aFileThatIsntTheListsIsNeverOpened() = test {
        val good = core(1)
        val its = release(49, good)
        val other = good.copyOf().also { it[500] = (it[500] + 1).toByte() }
        publish(1, its)
        for ((what, file) in listOf(
            "changed" to other, "cut short" to good.copyOf(999), "longer" to good + 0, "empty" to ByteArray(0),
            "a page in its place" to "<!doctype html>".encodeToByteArray(), "gone" to null,
        )) {
            if (file == null) site.remove("0.49/std.wasm") else site["0.49/std.wasm"] = file
            assertEquals(what, "NOT_FETCHED", app(this).search(runs(49)))
            assertEquals(what, emptyList<String>(), keptCores())
        }
        assertEquals(0, opened)
        // the list has another's sum
        site["0.49/std.wasm"] = good
        publish(2, its.copy(standard = its.standard.copy(core = its.standard.core.copy(sha256 = sha256Hex(other)))))
        app(this).search(runs(49)) // (the list that was kept is still the first)
        ReleaseFeed(fetcher, disk, AT, emptyList()).ask()
        disk.files.keys.removeAll(keptCores().toSet())
        opened = 0
        assertEquals("NOT_FETCHED", app(this).search(runs(49)))
        assertEquals(0, opened)
    }

    @Test
    fun aKeptFileThatWasDamagedIsFetchedAnew() = test {
        publish(1, release(49, core(1)))
        app(this).search(runs(49))
        val name = keptCores().single()
        for (damaged in listOf(core(1).also { it[999] = 0 }, core(1).copyOf(500), ByteArray(0))) {
            disk.files[name] = damaged
            assertEquals("core 1", app(this).search(runs(49)))
            assertEquals(listOf("0.49/std.wasm"), fetched)
            assertEquals("", core(1).toList(), disk.files[keptCores().single()]!!.toList())
        }
        // and without a network it isn't opened
        disk.files[keptCores().single()] = core(3)
        isOffline = true
        opened = 0
        assertEquals("NOT_FETCHED", app(this).search(runs(49)))
        assertEquals(0, opened)
    }

    @Test
    fun firmwareFromAfterThisAppIsntDrawn() = test {
        val next = AppInterface.NEWEST + 1
        publish(1, release(49, core(1)), release(50, core(2), interfaceNumber = next))
        // the FM-1 says so itself: nothing is fetched for it
        assertEquals("APP_TOO_OLD", app(this).search(runs(50, next)))
        assertEquals(emptyList<String>(), fetched)
        // or only the list does
        assertEquals("APP_TOO_OLD", app(this).search(runs(50)))
        assertEquals(listOf("releases.json"), fetched)
        // or the whole list is for other apps
        disk.files.clear()
        publish(2, release(51, core(3)), format = ReleaseList.FORMAT + 1)
        assertEquals("APP_TOO_OLD", app(this).search(runs(51)))
        // and one from before the oldest that it knows
        assertEquals("NOT_IN_FIRMWARE", app(this).search(runs(40, AppInterface.OLDEST - 1)))
        assertEquals(0, opened)
    }

    @Test
    fun firmwareThatWasNeverReleasedIsUnknown() = test {
        publish(1, release(49, core(1)))
        assertEquals("UNKNOWN_FIRMWARE", app(this).search(runs(60)))
        // (released since: the list that is kept doesn't have it, so the site is asked)
        publish(2, release(60, core(6)), release(49, core(1)))
        assertEquals("core 6", app(this).search(runs(60)))
    }

    @Test
    fun aReleaseWhoseFilesWereReplacedIsFoundTheNextTime() = test {
        publish(1, release(49, core(1)))
        ReleaseFeed(fetcher, disk, AT, emptyList()).ask()
        publish(2, release(49, core(4)))
        val app = app(this)
        assertEquals("NOT_FETCHED", app.search(runs(49)))
        assertEquals("core 4", app.search(runs(49)))
    }

    @Test
    fun theLastFourAreKept() = test {
        publish(1, *(41..46).map { release(it, core(it)) }.toTypedArray())
        for (build in 41..46) assertEquals("core $build", app(this).search(runs(build)))
        assertEquals((43..46).map { "${it - 40}-${sha256Hex(core(it))}" }, keptCores().map { it.removePrefix("mirror-core-").removeSuffix(".wasm") })
        isOffline = true
        assertEquals("core 43", app(this).search(runs(43)))
        assertEquals("NOT_FETCHED", app(this).search(runs(42)))
    }

    @Test
    fun theLibraryDoesntListThem() = test {
        publish(1, release(49, core(1)))
        app(this).search(runs(49))
        val library = FileLibrary(disk, { 1_800_000_000_000 })
        library.open()
        assertEquals(0, library.entries.value.size)
        assertEquals(1, keptCores().size)
    }

    @Test
    fun aFullOrBrokenDiskOnlyMeansThatItsFetchedEachTime() = test {
        publish(1, release(49, core(1)))
        disk.failsAfter = 0
        disk.endsThere = true
        val app = app(this)
        repeat(2) {
            assertEquals("core 1", app.search(runs(49)))
            assertTrue("$fetched", "0.49/std.wasm" in fetched)
        }
    }

    @Test
    fun aFileThatIsNoCoreHasFailed() = test {
        publish(1, release(49, byteArrayOf(9)))
        assertEquals("FAILED", app(this).search(runs(49)))
    }

    // ---- with the real pages

    /**
     * An FM-1 whose firmware is one release later than the app's, and whose values are all 0: its pages are fetched, and draw. Then
     * the SD card edition is installed on it, and after that the app is opened without a network.
     */
    @Test
    fun anFm1WithALaterReleaseIsDrawn() = test {
        publish(1, release(99, releaseCore(MirrorEdition.STANDARD), releaseCore(MirrorEdition.SD_CARD)))
        for (edition in listOf(MirrorEdition.STANDARD, MirrorEdition.SD_CARD, MirrorEdition.STANDARD)) {
            if (edition == MirrorEdition.STANDARD && fetched.isNotEmpty()) isOffline = true
            fetched.clear()
            val asked = mutableListOf<IntArray>()
            val mirror = ScreenMirror(send = { _, args -> asked.add(args) }, load = { _, then -> then(null) })
            mirror.hosted = SiteCores(ReleaseFeed(fetcher, disk, AT, emptyList()), disk, this)
            mirror.show(true)
            mirror.onLinked(LcpConstants.CAP_MIRROR or LcpConstants.CAP_VERSION)
            mirror.onFirmware(runs(99))
            val id = idOf(edition)
            var now = 5_000L
            withTimeout(20_000) {
                while (mirror.facts().frames < 30) {
                    now += 16
                    mirror.tick(now)
                    for (args in asked.toList().also { asked.clear() }) zeros(mirror, args, id, edition, now)
                    delay(1)
                }
            }
            assertEquals("$edition", MirrorStatus.RUNNING, mirror.status.value)
            assertEquals("$edition", 5, mirror.picture.value.regions.size)
            assertTrue("$edition", mirror.facts().isHosted)
            assertEquals(isOffline, fetched.isEmpty())
            mirror.hosted = null
        }
    }

    private companion object {
        const val AT = "https://site.test/releases/"
    }
}
