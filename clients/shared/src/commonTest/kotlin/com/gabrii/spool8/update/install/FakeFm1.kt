package com.gabrii.spool8.update.install

import com.gabrii.spool8.FakeLoop
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.lcpFrame
import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.SessionLine
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8
import com.gabrii.spool8.link.unpack7
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.fullbackup.FullBackupFile
import com.gabrii.spool8.update.fullbackup.HelperPackage
import com.gabrii.spool8.update.fullbackup.TestFlash
import com.gabrii.spool8.update.fullbackup.startsFirmware
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * An FM-1 on a cable, its time the loop's. It takes an update as felucca-bsp's chip/ota.c and loader/ldr_core.c do: three tries
 * of 5 s for a read, and four times that for the last question; what they refuse; nothing kept of an update that stops before its
 * loader is there, and the loader again at every start until it has written everything, up to its own end and no further.
 */
internal class FakeFm1(private val loop: FakeLoop, runs: String, private val model: String = "FM-1") {
    var flash: ByteArray = TestPackage.flashOf(runs)

    /** The sectors of it that a loader wrote, also those that got what was there already. */
    val written = mutableListOf<Int>()

    /** What it says it runs. */
    val runs: String get() = flash.copyOfRange(TestPackage.IDENTITY_AT, TestPackage.IDENTITY_AT + 24).text()

    /** The name of the update loader that's in its place, null while the firmware runs. */
    var loader: String? = null

    /** What it has of the resource region, and the sum of what its firmware was built with (null: whatever it's given). */
    var resources: ByteArray? = null
    var ownResources: Long? = null

    /** Where its update loader stops writing: where the firmware it came with ends. */
    var loadersEnd: Int = flash.size

    /** What SPOOL-8 answers over its own link when it's asked what it runs. Null for LOOM-8, which is silent there. */
    var ownWords: (() -> ByteArray)? = null

    /** Said before each of its answers: messages of its own link, which aren't an install's. */
    var chatter: ByteArray? = null

    // What it can do, and how it goes wrong
    var loadersName = "ota-FM-1_900"
    var isLoaderFast = true
    var readerName: String? = null

    /** What it says to the page for samples, also over Bluetooth. */
    var loomName: String? = null
    var takesAnUpdate = true
    var comesBack = true
    var awayMs = 1_500L

    /** Its loader is another maker's: it writes what it's given, and doesn't look at the app's first bytes. */
    var isLoaderForeign = false

    /** Or it's made differently one day: it reads the package's start in one piece, or wants all of a package's parts in it. */
    var readsHeadWhole = false
    var wantsAllParts = false

    /** It answers the question for its whole identity from so long after it started. Null: never, as M-VAVE's. */
    var tellsAllAfter: Long? = 0
    var asksBeyond = false
    var resourcesCode = 0
    private var armed: Pair<Long, List<Byte>>? = null

    /**
     * M-Flasher's helper runs in the firmware's place (m-bootloader's rust/src/stage.rs), as its packages start it. An FM-1
     * that it leaves without a firmware doesn't come back: it has M-VAVE's bootloader.
     */
    var isHelper = false
    var memory: ByteArray = MEMORY
    var unitId = UNIT

    /** The power goes half way through that one of the helper's erases and writes, and is back at once. */
    var powerFailsAt: Int? = null

    /** And then it's off until [plug]. */
    var staysOff = false

    /** Those so far, and the sectors that were erased. */
    var operations = 0
        private set
    val erased = mutableListOf<Int>()
    var takesPackageWith: (parts: Set<Int>) -> Boolean = { true }
    var helpersKind: Byte = 2
    var helpersCapacity = MEMORY.size.toLong()
    var helpersSumIsOff = false
    var isHelperSilent = false
    private var packageSize = 0L

    /** What goes over the cable, the [n]th message: as it arrives, or null for one that doesn't. */
    var cable: (n: Int, message: ByteArray) -> ByteArray? = { _, m -> m }

