package com.gabrii.spool8.update.install

import com.gabrii.spool8.link.u32
import com.gabrii.spool8.mirror.MirrorEdition
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The FM-1's own updater and update loader (felucca-bsp's C, on a pipe: tests/install/updater_pipe.c and
 * base/bsp/tests/ldr_pipe.c) take an install from this app and one from the site's JavaScript, and both must send the FM-1 the
 * same messages in the same order.
 */
class RealUpdateTest : RealPrograms() {
    /** ldr_pipe.c as another edition's loader: what it lets the loader write ends at the standard one's. */
    private fun loaderEndingAt(appEnd: Int, isFast: Boolean): String {
        val name = "loader-${appEnd.toString(16)}-$isFast"
        val source = File(root, "base/bsp/tests/ldr_pipe.c").readText()
        assertEquals(3, source.split("0x97000u").size, "ldr_pipe.c has changed")
        val ours = source.replace("0x97000u", "FL_APP_END").replace("#include \"../", "#include \"$root/base/bsp/")
        val file = File(dir, "$name.c").apply { writeText(ours) }
        val fast = if (isFast) arrayOf("-DLDR_FAST_CHUNK=4096u", "-DOTA_FRAME_MAX=4200u") else emptyArray()
        return cc(name, file.path, "-DFL_APP_END=${appEnd}u", "-DLDR_SLOT_SWITCH=1", *fast)
    }

    private fun partOf(image: ByteArray, n: Int) = TestPackage.ciphered(image.copyOfRange(0x40 + n * 0x50, 0x90 + n * 0x50)).let { e ->
        image.copyOfRange(e.u32(8).toInt(), (e.u32(8) + e.u32(12)).toInt())
    }

    /** One edition: its loader's program, its firmware on a pipe, and its package. */
    private inner class Edition(val identity: String, val appEnd: Int, isFast: Boolean) {
        val loader = loaderEndingAt(appEnd, isFast)
        val firmware = cc("runs-$appEnd", "tests/install/updater_pipe.c", "-DFELUCCA_ID=\"$identity\"", "-DRES_BASE=0xD0000u", "-DRES_SIZE=0xB000u")
        private val made = File(dir, "made-$appEnd-$isFast").also { run(loader, "init", it.path, "$it-image") }
        val file = TestPackage(identity, flash = partOf(File("$made-image").readBytes(), 0)).also { assertEquals(appEnd, it.flash.size) }

        /** The flash of an FM-1 whose loader waits. */
        fun waiting(name: String) = made.copyTo(File(dir, name), overwrite = true)

        fun isIn(flash: File) = flash.readBytes().let { now -> (0x4000 until appEnd).all { now[it] == file.flash[it] } }
    }

    private fun give(file: TestPackage, lives: List<List<String>>, cable: (ByteArray) -> Boolean = { true }): Result<Installed> {
        val fm1 = PipeFm1(lives, cable)
        return runCatching { runBlocking { Installer(FirmwarePackage.of(file.file), canSendLong = true).run(fm1) } }.also { fm1.close() }
    }

    @Test
    fun aWaitingLoaderIsWrittenOnlyByAPackageThatEndsWhereItDoes() {
        needs("cc")
        val all = listOf(true, false).flatMap { isFast ->
            // (also an older LOOM-8's end, which M-VAVE's V15 has too, and V16's)
            val others = listOf(0x93000, 0xA9000).map { end -> inBackground { checkEnd(end, isFast) } }
            val standard = Edition("FM-1_10004800", 0x97000, isFast)
            val card = Edition("FM-1_16004800", 0xAD000, isFast)
            others + listOf(standard to card, card to standard).map { (its, other) -> inBackground { checkOnlyItsOwn(its, other, isFast) } }
        }
        for (check in all) check.get(120, TimeUnit.SECONDS)
    }

    private fun checkEnd(end: Int, isFast: Boolean) {
        val loader = loaderEndingAt(end, isFast)
        val flash = File(dir, "waits-$end-$isFast").also { run(loader, "init", it.path, "$it-image") }
        assertEquals(end, endOf(loader, flash))
    }

    private fun checkOnlyItsOwn(its: Edition, other: Edition, isFast: Boolean) {
        val flash = its.waiting("waits-${its.appEnd}-$isFast")
        assertEquals(its.appEnd, endOf(its.loader, flash))
        val before = flash.readBytes()
        val lives = listOf(listOf(its.loader, "run", flash.path), listOf(its.firmware, flash.path))
        val refused = give(other.file, lives).exceptionOrNull() as InstallException
        assertEquals(InstallProblem.OTHER_CUT_OFF, refused.problem)
        assertEquals(editionEndingAt(its.appEnd), refused.edition)
        assertContentEquals(before, flash.readBytes(), "nothing is written")
        assertEquals(its.identity, give(its.file, lives).getOrThrow().identity)
        assertTrue(its.isIn(flash))
    }

