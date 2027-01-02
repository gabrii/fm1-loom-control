package com.gabrii.spool8.update

import com.gabrii.spool8.backup.BackupContents
import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.backup.Fm1Backup
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.FileExchange
import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.library.Library
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.LibraryException
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.library.fileName
import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.net.FetchException
import com.gabrii.spool8.update.install.BegunInstalls
import com.gabrii.spool8.update.install.FirmwareIdentity
import com.gabrii.spool8.update.install.FirmwarePackage
import com.gabrii.spool8.update.install.FirmwareResources
import com.gabrii.spool8.update.install.InstallException
import com.gabrii.spool8.update.install.InstallNotice
import com.gabrii.spool8.update.install.InstallProblem
import com.gabrii.spool8.update.install.InstallProgress
import com.gabrii.spool8.update.install.InstallStep
import com.gabrii.spool8.update.install.Installed
import com.gabrii.spool8.update.install.LoomIdentity
import com.gabrii.spool8.update.install.WaitingInstall
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Puts SPOOL-8 on the FM-1, its first or a newer one, from the look at what it runs to the sounds that a first install needs.
 * It goes on whether its screen is open or not.
 *
 * Nothing goes to the FM-1 before the download is there and checked, and nothing is written on it before what it has is in the
 * [library], or the person said that it may be lost. The installer is asked only for an FM-1 on the cable, the one that was
 * looked at, and with the edition it has or was being given.
 */