    /** The [n]th message arrives twice. */
    var isDoubled: (n: Int) -> Boolean = { false }
    val toFm1 = mutableListOf<ByteArray>()
    val toApp = mutableListOf<ByteArray>()
    val messages: Int get() = toFm1.size + toApp.size

    var transport = ActiveFm1Transport.USB
        private set

    /** With others beside it on their cables. */
    var fm1s = 1
    private var app: SessionLine? = null
    private val scope = CoroutineScope(LoopDispatcher(loop))
    private var life: Job? = null
    private var startedAt = 0L
    private val own = SessionLine(loop, LineUse.ALONE, { ActiveFm1Transport.USB }, { say(it) })

    init {
        switchOn()
    }

    /** What an app opens to it. */
    fun line(over: ActiveFm1Transport = ActiveFm1Transport.USB): SessionLine {
        transport = if (transport == ActiveFm1Transport.NONE) transport else over
        return SessionLine(loop, LineUse.ALONE, { transport }, ::hear, count = { fm1s }).also { app = it }
    }

    fun unplug() {
        life?.cancel()
        go(ActiveFm1Transport.NONE)
    }

    fun plug() {
        go(ActiveFm1Transport.USB)
        switchOn()
    }

    /** The cable alone: what runs goes on. */
    fun pullOut() = go(ActiveFm1Transport.NONE)
    fun plugIn() = go(ActiveFm1Transport.USB)

    private fun go(to: ActiveFm1Transport) {
        transport = to
        app?.onLinkChanged()
        onLinkChanged()
    }

    /** What is at the cable's other end when that isn't a [line]. */
    var onSaid: (ByteArray) -> Unit = {}
    var onLinkChanged: () -> Unit = {}

    fun hear(message: ByteArray) {
        toFm1.add(message)
        if (message.contentEquals(ASK_LOOM)) loomName?.let { app?.hear(bytes("F07D464C01") + it.encodeToByteArray() + ByteArray(7) + 0xF7.toByte()) }
        if (transport != ActiveFm1Transport.USB) return
        val it = cable(messages, message) ?: return
        repeat(if (isDoubled(messages)) 2 else 1) { _ -> if (transport == ActiveFm1Transport.USB) own.hear(it) }
    }

    private fun say(message: ByteArray) {
        toApp.add(message)
        chatter?.let { app?.hear(it) }
        val it = cable(messages, message) ?: return
        repeat(if (isDoubled(messages)) 2 else 1) { _ -> if (transport == ActiveFm1Transport.USB) app?.hear(it) ?: onSaid(it) }
    }

    private fun switchOn() {
        own.forget()
        startedAt = loop.nowMs()
        life = scope.launch {
            while (true) {
                val message = own.next(if (isHelper) 300_000 else 3_600_000)
                if (message == null || (isHelper && message.contentEquals(LEAVES))) {
                    if (isHelper) leaveHelper()
                    continue
                }
                if (isHelper && isHelperSilent) continue
                if (answerAsked(message)) continue
                when {
                    message.contentEquals(UPGRADE) && isHelper -> helperInstalls()
                    message.contentEquals(UPGRADE) -> if (takesAnUpdate) {
                        do {
                            isAskedAgain = false
                            update()
                        } while (isAskedAgain)
                    }
                    message.contentEquals(READER_HELLO) -> readerName?.takeIf { loader == null }?.let {
                        own.send(READER_HELLO.copyOf(6) + "$it\u0000https://words.json".encodeToByteArray() + 0xF7.toByte())
                    }
                    message.size == 8 && message.copyOf(6).contentEquals(WHICH_VERSION) -> ownWords?.takeIf { loader == null }?.let { own.send(it()) }
                    else -> Fm1Frame.of(message)?.let { take(it) }
                }
            }
        }
    }

