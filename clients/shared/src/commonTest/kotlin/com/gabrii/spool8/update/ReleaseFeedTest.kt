package com.gabrii.spool8.update

import com.gabrii.spool8.AsyncTest
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.asyncTest
import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.net.FetchException
import com.gabrii.spool8.net.Fetcher
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json

/** The site's releases, from a site and a disk that are only here. */
class ReleaseFeedTest {
    private val site = FakeSite()
    private val files = FakeFiles()

    private fun feed(keys: List<String> = emptyList()) = ReleaseFeed(site, files, AT, keys)

    private fun test(work: suspend () -> Unit): AsyncTest = asyncTest { work() }

    // ---- the list

    @Test
    fun aSignedListIsReadAndWhatItHasThatTheAppDoesntKnowIsSkipped() = test {
        site.put(SignedList.TEXT, SignedList.SIGNATURE)
        val news = feed(listOf(SignedList.KEY)).ask()
        assertNull(news.error)
        assertEquals(listOf("0.49", "0.48-2", "0.48"), news.list!!.releases.map { it.version })
        assertEquals("Chords of eight notes, “à la carte”.", news.list.releases[0].notes.single())
        assertEquals("0.48/spool-8-sd-0.48-pages.wasm", news.list.releases[2].filesOf(MirrorEdition.SD_CARD).core.path)
        val (newest, _, old) = news.list.releases
        assertEquals(listOf("bank.bin"), newest.standard.sounds.map { it.name })
        assertEquals(listOf("orch hit.wav", "9hh.csp"), newest.card.sounds.map { it.name })
        assertTrue("one from before they were in the list", old.standard.sounds.isEmpty() && old.card.sounds.isEmpty())
    }

    @Test
    fun aListThatIsntSignedRightIsRefused() = test {
        val keys = listOf(SignedList.KEY)
        for ((what, signature) in listOf(
            "another key" to SignedList.OTHER_SIGNATURE, "nonsense" to "no signature", "nothing" to "\n",
            "a page in its place" to "<!doctype html>".repeat(20),
        )) {
            site.put(SignedList.TEXT, signature)
            val news = feed(keys).ask()
            assertNull(what, news.list)
            assertEquals(what, "The list of releases on the site couldn't be checked. Try again in a few minutes.", news.error)
        }
        site.put(SignedList.TEXT.replace("\"serial\": 7", "\"serial\": 8"), SignedList.SIGNATURE)
        assertNull("the list changed", feed(keys).ask().list)
        site.put(SignedList.TEXT, null)
        assertEquals("no signature there", "The list of releases on the site couldn't be checked. Try again in a few minutes.", feed(keys).ask().error)
        assertTrue("nothing of it is kept", files.all.isEmpty())
    }

    @Test
    fun withoutKeysTheSignatureIsntEvenAskedFor() = test {
        site.put(list(1, release(48)))
        assertEquals(1, feed().ask().list!!.serial)
        assertEquals(listOf(AT + "releases.json"), site.asked)
    }

    @Test
    fun fromAListThatIsntSignedToOneThatIs() = test {
        val withKey = ReleaseFeed(site, FakeFiles(), AT, listOf(SignedList.KEY))
        val without = feed()
        site.put(list(6, release(48)))
        assertEquals(6, without.ask().list!!.serial)
        assertNull("the app with a key waits for the signed one", withKey.ask().list)
        site.put(SignedList.TEXT, SignedList.SIGNATURE)
        assertEquals(7, withKey.ask().list!!.serial)
        assertEquals("and the one without goes on", 7, without.ask().list!!.serial)
        site.put(list(8, release(48)))
        assertEquals("never back to one that isn't", 7, withKey.ask().list!!.serial)
    }

    @Test
    fun aListAndTheSignaturesOfTwoListsInTurn() = test {
        site.put(SignedList.TEXT, "\n${SignedList.OTHER_SIGNATURE}\r\n\n${SignedList.SIGNATURE}\n")
        assertEquals(7, feed(listOf(SignedList.KEY)).ask().list!!.serial)
    }

