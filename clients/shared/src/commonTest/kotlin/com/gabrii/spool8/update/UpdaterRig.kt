package com.gabrii.spool8.update

import com.gabrii.spool8.FakeLoop
import com.gabrii.spool8.backup.BackupContents
import com.gabrii.spool8.backup.Fm1Backup
import com.gabrii.spool8.card.CardEntry
import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.engine.EngineLoop
import com.gabrii.spool8.engine.LoopTask
import com.gabrii.spool8.library.FileExchange
import com.gabrii.spool8.library.FileLibrary
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.net.FetchException
import com.gabrii.spool8.net.Fetcher
import com.gabrii.spool8.projects.ProjectSummary
import com.gabrii.spool8.samples.BankSample
import com.gabrii.spool8.samples.SampleBank
import com.gabrii.spool8.update.install.APP
import com.gabrii.spool8.update.install.BegunInstall
import com.gabrii.spool8.update.install.BegunInstalls
import com.gabrii.spool8.update.install.FirmwareIdentity
import com.gabrii.spool8.update.install.FirmwarePackage
import com.gabrii.spool8.update.install.FirmwareResources
import com.gabrii.spool8.update.install.InstallException
import com.gabrii.spool8.update.install.InstallProblem
import com.gabrii.spool8.update.install.InstallProgress
import com.gabrii.spool8.update.install.InstallStep
import com.gabrii.spool8.update.install.Installed
import com.gabrii.spool8.update.install.LoomIdentity
import com.gabrii.spool8.update.install.SECTOR
import com.gabrii.spool8.update.install.TestPackage
import com.gabrii.spool8.update.install.WaitingInstall
import com.gabrii.spool8.update.install.editionEndingAt
import com.gabrii.spool8.update.install.firmwareOf
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json

/** An [Updater] with a site, a disk and an FM-1 that are only here, its time the loop's. */
internal class UpdaterRig(runs: String? = "FM-1_10004800", val store: MemoryStore = MemoryStore()) {
    val loop = FakeLoop()
    val site = ReleaseSite()
    val says = MutableStateFlow(SessionSays())
    val fm1 = FakeAccess(loop, onTaken = ::link)
    val tools = FakeTools(loop, fm1, runs)
    val backup = FakeBackup()
    val sounds = FakeSounds()
    val exchange = FakeExchange()
    var whole: WholeCopy? = null
    lateinit var updater: Updater
    private val scope = CoroutineScope(SupervisorJob() + LoopDispatcher(loop))
    private lateinit var library: FileLibrary

    val state: UpdateState get() = updater.state.value
    val work: UpdateWork? get() = state.work
    val kept: List<LibraryEntry> get() = library.entries.value

    /** The session links with a SPOOL-8 that it has, and has no link while somebody's work has the FM-1. */
    fun link() {
        val isLinked = fm1.transport.value != ActiveFm1Transport.NONE && !fm1.isTaken.value
        says.value = says.value.copy(firmware = if (isLinked) tools.version() else null)
    }

    /** The app is opened, the FM-1 plugged in or on Bluetooth, and both it and the site asked. */
    fun start(on: ActiveFm1Transport = ActiveFm1Transport.USB, spool8: Boolean = false): UpdaterRig {
        tools.isSpool8 = spool8
        library = FileLibrary(store, now = { 1_798_000_000_000 }, sum = { sha256Hex(it) })
        says.value = says.value.copy(onCable = if (on == ActiveFm1Transport.USB) 1 else 0)
        fm1.transport.value = on
        link()
        updater = Updater(
            scope, fm1, says, ReleaseFeed(site, store, ReleaseSite.AT, emptyList()), library, store, exchange, backup, sounds, whole, tools,
            EmptyCoroutineContext, { loop.sleep(it) },
        )
        loop.run(10_000)
        return this
    }

    fun install(edition: MirrorEdition = MirrorEdition.STANDARD, ms: Long = 60_000): UpdaterRig {
        loop.post { updater.install(edition) }
        loop.run(ms)
        return this
    }

    fun tap(ms: Long = 60_000, what: Updater.() -> Unit): UpdaterRig {
        link()
        loop.post { updater.what() }
        loop.run(ms)
        return this
    }

    fun unplug() {
        fm1.transport.value = ActiveFm1Transport.NONE
        says.value = says.value.copy(onCable = 0)
        link()
        loop.run(1_000)
    }