    private suspend fun take(frame: Fm1Frame) {
        when {
            isHelper -> answerHelper(frame)
            frame.cmd == 0x31 && loader != null && isLoaderFast -> {
                isFast = true
                own.send(Fm1Frame(0x31, byteArrayOf(1, 0, 0x10)).toSysEx())
            }
            frame.cmd == 0x44 && loader == null -> takeResources(frame.body.u32(0).toInt(), frame.body.u32(4))
            frame.cmd == 49 && isOpen() -> own.send(Fm1Frame(49, "FMC1".encodeToByteArray() + 9 + OPENS_WORD + 0 + ByteArray(40)).toSysEx())
            frame.cmd == 50 && isOpen() -> {
                val b = frame.body
                armed = b.u32(2) to b.slice(6 until 38)
                own.send(Fm1Frame(50, byteArrayOf(if (b.u8(0) == 1 && b[1] == OPENS_WORD) 0 else 1)).toSysEx())
            }
        }
    }

    private fun isOpen() = loader == null && FirmwareIdentity.named(runs)?.isOpen == true

    /** True for a question about what it runs, which it answers in the middle of everything. */
    private fun answerAsked(message: ByteArray): Boolean {
        val isPlain = message.contentEquals(HS)
        if (!isPlain && !message.contentEquals(HS_WHOLE)) return false
        val name = loader ?: if (runs.startsWith("FM-1_")) runs.replaceBefore('_', model) else runs
        val isLong = Regex("[^_]+_\\d{4,}").matches(name)
        when {
            isPlain -> identify(if (isLong && loader == null && tellsAllAfter != null) name.substring(0, name.indexOf('_') + 4) else name)
            loader == null && tellsAllAfter.let { it != null && loop.nowMs() - startedAt >= it } -> identify(name)
        }
        return true
    }

    private fun identify(name: String) = own.send(identityMessage(name))

    private var isFast = false

    /** Asked for an update in the middle of one (chip/usb.c keeps it beside the other messages): it begins after that. */
    private var isAskedAgain = false

    private suspend fun update() {
        if (loader == null) {
            if (!stage()) return
            isHelper = HelperPackage.entries.any { it.image.size.toLong() == packageSize }
            if (isHelper) helpersKind = 2
            loader = if (isHelper) "ota-FM-1_900" else loadersName
        } else {
            val isNowFast = isFast
            isFast = false
            if (!(if (isNowFast) writeFast() else writeClassic())) return
            loader = null
        }
        restart()
    }

    /** rust/src/midi_update/protocol.rs, all but its install. */
    private fun answerHelper(frame: Fm1Frame) {
        val b = frame.body
        when (frame.cmd) {
            0x12 -> own.send(
                Fm1Frame(
                    0x12,
                    "MBOOT".encodeToByteArray() + 1 + helpersKind + 1 + le16(0x980F) + le32(helpersCapacity) + le32(0x856014) +
                        bytes(unitId) + 0 + 0 + "3.1-f71b87f\u0000".encodeToByteArray(),
                ).toSysEx(),
            )
            0x23, 0x24 -> {
                val at = b.u32(1)
                val size = b.u16(5) or (b.u8(7) shl 16)
                val isRead = frame.cmd == 0x23
                if (b.size != 8 || b.u8(0) != 0 || size == 0 || at + size > memory.size || (isRead && size > 512)) {
                    return own.send(Fm1Frame(0, byteArrayOf(1)).toSysEx())
                }
                val from = at.toInt()
                val sum = crc32(memory, from, from + size) xor if (helpersSumIsOff) 1 else 0
                own.send(Fm1Frame(frame.cmd, b + if (isRead) memory.copyOfRange(from, from + size) else le32(sum)).toSysEx())
            }
            0x30 -> Unit
            else -> own.send(Fm1Frame(0, byteArrayOf(1)).toSysEx())
        }
    }

    /** The firmware starts when there is one. */
    private suspend fun leaveHelper() {
        startAgain()
        restart()
    }

    private fun startAgain() {
        isHelper = false
        loader = null
        comesBack = FullBackupFile(memory).contents.isFirmwareWhole
        if (comesBack && memory.decodeToString(TestPackage.IDENTITY_AT, TestPackage.IDENTITY_AT + 5) == "FM-1_") {
            flash = memory.copyOf(flash.size)
        }
    }

    private class PowerFailure : Exception()

