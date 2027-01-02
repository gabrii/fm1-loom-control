package com.gabrii.spool8.update.install

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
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

    @Test
    fun theSiteAndTheAppSendTheSame() {
        assumeTrue("needs cc, node and the submodule base", has("cc") && has("node") && File(root, "base/bsp/chip/ota.c").exists())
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
        fun part(n: Int) = TestPackage.ciphered(image.copyOfRange(0x40 + n * 0x50, 0x90 + n * 0x50)).let { e ->
            image.copyOfRange(e.u32(8).toInt(), (e.u32(8) + e.u32(12)).toInt())
        }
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
            val (sent, told) = app.get(120, TimeUnit.SECONDS)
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
        val installer = Installer(FirmwarePackage.of(file.file), resources?.let(FirmwareResources::of), canSendLong) {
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
private class PipeFm1(lives: List<List<String>>) : Fm1Line {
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
