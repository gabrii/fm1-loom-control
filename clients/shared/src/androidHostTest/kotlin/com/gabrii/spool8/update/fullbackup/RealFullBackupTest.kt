package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.update.install.InstallException
import com.gabrii.spool8.update.install.PipeFm1
import com.gabrii.spool8.update.install.RealPrograms
import com.gabrii.spool8.update.install.STAGED
import com.gabrii.spool8.update.install.TestPackage
import com.gabrii.spool8.update.install.UPGRADE
import com.gabrii.spool8.update.install.askIdentity
import com.gabrii.spool8.update.install.serve
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

/**
 * A full backup with the FM-1's own updater (felucca-bsp's C, on a pipe: tests/install/updater_pipe.c). With the sources of
 * M-Flasher and m-bootloader at hand (M_FLASHER and M_BOOTLOADER, their folders) also with the real helper, which this app and
 * M-Flasher's own JavaScript read with the same messages.
 */
class RealFullBackupTest : RealPrograms() {
    private fun firmware(identity: String) = cc(
        identity, "tests/install/updater_pipe.c", "-DFELUCCA_ID=\"$identity\"", "-DRES_BASE=0xAB000u", "-DRES_SIZE=0xB000u",
    )

    /** A firmware, nobody's bytes around it, and nothing where an update's loader is stored. */
    private fun flash(name: String) = File(dir, name).apply {
        val firmware = TestFlash.of("x".repeat(9_000))
        val flash = TestPackage.noise(FLASH_SIZE, 5)
        firmware.copyInto(flash, 0x4000, 0x4000, 0x4100 + 9_000)
        writeBytes(flash.also { it.fill(-1, STORED_AT, STORED_END) })
    }

    private fun ByteArray.withoutStored() = copyOf().also { it.fill(-1, STORED_AT, STORED_END) }

    /** Gives the firmware [helper] as far as message [until], when the power goes. */
    private fun store(firmware: String, flash: File, helper: HelperPackage, until: Int = Int.MAX_VALUE): Boolean {
        var n = 0
        val fm1 = PipeFm1(listOf(listOf(firmware, flash.path)))
        return try {
            runBlocking {
                assertNotNull(fm1.askIdentity(tries = 2))
                fm1.send(UPGRADE)
                fm1.serve(helper.image, STAGED, 15_000, { why, detail -> throw InstallException(why, detail) }) {
                    if (++n == until) throw InterruptedException()
                }
                // (it ends by itself, and there is nothing after it)
                fm1.awaitRestart(2_000)
            }
            true
        } catch (_: InterruptedException) {
            false
        } finally {
            fm1.close()
        }
    }

    @Test
    fun theFirmwaresUpdaterStoresTheHelperAndNothingElse() {
        needs("cc")
        for ((identity, helper) in listOf("FM-1_10004800" to HelperPackage.LISTED, "FM-1_016" to HelperPackage.PLAIN)) {
            val firmware = firmware(identity)
            val flash = flash("stores-$helper")
            val before = flash.readBytes()
            assertTrue(store(firmware, flash, helper))
            val stored = flash.readBytes()
            assertContentEquals(before, stored.withoutStored(), "$helper: nothing else is written")
            assertTrue((STORED_AT until STORED_END).count { stored[it] != (-1).toByte() } > 7_000, "$helper")

            // and when the power goes half way, the firmware starts: without its head a stored loader is none
            for (until in 1..19 step 3) {
                flash.writeBytes(before)
                assertTrue(!store(firmware, flash, helper, until))
                val left = flash.readBytes()
                assertContentEquals(before, left.withoutStored(), "$helper until $until")
                assertTrue((STORED_AT until STORED_AT + 32).all { left[it] == (-1).toByte() }, "$helper until $until")
                val fm1 = PipeFm1(listOf(listOf(firmware, flash.path)))
                assertEquals(identity, runBlocking { fm1.askIdentity(tries = 2) }?.text)
                fm1.close()
            }
            // (and what is left of it is in nothing's way)
            assertTrue(store(firmware, flash, helper))
            assertContentEquals(stored, flash.readBytes(), "$helper")
        }
    }

    /** It calls itself the same. */
    @Test
    fun anUpdateLoaderIsNotTakenForTheHelper() {
        needs("cc")
        val loader = cc("loader", "base/bsp/tests/ldr_pipe.c", "-DLDR_FAST_CHUNK=4096u", "-DOTA_FRAME_MAX=4200u")
        val flash = File(dir, "waits")
        run(loader, "init", flash.path, "$dir/image")
        val before = flash.readBytes()
        val fm1 = PipeFm1(listOf(listOf(loader, "run", flash.path)))
        runBlocking {
            assertEquals(HELPER_IDENTITY, fm1.askIdentity(tries = 2)?.text)
            assertNull(fm1.askHelper())
            val why = runCatching { FullBackup().run(fm1) }.exceptionOrNull()
            assertEquals(FullBackupProblem.UPDATE_MODE, (why as? FullBackupException)?.problem, "$why")
        }
        fm1.close()
        assertContentEquals(before, flash.readBytes())
    }