    private fun endOf(loader: String, flash: File): Int? {
        val before = flash.readBytes()
        val fm1 = PipeFm1(listOf(listOf(loader, "run", flash.path)))
        val found = runBlocking { findWaitingInstall(fm1) }
        fm1.close()
        assertContentEquals(before, flash.readBytes(), "asking writes nothing")
        return found?.appEnd
    }

    /** The one that was given the loader isn't always the one that answers after the restart. */
    @Test
    fun anotherEditionsLoaderAfterTheRestartGetsNothingAndTheRightPackageStillFinishes() {
        needs("cc")
        val standard = Edition("FM-1_10004800", 0x97000, isFast = true)
        val card = Edition("FM-1_16004800", 0xAD000, isFast = true)
        val flash = standard.waiting("stopped")
        val before = flash.readBytes()
        val waits = listOf(standard.loader, "run", flash.path)
        // (the firmware took the card's loader, and after the restart there is the standard one's)
        val stopped = give(card.file, listOf(listOf(standard.firmware, flash.path), waits)).exceptionOrNull() as InstallException
        assertEquals(InstallProblem.ANOTHER_FM1, stopped.problem)
        // (the firmware's program, which shares the file here, stored the card's loader)
        val now = flash.readBytes()
        assertContentEquals(before.copyOf(0xE0000), now.copyOf(0xE0000), "nothing is written")
        assertEquals(standard.identity, give(standard.file, listOf(waits, listOf(standard.firmware, flash.path))).getOrThrow().identity)
        assertTrue(standard.isIn(flash))
    }

    /** The loader finishes by itself when it hears nothing, and sooner when it's answered again. */
    @Test
    fun theAnswerToTheLastQuestionLost() {
        needs("cc")
        val standard = Edition("FM-1_10004800", 0x97000, isFast = true)
        val flash = standard.waiting("unheard")
        var lost = 0
        val lives = listOf(listOf(standard.loader, "run", flash.path), listOf(standard.firmware, flash.path))
        val result = give(standard.file, lives) { m -> !(FakeFm1.commandOf(m) == 0x30 && m.size in 26..32 && lost++ == 0) }
        assertEquals(standard.identity, result.getOrThrow().identity)
        assertEquals(2, lost)
        assertTrue(standard.isIn(flash))
    }

