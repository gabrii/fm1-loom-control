package com.gabrii.spool8.backup

import com.gabrii.spool8.card.CardEntry
import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.pack7
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.samples.BankSample
import com.gabrii.spool8.samples.SampleBank
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.io.encoding.Base64

/** One of the vectors' files. */
internal fun vector(name: String): ByteArray {
    val packed = Base64.decode(BackupVectors.files.getValue(name))
    val out = ArrayList<Byte>()
    var i = 0
    while (i < packed.size) {
        val b = packed[i++]
        if (b != 0.toByte()) out.add(b) else repeat(packed.u8(i++)) { out.add(0) }
    }
    return out.toByteArray()
}

/** Runs [work], which only waits for a [FakeLine]: that never takes real time. */
internal fun <T> now(work: suspend () -> T): T {
    var result: Result<T>? = null
    work.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return checkNotNull(result) { "It waits for something else" }.getOrThrow()
}

/**
 * An FM-1's side of backups and restores, as base/device/backup.c has it (the tests check that it says the same, byte for
 * byte). [image] is what its flash holds.
 */
internal class FakeFm1(var image: ByteArray, private val identity: String = STANDARD) {
    var isPlaying = false

    /** What its question on the screen gets: 0 for SEL, or the code of why not. */
    var answer = 0
    var answersAfterMs = 0L

    /** Its flash has no room for the new one beside the old one. */
    var hasNoRoom = false

    /** What it makes of a restored image as it opens its project. */
    var tidies: (ByteArray) -> ByteArray = { it }

    /** From before 2026-12-12: nothing can be left out of what it takes. */
    var isOld = false

    /** How long each of its messages takes, as with a slow card. */
    var slowMs = 0L

    /** What a backup ends with: 1 for what can't be read. */
    var status = 0

    /** Those of its messages that don't arrive, or arrive twice, and ours that don't, counted from the last request on. */
    var lost = setOf<Int>()
    var doubled = setOf<Int>()
    var unheard = setOf<Int>()

    val said = ArrayList<ByteArray>()
    val heard = ArrayList<ByteArray>()
    val coming = ArrayDeque<Pair<Long, ByteArray>>()
    var asked = 0
    private var now = 0L
    private var freeAt = 0L

    private var work: Iterator<Ask>? = null
    private var waitsFor: Ask? = null
    private var tries = 0
    private var triesAgainAt = NEVER
    private var given: ByteArray? = null

    private class Ask(val address: Long, val size: Int, val tryMs: Long)

    /** When it does something by itself next. */
    val wakesAt: Long get() = triesAgainAt

    fun wake(nowMs: Long) {
        now = nowMs
        triesAgainAt = NEVER
        if (tries < 3) request() else goOn(null)
    }

    fun hear(message: ByteArray, nowMs: Long) {
        now = nowMs
        if (message.contentEquals(WHO)) return sayIdentity(identity.take(identity.indexOf('_') + 4))
        if (message.contentEquals(WHO_WHOLE)) return sayIdentity(identity)
        val frame = Fm1Frame.of(message) ?: return
        if (frame.cmd == 0x41 || frame.cmd == 0x42) {
            said.clear()
            heard.clear()
        }
        heard += message
        if (heard.size - 1 in unheard) return
        when (frame.cmd) {
            0x42 -> sendImage()
            0x41 -> {
                work = restoring(frame.body.u32(0).toInt(), frame.body.u32(4)).iterator()
                goOn(null)
            }
            0x30 -> {
                val ask = waitsFor ?: return
                if (frame.body.u32(1) != ask.address || frame.body.size != 8 + ask.size) return
                goOn(frame.body.copyOfRange(8, frame.body.size))
            }
        }
    }

    private fun say(message: ByteArray) {
        val k = said.size
        said += message
        freeAt = maxOf(now, freeAt) + slowMs
        if (k !in lost) coming += freeAt to message
        if (k in doubled) coming += freeAt to message
    }

    private fun sayIdentity(text: String) {
        val body = text.encodeToByteArray().copyOf(27)
        le32(0x1460B3).copyInto(body, 24, 0, 3) // (the flash's own number)
        coming += now to Fm1Frame(0x11, body).toSysEx()
    }

