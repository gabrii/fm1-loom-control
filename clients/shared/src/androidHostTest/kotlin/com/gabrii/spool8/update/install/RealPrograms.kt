package com.gabrii.spool8.update.install

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.protocol.MidiStreamParser
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import org.junit.Assume.assumeTrue

/** What a test needs to run the FM-1's own programs on this computer. */
abstract class RealPrograms {
    protected val root = File("../..").canonicalFile
    protected val dir = File(System.getProperty("java.io.tmpdir"), "spool8-install-${ProcessHandle.current().pid()}").apply { mkdirs() }

    protected fun has(program: String) = System.getenv("PATH").orEmpty().split(':').any { File(it, program).canExecute() }

    protected fun run(vararg command: String): List<String> {
        val p = program(command.toList()).start()
        val said = p.inputStream.bufferedReader().readLines()
        assertEquals(0, p.waitFor(), command.take(4).joinToString(" "))
        return said
    }

    protected fun cc(name: String, source: String, vararg flags: String): String {
        val out = File(dir, name)
        val common = arrayOf("-std=c11", "-D_DEFAULT_SOURCE", "-D_DARWIN_C_SOURCE", "-O1", "-w", "-I$root/base/bsp/chip")
        run("cc", *common, "-include", "tests/install/one_by_one.h", *flags, "-o", out.path, source)
        return out.path
    }

    /** Left out on a computer without them, but never in silence where every change is checked. */
    protected fun needs(vararg programs: String) {
        val missing = programs.filterNot(::has) + listOfNotNull("the submodule base".takeIf { !File(root, "base/bsp/chip/ota.c").exists() })
        if (System.getenv("CI") != null) assertEquals(emptyList(), missing, "missing here")
        assumeTrue("needs $missing", missing.isEmpty())
    }

    /** M-Flasher's helper, from the source of m-bootloader in [home] and tests/install/helper_pipe.rs. */
    protected fun helperIn(home: String): String {
        val at = File(dir, "helper_pipe").apply { mkdirs() }
        File(root, "tests/install/helper_pipe.rs").copyTo(File(at, "helper_pipe.rs"), overwrite = true)
        for (part in listOf("formats.rs", "midi_update.rs", "midi_update/protocol.rs")) {
            File(home, "rust/src/$part").copyTo(File(at, part), overwrite = true)
        }
        val out = File(dir, "helper")
        run("rustc", "--edition", "2024", "-O", "-A", "warnings", "$at/helper_pipe.rs", "-o", out.path)
        return out.path
    }

    @AfterTest
    fun clean() {
        dir.deleteRecursively()
    }

    protected fun <T> inBackground(work: () -> T): CompletableFuture<T> = CompletableFuture<T>().also { done ->
        thread(isDaemon = true) { runCatching(work).fold(done::complete, done::completeExceptionally) }
    }
}

/** (A classic install answers the loader's first read after 2 s: its three tries have to last, as the FM-1's of 5 s do.) */
internal fun program(command: List<String>) = ProcessBuilder(command).directory(File("../..").canonicalFile)
    .redirectError(ProcessBuilder.Redirect.INHERIT).apply { environment()["LDR_PIPE_TRY_MS"] = "3000" }

/** An FM-1 that is another program after each restart, on its pipes. */
internal class PipeFm1(lives: List<List<String>>, private val cable: (ByteArray) -> Boolean = { true }) : Fm1Line {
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