    /** Its install. When that fails it listens again, with what it has written. */
    private suspend fun helperInstalls() {
        suspend fun read(at: Long, size: Int) = read(at, size, tries = 5, ms = 2_000)
        suspend fun sector(at: Long): ByteArray? {
            var sector = ByteArray(0)
            while (sector.size < SECTOR) sector += read(at + sector.size, 512) ?: return null
            return sector
        }

        val (at, size) = partsOf(::read)?.get(0) ?: return
        if (size <= APP || size > 0xFF000 || size % SECTOR != 0) return
        if (!startsFirmware(read(at + APP, 32) ?: return, 0, FM1_KEY)) return
        val all = ByteArray(size)
        for (from in all.indices step SECTOR) (sector(at + from) ?: return).copyInto(all, from)
        if (crc16(all) != flashSum) return
        memory = memory.copyOf()
        try {
            erase(APP)
            for (to in (APP + SECTOR until size step SECTOR) + APP) {
                val sector = sector(at + to) ?: return
                if (crc16(sector) != crc16(all, to, to + SECTOR)) return
                if (sector.contentEquals(memory.copyOfRange(to, to + SECTOR))) continue
                erase(to)
                for (i in 0 until SECTOR step 512) operation(512) { n -> sector.copyInto(memory, to + i, i, i + n) }
            }
            read(0xF0000000, 8)
        } catch (_: PowerFailure) {
            if (staysOff) {
                startAgain()
                unplug()
                yield()
            }
        }
        leaveHelper()
    }

    private suspend fun erase(at: Int) {
        erased.add(at)
        operation(SECTOR) { n -> memory.fill(-1, at, at + n) }
        own.pause(40)
    }

    private fun operation(size: Int, work: (Int) -> Unit) {
        val isCut = ++operations == powerFailsAt
        work(if (isCut) size / 2 else size)
        if (isCut) throw PowerFailure()
    }

    private suspend fun restart() {
        go(ActiveFm1Transport.NONE)
        own.pause(awayMs)
        if (!comesBack) own.pause(3_600_000)
        own.forget()
        isAskedAgain = false
        startedAt = loop.nowMs()
        go(ActiveFm1Transport.USB)
    }

    /** chip/ota.c's ota_stage: null for a read that failed. */
    private suspend fun stage(): Boolean {
        val parts = partsOf() ?: return false
        if (!takesPackageWith(parts.keys)) return false
        if (isOpen() && armed != (packageSize to sha256OfServed)) return false
        if (asksBeyond) {
            read(0x7FFF0000, 512)
            return false
        }
        val (at, size) = parts[100] ?: return false
        val head = read(at, 512) ?: return false
        val isWell = crc16(head, 2, 32) == head.u16(0) && head.u32(4) == 0x20L && head.u8(12) == 0x41 &&
            head.u32(8) + 32 == size.toLong() && size <= 0x5000 - 0x200 + 32 && crc16(head, 34, 64) == head.u16(32) &&
            head.u32(40) == 0x01C0A800L
        if (!isWell) return false
        val isOurs = "FELUCCA-LOADER-1" in head.decodeToString(0x48, 0x98) && head.u32(36) <= 0x14000
        val flashPart = parts[0]
        if (flashPart != null && !isOurs && !hasBootloader(flashPart.first)) return false
        read(at, 512) ?: return false
        var body = ByteArray(0)
        while (body.size < size - 32) body += read(at + 32 + body.size, minOf(512, size - 32 - body.size)) ?: return false
        if (crc16(body) != head.u16(2)) return false
        repeat(4) {
            if (read(0xE0000000, 8)?.text() == "success") {
                loadersEnd = flashPart?.second ?: loadersEnd
                return true
            }
        }
        return false
    }