    private fun sendImage() {
        for (at in image.indices step 128) {
            say(Fm1Frame(0x42, le32(at.toLong()) + image.copyOfRange(at, minOf(at + 128, image.size))).toSysEx())
        }
        say(Fm1Frame(0x43, le32(image.size.toLong()) + le32(crc32(image)) + byteArrayOf(status.toByte(), 0)).toSysEx())
    }

    private fun goOn(data: ByteArray?) {
        given = data
        triesAgainAt = NEVER
        tries = 0
        val w = work ?: return
        waitsFor = if (w.hasNext()) w.next() else null
        if (waitsFor != null) request() else work = null
    }

    private fun request() {
        val ask = waitsFor ?: return
        tries++
        say(Fm1Frame(0x30, byteArrayOf(0) + le32(ask.address) + le32(ask.size.toLong()).copyOf(3)).toSysEx())
        triesAgainAt = maxOf(now, freeAt) + ask.tryMs
    }

    private fun restoring(size: Int, sum: Long): Sequence<Ask> = sequence {
        var tryMs = 300L // (its head at once, or nobody is there)
        suspend fun SequenceScope<Ask>.fail(code: Int) = yield(Ask(0xCF000000L or code.toLong(), 8, tryMs))
        suspend fun SequenceScope<Ask>.fetch(at: Int, n: Int): ByteArray? {
            yield(Ask(at.toLong(), n, tryMs))
            return given
        }

        /** The parts from [at] on, null for one left out; or the code of what went wrong. */
        suspend fun SequenceScope<Ask>.parts(count: Int, got: (ByteArray) -> Unit): Any {
            var at = 16
            return List(count) {
                val record = fetch(at, 8) ?: return 2
                got(record)
                at += 8
                val n = record.u16(2)
                if (n == 0xFFFF) {
                    if (isOld) return 4
                    return@List null
                }
                var part = ByteArray(0)
                while (part.size < n) part += fetch(at + part.size, minOf(512, n - part.size)) ?: return 2
                got(part)
                at += n
                if (crc32(part) != record.u32(4)) return 5
                part
            }
        }

        if (isPlaying) return@sequence fail(10)
        var whole = fetch(0, 16) ?: return@sequence fail(2)
        if (whole.u32(12) != crc32(whole, 0, 12)) return@sequence fail(3)
        tryMs = 5_000
        val count = whole.u16(6)
        val staged = parts(count) { whole += it }
        if (staged is Int) return@sequence fail(staged)
        whole += fetch(whole.size, 4) ?: return@sequence fail(2)
        if (whole.size != size || crc32(whole) != sum) return@sequence fail(6)
        yield(Ask(0xC1000000L, 8, tryMs))
        asked++
        freeAt = maxOf(now, freeAt) + answersAfterMs
        if (answer != 0) return@sequence fail(answer)
        val new = if (hasNoRoom) parts(count) {} else staged
        if (new is Int) {
            image = ByteArray(0) // (a part of it)
            return@sequence fail(new)
        }
        val old = Loom8File.of(image).parts
        val kept = (new as List<*>) + List(24 - count) { ByteArray(0) }
        image = Loom8File.imageOf(kept.mapIndexed { i, part -> part as ByteArray? ?: old[i].data.takeIf { !old[i].isLeftOut } })
            .let(tidies)
        yield(Ask(0xC0000000L, 8, tryMs))
    }

    companion object {
        const val STANDARD = "FM-1_10004300"
        const val SD_CARD = "FM-1_16004300"
        const val NEVER = Long.MAX_VALUE

        private val WHO = byteArrayOf(0xF0.toByte(), 0, 0x32, 0x45, 0, 0, 0, 0x40, 0x7F, 0xF7.toByte())
        private val WHO_WHOLE =
            byteArrayOf(0xF0.toByte()) + pack7(byteArrayOf(0, 0x59, 0x11, 1, 0, 0, 1, 1.inv().toByte())) + 0xF7.toByte()
    }
}