    @Test
    fun whatIsNoListIsRefused() = test {
        val good = list(3, release(48))
        for (bad in listOf(
            "", "<!doctype html>", "[]", "{}", good.dropLast(20), good.replace("\"serial\":3", "\"serial\":0"), good.replace("\"serial\":3,", ""),
            good.replace("\"build\":48", "\"build\":0"), list(3, release(48), release(48)),
            good.replace("0.48/spool-8-0.48.fwsc", "https://example.com/a.fwsc"), good.replace("0.48/spool-8-0.48.fwsc", "//example.com/a"),
            good.replace("0.48/spool-8-0.48.fwsc", "../../a"), good.replace("0.48/spool-8-0.48.fwsc", "/a"), good.replace("0.48/spool-8-0.48.fwsc", "a?b"),
            good.replace("\"size\":5", "\"size\":4000001"), good.replace("\"size\":5", "\"size\":0"), good.replace("\"sha256\":\"", "\"sha256\":\"X"),
        )) {
            assertFalse(bad == good)
            site.put(bad)
            val news = feed().ask()
            assertTrue(bad.take(200), news.list == null && news.error != null)
        }
        site.files[AT + "releases.json"] = byteArrayOf(0xC3.toByte(), 0x28)
        assertNull("no text", feed().ask().list)
        site.files[AT + "releases.json"] = ByteArray(1_000_001)
        assertNull("too long", feed().ask().list)
        site.put(good)
        assertEquals("the good one is", 3, feed().ask().list!!.serial)
    }

    // ---- the one that is kept

    @Test
    fun withoutANetworkTheLastGoodListIsStillThere() = test {
        assertNull(feed().kept())
        site.put(list(4, release(48)))
        feed().ask()
        site.isOffline = true
        val later = feed()
        assertEquals(4, later.kept()!!.serial)
        val news = later.ask()
        assertEquals(4, news.list!!.serial)
        assertEquals("The site can't be reached.", news.error)
        assertEquals("0.48", news.offerFor(LOOM).release!!.version)
    }

    @Test
    fun anOlderListIsNeverTaken() = test {
        site.put(list(9, release(50), release(48)))
        val feed = feed()
        feed.ask()
        site.put(list(8, release(48)))
        for (app in listOf(feed, feed())) {
            val news = app.ask()
            assertEquals(9, news.list!!.serial)
            assertNull("no error: a cache may have it", news.error)
        }
        site.put(list(9, release(99)))
        assertEquals("another one with the same number", 50, feed().ask().list!!.releases[0].build)
        site.put(list(10, release(51)))
        assertEquals(51, feed().ask().list!!.releases[0].build)
        assertEquals("and it is the one kept", 10, feed().kept()!!.serial)
    }

    @Test
    fun aBadListLeavesTheGoodOne() = test {
        site.put(list(5, release(48)))
        feed().ask()
        site.put("<html>")
        val news = feed().ask()
        assertEquals(5, news.list!!.serial)
        assertTrue(news.error != null)
        assertEquals(5, feed().kept()!!.serial)
    }

    @Test
    fun whatIsKeptIsCheckedAgain() = test {
        site.put(SignedList.TEXT, SignedList.SIGNATURE)
        feed(listOf(SignedList.KEY)).ask()
        assertEquals(7, feed(listOf(SignedList.KEY)).kept()!!.serial)
        assertEquals("the app has a second key now", 7, feed(listOf(SignedList.OTHER_KEY, SignedList.KEY)).kept()!!.serial)
        assertNull("and no more the first", feed(listOf(SignedList.OTHER_KEY)).kept())
        val (name, kept) = files.all.entries.single()
        files.all[name] = kept.copyOf().also { it[200] = (it[200] + 1).toByte() }
        assertNull("damaged", feed(listOf(SignedList.KEY)).kept())
        files.all[name] = kept.copyOf(50)
        assertNull("cut off", feed(listOf(SignedList.KEY)).kept())
    }

    @Test
    fun anUnsignedListFromBeforeThereWereKeysIsForgotten() = test {
        site.put(list(2_000_000_000, release(48)))
        feed().ask()
        site.put(SignedList.TEXT, SignedList.SIGNATURE)
        assertEquals(7, feed(listOf(SignedList.KEY)).ask().list!!.serial)
    }