    /** The sources of M-Flasher and of m-bootloader. */
    private fun sources(): Pair<String, String> {
        val (mFlasher, mBootloader) = listOf("M_FLASHER", "M_BOOTLOADER").map { System.getenv(it).orEmpty() }
        assumeTrue("needs the sources of M-Flasher and m-bootloader", mFlasher.isNotEmpty() && mBootloader.isNotEmpty())
        needs("cc", "node", "rustc")
        return mFlasher to mBootloader
    }

    @Test
    fun theRealHelperIsReadWithMFlashersOwnMessages() {
        val (mFlasher, mBootloader) = sources()
        val helper = helperIn(mBootloader)
        for ((identity, file) in listOf("FM-1_10004800" to "stage-fm1-listed.fwsc", "FM-1_016" to "stage-fm1.fwsc")) {
            val firmware = firmware(identity)
            fun lives(flash: File) = listOf(listOf(firmware, flash.path), listOf(helper, flash.path, "2", UNIT), listOf(firmware, flash.path))

            val ours = flash("app-$identity")
            val before = ours.readBytes()
            val fm1 = PipeFm1(lives(ours))
            val copy = runBlocking { FullBackup().run(fm1) }
            fm1.close()
            assertEquals(UNIT, copy.unitId)
            assertContentEquals(before, copy.bytes.withoutStored(), "$identity: all of it")
            assertContentEquals(before, ours.readBytes(), "$identity: and the FM-1 is as it was")

            val theirs = flash("page-$identity")
            val page = run(
                "node", "tests/install/m_flasher.mjs", mFlasher, "$mFlasher/web/assets/$file", "$dir/copy",
                *lives(theirs).map { it.joinToString(",") }.toTypedArray(),
            )
            assertContentEquals(File(dir, "copy").readBytes(), copy.bytes, "$identity: the helper stored the same way too")
            // (who it is, it's asked more or less often)
            fun List<String>.work() = filterNot { it == WHO || it == WHO_IN_FULL }
            // (and before the copy the app alone looks whether there is a firmware: at its first sector, which the copy reads again)
            val sent = fm1.sent.work()
            val alike = page.work().zip(sent).takeWhile { (theirs, ours) -> theirs == ours }.size
            val looks = sent.drop(alike).take(0x1000 / MOST_READ)
            assertTrue(page.work().containsAll(looks), identity)
            assertEquals(page.work().size, sent.size - looks.size, identity)
            val alone = sent.take(alike) + sent.drop(alike + looks.size)
            page.work().zip(alone).forEachIndexed { i, (theirs, ours) -> assertEquals(theirs, ours, "$identity: message $i") }
        }
    }

    /** The same flash with the firmware's start erased, or cut off while that was written, which is done last. */
    @Test
    fun theRealHelperStaysWhereTheFirmwaresStartIsMissing() {
        val firmware = firmware("FM-1_10004800")
        val helper = helperIn(sources().second)
        for (from in listOf(0x4000, 0x4800, 0x4F00)) {
            val flash = flash("half-${from.toString(16)}").apply { writeBytes(readBytes().also { it.fill(-1, from, 0x5000) }) }
            val before = flash.readBytes()
            val fm1 = PipeFm1(listOf(listOf(firmware, flash.path), listOf(helper, flash.path, "2", UNIT), listOf(firmware, flash.path)))
            val why = runBlocking { runCatching { FullBackup().run(fm1) } }.exceptionOrNull() as? FullBackupException
            assertEquals(FullBackupProblem.HALF_WRITTEN, why?.problem, "from ${from.toString(16)}: $why")
            assertEquals(true, why?.isAway)
            assertEquals(HELPER_IDENTITY, runBlocking { fm1.askIdentity(tries = 2) }?.text, "it isn't sent away")
            fm1.close()
            assertContentEquals(before, flash.readBytes().withoutStored(), "nothing is written")
        }
    }

    private companion object {
        const val STORED_AT = 0xE0000
        const val STORED_END = 0xE5000
        const val UNIT = "0102030405060708"
        const val WHO = "f0003245000000407ff7"
        const val WHO_IN_FULL = "f000324508000040007e01f7"
    }
}