    fun plug() {
        says.value = says.value.copy(onCable = 1)
        fm1.transport.value = ActiveFm1Transport.USB
        link()
        loop.run(10_000)
    }
}

internal suspend fun EngineLoop.sleep(ms: Long) = suspendCancellableCoroutine { waiting ->
    postDelayed(LoopTask { if (waiting.isActive) waiting.resume(Unit) }, ms)
}

/** Where the app's part of each edition ends in the FM-1's flash. */
internal const val STANDARD_ENDS = 0x97000
internal const val CARD_ENDS = 0xAD000

/** The site's releases folder: packages that the app's own checks take, as large as the real ones only when [isRealSize]. */
internal class ReleaseSite(private val isRealSize: Boolean = false) : Fetcher {
    val files = mutableMapOf<String, ByteArray>()
    val asked = mutableListOf<String>()
    var isOffline = false
    var onGet: (path: String) -> Unit = {}
    private var serial = 0

    init {
        offer("0.49" to 49)
    }

    fun offer(vararg releases: Pair<String, Int>, interfaceNumber: Int = 1, sounds: Boolean = true): List<Release> {
        val all = releases.map { (version, build) -> release(version, build, interfaceNumber, sounds) }
        files["releases.json"] = Json.encodeToString(ReleaseList(ReleaseList.FORMAT, ++serial, all)).encodeToByteArray()
        return all
    }

    private fun release(version: String, build: Int, interfaceNumber: Int, sounds: Boolean): Release {
        fun filesOf(edition: MirrorEdition): EditionFiles {
            val isCard = edition == MirrorEdition.SD_CARD
            val resources = TestPackage.resourcesOf(seed = build + if (isCard) 1_000 else 0)
            val identity = (if (isCard) "FM-1_1600" else "FM-1_1000") + version.substringAfter('.').substringBefore('-') + "00"
            val at = "$version/${edition.name.lowercase().replace("_", "-")}"
            val own = if (!sounds) emptyList() else if (isCard) listOf("kick.wav", "orch hit.wav") else listOf("bank")
            val sectors = ((if (isCard) CARD_ENDS else STANDARD_ENDS) - APP) / SECTOR
            val flash = TestPackage.flashOf(identity, if (isRealSize) sectors else TestPackage.SECTORS, build)
            return EditionFiles(
                firmware = host("$at.fwsc", TestPackage(identity, flash, resources = resources).file),
                resources = host("$at.res", resources),
                core = host("$at.wasm", byteArrayOf(1, 2, 3)),
                sounds = own.map { SoundFile(it, host("$at-${it.substringBefore('.').replace(" ", "-")}.bin", it.encodeToByteArray())) },
            )
        }
        return Release(
            version, build, interfaceNumber, "2027-01-02", listOf("New things."),
            filesOf(MirrorEdition.STANDARD), filesOf(MirrorEdition.SD_CARD),
        )
    }

    private fun host(path: String, bytes: ByteArray): HostedFile {
        files[path] = bytes
        return HostedFile(path, bytes.size.toLong(), sha256Hex(bytes))
    }

    override suspend fun get(url: String, onPart: (Long) -> Unit): ByteArray {
        val path = url.removePrefix(AT)
        asked += path
        onGet(path)
        yield()
        if (isOffline) throw FetchException(null, "The site can't be reached. Check that this device is online.")
        val bytes = files[path] ?: throw FetchException(404, "The site doesn't have this file (404).")
        onPart(bytes.size / 2L)
        yield()
        onPart(bytes.size.toLong())
        return bytes
    }

    companion object {
        const val AT = "https://site.test/releases/"
    }
}

/** The session's side: who has the FM-1, and whether it's always given back. */
internal class FakeAccess(private val loop: FakeLoop, private val onTaken: () -> Unit) : Fm1Access {
    override val transport = MutableStateFlow(ActiveFm1Transport.NONE)
    override val isTaken = MutableStateFlow(false)
    val uses = mutableListOf<LineUse>()
    var open = 0
    var isBusy = false
    var fm1s = 1
    var onUse: () -> Unit = {}

    override suspend fun <T> use(use: LineUse, work: suspend Fm1Line.() -> T): T {
        if (isBusy || open > 0) throw LineBusyException()
        if (transport.value == ActiveFm1Transport.NONE) throw LineLostException()
        uses += use
        onUse()
        open++
        if (use == LineUse.ALONE) take(true)
        try {
            return Line().work()
        } finally {
            open--
            if (use == LineUse.ALONE) take(false)
        }
    }

