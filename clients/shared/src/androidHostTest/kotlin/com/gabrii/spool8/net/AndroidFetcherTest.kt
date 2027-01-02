package com.gabrii.spool8.net

import com.gabrii.spool8.asyncTest
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.Test

/** (on this computer's Java, whose HTTP has the same face as Android's and another inside) */
class AndroidFetcherTest {
    @Test
    fun aServerOnThisComputer() = asyncTest {
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) { runCatching { while (true) server.accept().let { thread(isDaemon = true) { serve(it) } } } }
            checkRealFetcher("http://127.0.0.1:${server.localPort}", ::AndroidFetcher)
        }
    }

    private fun serve(socket: Socket) = runCatching {
        socket.use {
            val lines = it.getInputStream().bufferedReader().let { from -> generateSequence { from.readLine()?.takeIf(String::isNotEmpty) }.toList() }
            val answer = answerTo(lines.joinToString("\n"))
            it.getOutputStream().run { write(answer.bytes); flush() }
            if (answer.waits) it.getInputStream().read()
        }
    }
}
