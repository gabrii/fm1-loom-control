package com.gabrii.spool8.mirror

import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.update.Fm1Firmware
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How the mirror is doing, for the screen that shows it. */
enum class MirrorStatus {
    OFF,

    /** Asked for: nothing to show yet, or no FM-1 is linked. */
    WAITING,
    RUNNING,

    /** The FM-1's firmware is an earlier one: without a mirror, or from before the releases had their pages on the site. */
    NOT_IN_FIRMWARE,

    /** The pages of the FM-1's firmware are on their way from the site. */
    FETCHING,

    /** They couldn't be fetched: no network, say. It's tried again by itself, and at once with [ScreenMirror.tryAgain]. */
    NOT_FETCHED,

    /** The FM-1's firmware is from after this app, which can't draw its pages. */
    APP_TOO_OLD,

    /** The FM-1's firmware is in no release, and not the one that this app was built with. */
    UNKNOWN_FIRMWARE,

    /** The pages are there and don't run. */
    FAILED,

    /** This build of the app has no mirror. */
    NOT_IN_APP,
}

/**
 * The FM-1's screen in the app. The FM-1 sends no picture: its own pages run here ([MirrorCore]) on the values they
 * read, which the FM-1 sends once and then again when they change. Which ones those are the pages find out as they draw,
 * so only what the open page shows is ever asked for.
 *
 * The pages have to be those of the firmware that the FM-1 runs. So they are the app's own when that is the version it was
 * built with, else the release's ([hosted]), and the app's own again when those can't be had and the FM-1's values fit them:
 * firmware that was never released, or no network.
 *
 * It is on while someone looks at it ([show]). Everything here happens on the engine's thread.
 */