    /** The session does, with what the FM-1 runs now. */
    fun links() = onTaken()

    private fun take(isIt: Boolean) {
        isTaken.value = isIt
        onTaken()
    }

    private inner class Line : Fm1Line {
        override val transport get() = this@FakeAccess.transport.value
        override val fm1s get() = this@FakeAccess.fm1s
        override fun nowMs() = loop.nowMs()
        override fun send(message: ByteArray) = error("only the installer's own sends")
        override suspend fun next(timeoutMs: Long): ByteArray? = null.also { loop.sleep(timeoutMs) }
        override fun forget() = Unit
        override suspend fun pause(ms: Long) {
            if (transport == ActiveFm1Transport.NONE) throw LineLostException()
            loop.sleep(ms)
            if (transport == ActiveFm1Transport.NONE) throw LineLostException()
        }

        override suspend fun awaitRestart(timeoutMs: Long) = true
    }
}

/** The installer as [InstallTools] has it, and the FM-1 it works on: [runs] is its identity, null for one that says nothing. */
internal class FakeTools(private val loop: FakeLoop, private val fm1: FakeAccess, var runs: String?) : InstallTools() {
    /** And not LOOM-8, which has the same identities. */
    var isSpool8 = false

    /** One from before the version message tells only its version. */
    var tellsBuild = true

    /** What an FM-1 in its update mode says of the install it waits for: where that firmware ends. */
    var waitsFor: Int? = null

    /** It waited only for its last question, and runs this once it's back. */
    var finishesAs: String? = null

    /** It's M-Flasher's helper, that a full backup left there. */
    var isHelper = false

    /** That the last install was the one that was cut off, when the FM-1 doesn't say it. */
    var isChosen = false

    /** Each install that was asked for, by the package's identity. */
    val installs = mutableListOf<String>()

    /** What happens as it comes to a step. */
    var at: suspend (InstallStep) -> Unit = {}
    var comesBackAs: String? = null
    var missing: InstallException? = null
    var identified = 0

    /** What an install runs in. */
    var job: Job? = null

    override suspend fun identify(line: Fm1Line, says: SessionSays): Fm1Firmware? {
        identified++
        line.pause(200)
        val isOnCable = line.transport == ActiveFm1Transport.USB
        val sure = says.firmware ?: if (isOnCable && fm1.isTaken.value) version() else null
        val who = if (isOnCable) FirmwareIdentity.named(runs ?: return null) else null
        val found = firmwareOf(who, null, sure != null || says.usbName.orEmpty().contains("SPOOL-8")) ?: return null
        if (sure == null || found.isUpdating) return found
        return found.copy(version = sure.version ?: found.version, build = sure.build, edition = sure.edition ?: found.edition)
    }

    /** What it says to the session: its build is its version's second number. */
    fun version(): Fm1Firmware? {
        val loom = runs?.takeIf { isSpool8 }?.let(LoomIdentity::of) ?: return null
        val all = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", loom.version, loom.version?.substringAfter('.')?.toInt(), 1, loom.edition)
        return if (tellsBuild) all else all.copy(build = null, interfaceNumber = null, edition = null)
    }

    override suspend fun waiting(line: Fm1Line): WaitingInstall? {
        check(fm1.isTaken.value && runs == "ota-FM-1_900")
        finishesAs?.let {
            finishesAs = null
            runs = null
            loop.postDelayed(
                LoopTask {
                    runs = it
                    isSpool8 = true
                    fm1.links()
                },
                5_000,
            )
            return null
        }
        if (isHelper) return null
        return WaitingInstall(waitsFor, null)
    }