class Updater internal constructor(
    /** The hub's, of one thread, which the screen is on too. */
    private val scope: CoroutineScope,
    private val fm1: Fm1Access,
    private val says: StateFlow<SessionSays>,
    private val feed: ReleaseFeed,
    private val library: Library,
    files: FileStore,
    private val exchange: FileExchange,
    private val backup: Fm1Backup,
    private val sounds: FactorySounds,
    /** Null where the app has none. */
    private val wholeCopy: WholeCopy?,
    private val tools: InstallTools,
    /** For the sums over whole files: not where the pads are played. */
    private val elsewhere: CoroutineContext,
    private val pause: suspend (Long) -> Unit,
) : UpdateModel {
    constructor(
        scope: CoroutineScope,
        fm1: Fm1Access,
        says: StateFlow<SessionSays>,
        feed: ReleaseFeed,
        library: Library,
        files: FileStore,
        exchange: FileExchange,
        backup: Fm1Backup,
        sounds: FactorySounds,
        wholeCopy: WholeCopy? = null,
    ) : this(
        scope, fm1, says, feed, library, files, exchange, backup, sounds, wholeCopy, InstallTools(), Dispatchers.Default, { delay(it) },
    )

    private val _state = MutableStateFlow(UpdateState())
    override val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val begun = CutOffInstalls(files)

    /** What an FM-1 in its update mode said itself. */
    private var waiting: WaitingInstall? = null

    /** On cables. */
    private var fm1s = 0
    private var news = ReleaseNews(null)
    private var siteJob: Job? = null
    private var hasAsked = false
    private var isAskingFm1 = false

    /** The build that was put off, 0 for none there was to offer. */
    private var putOff: Int? = null

    /** The person wanted an install, and the FM-1 was on Bluetooth. */
    private var isCableAsked = false

    /** Goes up when the FM-1 should be asked once more. */
    private val looks = MutableStateFlow(0)

    /** Who has the FM-1: a look at it, or an install. */
    private val turn = Mutex()

    private var job: Job? = null
    private var copying: Job? = null
    private var isWorking = false

    /** What a cancel ends, when that isn't all of [job]. */
    private var cancellable: Job? = null
    private var answer: CompletableDeferred<Boolean>? = null

    /** [WholeCopy.away] after a cancel, which has no words of its own. */
    private var leftAway: String? = null

    /** The last install's FM-1 is away, and another one came back in its place. */
    private var isAnothers = false

    /** What was downloaded last: an install that is cut off goes on without the site. */
    private var fetched: Fetched? = null

    init {
        scope.launch {
            begun.all()
            show()
            news = ReleaseNews(withContext(elsewhere) { feed.kept() })
            combine(fm1.transport, says, looks) { transport, says, _ -> transport to says }
                .collectLatest { (transport, says) -> turn.withLock { if (!isWorking) look(transport, says) } }
        }
    }

    override fun check() {
        // (an older loader takes ten seconds to say what it waits for: that isn't begun again for a page that is opened)
        if (!isAskingFm1) looks.update { it + 1 }
        askSite()
    }

    override fun later() {
        putOff = _state.value.offer?.build ?: 0
        show()
    }

    override fun dismiss() {
        if (isWorking) return
        if (_state.value.fm1?.isUpdating != true) fetched = null
        isAnothers = false
        show { it.copy(work = null) }
    }

    override fun answer(yes: Boolean) {
        answer?.complete(yes)
    }

    override fun saveCopy(id: String) {
        val entry = _state.value.work?.backups?.firstOrNull { it.id == id } ?: return
        if (copying?.isActive == true) return
        copying = scope.launch {
            val said = try {
                if (exchange.give(entry.fileName(), library.read(entry.id))) COPY_SAVED else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { // (the browser's own errors are no Exceptions)
                (e as? LibraryException)?.message ?: NO_COPY
            }
            show {
                val work = it.work?.takeIf { work -> entry in work.backups } ?: return@show it
                it.copy(work = work.copy(copies = if (said == null) work.copies - id else work.copies + (id to said)))
            }
        }
    }

    override fun cancel() {
        if (_state.value.work?.canCancel == true) (cancellable ?: job)?.cancel()
    }

    // ---- what is there, and what it can be given

    private suspend fun look(transport: ActiveFm1Transport, says: SessionSays) {
        if (transport != ActiveFm1Transport.BLUETOOTH) isCableAsked = false
        if (transport == ActiveFm1Transport.NONE) {
            waiting = null
            fm1s = 0
            show { it.copy(fm1 = null, isConnected = false, isOnCable = false) }
            return
        }
        isAskingFm1 = true
        show { it.copy(isConnected = true, isOnCable = transport == ActiveFm1Transport.USB) }
        try {
            pause(LATE_ANSWERS)
            val seen = ask(says)
            // (LOOM-8 and SPOOL-8 are told apart once it's linked: this starts again then)
            if (seen?.firmware?.edition != null && says.firmware == null) pause(LINKS_WITHIN)
            see(seen)
        } finally {
            isAskingFm1 = false
        }
        show()
        if (!hasAsked) askSite()
    }

    /** Again when it has other work, and when it's slow to begin with. Null when it says nothing. */
    private suspend fun ask(says: SessionSays): Seen? {
        var tries = 0
        while (true) {
            try {
                val seen = identified(says)
                // (its first start after an install may take long to tell its version)
                val isAll = seen != null && !seen.isLeaving && (seen.firmware.edition == null || seen.firmware.version != null)
                if (isAll || ++tries == LOOKS) return seen
            } catch (_: LineBusyException) {
                // (somebody's backup: it's asked when that is done)
            } catch (_: LineLostException) {
                return null // (and when it's back)
            }
            pause(2_000)
        }
    }

    /**
     * @property isLeaving it's in its update mode and waits for nothing: that was its last question, and it restarts into what it was
     * given. Or it's the helper of a full backup that was cut off, which stays for minutes.
     */
    private class Seen(val firmware: Fm1Firmware, val waiting: WaitingInstall?, val fm1s: Int, val isLeaving: Boolean)

    private suspend fun identified(says: SessionSays): Seen? {
        var many = 1
        val firmware = fm1.use(LineUse.BESIDE) {
            many = fm1s
            tools.identify(this, says)
        } ?: return null
        // (one in its update mode plays nothing that this could stop: but no other maker's is asked)
        val canFinish = firmware.isUpdating && many == 1 && whyNot(firmware, isOnCable = true) == null
        val waiting = if (canFinish) fm1.use(LineUse.ALONE) { tools.waiting(this) } else null
        return Seen(firmware, waiting, many, isLeaving = canFinish && waiting == null)
    }

    private suspend fun see(seen: Seen?) {
        val firmware = seen?.firmware
        waiting = seen?.waiting
        fm1s = seen?.fm1s ?: 0
        begun.all().firstOrNull { it.runsOn(firmware) }?.let { finished(it) }
        show { it.copy(fm1 = firmware, editions = editionsFor(firmware)) }
    }

    /** It was written, but nobody saw the FM-1 come back: now it's there. */
    private suspend fun finished(install: CutOffInstall) {
        begun.remove(install.edition)
        val note = sounds.stillToAdd(install.edition, install.sounds)
        show {
            val work = it.work
            if (work?.error == null || work.edition != install.edition || work.release.build != install.release.build) it else {
                it.copy(work = work.copy(step = UpdateStep.DONE, error = null, leaves = null, notes = listOfNotNull(note)))
            }
        }
    }

    /** (two that were begun are of two FM-1s, and nobody knows which one this is) */
    private fun editionsFor(firmware: Fm1Firmware?): List<MirrorEdition> {
        val only = if (firmware?.isUpdating == true) waiting?.edition ?: begun.known.singleOrNull()?.edition else firmware?.edition
        return if (only != null) listOf(only) else MirrorEdition.entries
    }

    private fun askSite() {
        if (siteJob?.isActive == true) return
        hasAsked = true
        siteJob = scope.launch {
            show { it.copy(isLooking = true) }
            try {
                news = withContext(elsewhere) { feed.ask() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) { // (the browser's own errors are no Exceptions)
                news = news.copy(error = NO_ANSWER)
            } finally {
                siteJob = null
                show { it.copy(error = news.error) }
            }
        }
    }

    /** [change], and all that follows from it. */
    private fun show(change: (UpdateState) -> UpdateState = { it }) = _state.update { old ->
        val new = change(old)
        val firmware = new.fm1
        val whyNot = whyNot(firmware, new.isOnCable, waiting)
        val offer = firmware?.let { offerFor(it, new.editions) } ?: ReleaseOffer()
        val isToBegin = firmware != null && !firmware.isUpdating && new.isOnCable && offer.release != null && whyNot == null
        new.copy(
            isLooking = isAskingFm1 || siteJob?.isActive == true,
            offer = offer.release,
            needsNewerApp = offer.needsNewerApp,
            isPutOff = putOff == (offer.release?.build ?: 0),
            mustSayEdition = firmware?.isUpdating == true && whyNot == null && new.editions.size > 1,
            notices = if (!isToBegin) emptyMap() else {
                new.editions.mapNotNull { edition -> noticeOf(firmware, edition, offer.release)?.let { edition to it.text } }.toMap()
            },
            aboutFullBackup = if (!isToBegin) emptyList() else wholeCopyOf(firmware)?.noticesFor(firmware).orEmpty(),
            whyNot = whyNot,
            cutOffBackups = begun.known.flatMap { it.backups }.toSet(),
        )
    }

    private fun offerFor(firmware: Fm1Firmware, editions: List<MirrorEdition>): ReleaseOffer {
        // (the very release that was begun: a later one may be laid out in another way than the FM-1's loader writes it)
        if (firmware.isUpdating) begunOf(editions.singleOrNull())?.let { return ReleaseOffer(it.release) }
        val offer = news.offerFor(firmware)
        val release = offer.release
        // One that isn't linked yet hasn't told its build: by its version, so that it isn't offered what it has
        val isKnownOlder = firmware.maker != FirmwareMaker.SPOOL8 || firmware.build != null || says.value.firmware != null ||
            firmware.version == null || release == null || (LoomIdentity.compare(firmware.version, release.version) ?: -1) < 0
        return if (isKnownOlder) offer else offer.copy(release = null)
    }

    /** One that the site may still have. */
    private fun begunOf(edition: MirrorEdition?): CutOffInstall? = begun.known.firstOrNull { it.edition == edition }
        ?.takeIf { b -> news.list?.releases?.any { it.build == b.release.build } != false }

    /** Before the installer is asked at all. What it would refuse itself is here in its own words. */
    private fun whyNot(firmware: Fm1Firmware?, isOnCable: Boolean, waiting: WaitingInstall? = null): String? {
        val model = firmware?.identity?.let(FirmwareIdentity::named)?.model?.lowercase()?.removePrefix("ota-")
        return when {
            says.value.onCable > 1 || fm1s > 1 -> InstallProblem.MORE_THAN_ONE.text
            firmware == null -> null
            !isOnCable -> if (isCableAsked) InstallProblem.NEEDS_CABLE.text else null
            firmware.identity == null -> InstallProblem.NOT_FOUND.text
            firmware.isOpen -> InstallProblem.OPEN_FIRMWARE.text
            model != "fm-1" -> InstallProblem.NOT_AN_FM1.text
            firmware.isUpdating && firmware.maker == FirmwareMaker.MVAVE -> InstallProblem.FOREIGN_LOADER.text
            firmware.isUpdating && waiting?.appEnd != null && waiting.edition == null -> InstallProblem.OTHER_CUT_OFF.text
            else -> null
        }
    }

    // ---- all of an install

    /** An update keeps everything by itself: what can be put back from this app is enough there, and quick. */
    private fun wholeCopyOf(now: Fm1Firmware): WholeCopy? = wholeCopy?.takeIf { now.maker != FirmwareMaker.SPOOL8 && it.canCopy(now) }

    private fun noticeOf(now: Fm1Firmware, edition: MirrorEdition, release: Release): InstallNotice? =
        InstallNotice.of(now, edition, release.version, build = release.build)

    override fun install(edition: MirrorEdition) {
        val last = _state.value.work
        val can = _state.value.editions
        // (once more after one that failed because the FM-1 has another: then that one)
        begin(if (last?.error != null && edition == last.edition && edition !in can && !isAnothers) can.first() else edition, last)
    }

    private fun begin(edition: MirrorEdition, last: UpdateWork?) {
        if (isWorking) return
        if (fm1.transport.value == ActiveFm1Transport.BLUETOOTH) {
            isCableAsked = true
            return show { it.copy(work = null) }
        }
        // (once more what failed, or what a part of is missing)
        val again = last?.release?.takeIf { last.edition == edition && (last.error != null || last.isPartMissing) }
        val release = again ?: _state.value.offer ?: return
        isWorking = true
        job = scope.launch {
            leftAway = null
            show {
                val work = UpdateWork(
                    UpdateStep.DOWNLOADING, release, edition, detail = LOOKING,
                    backups = last?.backups.orEmpty(), notSaved = last?.notSaved, copies = last?.copies.orEmpty(),
                )
                it.copy(work = work)
            }
            looks.update { it + 1 } // (one that is on its way ends)
            try {
                turn.withLock {
                    pause(LATE_ANSWERS)
                    work(edition, release)
                }
            } catch (_: CancellationException) {
                leftAway?.let { end(Ended(it, null)) } ?: show { it.copy(work = null) }
            } catch (_: No) {
                show { it.copy(work = null) }
            } catch (e: Throwable) { // (the browser's own errors are no Exceptions)
                end(e)
            } finally {
                isWorking = false
                cancellable = null
                answer = null
                show()
                looks.update { it + 1 }
            }
        }
    }

    private suspend fun work(edition: MirrorEdition, offered: Release) {
        // What is there now: the cable may be in another FM-1 since
        val told = says.value
        val before = fm1Now(edition, told)
        val was = if (before.isUpdating) begunOf(edition) else null
        val release = was?.release ?: offered
        val needsSounds = if (before.isUpdating) was?.sounds == SoundsPlan.ADD else before.maker != FirmwareMaker.SPOOL8

        step(UpdateStep.DOWNLOADING, canCancel = true) { it.copy(release = release, progress = 0f) }
        val files = fetch(release, edition, needsSounds)

        if (!before.isUpdating) save(before, edition, release)

        step(UpdateStep.INSTALLING)
        fm1.use(LineUse.ALONE) {
            // (in its own words: what the session was told may be of another one)
            val now = tools.identify(this, told.copy(firmware = null))
            if (now == null || !now.isStill(before)) throw Ended(CHANGED, AS_IT_WAS)
            whyNot(now, transport == ActiveFm1Transport.USB)?.let { throw Ended(it, AS_IT_WAS) }
            val plan = was?.sounds ?: sounds.plan(this, now, edition)
            // (it's the one that the FM-1 waits for, by what this app remembers or the person says)
            val isChosen = now.isUpdating && waiting?.appEnd == null
            if (isChosen && begun.known.size != 1) begun.forgetLast()
            val saved = was?.backups.orEmpty() + _state.value.work?.backups.orEmpty().map { it.id }
            val installed = installed(files, begun.of(CutOffInstall(edition, release, plan, saved.distinct())), isChosen)
            requireToRun(release, files.firmware.identity, installed)
            putBack(edition, plan, files, installed)
        }
        fetched = null
    }

    /** It says so itself, once more: by its build, or the package's name, or the start of that when its first start takes long. */
    private suspend fun Fm1Line.requireToRun(release: Release, identity: String, installed: Installed?) {
        val now = tools.identify(this, SessionSays())
        val says = now?.identity
        if (says == null) throw Ended(InstallProblem.NO_RETURN.unchanged, IF_NOT)
        if (now.isUpdating) throw Ended(InstallProblem.NO_RETURN.text, WAITS)
        val isIt = if (now.build != null) now.build == release.build else {
            says == identity || (says == installed?.identity && identity.startsWith(says))
        }
        if (!isIt) throw Ended(InstallProblem.OTHER_IDENTITY.text, null)
    }

    private suspend fun fm1Now(edition: MirrorEdition, told: SessionSays): Fm1Firmware {
        if (fm1.transport.value == ActiveFm1Transport.NONE) throw Ended(InstallProblem.NOT_FOUND.text, AS_IT_WAS)
        if (fm1.transport.value != ActiveFm1Transport.USB) throw Ended(InstallProblem.NEEDS_CABLE.text, AS_IT_WAS)
        val first = identified(told) ?: throw Ended(InstallProblem.NOT_FOUND.text, AS_IT_WAS)
        val seen = if (first.isLeaving) whatComesBack() else first
        see(seen)
        val now = seen.firmware
        whyNot(now, isOnCable = true, waiting)?.let { throw Ended(it, AS_IT_WAS) }
        if (first.isLeaving && !now.isUpdating) throw Ended(InstallProblem.ANOTHER_FINISHED.unchanged, null)
        if (isAnothers && (!now.isUpdating || edition !in _state.value.editions)) throw Ended(InstallProblem.ANOTHER_FM1.text, WAITS)
        isAnothers = false
        if (edition !in _state.value.editions) throw Ended(OTHER_EDITION, AS_IT_WAS)
        return now
    }

    private suspend fun whatComesBack(): Seen {
        repeat(COMES_BACK) {
            pause(2_000)
            try {
                identified(says.value)?.let { return it }
            } catch (_: LineLostException) {
                // (it restarts)
            } catch (_: LineBusyException) {
                // (the session links with it)
            }
        }
        throw Ended(InstallProblem.NO_RETURN.unchanged, IF_NOT)
    }

    /** The FM-1 that was looked at, and saved. */
    private fun Fm1Firmware.isStill(before: Fm1Firmware): Boolean =
        isUpdating == before.isUpdating && edition == before.edition && (isUpdating || version == null || version == before.version)

    private class Fetched(
        val build: Int,
        val edition: MirrorEdition,
        val firmware: FirmwarePackage,
        val resources: FirmwareResources,
        /** Null when they weren't asked for. */
        val sounds: Map<String, ByteArray>?,
    )

    /** All that the install needs, whole and checked: from here on the site isn't needed. */
    private suspend fun fetch(release: Release, edition: MirrorEdition, needsSounds: Boolean): Fetched {
        fetched?.let { if (it.build == release.build && it.edition == edition && (!needsSounds || it.sounds != null)) return it }
        val hosted = release.filesOf(edition)
        val extra = if (needsSounds) hosted.sounds else emptyList()
        val main = hosted.firmware.size + hosted.resources.size
        val all = (main + extra.sumOf { it.file.size }).toFloat()
        fun came(bytes: Float) = step(UpdateStep.DOWNLOADING, canCancel = true) { it.copy(progress = (bytes / all).coerceIn(0f, 1f)) }
        return withContext(elsewhere) {
            val files = feed.fetch(release, edition) { came(it * main) }
            val firmware = FirmwarePackage.of(files.firmware)
            val resources = FirmwareResources.of(files.resources)
            firmware.requireToBe(edition, release.version, resources, build = release.build)
            var before = main
            val sounds = extra.associate { sound ->
                sound.name to feed.fetch(sound.file) { came((before + it).toFloat()) }.also { before += sound.file.size }
            }
            Fetched(release.build, edition, firmware, resources, sounds.takeIf { needsSounds })
        }.also { fetched = it }
    }

    /**
     * What is on the FM-1 into the library: first what its firmware gives, which SPOOL-8 takes back, then before a first install all
     * of its memory, which brings that firmware back. One of them is enough to go on. With none, the person says whether to.
     */
    private suspend fun save(now: Fm1Firmware, edition: MirrorEdition, release: Release) {
        step(UpdateStep.SAVING, canCancel = true) { it.copy(progress = 0f, backups = emptyList(), notSaved = null, copies = emptyMap()) }
        val name = listOfNotNull(now.name, now.version).joinToString(" ")
        val before = "SPOOL-8 ${release.version}"
        val givesItsOwn = now.maker == FirmwareMaker.SPOOL8 || now.maker == FirmwareMaker.FM1_BASE
        val whole = wholeCopyOf(now)
        var why = "The app can't save what ${now.name} keeps on the FM-1."
        if (givesItsOwn || whole != null) fm1.use(LineUse.ALONE) {
            if (givesItsOwn) {
                try {
                    val file = backup.save(this) { part ->
                        step(UpdateStep.SAVING, canCancel = true) { it.copy(progress = part, detail = if (whole != null) ITS_OWN else null) }
                    }
                    val holds = withContext(elsewhere) { backup.contentsOf(file) }
                    keep(NewEntry(EntryKind.BACKUP, name, now.name, now.version, now.edition, holds.inWords(), savedBefore = before, format = holds.format), file)
                } catch (e: BackupException) {
                    why = e.message ?: why
                    step(UpdateStep.SAVING) { it.copy(notSaved = ONLY_WHOLE) }
                }
            }
            if (whole != null) {
                try {
                    val copied = whole.copy(this) { detail, progress, canCancel ->
                        step(UpdateStep.SAVING, canCancel) { it.copy(progress = progress, detail = detail) }
                    }
                    val entry = withContext(elsewhere) { copied.entry(name) }
                    keep(entry.copy(savedBefore = before), copied.bytes)
                    whole.away?.let { throw Ended(it, null) }
                } catch (e: CancellationException) {
                    leftAway = whole.away
                    throw e
                } catch (e: NoCopyException) {
                    if (whole.away != null) throw Ended(e.message, null)
                    why = e.message
                    step(UpdateStep.SAVING) { it.copy(notSaved = "There is no full backup: ${now.name} can only come back from its own installer.") }
                }
            }
        }
        if (_state.value.work?.backups?.isNotEmpty() == true) return
        step(UpdateStep.SAVING) { it.copy(notSaved = null) }
        val notice = noticeOf(now, edition, release) ?: InstallNotice.OTHER_FIRMWARE
        val question = UpdateQuestion(why, if (notice == InstallNotice.KEEPS_ALL) KEEPS_BUT else notice.text)
        val said = CompletableDeferred<Boolean>().also { answer = it }
        step(UpdateStep.SAVING) { it.copy(question = question, progress = null, detail = null) }
        val isYes = said.await()
        answer = null
        step(UpdateStep.SAVING) { it.copy(question = null) }
        if (!isYes) throw No()
    }

    private suspend fun keep(what: NewEntry, file: ByteArray) {
        val entry: LibraryEntry = library.add(what, file)
        step(UpdateStep.SAVING) { it.copy(backups = it.backups + entry, progress = 1f, detail = null) }
    }

    private fun BackupContents.inWords(): List<String> = listOfNotNull(
        countOf(projects.size, "project"), countOf(presets, "preset"), countOf(kits, "kit"), countOf(samples?.size ?: 0, "sample"),
    )

    private fun countOf(n: Int, what: String): String? = if (n == 0) null else "$n $what" + if (n == 1) "" else "s"

    /**
     * Null when it was cancelled just as the FM-1 went into its update mode: the installer then goes on to the end, and the
     * FM-1 says what came of it.
     */
    private suspend fun Fm1Line.installed(files: Fetched, begun: BegunInstalls, isChosen: Boolean): Installed? = supervisorScope {
        var isPast = false
        val run = async {
            tools.install(this@installed, files.firmware, files.resources, begun, isChosen) {
                isPast = isPast || !it.canCancel
                show(it)
            }
        }
        cancellable = run
        try {
            run.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!isPast) throw e
            null
        } finally {
            cancellable = null
        }
    }

    private fun show(install: InstallProgress) {
        val step = when (install.step) {
            InstallStep.CHECKING, InstallStep.RESTARTING_TO_UPDATE, InstallStep.WRITING -> UpdateStep.INSTALLING
            InstallStep.RESTARTING -> UpdateStep.RESTARTING
            InstallStep.RESOURCES -> UpdateStep.PUTTING_BACK
        }
        step(step, install.canCancel) { it.copy(progress = install.progress, detail = install.step.text) }
    }

    private suspend fun Fm1Line.putBack(edition: MirrorEdition, plan: SoundsPlan, files: Fetched, installed: Installed?) {
        val missing = installed?.missing?.message
        if (plan != SoundsPlan.NONE) step(UpdateStep.PUTTING_BACK) { it.copy(progress = null, detail = ADDING_SOUNDS) }
        val note = sounds.putBack(this, edition, plan, files.sounds.orEmpty()) { part ->
            step(UpdateStep.PUTTING_BACK) { it.copy(progress = part, detail = ADDING_SOUNDS) }
        }
        step(UpdateStep.DONE) {
            it.copy(progress = null, detail = null, notes = listOfNotNull(missing, note), isPartMissing = missing != null)
        }
    }

    private fun step(step: UpdateStep, canCancel: Boolean = false, change: (UpdateWork) -> UpdateWork = { it }) = _state.update {
        val work = it.work ?: return@update it
        it.copy(work = change(work.copy(step = step, canCancel = canCancel)))
    }

    /** What went wrong, in words, and how that leaves the FM-1. */
    private fun end(e: Throwable) {
        val problem = (e as? InstallException)?.problem
        if (problem == InstallProblem.ANOTHER_FM1) isAnothers = true
        // (that restart was the one before's: this install hasn't begun)
        val step = if (problem == InstallProblem.ANOTHER_FINISHED) UpdateStep.DOWNLOADING else _state.value.work?.step
        val (error, leaves) = when (e) {
            is Ended -> e.message to e.leaves
            is InstallException -> e.message to when {
                e.isInUpdateMode -> WAITS
                e.problem == InstallProblem.NO_RETURN -> IF_NOT
                // (those say themselves that nothing was changed)
                e.problem == InstallProblem.OTHER_IDENTITY || e.problem == InstallProblem.REFUSED -> null
                e.problem.unchanged != e.problem.text -> null
                else -> AS_IT_WAS
            }
            is LineBusyException -> InstallProblem.BUSY.text to AS_IT_WAS
            is LineLostException -> when {
                step == UpdateStep.SAVING -> LOST_SAVING to AS_IT_WAS
                step == UpdateStep.RESTARTING || step == UpdateStep.PUTTING_BACK -> InstallProblem.NO_RETURN.unchanged to IF_NOT
                else -> InstallProblem.NOT_FOUND.text to AS_IT_WAS
            }
            is FetchException, is LibraryException -> e.message to AS_IT_WAS
            else -> FAILED to if (step != null && step > UpdateStep.SAVING) null else AS_IT_WAS
        }
        show {
            val work = it.work ?: return@show it
            val ended = work.copy(error = error, leaves = leaves, canCancel = false, question = null, detail = null)
            it.copy(work = ended.copy(step = step ?: work.step))
        }
    }

    private class Ended(override val message: String, val leaves: String?) : Exception(message)

    /** The person's. */
    private class No : Exception()

    internal companion object {
        private const val LOOKS = 3

        /** An FM-1 that restarts is asked so many times, 2 s apart. */
        private const val COMES_BACK = 20

        /** What an FM-1 still says to a question that nobody waits for any more isn't taken for the next one's answer. */
        private const val LATE_ANSWERS = 300L

        /** The session's own link, after the FM-1 is plugged in. */
        private const val LINKS_WITHIN = 4_000L
        private const val NO_ANSWER = "The site couldn't be asked. Try again."
        private const val LOOKING = "Looking at the FM-1"
        private const val ADDING_SOUNDS = "Adding the sounds"
        private const val ITS_OWN = "Copying its projects and samples"

        const val LOST_SAVING = "The FM-1 was disconnected, so there is no backup yet. Connect it and tap Install again."
        const val ONLY_WHOLE = "Its projects are only in the full backup: SPOOL-8 can't take them back one by one."
        const val CHANGED = "This isn't the FM-1 that was looked at before, or it runs something else now. Tap Install again."
        const val OTHER_EDITION = "The FM-1 can only be given the edition it has. Tap Install again."
        const val FAILED = "That didn't work. Try again."
        const val COPY_SAVED = "A copy is saved."
        const val NO_COPY = "The copy couldn't be saved. Try again."

        const val AS_IT_WAS = "Your FM-1 is as it was."
        const val WAITS = "Your FM-1 isn't damaged. It waits for the rest of the install, and plays again when that is done."
        const val IF_NOT = "If it doesn't play then, connect it and tap Install again."
        const val KEEPS_BUT = "The install keeps your projects, presets and samples. But if something goes wrong, nothing brings them back."
    }
}
