package com.gabrii.spool8.net

import com.gabrii.spool8.asyncTest
import kotlin.concurrent.AtomicInt
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar

@OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)
class IosFetcherTest {
    @Test
    fun aServerOnThisComputer() = asyncTest {
        val (server, port) = listening()
        val isDone = AtomicInt(0)
        val worker = Worker.start()
        worker.executeAfter(0L) {
            while (isDone.value == 0) {
                val line = accept(server, null, null)
                if (line >= 0) Worker.start().run { executeAfter(0L) { serve(line) }; requestTermination() }
            }
        }
        try {
            checkRealFetcher("http://127.0.0.1:$port", ::IosFetcher)
        } finally {
            isDone.value = 1
            close(server)
            worker.requestTermination()
        }
    }

    private fun listening(): Pair<Int, Int> = memScoped {
        val server = socket(AF_INET, SOCK_STREAM, 0)
        val at = alloc<sockaddr_in>()
        at.sin_family = AF_INET.convert()
        at.sin_addr.s_addr = 0x0100007Fu                     // (127.0.0.1, its bytes in the network's order)
        at.sin_port = 0u
        check(bind(server, at.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0 && listen(server, 50) == 0)
        val size = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
        getsockname(server, at.ptr.reinterpret(), size.ptr)
        val port = at.sin_port.toInt()
        server to ((port and 0xFF shl 8) or (port shr 8))
    }

    private fun serve(line: Int) {
        memScoped {
            val on = alloc<kotlinx.cinterop.IntVar>().apply { value = 1 }
            setsockopt(line, SOL_SOCKET, SO_NOSIGPIPE, on.ptr, 4u)
        }
        val piece = ByteArray(4096)
        fun more() = piece.usePinned { recv(line, it.addressOf(0), piece.size.convert(), 0) }.toInt()
        var request = ""
        while (!request.endsWith("\r\n\r\n")) request += piece.decodeToString(0, more().also { if (it <= 0) return Unit.also { close(line) } })
        val answer = answerTo(request.replace("\r\n", "\n"))
        var sent = 0
        answer.bytes.usePinned {
            while (sent < answer.bytes.size) sent += send(line, it.addressOf(sent), (answer.bytes.size - sent).convert(), 0).toInt().also { n -> if (n <= 0) sent = answer.bytes.size }
        }
        if (answer.waits) more()
        close(line)
    }
}
