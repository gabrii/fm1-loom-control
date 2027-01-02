package com.gabrii.spool8.update.install

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.protocol.MidiStreamParser
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

/**
 * The FM-1's own updater and update loader (felucca-bsp's C, on a pipe: tests/install/updater_pipe.c and
 * base/bsp/tests/ldr_pipe.c) take an install from this app and one from the site's JavaScript, and both must send the FM-1 the
 * same messages in the same order.
 */
class RealUpdateTest {
    private val root = File("../..").canonicalFile
    private val dir = File(System.getProperty("java.io.tmpdir"), "spool8-install-${ProcessHandle.current().pid()}").apply { mkdirs() }

    private fun has(program: String) = System.getenv("PATH").orEmpty().split(':').any { File(it, program).canExecute() }

    private fun run(vararg command: String): List<String> {
        val p = program(command.toList()).start()
        val said = p.inputStream.bufferedReader().readLines()
        assertEquals(0, p.waitFor(), command.take(4).joinToString(" "))
        return said
    }

    private fun cc(name: String, source: String, vararg flags: String): String {
        val out = File(dir, name)
        val common = arrayOf("-std=c11", "-D_DEFAULT_SOURCE", "-D_DARWIN_C_SOURCE", "-O1", "-w", "-I$root/base/bsp/chip")
        run("cc", *common, *flags, "-o", out.path, source)
        return out.path
    }

    /** Left out on a computer without them, but never in silence where every change is checked. */
    private fun needs(vararg programs: String) {
        val missing = programs.filterNot(::has) + listOfNotNull("the submodule base".takeIf { !File(root, "base/bsp/chip/ota.c").exists() })
        if (System.getenv("CI") != null) assertEquals(emptyList(), missing, "missing here")
        assumeTrue("needs $missing", missing.isEmpty())
    }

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

    /** The last net: a fast loader says how many sectors it goes over, and the first time that isn't the package's it's left. */
    @Test
    fun anotherEditionsLoaderIsStoppedAsItComparesAndTheRightPackageStillFinishes() {
        needs("cc")
        val standard = Edition("FM-1_10004800", 0x97000, isFast = true)
        val card = Edition("FM-1_16004800", 0xAD000, isFast = true)
        val flash = standard.waiting("stopped")
        val before = flash.readBytes()
        val waits = listOf(standard.loader, "run", flash.path)
        // (the firmware took the card's loader, and after the restart there is the standard one's)
        val stopped = give(card.file, listOf(listOf(standard.firmware, flash.path), waits)).exceptionOrNull() as InstallException
        assertEquals(InstallProblem.OTHER_CUT_OFF, stopped.problem)
        assertEquals(MirrorEdition.STANDARD, stopped.edition)
        val now = flash.readBytes()
        val written = (0x4000 until 0xE0000 step 0x1000).filter { at -> (at until at + 0x1000).any { now[it] != before[it] } }
        assertTrue(written.size <= 8 && written.all { it < 0x14000 }, "only the first few: $written")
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
            val (said, asked) = site.get(120, TimeUnit.SECONDS).partition { it.startsWith("say ") }
            val (all, told) = app.get(120, TimeUnit.SECONDS)
            // (a waiting loader is first asked where it ends, which the site leaves out)
            val first = if (case.isWaiting) 1 + 11 * 5 else 0
            assertTrue(all.take(first).none { it.length > 2 * 1_300 }, case.name)
            val sent = if (case.isWaiting) all.take(1) + all.takeLast(asked.size - 1) else all
            assertTrue(all.size <= asked.size + first, "${case.name}: ${all.size} and ${asked.size}")
            assertEquals(asked.size, sent.size, case.name)
            asked.zip(sent).forEachIndexed { i, (theirs, ours) -> assertEquals(theirs, ours, "${case.name}: message $i") }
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

    @AfterTest
    fun clean() {
        dir.deleteRecursively()
    }

    private fun <T> inBackground(work: () -> T): CompletableFuture<T> = CompletableFuture<T>().also { done ->
        thread(isDaemon = true) { runCatching(work).fold(done::complete, done::completeExceptionally) }
    }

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

/** (A classic install answers the loader's first read after 2 s: its three tries have to last, as the FM-1's of 5 s do.) */
private fun program(command: List<String>) = ProcessBuilder(command).directory(File("../..").canonicalFile)
    .redirectError(ProcessBuilder.Redirect.INHERIT).apply { environment()["LDR_PIPE_TRY_MS"] = "3000" }

/** An FM-1 that is another program after each restart, on its pipes. */
private class PipeFm1(lives: List<List<String>>, private val cable: (ByteArray) -> Boolean = { true }) : Fm1Line {
    private val left = ArrayDeque(lives)
    private val heard = LinkedBlockingQueue<ByteArray>()
    private val starts = LinkedBlockingQueue<Unit>()

    @Volatile private var life: Process? = null
    val sent = mutableListOf<String>()

    init {
        begin()
        starts.take()
    }

    private fun begin() {
        val now = program(left.removeFirstOrNull() ?: return).start()
        life = now
        starts.put(Unit)
        thread(isDaemon = true) {
            val parser = MidiStreamParser()
            val piece = ByteArray(1_024)
            while (true) {
                val n = now.inputStream.read(piece)
                if (n < 0) break
                parser.feed(piece, 0, n) { heard.put(it) }
            }
            life = null
            Thread.sleep(300)
            begin()
        }
    }

    fun close() {
        left.clear()
        life?.destroy()
    }

    override val transport get() = if (life == null) ActiveFm1Transport.NONE else ActiveFm1Transport.USB
    override fun nowMs(): Long = System.nanoTime() / 1_000_000

    override fun send(message: ByteArray) {
        val to = life?.outputStream ?: throw LineLostException()
        sent.add(message.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') })
        if (!cable(message)) return
        to.write(message)
        to.flush()
    }

    override suspend fun next(timeoutMs: Long): ByteArray? {
        val end = nowMs() + timeoutMs
        while (true) {
            heard.poll(minOf(20, maxOf(0, end - nowMs())), TimeUnit.MILLISECONDS)?.let { return it }
            if (life == null) throw LineLostException()
            if (nowMs() >= end) return null
        }
    }

    override fun forget() = heard.clear()

    /** (The classic install's 10 ms before each answer, a few thousand of them, left out.) */
    override suspend fun pause(ms: Long) {
        if (ms > 10) Thread.sleep(ms)
    }

    override suspend fun awaitRestart(timeoutMs: Long): Boolean {
        starts.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: return false
        heard.clear()
        return true
    }
}