    @Test
    fun aDiskThatDoesntWorkOnlyForgets() = test {
        site.put(list(4, release(48)))
        files.isBroken = true
        val feed = feed()
        assertEquals(4, feed.ask().list!!.serial)
        site.isOffline = true
        assertEquals(4, feed.ask().list!!.serial)
        assertNull(feed().ask().list)
    }

    @Test
    fun aListOfALaterFormatIsForNewerApps() = test {
        site.put(list(4, release(48)))
        feed().ask()
        site.put("""{"format": 2, "serial": 5, "releases": "elsewhere"}""")
        val news = feed().ask()
        assertTrue(news.isForNewerApps)
        assertEquals(4, news.list!!.serial)
        assertEquals(ReleaseOffer(news.list.releases[0], needsNewerApp = true), news.offerFor(LOOM))
        site.put("""{"format": 2, "serial": 3}""")
        assertFalse("an old one again", feed().ask().isForNewerApps)
    }

    // ---- what is offered

    @Test
    fun theNewestThatTheAppCanPlayOnIsOffered() {
        val list = parsed(list(1, release(52, AppInterface.NEWEST + 1), release(50), release(48)))
        fun offer(build: Int?) = list.offerFor(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48", build))
        assertEquals(50 to true, offer(48).let { it.release?.build to it.needsNewerApp })
        assertEquals(50 to true, offer(49).let { it.release?.build to it.needsNewerApp })
        assertEquals("it has the newest it can have here", null to true, offer(50).let { it.release?.build to it.needsNewerApp })
        assertEquals("and never an older one", null to false, offer(52).let { it.release?.build to it.needsNewerApp })
        assertEquals(ReleaseOffer(), offer(90))
    }

    @Test
    fun aFirmwareFromBeforeTheListIsOfferedTheNewest() {
        val list = parsed(list(1, release(50), release(48)))
        assertEquals(50, list.offerFor(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.47")).release!!.build)
        assertEquals(50, list.offerFor(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8")).release!!.build)
    }

    @Test
    fun anotherFirmwareIsOfferedItsFirst() {
        val list = parsed(list(1, release(50), release(48)))
        assertEquals(50, list.offerFor(LOOM).release!!.build)
        assertEquals(50, list.offerFor(Fm1Firmware(FirmwareMaker.MVAVE, "M-VAVE", "16", build = 60)).release!!.build)
        assertEquals(ReleaseOffer(), parsed(list(1)).offerFor(LOOM))
        assertEquals("only for newer apps", ReleaseOffer(needsNewerApp = true), parsed(list(1, release(50, 9))).offerFor(LOOM))
    }

    @Test
    fun theReleaseAnFm1RunsIsFoundByItsBuild() {
        val list = parsed(list(1, release(50), release(48)))
        assertEquals("0.48", list.runningOn(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48", 48))!!.version)
        assertNull(list.runningOn(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.49", 49)))
        assertNull(list.runningOn(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.47")))
    }

    // ---- its files

    @Test
    fun anEditionsFilesComeWholeAndChecked() = test {
        val list = parsed(list(1, release(48)))
        for ((edition, name) in listOf(MirrorEdition.STANDARD to "spool-8-0.48", MirrorEdition.SD_CARD to "spool-8-sd-0.48")) {
            site.files["${AT}0.48/$name.fwsc"] = FILE
            site.files["${AT}0.48/$name-res.bin"] = FILE
            val told = ArrayList<Float>()
            val got = feed().fetch(list.releases[0], edition) { told += it }
            assertEquals(FILE.toList(), got.firmware.toList())
            assertEquals(FILE.toList(), got.resources.toList())
            assertEquals(listOf(0.2f, 0.5f, 0.7f, 1f), told)
        }
        assertTrue(site.asked.take(2).none { "-sd-" in it } && site.asked.drop(2).all { "-sd-" in it })
    }

    @Test
    fun aSoundThatReleasesShareComesFromTheirFolder() = test {
        site.put(SignedList.TEXT, SignedList.SIGNATURE)
        val hit = feed(listOf(SignedList.KEY)).ask().list!!.releases[0].card.sounds[0].file
        assertEquals("sounds/orch-hit-00000000000062ac.wav", hit.path)
        site.files[AT + hit.path] = FILE
        val shared = hit.copy(size = FILE.size.toLong(), sha256 = sha256Hex(FILE))
        assertEquals(FILE.toList(), feed().fetch(shared).toList())
        for (path in listOf("../sounds/hit.wav", "sounds/orch hit.wav", "sounds//hit.wav")) {
            assertFailsWith<FetchException>(path) { feed().fetch(shared.copy(path = path)) }
        }
        assertEquals("nor asked for", AT + hit.path, site.asked.last())
    }

    @Test
    fun aFileThatIsntTheListsNeverComesOut() = test {
        val firmware = parsed(list(1, release(48))).releases[0].standard.firmware
        suspend fun refused(bytes: ByteArray?): String {
            if (bytes == null) site.files.clear() else site.files[AT + firmware.path] = bytes
            return assertFailsWith<FetchException> { feed().fetch(firmware) }.message!!
        }
        val other = "The download isn't the file it should be. Try again in a few minutes."
        assertEquals("another sum", other, refused(FILE.copyOf().also { it[4] = 9 }))
        assertEquals("more", other, refused(FILE + 0))
        assertEquals("cut off", "The download broke off. Try again.", refused(FILE.copyOf(4)))
        assertEquals("gone", "The site doesn't have this file (404).", refused(null))
        site.asked.clear()
        assertFailsWith<FetchException> { feed().fetch(firmware.copy(path = "https://example.com/a")) }
        assertTrue("nothing is asked of another site", site.asked.isEmpty())
    }

    private fun parsed(text: String): ReleaseList = JSON.decodeFromString(text)

    private companion object {
        const val AT = "https://site.test/releases/"
        val LOOM = Fm1Firmware(FirmwareMaker.FM1_BASE, "LOOM-8", "0.47")
        val FILE = byteArrayOf(1, 2, 3, 4, 5)
        val JSON = Json { encodeDefaults = true }

        fun release(build: Int, interfaceNumber: Int = AppInterface.NEWEST): Release {
            fun file(path: String) = HostedFile(path, FILE.size.toLong(), sha256Hex(FILE))
            fun edition(name: String) = EditionFiles(file("$name.fwsc"), file("$name-res.bin"), file("$name-pages.wasm"))
            val version = "0.$build"
            return Release(
                version, build, interfaceNumber, "2027-01-31", listOf("New."),
                edition("$version/spool-8-$version"), edition("$version/spool-8-sd-$version"),
            )
        }

        fun list(serial: Int, vararg releases: Release): String =
            JSON.encodeToString(ReleaseList(ReleaseList.FORMAT, serial, releases.toList()))
    }
}

/** A site whose files are [files], by their whole address. They come in pieces of two bytes and the rest. */
private class FakeSite : Fetcher {
    val files = mutableMapOf<String, ByteArray>()
    val asked = mutableListOf<String>()
    var isOffline = false

    fun put(list: String, signature: String? = null) {
        files["https://site.test/releases/releases.json"] = list.encodeToByteArray()
        files.remove("https://site.test/releases/releases.sig")
        if (signature != null) files["https://site.test/releases/releases.sig"] = signature.encodeToByteArray()
    }

    override suspend fun get(url: String, onPart: (Long) -> Unit): ByteArray {
        asked += url
        if (isOffline) throw FetchException(null, "The site can't be reached.")
        val file = files[url] ?: throw FetchException(404, "The site doesn't have this file (404).")
        onPart(minOf(2, file.size).toLong())
        if (file.size > 2) onPart(file.size.toLong())
        return file
    }
}

private class FakeFiles : FileStore {
    val all = mutableMapOf<String, ByteArray>()
    var isBroken = false
    override suspend fun names() = all.keys.toList()
    override suspend fun read(name: String): ByteArray? = if (isBroken) error("the disk") else all[name]
    override suspend fun write(name: String, bytes: ByteArray) {
        if (isBroken) error("the disk")
        all[name] = bytes
    }

    override suspend fun remove(name: String) {
        all.remove(name)
    }
}
