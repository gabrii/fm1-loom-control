package com.gabrii.spool8.mirror

import com.gabrii.spool8.FakeUsb
import com.gabrii.spool8.OLD_CAPS
import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.asyncTest
import com.gabrii.spool8.lcpFrame
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.net.FetchException
import com.gabrii.spool8.net.Fetcher
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.EditionFiles
import com.gabrii.spool8.update.HostedFile
import com.gabrii.spool8.update.Release
import com.gabrii.spool8.update.ReleaseFeed
import com.gabrii.spool8.update.ReleaseList
import kotlin.test.Test
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json

/** An FM-1 with a later release than the app's, linked to the app's session: what it says it runs brings its pages from the site. */
class SessionMirrorTest {
    @Test
    fun aLaterReleasesPagesAreFetchedAndDraw() = asyncTest {
        val core = releaseCore(MirrorEdition.STANDARD)
        val its = HostedFile("0.99/pages.wasm", core.size.toLong(), sha256Hex(core))
        val files = EditionFiles(its.copy(path = "0.99/a"), its.copy(path = "0.99/b"), its)
        val list = ReleaseList(ReleaseList.FORMAT, 1, listOf(Release("0.99", 99, 1, "2027-01-31", emptyList(), files, files)))
        var isOnline = false
        val fetcher = Fetcher { url, _ ->
            when {
                !isOnline -> throw FetchException(null, "The site can't be reached.")
                url.endsWith("releases.json") -> Json.encodeToString(list).encodeToByteArray()
                url.endsWith(its.path) -> core
                else -> throw FetchException(404, url)
            }
        }
        val disk = MemoryStore()
        val id = idOf(MirrorEdition.STANDARD)
        val answers = ArrayDeque<ByteArray>()
        val r = SessionRig()
        r.usb.onSent = { _, m ->
            val cmd = if (m.size > 6 && m[0] == 0xF0.toByte()) m[5].toInt() else -1
            val args = if (cmd < 0) emptyList() else m.slice(6 until m.size - 1).map { it.toInt() }
            when {
                cmd == LcpConstants.CMD_HELLO -> {
                    val caps = OLD_CAPS or LcpConstants.CAP_VERSION or LcpConstants.CAP_MIRROR
                    answers += lcpFrame(LcpConstants.MSG_HELLO_REPLY, args[0], 1, 0, 99, caps and 0x7F, caps ushr 7, 8, 32, 36, 1, 0, 1)
                }
                cmd == LcpConstants.CMD_VERSION ->
                    answers += lcpFrame(LcpConstants.MSG_VERSION, args[0], 99, 0, 1, 0, 7, 83, 80, 79, 79, 76, 45, 56, 4, 48, 46, 57, 57)
                cmd == LcpConstants.CMD_WATCH && args.size == 2 -> if (args[1] != 0) {
                    answers += lcpFrame(LcpConstants.MSG_MIRROR_INFO, id and 0x7F, id shr 7, 96, 1, 2, 3, 0, 0)
                }
                cmd == LcpConstants.CMD_WATCH -> for (run in 2 until args.size - 2 step 3) repeat(args[run]) {
                    val chunk = args[run + 1] + (args[run + 2] shl 7) + it
                    answers += lcpFrame(LcpConstants.MSG_CHUNK, chunk and 0x7F, chunk shr 7, 0)
                }
            }
        }
        suspend fun until(status: MirrorStatus) = withTimeout(30_000) {
            while (r.session.mirrorStatus.value != status) {
                r.loop.run(16)
                while (answers.isNotEmpty()) r.usb.says(FakeUsb.FM1, 0, answers.removeFirst())
                delay(1)
            }
        }
        r.start()
        r.session.setReleases(ReleaseFeed(fetcher, disk, "https://site.test/", emptyList()), disk)
        r.session.setUiVisible(true)
        r.session.setMirrorShown(true)
        r.usb.plug(FakeUsb.FM1)
        until(MirrorStatus.RUNNING) // (without a network it's the app's own, whose values fit here)
        assertEquals(0, disk.files.keys.count { it.startsWith("mirror-core-") })

        isOnline = true
        r.session.setMirrorShown(false)
        r.loop.run(16)
        r.session.setMirrorShown(true)
        until(MirrorStatus.RUNNING)
        withTimeout(30_000) {
            while (disk.files.keys.none { it.startsWith("mirror-core-") }) {
                r.loop.run(16)
                while (answers.isNotEmpty()) r.usb.says(FakeUsb.FM1, 0, answers.removeFirst())
                delay(1)
            }
        }
        until(MirrorStatus.RUNNING)
    }
}