    override suspend fun install(
        line: Fm1Line,
        firmware: FirmwarePackage,
        resources: FirmwareResources,
        begun: BegunInstalls,
        isChosen: Boolean,
        onProgress: (InstallProgress) -> Unit,
    ): Installed {
        this.isChosen = isChosen
        if (runs!!.startsWith("ota-")) {
            val waits = waitsFor?.let(::editionEndingAt) ?: begun.read()?.edition
            if (waits == null && !isChosen) throw InstallException(InstallProblem.WHICH_CUT_OFF, isInUpdateMode = true)
            check(waits == null || waits == firmware.edition) { "the wrong one: the FM-1 may not start again" }
        }
        check(line.transport == ActiveFm1Transport.USB && fm1.isTaken.value)
        job = currentCoroutineContext()[Job]
        installs += firmware.identity
        if (!runs!!.startsWith("ota-")) {
            go(line, InstallStep.CHECKING, onProgress)
            runs = "ota-FM-1_900"
        }
        return withContext(NonCancellable) {
            begun.write(BegunInstall(firmware.identity, firmware.edition, firmware.version, firmware.appEnd, firmware.sha256))
            for (step in listOf(InstallStep.RESTARTING_TO_UPDATE, InstallStep.WRITING)) go(line, step, onProgress)
            go(line, InstallStep.RESTARTING, onProgress) {
                runs = comesBackAs ?: firmware.identity
                isSpool8 = true
            }
            if (runs!!.startsWith("ota-")) throw InstallException(InstallProblem.NO_RETURN, isInUpdateMode = true)
            begun.write(null)
            if (missing == null) go(line, InstallStep.RESOURCES, onProgress)
            Installed(runs!!, missing)
        }
    }

    private suspend fun go(line: Fm1Line, step: InstallStep, onProgress: (InstallProgress) -> Unit, ends: () -> Unit = {}) = try {
        for (part in listOf(0f, 0.5f, 0.9f)) {
            onProgress(InstallProgress(step, part, canCancel = step == InstallStep.CHECKING))
            line.pause(1_000)
            if (part == 0.5f) at(step)
        }
        ends()
    } catch (_: LineLostException) {
        throw InstallException(InstallProblem.LOST, isInUpdateMode = runs!!.startsWith("ota-"))
    }
}

/** Where copies go that leave the app. */
internal class FakeExchange : FileExchange {
    val given = mutableMapOf<String, ByteArray>()
    var onGive: suspend () -> Boolean = { true }

    override suspend fun give(name: String, bytes: ByteArray): Boolean = onGive().also { if (it) given[name] = bytes }
    override suspend fun take(): TakenFile? = error("never")
}

internal class FakeBackup : Fm1Backup {
    var saves = 0
    var onSave: suspend (Fm1Line) -> Unit = {}

    override suspend fun save(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray {
        saves++
        onProgress(0.5f)
        line.pause(1_000)
        onSave(line)
        return "what it keeps".encodeToByteArray()
    }

    override suspend fun restore(line: Fm1Line, file: ByteArray, onAsked: () -> Unit, onProgress: (Float) -> Unit) = error("never")

    override fun contentsOf(file: ByteArray) =
        BackupContents("SPOOL-8", "0.48", MirrorEdition.STANDARD, listOf(ProjectSummary(0), ProjectSummary(2)), presets = 1, kits = 0, samples = null)
}

internal class FakeSounds : FactorySounds(NoBank, NoCard) {
    var plan: SoundsPlan? = null
    var says: String? = null
    val put = mutableListOf<Set<String>>()

    override suspend fun plan(line: Fm1Line, fm1: Fm1Firmware, edition: MirrorEdition): SoundsPlan =
        plan ?: if (fm1.maker == FirmwareMaker.SPOOL8) SoundsPlan.NONE else SoundsPlan.ADD

    override suspend fun putBack(
        line: Fm1Line,
        edition: MirrorEdition,
        plan: SoundsPlan,
        files: Map<String, ByteArray>,
        onProgress: (Float) -> Unit,
    ): String? {
        if (plan == SoundsPlan.ADD) put += files.keys
        return says
    }

    private object NoBank : SampleBank {
        override suspend fun read(line: Fm1Line, onProgress: (Float) -> Unit) = error("not here")
        override suspend fun write(line: Fm1Line, image: ByteArray, onProgress: (Float) -> Unit) = error("not here")
        override suspend fun names(line: Fm1Line): List<BankSample> = error("not here")
        override fun namesIn(image: ByteArray): List<BankSample> = error("not here")
    }

    private object NoCard : CardFiles {
        override suspend fun list(line: Fm1Line, folder: String): List<CardEntry> = error("not here")
        override suspend fun stat(line: Fm1Line, path: String): CardEntry? = error("not here")
        override suspend fun read(line: Fm1Line, path: String, onProgress: (Float) -> Unit) = error("not here")
        override suspend fun write(line: Fm1Line, path: String, bytes: ByteArray, onProgress: (Float) -> Unit) = error("not here")
        override suspend fun remove(line: Fm1Line, path: String) = error("not here")
        override suspend fun makeFolder(line: Fm1Line, path: String) = error("not here")
        override suspend fun rename(line: Fm1Line, from: String, to: String) = error("not here")
    }
}