    @Test
    fun theSiteAndTheAppSendTheSame() {
        needs("cc", "node")
        val region = arrayOf("-DRES_BASE=0xAB000u", "-DRES_SIZE=0xB000u") // (ldr_pipe.c's)
        val old = cc("old", "tests/install/updater_pipe.c", "-DFELUCCA_ID=\"FM-1_10004700\"", *region)
        val new = cc("new", "tests/install/updater_pipe.c", "-DFELUCCA_ID=\"FM-1_10004800\"", *region)
        val open = cc("open", "tests/install/updater_pipe.c", "-DFELUCCA_ID=\"FM-1_8000014\"", "-DOPEN_FIRMWARE", *region)
        val mvaves = cc("mvaves", "tests/install/updater_pipe.c", "-DFELUCCA_ID=\"FM-1_017\"", *region)
        val fast = cc("fast", "base/bsp/tests/ldr_pipe.c", "-DLDR_FAST_CHUNK=4096u", "-DOTA_FRAME_MAX=4200u")
        val classic = cc("classic", "base/bsp/tests/ldr_pipe.c")

        // An FM-1's flash, and a package for it: what ldr_pipe makes, with an update loader in it that the updater takes
        val flash = File(dir, "flash")
        run(fast, "init", flash.path, "$dir/image", "res")
        // (nothing staged to begin with: ldr_pipe's has the loader in already)
        flash.writeBytes(flash.readBytes().also { it.fill(-1, 0xE0000, 0xE5000) })
        val image = File(dir, "image").readBytes()
        fun part(n: Int) = partOf(image, n)
        val resources = part(2).let { it.copyOf(32 + it.u32(4).toInt()) }
        val whole = TestPackage("FM-1_10004800", flash = part(0), resources = resources, resourcesBase = 0xAB000)
        val without = TestPackage("FM-1_10004800", flash = part(0))
        assertEquals(0x93000, whole.flash.size)

        val stock = TestPackage("FM-1_017", flash = part(0))
        class Case(val name: String, val file: TestPackage, val loader: String, val isFast: Boolean, val isWaiting: Boolean = false) {
            val isMvaves = file === stock
        }
        listOf(
            Case("fast", whole, fast, isFast = true),
            Case("the resources after it", without, fast, isFast = true),
            Case("an older loader", whole, classic, isFast = false),
            Case("no long messages", whole, fast, isFast = false),
            Case("a loader left waiting", whole, fast, isFast = true, isWaiting = true),
            Case("the Open firmware", stock, fast, isFast = true),
        ).map { case ->
            fun lives(by: String): List<List<String>> {
                val own = flash.copyTo(File(dir, "${case.name} $by"), overwrite = true).path
                if (case.isWaiting) run(fast, "rearm", own)
                val before = listOf(if (case.isMvaves) open else old, own)
                val after = listOf(if (case.isMvaves) mvaves else new, own, "$dir/res")
                return listOfNotNull(before.takeIf { !case.isWaiting }, listOf(case.loader, "run", own), after)
            }
            File(dir, "res").writeBytes(resources)
            val file = File(dir, "${case.name}.fwsc").apply { writeBytes(case.file.file) }.path
            // (on Linux the site asks for no fast install, and the older loader says nothing to the question)
            val mode = if (case.isFast || case.loader == classic) "fast" else "classic"
            val res = if (case.isMvaves) "-" else "$dir/res"
            val sites = lives("site").map { it.joinToString(",") }.toTypedArray()
            val site = inBackground { run("node", "tests/install/site.mjs", file, res, mode, *sites) }
            val app = inBackground { fromTheApp(case.file, resources.takeIf { !case.isMvaves }, canSendLong = mode == "fast", lives("app")) }
            Triple(case, site, app)
        }.forEach { (case, site, app) ->
            val (said, siteSent) = site.get(120, TimeUnit.SECONDS).partition { it.startsWith("say ") }
            val (appSent, told) = app.get(120, TimeUnit.SECONDS)
            // (how often it's asked who it is or told to begin goes by the clock. And on a busy computer the FM-1 asks again for what
            // took too long, and gets the same answer twice. So what counts is what carries data, each once)
            val (asked, all) = listOf(siteSent, appSent).map { its -> its.filter { it !in words }.distinct() }
            // (a loader is first asked where it ends, by each in its own way and with its own waits, and by the app one that waited
            // whether it's a full backup's helper. So each has a few short ones of its own. The others are the same, in one order)
            val most = if (case.isWaiting) 3 + 11 * 5 else 3 * 5
            for ((by, own) in listOf("site" to asked - all.toSet(), "app" to all - asked.toSet())) {
                assertTrue(own.size <= most && own.none { it.length > 2 * 1_300 }, "${case.name}: ${own.size} only by the $by: " + own.joinToString(" ") { it.take(40) })
            }
            val sent = all.filter(asked.toSet()::contains)
            assertEquals(asked.filter(all.toSet()::contains).joinToString("\n") { it.take(40) }, sent.joinToString("\n") { it.take(40) }, case.name)
            // (an older loader reads it all twice, and then both send it twice)
            val (siteAgain, appAgain) = listOf(siteSent to asked, appSent to all).map { (sent, once) -> sent.count { it !in words } - once.size }
            assertTrue(abs(siteAgain - appAgain) <= most + asked.size / 50, "${case.name}: $siteAgain again by the site, $appAgain by the app")
            assertEquals(case.isFast, sent.any { it.length > 2 * 4_096 }, case.name)
            val saidSteps = steps(said.map { it.split(' ').let { (_, step, percent) -> step to percent.toFloat() } })
            if (!case.isMvaves) assertEquals(saidSteps, told, case.name)
            // and both FM-1s are as they should be: the boot area as it was, the app and the resources the package's
            for (by in listOf("site", "app")) {
                val now = File(dir, "${case.name} $by").readBytes()
                assertContentEquals(flash.readBytes().copyOf(0x4000), now.copyOf(0x4000), case.name)
                assertContentEquals(case.file.flash.drop(0x4000), now.slice(0x4000 until 0x93000), case.name)
                if (!case.isMvaves) assertContentEquals(resources.toList(), now.slice(0xAB000 until 0xAB000 + resources.size), case.name)
            }
        }
    }

    /** Who are you, in both lengths; can you do a fast install; begin. */
    private val words = setOf("f0003245000000407ff7", "f000324508000040007e01f7", "f0003245190000400000203807f7", "f02224357ff7")

    /** What is said of the way: each step with its first and its last percent, in whole ones. */
    private fun steps(said: List<Pair<String, Float>>): Map<String, Pair<Int, Int>> =
        said.groupBy({ it.first }, { it.second.toInt() }).mapValues { (_, percents) -> percents.first() to percents.last() }

    private fun fromTheApp(
        file: TestPackage,
        resources: ByteArray?,
        canSendLong: Boolean,
        lives: List<List<String>>,
    ): Pair<List<String>, Map<String, Pair<Int, Int>>> {
        val said = mutableListOf<Pair<String, Float>>()
        val fm1 = PipeFm1(lives)
        val installer = Installer(FirmwarePackage.of(file.file), resources?.let(FirmwareResources::of), canSendLong = canSendLong) {
            val step = when (it.step) {
                InstallStep.CHECKING -> "check"
                InstallStep.RESTARTING_TO_UPDATE -> "restart"
                InstallStep.WRITING -> "write"
                InstallStep.RESTARTING -> "finish"
                InstallStep.RESOURCES -> return@Installer
            }
            said.add(step to it.progress * 100)
        }
        val installed = runBlocking { installer.run(fm1) }
        fm1.close()
        assertEquals(file.identity, installed.identity)
        assertNull(installed.missing)
        return fm1.sent to steps(said)
    }
}