    /** chip/ota.c's ota_boot_valid. */
    private suspend fun hasBootloader(flashAt: Long): Boolean {
        val heads = read(flashAt, 64) ?: return false
        val top = TestPackage.ciphered(heads.copyOf(32))
        val line = TestPackage.ciphered(heads.copyOfRange(32, 64))
        val size = line.u32(8).toInt()
        if (crc16(top, 2) != top.u16(0) || crc16(line, 2) != line.u16(0) || line.u32(4) != 0xA0L || size !in 0x60..0x3F60) return false
        var file = ByteArray(0)
        while (file.size < size) file += read(flashAt + 0xA0 + file.size, minOf(512, size - file.size)) ?: return false
        val head = TestPackage.ciphered(file.copyOf(16))
        val program = TestPackage.ciphered(file.copyOfRange(16, size))
        return crc16(head, 0, 14) == head.u16(14) && head.u16(0) == 1 && head.u32(4) == 0x01C02000L &&
            crc16(program) == head.u16(12) && crc16(head + program) == line.u16(2)
    }

    /** What an Open firmware compares what it was armed with to. */
    var sha256OfServed: List<Byte>? = null

    private suspend fun partsOf(read: suspend (Long, Int) -> ByteArray? = ::read): Map<Int, Pair<Long, Int>>? {
        val head = if (readsHeadWhole && loader != null) {
            read(0, SECTOR) ?: return null
        } else {
            (read(0, 512) ?: return null) + (read(512, 512) ?: return null)
        }
        val header = TestPackage.ciphered(head.copyOf(0x40))
        val n = header.u16(8)
        if (crc16(header, 2) != header.u16(0) || n !in 1..11 || crc16(head, 0x40, 0x40 + n * 0x50) != header.u16(2)) return null
        packageSize = header.u32(4)
        if (wantsAllParts && loader != null && n == 1) return null
        return (0 until n).associate { i ->
            val e = TestPackage.ciphered(head.copyOfRange(0x40 + i * 0x50, 0x90 + i * 0x50))
            if (e.u16(0) == 0) flashSum = e.u16(4)
            e.u16(0) to (e.u32(8) to e.u32(12).toInt())
        }
    }

    private var flashSum = 0

    /** loader/ldr_core.c's ldr_head: where flash.bin is in the package, and how long, when it's one for this loader. */
    private suspend fun flashPart(): Pair<Long, Int>? {
        val (at, size) = partsOf()?.get(0) ?: return null
        if (isLoaderForeign) return at to size
        if (size < loadersEnd || size > 0x100000) return null
        val head = read(at + APP, 32) ?: return null
        return (at to size).takeIf { crc16(head, 2) == head.u16(0) }
    }

    private suspend fun writeClassic(): Boolean {
        val (at, size) = flashPart() ?: return false
        var all = ByteArray(0)
        for (i in 0 until size step 512) all += read(at + i, 512) ?: return false
        if (crc16(all) != flashSum) return false
        for (i in APP until (if (isLoaderForeign) size else loadersEnd) step SECTOR) {
            var sector = ByteArray(0)
            while (sector.size < SECTOR) sector += read(at + i + sector.size, 512) ?: return false
            put(i, sector)
        }
        return asksTheLast()
    }

    private suspend fun writeFast(): Boolean {
        val (at, size) = flashPart() ?: return false
        val n = size / SECTOR
        val table = read(0xD0000000 + at, n * 6) ?: return false
        // (the sectors' sums make the whole one's: 4 KiB of zeros move it on by one bit)
        val sum = (0 until n).fold(0) { c, i -> ((if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1) and 0xFFFF) xor table.u16(i * 6) }
        if (sum != flashSum) return false
        fun isThere(i: Int, sector: ByteArray) = crc16(sector) == table.u16(i * 6) && crc32(sector) == table.u32(i * 6 + 2)
        for (from in APP until (if (isLoaderForeign) size else loadersEnd) step SECTOR) {
            val i = from / SECTOR
            if (!(flash.size >= from + SECTOR && isThere(i, flash.copyOfRange(from, from + SECTOR)))) {
                var sector = read(at + from, SECTOR) ?: return false
                repeat(2) { if (!isThere(i, sector)) sector = read(at + from, SECTOR) ?: return false }
                if (!isThere(i, sector)) return false
                put(from, sector)
            }
            if (!isLoaderForeign) own.send(Fm1Frame(0x32, le16(i + 1 - APP / SECTOR) + le16((loadersEnd - APP) / SECTOR)).toSysEx())
        }
        return asksTheLast()
    }

