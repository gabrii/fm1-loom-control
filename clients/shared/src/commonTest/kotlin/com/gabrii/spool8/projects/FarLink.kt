package com.gabrii.spool8.projects

import com.gabrii.spool8.SessionRig
import com.gabrii.spool8.backup.PlainBank
import com.gabrii.spool8.backup.PlainCard
import com.gabrii.spool8.backup.SavedBackup
import com.gabrii.spool8.backup.UsbBackup
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.hub.FakeExchange
import com.gabrii.spool8.hub.Fm1Work
import com.gabrii.spool8.hub.Loom8Files
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.protocol.BleMidiDecoder
import com.gabrii.spool8.protocol.BleMidiEncoder
import com.gabrii.spool8.samples.SampleBank
import com.gabrii.spool8.update.Fm1Firmware
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What is at the other end of a [FarLink]. */
internal interface FarEnd {
    fun onLink(isUp: Boolean)
    fun take(message: ByteArray)

    /** What it says in the next [ms], while [waiting] packets of it still wait to go. */
    fun says(ms: Long, waiting: Int): List<ByteArray>
}

/** Bluetooth to [end]: each message in packets of [mtu] - 3 bytes, a few of them at each turn of the link, every [turnMs]. */
internal class FarLink(private val rig: SessionRig, private val end: FarEnd, private val mtu: Int, private val turnMs: Long) {
    private val toFm1 = ArrayDeque<ByteArray>()
    private val toApp = ArrayDeque<ByteArray>()
    private val heard = BleMidiDecoder()
    private val said = BleMidiDecoder()
    private var isUp = false
    private val turn = LoopTask(::onTurn)

    /** Those so far, both ways. */
    var packets = 0
        private set
    var longest = 0
        private set
    var isLost: (n: Int) -> Boolean = { false }

    /** At this packet the link goes, and comes back after [awayMs], if the app reaches for it then. Null: it stays away. */
    var cutAt = Int.MAX_VALUE
    var awayMs: Long? = null

    fun link() {
        listOf(toFm1, toApp).forEach { it.clear() }
        heard.reset()
        said.reset()
        rig.ble.onSent = { if (isUp) toFm1 += it.inPackets() }
        rig.ble.hasSent = { toFm1.isEmpty() }
        isUp = true
        end.onLink(true)
        rig.linkBle()
        rig.loop.postDelayed(turn, turnMs)
    }

    private fun ByteArray.inPackets() = BleMidiEncoder.encode(this, rig.loop.nowMs(), mtu - 3)

    private fun onTurn() {
        repeat(4) { toFm1.pass { heard.decode(it, end::take) } }
        repeat(2) { toApp.pass { said.decode(it, rig.ble::says) } }
        if (!isUp) return
        end.says(turnMs, toApp.size).forEach { toApp += it.inPackets() }
        rig.loop.postDelayed(turn, turnMs)
    }

    private fun ArrayDeque<ByteArray>.pass(arrives: (ByteArray) -> Unit) {
        val packet = (if (isUp) removeFirstOrNull() else null) ?: return
        longest = maxOf(longest, packet.size)
        if (++packets == cutAt) return cut()
        if (!isLost(packets)) arrives(packet)
    }

    private fun cut() {
        isUp = false
        end.onLink(false)
        rig.ble.lose()
        awayMs?.let { rig.loop.postDelayed(LoopTask { if (rig.ble.reconnects) rig.loop.post(::link) }, it) }
    }
}

/** The projects page with an FM-1 behind a [FarLink]. */
internal class FarPage(rig: SessionRig, private val far: FarLink, runs: StateFlow<Fm1Firmware?>, val bank: SampleBank = PlainBank()) {
    private val loop = rig.loop
    private val scope = CoroutineScope(LoopDispatcher(loop))
    val work = Fm1Work(rig.session.fm1, runs, scope)
    private val exchange = FakeExchange()
    private val card = PlainCard()
    val library = FileLibrary(MemoryStore(), { loop.nowMs() }, { sha256Hex(it) })
    private val link = LinkProjects(bank::names)
    private val usb = UsbProjects(bank, card)
    val page = ProjectMover(
        scope, work, library, exchange, Loom8Files(UsbBackup(bank, card), bank, card), { ProjectsLink.on(it, link, usb) }, { loop.nowMs() },
    )
    val state get() = page.state.value

    /** Until what is being written is, or isn't. */
    fun finish() {
        while (state.work != null) loop.run(20)
    }

    /** Until the page has nothing more to do, and how long that took. */
    fun settle(): Long {
        val from = loop.nowMs()
        var still = 0
        while (still < 3) {
            loop.run(20)
            still = if (state.work != null || state.isLooking) 0 else still + 1
            check(loop.nowMs() - from < 600_000) { "It never ends" }
        }
        return loop.nowMs() - from - 60
    }

    fun backup(onProgress: (Float) -> Unit = {}): Result<SavedBackup> {
        var made: Result<SavedBackup>? = null
        scope.launch { made = runCatching { work.use(LineUse.ALONE) { LinkBackup.save(this, bank, onProgress) } } }
        while (true) made?.let { return it } ?: loop.run(20)
    }

    fun open() {
        far.link()
        page.setShown(true)
        settle()
    }

    /** [parts] in the library, as [name]. */
    fun take(name: String, parts: List<ByteArray>): LibraryEntry {
        exchange.toTake = TakenFile("$name.loom8", oneProjectFile(0, parts, isSd = false))
        page.take()
        settle()
        return library.entries.value.single { it.what.name == name }
    }

    /** As far as the question whether [entry] may replace what is in [slot]. */
    fun ask(entry: LibraryEntry, slot: Int) {
        page.putOnFm1(entry.id, slot)
        settle()
        assertNotNull(state.question, state.error)
    }
}