/** A line to [fm1]. Its time goes on only while something waits. */
internal class FakeLine(
    private val fm1: FakeFm1,
    override val transport: ActiveFm1Transport = ActiveFm1Transport.USB,
) : Fm1Line {
    /** The cable comes out once this many of the FM-1's messages have come. */
    var outAfter = Int.MAX_VALUE
    var heard = 0
        private set
    private var now = 1_000L

    override fun nowMs() = now

    override fun send(message: ByteArray) {
        check()
        fm1.hear(message, now)
    }

    override suspend fun next(timeoutMs: Long): ByteArray? {
        val end = now + timeoutMs
        while (true) {
            check()
            val first = fm1.coming.firstOrNull()
            val at = minOf(first?.first ?: FakeFm1.NEVER, fm1.wakesAt)
            if (at > end) {
                now = end
                return null
            }
            now = maxOf(now, at)
            if (first != null && first.first <= at) {
                fm1.coming.removeFirst()
                heard++
                return first.second
            }
            fm1.wake(now)
        }
    }

    override fun forget() = fm1.coming.clear()

    override suspend fun pause(ms: Long) {
        now += ms
    }

    override suspend fun awaitRestart(timeoutMs: Long): Boolean = error("It doesn't restart")

    /** What is in the middle of the samples or the card breaks off too. */
    fun check() {
        if (heard >= outAfter) throw LineLostException()
    }
}

/** The bank of an FM-1, [image] as it is in a backup. */
internal class FakeBank(var image: ByteArray = ByteArray(0)) : SampleBank {
    var breaksWith: Exception? = null
    var namesAsked = 0

    override suspend fun read(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray {
        breaksWith?.let { throw it }
        onProgress(0.5f)
        onProgress(1f)
        return image
    }

    override suspend fun write(line: Fm1Line, image: ByteArray, onProgress: (Float) -> Unit) {
        breaksWith?.let { throw it }
        onProgress(1f)
        this.image = image
    }

    override suspend fun names(line: Fm1Line): List<BankSample> {
        namesAsked++
        return namesIn(image)
    }

    override fun namesIn(image: ByteArray): List<BankSample> {
        check(image.size >= 2048 && image.size.toLong() == 2048 + image.u32(8) && image.u32(12) == crc32(image, 2048))
        var place = 0
        return (0 until image.u8(6)).map { 64 + 40 * it }.map { at ->
            val isOwn = image.u8(at + 33) == 0
            BankSample(
                name = (at until at + 12).map { image.u8(it) }.takeWhile { it != 0 }.joinToString("") { it.toChar().toString() },
                place = if (isOwn) ++place else null,
                rate = image.u16(at + 36),
                frames = image.u32(at + 20).toInt(),
            )
        }
    }

    companion object {
        /** One of [size] bytes with its header, and no samples in it. */
        fun imageOf(size: Int): ByteArray {
            val data = ByteArray(size - 2048)
            val head = le32(0x504D534C) + le16(3) + le16(0) + le32(data.size.toLong()) + le32(crc32(data)) + le32(size.toLong())
            return head.copyOf(2048) + data
        }
    }
}

internal class FakeCard(vararg files: Pair<String, ByteArray>) : CardFiles {
    val files = linkedMapOf(*files)
    val folders = mutableListOf<String>()
    var breaksWith: Exception? = null
    var breaksWritesWith: Exception? = null

    override suspend fun stat(line: Fm1Line, path: String): CardEntry? {
        breaksWith?.let { throw it }
        return files[path]?.let { CardEntry(path.substringAfterLast('/'), false, it.size.toLong(), 0) }
    }

    override suspend fun read(line: Fm1Line, path: String, onProgress: (Float) -> Unit): ByteArray = files.getValue(path)

    override suspend fun write(line: Fm1Line, path: String, bytes: ByteArray, onProgress: (Float) -> Unit) {
        (breaksWith ?: breaksWritesWith)?.let { throw it }
        check(path.substringBeforeLast('/') in folders) { "No folder for $path" }
        files[path] = bytes
        onProgress(1f)
    }

    override suspend fun makeFolder(line: Fm1Line, path: String) {
        folders += path
    }

    override suspend fun list(line: Fm1Line, folder: String): List<CardEntry> = error("Not asked")
    override suspend fun remove(line: Fm1Line, path: String) = error("Not asked")
    override suspend fun rename(line: Fm1Line, from: String, to: String) = error("Not asked")
}
