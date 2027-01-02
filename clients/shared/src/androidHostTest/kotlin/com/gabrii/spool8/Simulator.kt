package com.gabrii.spool8

import java.io.File
import org.junit.Assume.assumeTrue

/** The firmware itself on this computer, asked a line at a time. Tests that need it are skipped where it isn't built. */
internal class Simulator(program: File, vararg env: Pair<String, String>) : AutoCloseable {
    private val folder = kotlin.io.path.createTempDirectory("simulator").toFile()
    private val process = ProcessBuilder(program.absolutePath, *(if (env.isEmpty()) emptyArray() else arrayOf("--serve")))
        .directory(folder).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).apply { environment() += env }.start()
    private val out = process.outputStream.bufferedWriter()
    private val lines = process.inputStream.bufferedReader()

    fun say(line: String) {
        out.write(line + "\n")
        out.flush()
    }

    fun line(): String = checkNotNull(lines.readLine()) { "the simulator stopped" }

    fun ask(line: String): String {
        say(line)
        return line()
    }

    override fun close() {
        process.destroy()
        folder.deleteRecursively()
    }

    companion object {
        /** The file that the environment's [name] says, or the test is skipped. */
        fun file(name: String): File {
            val path = System.getenv(name)
            assumeTrue("$name isn't set", path != null)
            return File(path!!)
        }
    }
}