    /** (It has written everything: nothing stops it any more, an answer or none.) */
    private suspend fun asksTheLast(): Boolean {
        for (i in 0 until 4) if (read(0xF0000000, 8) != null) break
        return true
    }

    private fun put(at: Int, sector: ByteArray) {
        written.add(at)
        if (flash.size < at + SECTOR) flash = flash.copyOf(at + SECTOR)
        sector.copyInto(flash, at)
    }

    /** device/res.c's res_rx. */
    private suspend fun takeResources(size: Int, sum: Long) {
        var code = resourcesCode
        if (code == 0 && ownResources.let { it != null && it != sum }) code = 20
        if (code == 0 && resources?.let { crc32(it) } != sum) {
            var payload = ByteArray(0)
            while (payload.size < size) payload += read(payload.size.toLong(), minOf(512, size - payload.size)) ?: break
            if (payload.size == size && crc32(payload) == sum) resources = payload else code = 2
        }
        read(if (code == 0) 0xC0000000 else 0xCF000000 + code, 8)
    }

    private suspend fun read(at: Long, size: Int): ByteArray? = read(at, size, tries = 3, ms = 5_000)

    private suspend fun read(at: Long, size: Int, tries: Int, ms: Long): ByteArray? {
        repeat(tries) {
            own.send(Fm1Frame(0x30, byteArrayOf(0) + le32(at) + le16(size) + 0).toSysEx())
            own.answer(ms) { message ->
                if (answerAsked(message)) return@answer null
                if (message.contentEquals(UPGRADE)) isAskedAgain = true
                val b = Fm1Frame.of(message)?.takeIf { it.cmd == 0x30 }?.body ?: return@answer null
                b.takeIf { it.size == 8 + size && it.u32(1) == at && it.u16(5) == size }?.copyOfRange(8, 8 + size)
            }?.let { return it }
        }
        return null
    }

    companion object {
        private const val OPENS_WORD: Byte = 0x5A
        private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val HS = bytes("F0003245000000407FF7")
        val HS_WHOLE = bytes("F00032450800004000 7E01F7".replace(" ", ""))
        private val READER_HELLO = bytes("F07D53520101F7")
        private val LEAVES = bytes("F02224357EF7")

        const val UNIT = "0102030405060708"

        /** What a helper reads: nobody's, and a small firmware. */
        val MEMORY: ByteArray by lazy {
            val firmware = TestFlash.of(TestPackage.noise(SECTOR - 0x100, 12))
            TestPackage.noise(0x100000, 11).also { firmware.copyInto(it, APP, APP, APP + SECTOR) }
        }

        private val ASK_LOOM = bytes("F07D464C01F7")
        private val WHICH_VERSION = bytes("F07D4C500121")

        /** SPOOL-8's own words for what it runs, and what one from before them says to the question. */
        fun versionMessage(version: String, build: Int, isCard: Boolean = false): ByteArray {
            val texts = listOf("SPOOL-8", version).flatMap { text -> listOf(text.length) + text.map { it.code } }
            return lcpFrame(LcpConstants.MSG_VERSION, 1, build and 0x7F, build shr 7, 1, if (isCard) 1 else 0, *texts.toIntArray())
        }
        val VERSION_REFUSED = lcpFrame(LcpConstants.MSG_ACK, 1, LcpConstants.CMD_VERSION, 2)

        /** As chip/ota.c says it, the flash's number after the name. */
        fun identityMessage(name: String): ByteArray =
            Fm1Frame(0x11, name.encodeToByteArray().copyOf(24) + byteArrayOf(0x85.toByte(), 0x60, 0x14)).toSysEx()

        private fun ByteArray.text() = takeWhile { it.toInt() != 0 }.toByteArray().decodeToString()

        /** What a message of this protocol asks for or answers, for a test to say. */
        fun commandOf(message: ByteArray): Int? =
            unpack7(message, 1, message.size - 1).takeIf { it.size >= 7 && it.u8(1) == 0x59 }?.u8(2)
    }
}