class ScreenMirror(
    /** Sends a command to the FM-1. */
    private val send: (cmd: Int, args: IntArray) -> Unit,
    private val load: (MirrorEdition, (MirrorCore?) -> Unit) -> Unit = ::loadMirrorCore,
) {
    private val _picture = MutableStateFlow(MirrorPicture())
    val picture: StateFlow<MirrorPicture> = _picture.asStateFlow()

    private val _status = MutableStateFlow(MirrorStatus.OFF)
    val status: StateFlow<MirrorStatus> = _status.asStateFlow()

    /** Where the pages of other firmware than the app's own come from, with [onFirmware]. Without it there are only the app's own. */
    var hosted: HostedCores? = null
        set(value) {
            field = value
            dropSite()
            restart()
        }

    private var isShown = false
    private var isLinked = false
    private var isInFirmware = false

    /** It says what it runs ([firmware]), if not yet. */
    private var tellsVersion = false
    private var firmware: Fm1Firmware? = null

    /** The app's own, those that were asked for. */
    private val cores = HashMap<MirrorEdition, MirrorCore?>()
    private var loading: MirrorEdition? = null

    /** The release's: it stays while the link comes and goes, until an FM-1 runs something else. */
    private var site: Site? = null

    /** The one that draws. */
    private var core: MirrorCore? = null
    private var askedMs = Long.MIN_VALUE

    /** There is no core for what the FM-1 answered: it's only asked again when that changes. */
    private var isHeldUp = false
    private var waitingSinceMs = 0L
    private var lastMs = 0L
    private val times = FrameTimes()
    private var failed = 0

    /** The core of a release, or why there is none (yet). */
    private class Site(val firmware: Fm1Firmware, val edition: MirrorEdition) {
        /** WAITING while it's looked for on this device. */
        var status = MirrorStatus.WAITING
        var core: MirrorCore? = null
        var tries = 0
        var againMs = Long.MAX_VALUE
    }

    /** Shown on a screen, or not any more: then the FM-1 stops sending. */
    fun show(shown: Boolean) {
        if (shown == isShown) return
        isShown = shown
        if (!shown && isLinked && isInFirmware) send(LcpConstants.CMD_WATCH, intArrayOf(0))
        if (shown) {
            forgetMissing()
            forgetFailure()
        }
        restart()
    }

    /** The FM-1 said hello, with what its firmware can do. */
    fun onLinked(caps: Int) {
        isLinked = true
        isInFirmware = caps and LcpConstants.CAP_MIRROR != 0
        tellsVersion = caps and LcpConstants.CAP_VERSION != 0
        firmware = null
        restart()
    }

    /** What the FM-1 runs, when it has said so, or null. The same again changes nothing. */
    fun onFirmware(runs: Fm1Firmware?) {
        if (runs == firmware || !isLinked) return
        firmware = runs
        if (hosted != null) restart()
    }

    fun onUnlinked() {
        isLinked = false
        firmware = null
        restart()
    }

    /** The FM-1 said hello again on a link that was silent: it may have dropped its side meanwhile, the mirror with it. */
    fun onHelloAgain() {
        if (core != null) send(LcpConstants.CMD_WATCH, intArrayOf(STILL_ON))
    }

    /** The person asks for the pages that couldn't be had once more. */
    fun tryAgain() {
        if (core != null) return
        val isForgotten = forgetMissing()
        if (forgetFailure() || isForgotten) restart()
    }

    /** One of the app's own that did not load is loaded anew: a browser may have been offline. False when there is none. */
    private fun forgetMissing(): Boolean = cores.entries.removeAll { it.value == null }

    /** What the site didn't have, or what didn't come from it, is asked for anew. False when there is nothing to. */
    private fun forgetFailure(): Boolean {
        val its = site ?: return false
        if (its.core != null || its.status == MirrorStatus.WAITING || its.status == MirrorStatus.FETCHING) return false
        dropSite()
        return true
    }

    private fun dropSite() {
        site?.let { close(it) }
        site = null
    }

    private fun close(its: Site) {
        val old = its.core ?: return
        its.core = null
        if (core === old) core = null
        old.close()
    }

    private fun restart() {
        core = null
        askAgain()
        // (the last picture stays while the link comes back)
        if (!isShown) _picture.value = MirrorPicture()
        _status.value = when {
            !isShown -> MirrorStatus.OFF
            isLinked && !isInFirmware -> MirrorStatus.NOT_IN_FIRMWARE
            else -> MirrorStatus.WAITING
        }
    }

    /** With the next [tick], for a core that is there now: the FM-1's clock is in the answer. */
    private fun askAgain() {
        askedMs = Long.MIN_VALUE
        isHeldUp = false
    }

    fun onMessage(msg: Int, body: ByteArray, nowMs: Long) {
        if (!isShown) return
        if (msg == LcpConstants.MSG_MIRROR_INFO) {
            onInfo(body, nowMs)
        } else {
            core?.feed(msg, body)
        }
    }

    private fun onInfo(body: ByteArray, nowMs: Long) {
        if (body.size < INFO_BYTES) return
        if (body[2].toInt() == 0) { // off there: the answer to turning it off, or the FM-1 forgot
            if (core != null) restart()
            return
        }
        core?.let {
            if (it.feed(LcpConstants.MSG_MIRROR_INFO, body) != MirrorCore.Fed.RUNNING) restart()
            return
        }
        val edition = if (body[7].toInt() and INFO_SD_CARD != 0) MirrorEdition.SD_CARD else MirrorEdition.STANDARD
        if (edition in cores) choose(edition, body, nowMs) else loadOwn(edition)
    }

    private fun loadOwn(edition: MirrorEdition) {
        if (loading == edition) return
        loading = edition
        isHeldUp = true
        load(edition) {
            cores[edition] = it
            loading = null
            if (core == null) askAgain()
        }
    }

    /** Starts the pages for what the FM-1 runs, or says why there are none. */
    private fun choose(edition: MirrorEdition, info: ByteArray, nowMs: Long) {
        val own = cores[edition]
        val source = hosted
        val runs = firmware
        if (source != null && tellsVersion && runs == null) return holdUp(MirrorStatus.WAITING)
        val isOwn = own != null && runs?.build != null && own.build == runs.build
        if (isOwn && start(own, info, nowMs)) return
        val its = if (source != null && runs?.build != null) siteFor(source, runs, edition) else null
        if (its?.status == MirrorStatus.WAITING) return holdUp(MirrorStatus.WAITING)
        its?.core?.let { if (start(it, info, nowMs)) return }
        // (the app's own do as long as the release's are on their way)
        if (!isOwn && own != null && start(own, info, nowMs)) return
        holdUp(
            when {
                its != null -> its.status
                own == null -> MirrorStatus.NOT_IN_APP
                tellsVersion -> MirrorStatus.UNKNOWN_FIRMWARE
                else -> MirrorStatus.NOT_IN_FIRMWARE
            },
        )
    }

    private fun holdUp(why: MirrorStatus) {
        isHeldUp = true
        _status.value = why
    }

    /** False when it's for other values than this FM-1's, or has failed. */
    private fun start(its: MirrorCore, info: ByteArray, nowMs: Long): Boolean {
        its.reset()
        // (its clock goes by the last frame's)
        val fed = if (its.frame(nowMs) < 0) MirrorCore.Fed.FAILED else its.feed(LcpConstants.MSG_MIRROR_INFO, info)
        when (fed) {
            MirrorCore.Fed.RUNNING -> {
                core = its
                waitingSinceMs = nowMs
                times.clear()
                return true
            }
            MirrorCore.Fed.FAILED -> giveUp(its)
            else -> site?.takeIf { it.core === its }?.let {
                close(it)
                it.status = MirrorStatus.UNKNOWN_FIRMWARE // (built by someone from that version's sources)
            }
        }
        return false
    }

    /** A core that failed isn't run again, and the next in order takes its place. */
    private fun giveUp(its: MirrorCore) {
        failed++
        val of = site?.takeIf { it.core === its }
        if (of != null) {
            close(of)
            of.status = MirrorStatus.FAILED
        } else {
            cores.entries.firstOrNull { it.value === its }?.setValue(null)
            its.close()
        }
        if (core === its) core = null
    }

    private fun siteFor(source: HostedCores, runs: Fm1Firmware, edition: MirrorEdition): Site {
        site?.let { if (it.firmware == runs && it.edition == edition) return it }
        dropSite()
        return Site(runs, edition).also {
            site = it
            look(source, it)
        }
    }

    private fun look(source: HostedCores, its: Site) {
        its.againMs = Long.MAX_VALUE
        source.find(its.firmware, its.edition) { status, found -> onSite(its, status, found) }
    }

    private fun onSite(its: Site, status: MirrorStatus, found: MirrorCore?) {
        if (site !== its) { // (another FM-1 meanwhile)
            found?.close()
            return
        }
        its.status = status
        its.core = found
        if (status == MirrorStatus.NOT_FETCHED) {
            its.againMs = lastMs + AGAIN_MS[its.tries.coerceAtMost(AGAIN_MS.lastIndex)]
            its.tries++
        }
        when {
            !isShown -> Unit
            core == null -> askAgain()
            found != null -> restart()
        }
    }

    /** Every frame: draws what changed, and asks for what the page needs besides. */
    fun tick(nowMs: Long) {
        lastMs = nowMs
        if (!isShown || !isLinked || !isInFirmware) return
        val its = site
        val source = hosted
        if (its != null && source != null && nowMs >= its.againMs) look(source, its)
        val running = core
        if (running == null) {
            if (!isHeldUp && (askedMs == Long.MIN_VALUE || nowMs - askedMs >= ASK_AGAIN_MS)) {
                askedMs = nowMs
                send(LcpConstants.CMD_WATCH, intArrayOf(1))
            }
            return
        }
        val since = TimeSource.Monotonic.markNow()
        val words = running.frame(nowMs)
        times.add(nowMs, since.elapsedNow().inWholeMicroseconds.toInt())
        if (words < 0) {
            giveUp(running)
            restart()
            return
        }
        if (words > 0) {
            _picture.value = _picture.value.with(running.list, words)
            _status.value = MirrorStatus.RUNNING
        }
        for (i in 0 until MOST_ASKS) {
            val args = running.ask() ?: break
            send(LcpConstants.CMD_WATCH, IntArray(args.size) { args[it].toInt() and 0x7F })
        }
        // (nothing comes for so long: the FM-1 forgot, after a restart say)
        if (!running.isWaiting()) {
            waitingSinceMs = nowMs
        } else if (nowMs - waitingSinceMs >= START_OVER_MS) {
            restart()
        }
    }

    /**
     * A page with a made-up song on it, in [theme] (its 48 bytes): what the FM-1's screen would look like, drawn by the app's own
     * pages with or without an FM-1. Gives [then] null where this build of the app has none. It's the core of the edition that the
     * FM-1 isn't: each has one FM-1's state.
     */
    fun sample(page: Int, theme: ByteArray, then: (MirrorPicture?) -> Unit) {
        val edition = MirrorEdition.entries.first { cores[it] == null || cores[it] !== core }
        withOwn(edition) { its ->
            val words = if (its != null && its !== core && its.sample(page, theme)) its.frame(lastMs) else 0
            then(if (words > 0) MirrorPicture().with(its!!.list, words) else null)
        }
    }

    private fun withOwn(edition: MirrorEdition, then: (MirrorCore?) -> Unit) {
        val its = cores[edition]
        if (its != null) return then(its)
        load(edition) {
            // (one that the FM-1's screen has loaded meanwhile stays)
            then(cores[edition] ?: it?.also { loaded -> cores[edition] = loaded })
        }
    }

    /** How its core does on this device. */
    fun facts(): MirrorFacts {
        val took = times.ofLastMinute(lastMs)
        return MirrorFacts(
            isHosted = core != null && core === site?.core,
            frames = took.size,
            meanUs = if (took.isEmpty()) 0 else (took.sumOf { it.toLong() } / took.size).toInt(),
            p95Us = if (took.isEmpty()) 0 else took[(took.size - 1) * 95 / 100],
            failed = failed,
        )
    }

    private companion object {
        const val STILL_ON = 10 // (2 to 9 are the core's own questions)
        const val INFO_BYTES = 8
        const val INFO_SD_CARD = 0x10
        const val ASK_AGAIN_MS = 500L // (its answer is lost when much else is on its way: just after the hello)
        const val START_OVER_MS = 5000L
        const val MOST_ASKS = 128 // (a frame: as many as there are slots)

        /** After each time that a release's pages couldn't be fetched, and then always the last. */
        val AGAIN_MS = longArrayOf(5_000, 15_000, 30_000, 60_000, 120_000, 300_000)
    }
}
