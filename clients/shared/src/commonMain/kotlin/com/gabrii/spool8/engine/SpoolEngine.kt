package com.gabrii.spool8.engine

import com.gabrii.spool8.mirror.ScreenMirror
import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.protocol.LcpConstants.Rgb8
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.ThemeSlots
import com.gabrii.spool8.theme.ThemeWriter
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.LinkedFirmware
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardware MIDI output ports matching TouchOSC v0.9 Connections 1 (APC Control) & 2 (FM-1).
 */
interface MidiTransportSink {
    fun sendToApcControl(message: ByteArray)
    fun sendToApcControlBatch(messages: ByteArray) = sendToApcControl(messages)
    fun sendToFm1(message: ByteArray)
    fun isFm1TransportReady(): Boolean
}

/**
 * Pure Kotlin, deterministic port of `tools/touchosc/spool_8_v09.lua`.
 *
 * All timing comes from the caller-supplied monotonic clock (`nowMs`) so the entire controller
 * state machine (LCP v1 sync, APC 5x8 RGB pad matrix & soft buttons, 3s delete / green create
 * guards, 16-step drum sequencer with color averaging + playhead auto-follow, discrete knob
 * quantization, 1-click latching sustain, 24 dB/s meter ballistics, BPM unison blink, keepalive)
 * is 100% unit-testable off-device.
 */
class SpoolEngine(
    private val sink: MidiTransportSink,
    initialConfig: SpoolConfig = SpoolConfig(),
    initialReqId: Int = 0,
) {
    private var cfg: SpoolConfig = initialConfig

    /** The FM-1's screen, shown in the app. */
    /** The FM-1's own screen is on this one: the header names its page. */
    var isFm1ScreenShown: Boolean = false

    val mirror: ScreenMirror = ScreenMirror(send = { cmd, args -> if (sink.isFm1TransportReady()) sendLcp(cmd, *args) })

    private val linkedFirmware = LinkedFirmware(send = { cmd -> if (sink.isFm1TransportReady()) sendLcp(cmd) })

    private val themeSlots = ThemeSlots(
        ask = { slot -> if (sink.isFm1TransportReady()) sendLcp(LcpConstants.CMD_THEME, LcpConstants.THEME_READ + slot) },
    )

    private val themeWriter = ThemeWriter(send = { args -> sendLcp(LcpConstants.CMD_THEME, *args) })
    private val _themes = MutableStateFlow(Fm1Themes())

    /** The FM-1's theme slots, for the page that changes them. */
    val themes: StateFlow<Fm1Themes> = _themes.asStateFlow()

    fun readThemesAgain() = themeSlots.readAgain()

    fun showTheme(draft: FmTheme?, nowMs: Long) {
        themeWriter.show(draft)
        if (link == LinkStatus.LINKED) themeWriter.tick(nowMs)
    }

    fun keepTheme(theme: FmTheme, slot: Int, then: (Boolean) -> Unit) = themeWriter.keep(theme, slot, then)

    private fun tellThemes() {
        val all = themeSlots.all()
        _themes.value = when {
            link == LinkStatus.OFFLINE || link == LinkStatus.LINKING -> Fm1Themes()
            caps and LcpConstants.CAP_THEME == 0 -> Fm1Themes(Fm1Themes.Status.OLD_FIRMWARE, Themes.originals.map { it.theme }, themeIx)
            all == null -> Fm1Themes(Fm1Themes.Status.READING, shown = themeIx)
            else -> Fm1Themes(Fm1Themes.Status.READY, all, themeIx)
        }
    }

    /** What the linked FM-1 runs, null while none is or it hasn't told yet. */
    val firmware: StateFlow<Fm1Firmware?> get() = linkedFirmware.firmware

    // --- Link & firmware metadata ---
    private var link: LinkStatus = LinkStatus.OFFLINE
    private var fwMaj: Int = 0
    private var fwMin: Int = 0
    private var caps: Int = 0
    private var kitNote0: Int = 36
    private var projGen: Int = -1
    private var projSlot: Int = 127
    private var rev: Int = 0
    private var reqId: Int = initialReqId.coerceIn(0, 126)
    private var pendingHelloReqId: Int = 0
    private var prevHelloReqId: Int = 0
    private var inSnap: Boolean = false
    private var snapStartMs: Long = 0L
    private var themeIx: Int = 2
    private var batteryBars: Int? = null

    // --- Timers ---
    private var lastRxMs: Long = 0L
    private var lastSyncRxMs: Long = 0L
    private var lastHelloMs: Long = -10_000L
    private var lastTickNowMs: Long = 0L
    private var pingSentMs: Long = 0L
    private var pingCount: Int = 0
    private var rxCount: Long = 0L
    private var playStartMs: Long = 0L
    private var playBeatOn: Boolean = false
    private var susBlinkOn: Boolean = true
    private var susBlinkMs: Long = 0L
    private var pendingMuteReqId: Int = 0
    private var undoReqId: Int = 0
    private var muteHoldoffUntilMs: Long = 0L

    // --- Track & page selection (1-based 1..8 matching Lua semantics) ---
    private var uiTrack: Int = 1
    private var instTrack: Int = 1
    private var dsound: Int = 1
    private var r2Page: Int = 10

    private data class TrackModel(
        var ch: Int,
        var midiOut: Int,
        var eng: Int,
        var kslot: Int,
        var rgb: Rgb8,
        var apc: Int,
        var pkind: Int,
        var pid: Int,
        var name: String,
        var kitNote0: Int = 36,
    )

    private data class ParamModel(
        var trk: Int = 0,
        var avail: Boolean = false,
        var relOnly: Boolean = false,
        var bipolar: Boolean = false,
        var live: Boolean = false,
        var isPages: Boolean = false,
        var isList: Boolean = false,
        var isGlobal: Boolean = false,
        var lo: Int = 0,
        var hi: Int = 127,
        var valRaw: Int = 0,
        var liveVal: Int = LcpConstants.NONE14,
        var name: String = "—",
        var txt: String = "—",
    )

    private val tracks = Array(8) { idx -> defaultTrack(idx, shownTheme()) }
    private val pats = IntArray(8)
    private val patCued = arrayOfNulls<Int>(8)
    private val patUsed = IntArray(8)
    // Aux patterns for [COND (8), THROW (9), WEAVE (12), MOD (13)]
    private val auxPats = IntArray(4) { i -> if (i == 3) LcpConstants.NONE7 else 0 }
    private val auxPatCued = arrayOfNulls<Int>(4)
    private val auxPatUsed = IntArray(4)
    // Dynamic Pad 8 alias: when Algorithm scrolls past T8 to COND/THROW/WEAVE/MOD, Pad 8 turns lime and aliases it
    private var pad8AuxTrack0: Int? = null
    private var pendingDirectTrackSelect0: Int = -1
    private val params = Array(16) { ParamModel() }

    // --- Scenes ---
    private var sceneMask: Long = 0L
    private var sceneCount: Int = 0
    private var sceneActive: Int = 0
    private var sceneCued: Int? = null
    private var scenePolicy: Int = 0
    private var scenePage: Int = 0

    // --- Transport & recording ---
    private var play: Int = 0
    private var rec: Int = 0
    private var rmode: Int = 0
    private var cin: Int = 0
    private var clk: Int = 0
    private var songOn: Boolean = false
    private var bpmX10: Int = 1200

    // --- Mutes ---
    private var noteMute: Int = 0
    private var soloMask: Int = 0
    private val mixMute = IntArray(8)
    private var kitNoteMute: Int = 0
    private var kitAudioMute: Int = 0

    // --- Raw live meters & drum hits (no artificial decay/drag) ---
    private val meters = DoubleArray(8)
    private val drumFlash = HashMap<Int, Long>()

    // --- Drum 16-step sequencer ---
    private data class HeldDrum(val pad: Int, val d: Int)

    private val heldDrumStack = ArrayList<HeldDrum>()
    private var drumPage: Int = 0
    private var drumPatLen: Int = 16
    private val drumMasks = IntArray(11)
    private var drumPlayStep: Int = -1
    private var drumFollowPlayhead: Boolean = true

    // --- Track 16-step sequencer (Rows 3–4 mirror of FM-1 P_STEPS) ---
    private data class HeldStep(val trk0: Int, val page: Int, val stepOfs: Int)

    private var trackSeqPage: Int = 0
    private var trackPatLen: Int = 16
    private var trackStepMask: Int = 0
    private var trackTailMask: Int = 0
    private var trackHeldMask: Int = 0
    private var trackPlayStep: Int = -1
    private var trackFollowPlayhead: Boolean = true
    private val heldStepPads = HashMap<Int, HeldStep>()

    // --- Exclusive Middle-2-Row view (Rows 3-4) & Create/Delete guards ---
    private var middleView: MiddleView = MiddleView.METERS

    /** Pattern, bar and scene pads: picking, creating, deleting and copying ([SlotClipboard]). */
    private val slots = SlotClipboard()
    private var condCrossed = false // (the last copy: between a synth and the conductor)

    /** The upper pads' mode to go back to when the sequencer (which shows the bars there) is left. */
    private var padModeBeforeSeq: PadMode? = null

    // --- What just happened, over the footer for a moment ---
    private var notice: String = ""
    private var noticeUntilMs: Long = 0L

    // --- The SEL list the FM-1 has open, mirrored ---
    private var menu: MenuUi? = null
    private var menuClosing: Int = 0
    // What the row or knob last asked about can be set to; and a drag's place that is still to be sent
    private var options: OptionsUi? = null
    private var askedRow: Int = -1
    private var askReqId: Int = 0
    private var pendingPick: Int? = null
    private var lastPickMs: Long = 0L
    private val menuTitles = HashMap<Int, String>() // by depth, down to the open one
    private var lastAskMs: Long = 0L

    // --- The pages SELECT turns, by name; and one just picked here, shown as such until the FM-1 is there ---
    private val pageNames = PageNames(ask = { sendMenuRowAsk(LcpConstants.ROW_PAGES) })
    private var pages = PagesUi()
    private var pickedPage: Int? = null
    private var pickedPageUntilMs: Long = 0L
    private var fxReqId: Int = 0

    // --- Hold-SOLO / Hold-MUTE / Hold-REC modifiers & Shift tap-to-cycle ---
    private var soloHeld: Boolean = false
    private var soloUsed: Boolean = false
    private var muteHeld: Boolean = false
    private var recHoldBtn: Int = 0
    private var recHoldDownMs: Long = 0L
    private var recHoldActive: Boolean = false
    private var recHoldUsed: Boolean = false
    private var shiftDownMs: Long = 0L
    private var shiftUsed: Boolean = false

    // --- Discrete-option knob quantization, USB/BLE delta coalescing, & active touch highlight (0..15) ---
    private val knobAccum = IntArray(8)
    private val knobKey = Array(8) { "" }
    private val pendingParamDelta = IntArray(16)
    private val lastParamDeltaMs = LongArray(16)
    private val pendingParamTrack = IntArray(16)
    private val knobTouchedUntilMs = LongArray(16)

    // --- Local latching sustain & fixed key velocity ---
    private data class HeldNote(val ch: Int, val pitch: Int, val d: Int = 0)

    private var susState: SustainState = SustainState.OFF
    private val sustainedKeys = ArrayList<HeldNote>()
    private var fixedVelocity: Boolean = false

    // --- Local APC state (FREE/Home = 4-row meters & view pagination, SCENES, or DRUMS) ---
    private var padMode: PadMode = PadMode.SCENES
    private var shift: Boolean = false
    private val heldPads = HashMap<Int, HeldNote>()
    private val heldKeys = HashMap<Int, HeldNote>()

    // --- Diff caches, USB MIDI LED batch buffer & dirty flags ---
    private val ledCache = HashMap<Int, Int>()
    private val btnCache = HashMap<Int, Int>()
    private val apcTxBuf = ByteArray(256)
    private var apcTxLen: Int = 0
    private var padsDirty: Boolean = true
    private var uiDirty: Boolean = true
    private var metersDirty: Boolean = false
    private var apcDirty: Boolean = true
    private var footer: String = "Tap link dot to connect FM-1"

    init {
        resetStateTables()
    }

    fun updateConfig(newConfig: SpoolConfig, nowMs: Long) {
        val kitChanged = cfg.kitTrack != newConfig.kitTrack
        val themeChanged = cfg.displayTheme != newConfig.displayTheme
        val stoppedMetersChanged = cfg.showStoppedMeters != newConfig.showStoppedMeters
        cfg = newConfig
        if (kitChanged || themeChanged || stoppedMetersChanged) {
            padsDirty = true
            uiDirty = true
            if (themeChanged) {
                recomputeTrackApcColors()
            }
            if (padsDirty) {
                padsDirty = false
                drawAllHardware(nowMs)
            }
        }
    }

    fun onFm1TransportConnected(nowMs: Long) {
        invalidateLEDs()
        link = LinkStatus.LINKING
        inSnap = false
        pendingHelloReqId = 0
        prevHelloReqId = 0
        pendingParamDelta.fill(0)
        pingSentMs = 0L
        pingCount = 0
        footer = "Linking with FM-1..."
        sendHello(autoSnap = true, nowMs = nowMs)
        drawAllHardware(nowMs)
        padsDirty = false
        uiDirty = true
    }

    fun onFm1TransportDisconnected(reason: String = "FM-1 offline — tap link dot to connect") {
        markDisconnected(reason)
    }

    fun onApcConnected(nowMs: Long) {
        invalidateLEDs()
        drawAllHardware(nowMs)
        padsDirty = false
        uiDirty = true
    }

    fun onApcDisconnected() {
        releaseAllHeld(alsoSustain = false)
        invalidateLEDs() // (drawn again by the next tick: for the picture of it on a large screen)
        uiDirty = true
    }

    fun requestResync(nowMs: Long) {
        if (!sink.isFm1TransportReady()) {
            markDisconnected("FM-1 not connected")
            return
        }
        link = LinkStatus.LINKING
        inSnap = false
        pendingHelloReqId = 0
        prevHelloReqId = 0
        sendHello(autoSnap = true, nowMs = nowMs)
        uiDirty = true
    }

    fun refreshApcLeds(nowMs: Long) {
        invalidateLEDs()
        drawAllHardware(nowMs)
        padsDirty = false
    }

    /** Select an instrument track (1..8) directly from the companion sidebar. */
    fun selectTrack(trackNumber1: Int, nowMs: Long) {
        if (trackNumber1 !in 1..8) return
        if (!sink.isFm1TransportReady()) return
        slots.leave(nowMs)
        pendingDirectTrackSelect0 = trackNumber1 - 1
        when (middleView) {
            MiddleView.DRUM_SEQ -> {
                middleView = MiddleView.METERS
                actionSelectTrack(trackNumber1)
            }

            MiddleView.TRACK_SEQ -> {
                releaseHeldStepPads()
                trackSeqPage = 0
                trackFollowPlayhead = true
                actionSelectTrack(trackNumber1)
                sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, trackNumber1 - 1, 0)
            }

            else -> actionSelectTrack(trackNumber1)
        }
        padsDirty = true
        uiDirty = true
        if (padsDirty) {
            padsDirty = false
            drawAllHardware(nowMs)
        }
    }

    // --- The FM-1's SEL list, tapped on the app's screen instead of turned and pressed on the FM-1 ---

    /** SEL on a row: open it, do it, pick it, or switch it. Other values have only [menuTurn] and [pickOption]. */
    fun menuTap(row: Int) {
        val m = menu ?: return
        val r = m.rows.getOrNull(row) ?: return
        val pressable = when (r.kind) {
            MenuRowKind.ACTION, MenuRowKind.MENU, MenuRowKind.CHOICE -> true
            MenuRowKind.VALUE -> r.opens || r.isSwitch
            MenuRowKind.NOTE, MenuRowKind.HEAD -> false
        }
        if (pressable && !r.isOff) sendLcp(LcpConstants.CMD_MENU_ROW, m.gen, row, 0)
    }

    /** Turn a row's value by [delta]; in the file window, scroll by it. */
    fun menuTurn(row: Int, delta: Int) {
        val m = menu ?: return
        val r = m.rows.getOrNull(row)
        if (delta == 0 || (!m.isFiles && (r == null || r.isOff))) return
        sendLcp(LcpConstants.CMD_MENU_ROW, m.gen, row, s7(delta.coerceIn(-63, 63)))
    }

    /** Ask what a row of the list, or a knob, can be set to; it arrives in [SpoolDashboardState.options]. */
    fun askOptions(row: Int) {
        options = null
        pendingPick = null
        sendAskOptions(row)
        uiDirty = true
    }

    private fun sendAskOptions(row: Int) {
        val knob = row - LcpConstants.ROW_KNOB
        val hasOptions = when {
            row == LcpConstants.ROW_ENGINE -> uiTrack in 1..8
            row == LcpConstants.ROW_SOUND -> hasPresets()
            knob >= 0 -> params[knob].avail
            else -> menu?.rows?.getOrNull(row)?.hasOptions == true
        }
        if (!hasOptions) return
        askedRow = row
        lastAskMs = lastTickNowMs
        askReqId = sendMenuRowAsk(row)
    }

    private fun sendMenuRowAsk(row: Int): Int =
        sendLcp(LcpConstants.CMD_MENU_ROW, menu?.gen ?: 0, row, 0, LcpConstants.MENU_OPTS_ASK)

    /** The track shown has a preset, or a kit. */
    private fun hasPresets(): Boolean = uiTrack in 1..8 && tracks[uiTrack - 1].eng != LcpConstants.EG_MIDI

    /** Set the row or knob asked about to its [value]-th value. A drag sends its latest place, not every one. */
    fun pickOption(row: Int, value: Int, nowMs: Long) {
        val o = options?.takeIf { it.row == row } ?: return
        if (value !in 0..(o.amount?.most ?: (o.names.size - 1))) return
        if (nowMs - lastPickMs < PARAM_DELTA_MIN_INTERVAL_MS * 2) {
            pendingPick = value
        } else {
            sendPick(o, value, nowMs)
        }
    }

    private fun sendPick(o: OptionsUi, value: Int, nowMs: Long) {
        pendingPick = null
        lastPickMs = nowMs
        val knob = o.row - LcpConstants.ROW_KNOB
        val lo = value and 0x7F
        val hi = value shr 7
        when {
            knob >= 0 -> {
                if (o.row < LcpConstants.ROW_ENGINE) knobTouchedUntilMs[knob] = nowMs + LcpConstants.KNOB_TOUCH_HOLD_MS
                sendLcp(LcpConstants.CMD_PARAM_SET, LcpConstants.NONE7, knob, lo, hi)
            }

            o.amount != null -> sendLcp(LcpConstants.CMD_MENU_ROW, menu?.gen ?: return, o.row, 0, 0, lo, hi)
            else -> sendLcp(LcpConstants.CMD_MENU_ROW, menu?.gen ?: return, o.row, 0, value)
        }
        uiDirty = true
    }

    /** One level up; at the top, or on a question ("no"), out of it. */
    fun menuBack() {
        if (menu != null) sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_HOME)
    }

    /** All the way out: one level now, the rest as each one is reported closed. */
    fun menuClose() {
        val m = menu ?: return
        menuClosing = m.depth
        menuBack()
    }

    fun menuConfirm() {
        if (menu?.isQuestion == true) sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_SEL)
    }

    private fun onMenu(msg: ByteArray, nowMs: Long) {
        if (msg.size < 17) return
        val flags = b(msg, 6)
        val gen = b(msg, 7)
        val n = b(msg, 9)
        uiDirty = true
        if (!flagHas(flags, LcpConstants.MF_OPEN) && !flagHas(flags, LcpConstants.MF_ASK)) {
            menu = null
            closeRowOptions()
            menuClosing = 0
            menuTitles.clear()
            return
        }
        val prev = menu
        val depth = b(msg, 8)
        val title = readStr(msg, 15).first
        val isQuestion = flagHas(flags, LcpConstants.MF_ASK)
        val first = u14(b(msg, 11), b(msg, 12))
        if (!isQuestion) {
            menuTitles.keys.removeAll { it >= depth }
            menuTitles[depth] = title
        }
        // Firmware before MENU_OPTS answers each keepalive with the same list under a new number: its rows stay on the
        // screen until they are sent again, instead of blinking
        val sameList = prev != null && (
            prev.gen == gen || (
                nowMs - lastHelloMs < 1500L && prev.title == title && prev.depth == depth && prev.rows.size == n &&
                    prev.first == first
                )
            )
        menu = MenuUi(
            gen = gen,
            title = title,
            depth = depth,
            selected = b(msg, 10),
            rows = List(n) { i -> if (sameList) prev?.rows?.getOrNull(i) else null },
            isQuestion = isQuestion,
            isFiles = flagHas(flags, LcpConstants.MF_FILES),
            first = first,
            total = u14(b(msg, 13), b(msg, 14)),
            path = menuTitles.keys.filter { it < depth }.sorted().map { menuTitles.getValue(it) },
        )
        if (prev?.gen != gen) closeRowOptions()
        if (menuClosing > 0 && prev != null && depth < prev.depth) {
            menuClosing--
            menuBack()
        }
    }

    private fun onMenuRow(msg: ByteArray) {
        val m = menu ?: return
        val row = b(msg, 7)
        if (msg.size < 12 || b(msg, 6) != m.gen || row !in m.rows.indices) return
        val type = b(msg, 8)
        val (name, next) = readStr(msg, 9)
        val kind = MenuRowKind.entries.getOrElse(type and 7) { MenuRowKind.NOTE }
        val item = MenuRowUi(
            index = row,
            kind = kind,
            name = name.trim(),
            value = readStr(msg, next).first.trim(),
            isOff = flagHas(type, LcpConstants.MR_OFF),
            opens = flagHas(type, LcpConstants.MR_OPENS),
            hasOptions = flagHas(type, LcpConstants.MR_LIST) || flagHas(type, LcpConstants.MR_AMOUNT),
            isSwitch = flagHas(type, LcpConstants.MR_LIST) && flagHas(type, LcpConstants.MR_AMOUNT),
        )
        menu = m.copy(rows = m.rows.toMutableList().also { it[row] = item })
        // (a row says its value in words only: where an amount is now has to be asked again)
        if (options?.row == row && options?.amount != null && pendingPick == null) sendAskOptions(row)
        uiDirty = true
    }

    private fun onMenuOptions(msg: ByteArray) {
        if (msg.size < 13) return
        val row = b(msg, 7)
        if (row == LcpConstants.ROW_PAGES) onPageNames(msg)
        if (row != askedRow || (row < LcpConstants.ROW_KNOB && b(msg, 6) != menu?.gen)) return
        val n = b(msg, 8)
        uiDirty = true
        if (n == 0) { // an amount: its two ends in words, how many values it has, and the one it has
            val (least, second) = readStr(msg, 12)
            val (most, next) = readStr(msg, second)
            if (next + 4 > msg.size - 1) return
            options = OptionsUi(
                row, u14(b(msg, next + 2), b(msg, next + 3)), emptyList(),
                AmountUi(u14(b(msg, next), b(msg, next + 1)), least.trim(), most.trim()),
            )
            return
        }
        val names = (options?.takeIf { it.row == row && it.names.size == n }?.names ?: List(n) { null }).toMutableList()
        var pos = 12
        for (i in b(msg, 10) until b(msg, 10) + b(msg, 11)) {
            if (i !in names.indices || pos >= msg.size - 1) break
            val (name, next) = readStr(msg, pos)
            names[i] = nameOfOption(row, name.trim())
            pos = next
        }
        options = OptionsUi(row, b(msg, 9).let { if (it == LcpConstants.NONE7) -1 else it }, names)
    }

    private fun onPageNames(msg: ByteArray) {
        var pos = 12
        val names = ArrayList<String>()
        while (names.size < b(msg, 11) && pos < msg.size - 1) {
            val (name, next) = readStr(msg, pos)
            names += name
            pos = next
        }
        pageNames.onNames(pagesPlace(), b(msg, 8), b(msg, 9), b(msg, 10), names, r2Page) { page ->
            LcpConstants.pageNameFor(page, uiTrack, tracks[instTrack - 1].eng)
        }
        uiDirty = true
    }

    private fun pagesPlace() = PageNames.Place(
        uiTrack, tracks[instTrack - 1].eng,
        // (two pages that this app doesn't know may be in two sections)
        LcpConstants.sectionFor(r2Page, uiTrack).ifEmpty { "#$r2Page" },
        isStepHeld = r2Page == LcpConstants.PAGE_STEP_EDIT,
    )

    /** SELECT turns the rows of a list while one is open, not the pages. */
    private fun isListOpen(): Boolean = menu != null || params[PAGES_PID].txt.equals("list", ignoreCase = true)

    private fun pageCount(): Int = params[PAGES_PID].let { if (it.avail && it.isPages) it.hi - it.lo + 1 else 0 }

    private fun tickPages(nowMs: Long) {
        if (pickedPage != null && (nowMs >= pickedPageUntilMs || placeOf(params[PAGES_PID]) == pickedPage)) {
            pickedPage = null
            uiDirty = true
        }
        if (link != LinkStatus.LINKED || isListOpen()) return
        // (the FM-1 answers one question at a time)
        pageNames.tick(pagesPlace(), pageCount(), isFree = nowMs - lastAskMs >= ASK_MS, nowMs)
    }

    private fun pagesUi(): PagesUi {
        if (link != LinkStatus.LINKED) return PagesUi()
        if (!isListOpen()) {
            val shown = placeOf(params[PAGES_PID]).coerceAtLeast(0)
            val title = LcpConstants.pageNameFor(r2Page, uiTrack, tracks[instTrack - 1].eng)
            val names = pageNames.find(pagesPlace(), pageCount(), shown, title)
            pages = PagesUi(names, pickedPage?.takeIf { it in names.indices } ?: shown)
        }
        return pages
    }

    /** One of [SpoolDashboardState.pages] picked. */
    fun openPage(index: Int, nowMs: Long) {
        val pages = pagesUi()
        if (index !in pages.names.indices || index == pages.current || isListOpen()) return
        pickPage(index, nowMs)
        sendLcp(LcpConstants.CMD_PARAM_SET, LcpConstants.NONE7, PAGES_PID, index, 0)
    }

    /** To the next page (1) or the one before (-1), around their ends as SELECT does. */
    fun turnPage(by: Int, nowMs: Long) {
        val pages = pagesUi()
        if (pages.names.size < 2 || isListOpen()) return
        pickPage((pages.current + by).mod(pages.names.size), nowMs)
        sendLcp(LcpConstants.CMD_UI_NAV, if (by > 0) LcpConstants.UI_NAV_VIEW_NEXT else LcpConstants.UI_NAV_VIEW_PREV)
    }

    private fun pickPage(index: Int, nowMs: Long) {
        pages = pages.copy(current = index)
        pickedPage = index
        pickedPageUntilMs = nowMs + PICKED_MS
        uiDirty = true
    }

    /** The sections the track shown has: for the others the FM-1 would leave it for the instrument played last. */
    private fun sections(): List<FmSection> = FmSection.entries.filter {
        when (viewButtonTrack0()) {
            LcpConstants.AUX_MOD -> it != FmSection.EDIT && hasPage(LcpConstants.AUX_MOD, it.nav)
            LcpConstants.AUX_PUNCH -> it != FmSection.FX && hasPage(LcpConstants.AUX_PUNCH, it.nav)
            else -> hasPage(viewButtonTrack0(), it.nav)
        }
    }

    /** As its button on the FM-1, to the page of it shown last; on a page of it already, nothing. */
    fun openSection(section: FmSection) {
        if (link != LinkStatus.LINKED || section.name == LcpConstants.sectionFor(r2Page, uiTrack)) return
        disarmConfirm(silent = false)
        val req = sendLcp(LcpConstants.CMD_UI_NAV, section.nav)
        if (section == FmSection.FX) fxReqId = req
        uiDirty = true
    }

    /** The list of everything the page can do: as SEL. */
    fun openMenu() {
        if (link == LinkStatus.LINKED && !isListOpen()) sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_SEL)
    }

    /** A page comes as its number ("#24"), a track as "T3": here with its name, as the header and the sidebar have it. */
    private fun nameOfOption(row: Int, name: String): String {
        if (row !in LcpConstants.ROW_KNOB until LcpConstants.ROW_ENGINE) return name
        val track = name.removePrefix("T").toIntOrNull()?.takeIf { name.length == 2 && it in 1..8 }
        return when {
            name.startsWith("#") -> name.drop(1).toIntOrNull()?.let { LcpConstants.pageNameFor(it, uiTrack, tracks[instTrack - 1].eng) } ?: name
            track != null -> "$name  ${tracks[track - 1].name}"
            else -> name
        }
    }

    /** Firmware that can't tell what a knob can be set to: from what it says of the knob itself, without words. */
    private fun onAskRefused(nowMs: Long) {
        val row = askedRow
        if (row >= LcpConstants.ROW_ENGINE) return say(NEEDS_FIRMWARE, nowMs)
        val pr = params.getOrNull(row - LcpConstants.ROW_KNOB) ?: return
        if (pr.relOnly || pr.hi <= pr.lo) return
        options = OptionsUi(row, pr.valRaw - pr.lo, emptyList(), AmountUi(pr.hi - pr.lo, "", ""))
        uiDirty = true
    }

    private fun closeRowOptions() {
        if ((options?.row ?: return) < LcpConstants.ROW_KNOB) options = null
    }

    /** [options] as they are now: a knob's place is where it was last reported, and names left to be counted are. */
    private fun optionsUi(): OptionsUi? {
        val o = options ?: return null
        val knob = if (o.row >= LcpConstants.ROW_ENGINE) null else params.getOrNull(o.row - LcpConstants.ROW_KNOB)
        val current = if (knob == null) o.current else placeOf(knob)
        if (o.names.isEmpty() || o.names.any { it != "" }) return o.copy(current = current)
        val text = knob?.txt ?: menu?.rows?.getOrNull(o.row)?.value.orEmpty()
        val digits = text.takeLastWhile { it.isDigit() }
        val prefix = if (digits.isEmpty()) "" else text.dropLast(digits.length)
        val from = (digits.toIntOrNull() ?: current) - current
        return o.copy(current = current, names = o.names.indices.map { if (it + from == 0) "-" else "$prefix${it + from}" })
    }

    private fun placeOf(pr: ParamModel): Int = if (pr.valRaw in pr.lo..pr.hi) pr.valRaw - pr.lo else -1

    /** Toggle mute on an instrument track (1..8) directly from the companion sidebar. */
    fun toggleTrackMute(trackNumber1: Int, nowMs: Long) {
        if (trackNumber1 !in 1..8) return
        if (!sink.isFm1TransportReady()) return
        disarmConfirm(silent = false)
        actionToggleNoteMute(trackNumber1, nowMs)
        if (padsDirty) {
            padsDirty = false
            drawAllHardware(nowMs)
        }
    }

    /** Solo an instrument track (1..8), or let all of them sound again when it is the only one: from the companion's track list. */
    fun toggleTrackSolo(trackNumber1: Int, nowMs: Long) {
        if (trackNumber1 !in 1..8) return
        if (!sink.isFm1TransportReady()) return
        disarmConfirm(silent = false)
        actionSoloViaNoteMute(trackNumber1, nowMs)
        if (padsDirty) {
            padsDirty = false
            drawAllHardware(nowMs)
        }
    }

    /** A pad or a button (its note, [ApcKeys]) pressed or let go on the screen: the same as on the APC itself. */
    fun pressApc(note: Int, down: Boolean, nowMs: Long) =
        onApcControlMessage(byteArrayOf((if (down) 0x90 else 0x80).toByte(), note.toByte(), if (down) 127 else 0), nowMs)

    /** A button tapped with Shift held, in one touch: Shift itself is let go of, unless a finger is on it. */
    fun tapApcWithShift(note: Int, nowMs: Long) {
        val wasHeld = shift
        if (!wasHeld) pressApc(ApcKeys.SHIFT, true, nowMs)
        pressApc(note, true, nowMs)
        pressApc(note, false, nowMs)
        if (!wasHeld) pressApc(ApcKeys.SHIFT, false, nowMs)
    }

    fun tapSustain(nowMs: Long) =
        onApcControlMessage(byteArrayOf(0xB0.toByte(), ApcKeys.CC_SUSTAIN.toByte(), 127), nowMs)

    /** Knob 1..8 turned on the screen by [clicks] of the APC's: to the right when they are more than 0. */
    fun turnKnob(knob: Int, clicks: Int, nowMs: Long) {
        if (knob !in 1..8 || !sink.isFm1TransportReady()) return
        actionEncoder(knob, clicks, nowMs)
        if (padsDirty) {
            padsDirty = false
            drawAllHardware(nowMs)
        }
    }

    /** Select an aux track (COND/THROW/WEAVE/MOD) directly from the companion dashboard. */
    fun selectAuxTrack(trackId0: Int, nowMs: Long) {
        if (trackId0 !in 0..LcpConstants.AUX_MOD) return
        if (!sink.isFm1TransportReady()) return
        slots.leave(nowMs)
        pendingParamDelta.fill(0)
        knobTouchedUntilMs.fill(0L)
        pendingDirectTrackSelect0 = trackId0
        if (middleView == MiddleView.DRUM_SEQ) {
            middleView = MiddleView.METERS
        }
        if (middleView == MiddleView.TRACK_SEQ) {
            releaseHeldStepPads()
            if (trackId0 in 0..7 || isAuxPad8Track(trackId0)) {
                trackSeqPage = 0
                trackFollowPlayhead = true
                sendLcp(LcpConstants.CMD_SELECT_TRACK, trackId0)
                sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, trackId0, 0)
            } else {
                exitTrackSeq(MiddleView.METERS)
                sendLcp(LcpConstants.CMD_SELECT_TRACK, trackId0)
            }
        } else {
            sendLcp(LcpConstants.CMD_SELECT_TRACK, trackId0)
        }
        padsDirty = true
        uiDirty = true
        if (padsDirty) {
            padsDirty = false
            drawAllHardware(nowMs)
        }
    }

    fun sendByeIfReady() {
        releaseAllHeld(alsoSustain = false)
        if (sink.isFm1TransportReady()) {
            sendLcp(LcpConstants.CMD_BYE)
        }
    }

    fun shutdownCleanly() {
        releaseAllHeld(alsoSustain = true)
        if (sink.isFm1TransportReady()) {
            sendLcp(LcpConstants.CMD_BYE)
        }
        // Darken all APC pads and soft keys cleanly on exit
        for (p in 0 until 40) {
            sink.sendToApcControl(byteArrayOf(0x90.toByte(), p.toByte(), 0))
        }
        for (b in listOf(64, 65, 66, 67, 68, 69, 70, 71, 81, 82, 83, 84, 85, 86, 91, 93)) {
            sink.sendToApcControl(byteArrayOf(0x90.toByte(), b.toByte(), 0))
        }
        ledCache.clear()
        btnCache.clear()
        apcDirty = true
    }

    /** Returns true if a light of the APC changed since last asked. */
    fun consumeApcDirty(): Boolean = apcDirty.also { apcDirty = false }

    /** Returns true if UI state changed since last [buildUiState]. */
    fun consumeUiDirty(): Boolean {
        val dirty = uiDirty || metersDirty
        uiDirty = false
        metersDirty = false
        return dirty
    }

    fun isActivelyAnimating(): Boolean {
        if (play == 1) return true
        if (susState == SustainState.ARMED) return true
        if (slots.isTiming || notice.isNotEmpty()) return true
        if (recHoldBtn != 0 && !recHoldActive) return true
        if (pendingPick != null || pickedPage != null) return true
        if (drumFlash.isNotEmpty()) return true
        for (pid in 0 until 16) {
            if (pendingParamDelta[pid] != 0 || knobTouchedUntilMs[pid] > 0L) return true
        }
        return false
    }

    /**
     * Periodic tick (intended ~60 Hz when active / ~20 Hz when idle in background).
     * Mirrors TouchOSC `update()`.
     */
    fun tick(nowMs: Long) {
        lastTickNowMs = nowMs
        mirror.onFirmware(firmware.value)
        mirror.tick(nowMs)
        linkedFirmware.tick(nowMs)
        if (link == LinkStatus.LINKED) {
            themeSlots.tick(themeIx, nowMs)
            themeWriter.tick(nowMs)
        }
        tellThemes()

        // 0. Flush any coalesced continuous knob deltas (<= 1 frame / 18 ms per param)
        flushPendingParamDeltas(nowMs)
        val pick = pendingPick
        if (pick != null && nowMs - lastPickMs >= PARAM_DELTA_MIN_INTERVAL_MS * 2) {
            options?.let { sendPick(it, pick, nowMs) }
            pendingPick = null
        }
        tickPages(nowMs)

        // 1. Expire active knob touch highlights (900 ms matching FM-1 firmware ui.c touch())
        for (pid in 0 until 16) {
            val until = knobTouchedUntilMs[pid]
            if (until in 1L..nowMs) {
                knobTouchedUntilMs[pid] = 0L
                uiDirty = true
            }
        }

        // 2. Expire remote drum hit flashes
        if (drumFlash.isNotEmpty()) {
            val it = drumFlash.entries.iterator()
            var expired = false
            while (it.hasNext()) {
                if (nowMs >= it.next().value) {
                    it.remove()
                    expired = true
                }
            }
            if (expired && padMode == PadMode.DRUMS) {
                drawUpperPads(nowMs)
                flushApcBatch()
            }
        }

        // 3. Long hold -> solid RED delete confirmation; a copy carried for too long is put down
        if (slots.tick(nowMs, cfg.deleteHoldMs)) {
            padsDirty = true
            uiDirty = true
        }
        if (notice.isNotEmpty() && nowMs >= noticeUntilMs) {
            notice = ""
            uiDirty = true
        }

        // 3b. Hold REC / REC ARM >= 220 ms -> mirror FM-1 Record Settings (CLICK/COUNT/QUANT/MODE) onto K5–K8
        if (recHoldBtn != 0 && !recHoldActive && nowMs - recHoldDownMs >= LcpConstants.REC_HOLD_PREVIEW_MS) {
            recHoldActive = true
            sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_REC_HOLD_ON)
            footer = "Record Settings (K5–K8)"
            uiDirty = true
        }

        // 4. BPM beat blink: STOP ALL CLIPS (81, white) & REC ARM (85, red) blink in unison at BPM
        if (play == 1 && bpmX10 >= 400) {
            val beatMs = (600_000L / bpmX10).coerceAtLeast(1L)
            val onMs = min(140L, beatMs / 3L)
            val elapsed = (nowMs - playStartMs).coerceAtLeast(0L)
            val phase = elapsed % beatMs
            val on = phase < onMs
            if (on != playBeatOn) {
                playBeatOn = on
                drawHardwareButtons()
                flushApcBatch()
            }
        }

        // 5. Armed Sustain blink in dashboard header (2 Hz)
        if (susState == SustainState.ARMED && nowMs - susBlinkMs >= 260L) {
            susBlinkMs = nowMs
            susBlinkOn = !susBlinkOn
            uiDirty = true
        }

        // 5b. Auto-recover if a BLE snapshot STATE_BOUNDARY(end) packet was dropped
        if (inSnap && nowMs - snapStartMs >= 2500L) {
            inSnap = false
            padsDirty = true
            uiDirty = true
            if (sink.isFm1TransportReady()) {
                sendLcp(LcpConstants.CMD_GET_STATE, 0x7F)
            }
        }

        // 6. Connection handshake & keepalive watchdog (only when transport is up)
        if (sink.isFm1TransportReady()) {
            when (link) {
                LinkStatus.LINKING, LinkStatus.OFFLINE -> {
                    if (nowMs - lastHelloMs >= 2500L) {
                        sendHello(autoSnap = true, nowMs = nowMs)
                    }
                }

                LinkStatus.SYNCING -> {
                    if (nowMs - lastSyncRxMs >= 3000L && nowMs - lastHelloMs >= 3000L) {
                        inSnap = false
                        sendHello(autoSnap = true, nowMs = nowMs)
                    }
                }

                LinkStatus.LINKED -> {
                    if (nowMs - lastRxMs >= 6000L) {
                        if (pingSentMs == 0L) {
                            pingSentMs = nowMs
                            pingCount++
                            sendHello(autoSnap = false, nowMs = nowMs)
                        } else if (nowMs - pingSentMs >= 2500L) {
                            if (pingCount >= 2) {
                                markDisconnected("FM-1 offline — reconnecting...")
                            } else {
                                pingSentMs = nowMs
                                pingCount++
                                sendHello(autoSnap = false, nowMs = nowMs)
                            }
                        }
                    }
                }
            }
        }

        if (padsDirty) {
            padsDirty = false
            drawAllHardware(nowMs)
        }
    }

    /** Inbound complete MIDI message (SysEx or short) from FM-1 (Connection 2). */
    fun onFm1MidiMessage(msg: ByteArray, nowMs: Long) {
        if (msg.isEmpty()) return
        if ((msg[0].toInt() and 0xFF) == LcpConstants.SYSEX_START) {
            handleLcp(msg, nowMs)
        }
    }

    /** Inbound complete MIDI message from APC Key 25 MK2 Keys port (Connection 3). */
    fun onApcKeysMessage(msg: ByteArray, nowMs: Long) {
        if (msg.size < 2) return
        val s = msg[0].toInt() and 0xFF
        if (s >= 0xF0) return
        val n = msg[1].toInt() and 0x7F
        val v = if (msg.size >= 3) msg[2].toInt() and 0x7F else 0
        val kind = s and 0xF0
        val down = (kind == 0x90 && v > 0)
        val up = (kind == 0x80) || (kind == 0x90 && v == 0)

        // Local APC Sustain button (CC 64)
        if (kind == 0xB0 && n == 64) {
            if (v >= 64) {
                if (shift) shiftUsed = true
                handleSustainClick(nowMs)
            }
            return
        }

        val tr = tracks[instTrack - 1]
        val isConductor = uiTrack == LcpConstants.AUX_BRAIN + 1
        val targetCh = if (isConductor) 0 else tr.ch
        if (down) {
            if (shift) shiftUsed = true
            disarmConfirm(silent = false)
            var pitch = n
            if (!isConductor && tr.eng == LcpConstants.EG_KIT) {
                val d = n % 12
                if (d == 11) return
                pitch = (tr.kitNote0 + d) and 0x7F
            }
            if (susState == SustainState.ARMED) {
                susState = SustainState.ON
                footer = "Sustain ON"
                uiDirty = true
            }
            removeSustainedMatch(targetCh, pitch)
            heldKeys[n]?.let { prev -> noteOff(prev.ch, prev.pitch) }
            heldKeys[n] = HeldNote(targetCh, pitch)
            val outVel = if (fixedVelocity) LcpConstants.FM1_DEFAULT_KEY_VEL else v
            noteOn(targetCh, pitch, outVel)
        } else if (up) {
            val prev = heldKeys.remove(n)
            if (prev != null) {
                if (susState == SustainState.ON) {
                    sustainedKeys.add(prev)
                } else {
                    noteOff(prev.ch, prev.pitch)
                }
            }
        } else if (kind == 0xB0 || kind == 0xE0) {
            val ccCh = tr.ch
            sink.sendToFm1(byteArrayOf((kind or ((ccCh - 1) and 0x0F)).toByte(), n.toByte(), v.toByte()))
        } else if (kind == 0xD0) {
            val ccCh = tr.ch
            sink.sendToFm1(byteArrayOf((0xD0 or ((ccCh - 1) and 0x0F)).toByte(), n.toByte()))
        }
    }

    /** Inbound complete MIDI message from APC Key 25 MK2 Control port (Connection 1). */
    fun onApcControlMessage(msg: ByteArray, nowMs: Long) {
        if (msg.size < 2) return
        val s = msg[0].toInt() and 0xFF
        if (s >= 0xF0) return
        val n = msg[1].toInt() and 0x7F
        val v = if (msg.size >= 3) msg[2].toInt() and 0x7F else 0
        val kind = s and 0xF0
        val down = (kind == 0x90 && v > 0)
        val up = (kind == 0x80) || (kind == 0x90 && v == 0)

        // Sustain CC 64 can arrive on Control port on some setups
        if (kind == 0xB0 && n == 64) {
            if (v >= 64) {
                if (shift) shiftUsed = true
                handleSustainClick(nowMs)
            }
            return
        }

        // Eight relative encoders (CC 48..55: K1..K8)
        if (kind == 0xB0 && n in 48..55) {
            actionEncoder(n - 47, decodeDelta(v), nowMs)
            return
        }

        // Momentary Shift modifier (Note 98) + short tap on release cycles FM-1 view/sub-pages
        if (n == 98 && (down || up)) {
            if (down) {
                if (!shift) {
                    shift = true
                    shiftDownMs = nowMs
                    shiftUsed = false
                    uiDirty = true
                }
            } else {
                val wasShift = shift
                shift = false
                if (wasShift && !shiftUsed && nowMs - shiftDownMs < LcpConstants.TAP_HOLD_THRESHOLD_MS) {
                    if (slots.drop()) {
                        say("Copy cancelled", nowMs)
                        padsDirty = true
                    } else {
                        disarmConfirm(silent = false)
                        sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_VIEW_NEXT)
                    }
                }
                uiDirty = true
                if (padsDirty) {
                    padsDirty = false
                    drawAllHardware(nowMs)
                }
            }
            return
        }

        // Any other control press while Shift is held marks Shift as used (never fires tap-to-cycle on release)
        if (down && shift) shiftUsed = true

        // Record buttons (85 = REC ARM, 93 = REC): hold to mirror & tweak FM-1 Record Settings (K5–K8),
        // short tap on release to arm/toggle recording (never records when held or used to tweak knobs).
        // Shift + either one undoes instead (on press; its release does nothing).
        if ((n == 85 || n == 93) && (down || up)) {
            if (down) {
                disarmConfirm(silent = false)
                if (shift) {
                    actionUndo(nowMs)
                } else if (recHoldBtn == 0) {
                    recHoldBtn = n
                    recHoldDownMs = nowMs
                    recHoldActive = false
                    recHoldUsed = false
                }
            } else if (recHoldBtn == n) {
                val wasActive = recHoldActive
                val wasUsed = recHoldUsed
                val heldMs = nowMs - recHoldDownMs
                recHoldBtn = 0
                recHoldActive = false
                recHoldUsed = false
                if (wasActive) {
                    sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_REC_HOLD_OFF)
                    if (footer.startsWith("Record Settings")) footer = ""
                }
                if (!wasUsed && heldMs < LcpConstants.TAP_HOLD_THRESHOLD_MS) {
                    if (n == 85) {
                        if (play == 1) {
                            sendLcp(LcpConstants.CMD_RECORD_SET, 3)
                        } else {
                            sendLcp(LcpConstants.CMD_RECORD_SET, if (rec != 0) 0 else 2)
                        }
                    } else {
                        if (play == 1 && rec != 0) {
                            sendLcp(LcpConstants.CMD_RECORD_SET, 0)
                        } else {
                            sendLcp(LcpConstants.CMD_RECORD_SET, 1)
                        }
                    }
                }
                padsDirty = true
                uiDirty = true
            }
            if (padsDirty) {
                padsDirty = false
                drawAllHardware(nowMs)
            }
            return
        }

        // Side 2 / SOLO (83): hold + track pad = solo track via built-in note mute;
        // short tap release = toggle Drums mode <-> Home (FREE).
        if (n == 83 && (down || up)) {
            if (down) {
                slots.leave(nowMs)
                soloHeld = true
                soloUsed = false
                padsDirty = true
            } else {
                val used = soloUsed
                soloHeld = false
                soloUsed = false
                if (!used) {
                    actionToggleMode(PadMode.DRUMS)
                }
                padsDirty = true
                uiDirty = true
            }
            if (padsDirty) {
                padsDirty = false
                drawAllHardware(nowMs)
            }
            return
        }

        // Side 3 / MUTE (84): hold + track pad = toggle track note mute
        if (n == 84 && (down || up)) {
            if (down) disarmConfirm(silent = false)
            muteHeld = down
            padsDirty = true
            drawAllHardware(nowMs)
            padsDirty = false
            return
        }

        if (down) {
            handleApcControlDown(n, nowMs)
        } else if (up) {
            handleApcControlUp(n, nowMs)
        }

        if (padsDirty) {
            padsDirty = false
            drawAllHardware(nowMs)
        }
    }

    private fun handleApcControlDown(n: Int, nowMs: Long) {
        // RGB Pad Grid (Notes 0..39)
        if (n in 0 until 40) {
            val i = padIndex(n)
            when {
                i >= 32 -> {
                    // Row 5: Track selector (or Lime Pad 8 aux alias) / Hold-SOLO / Hold-MUTE
                    if (soloHeld || muteHeld) disarmConfirm(silent = false) else slots.leave(nowMs)
                    val t = i - 31
                    val aux8 = if (t == 8) pad8AuxTrack0 else null
                    if (aux8 != null) {
                        when {
                            soloHeld -> {
                                soloUsed = true
                                footer = "Solo applies to T1–T8"
                                uiDirty = true
                            }

                            muteHeld -> actionToggleAuxMute(aux8, nowMs)

                            else -> {
                                pendingParamDelta.fill(0)
                                knobTouchedUntilMs.fill(0L)
                                pendingDirectTrackSelect0 = aux8
                                when (middleView) {
                                    MiddleView.DRUM_SEQ -> {
                                        middleView = MiddleView.METERS
                                        sendLcp(LcpConstants.CMD_SELECT_TRACK, aux8)
                                        padsDirty = true
                                        uiDirty = true
                                    }

                                    MiddleView.TRACK_SEQ -> {
                                        releaseHeldStepPads()
                                        trackSeqPage = 0
                                        trackFollowPlayhead = true
                                        sendLcp(LcpConstants.CMD_SELECT_TRACK, aux8)
                                        sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, aux8, 0)
                                        padsDirty = true
                                        uiDirty = true
                                    }

                                    else -> {
                                        sendLcp(LcpConstants.CMD_SELECT_TRACK, aux8)
                                        padsDirty = true
                                        uiDirty = true
                                    }
                                }
                            }
                        }
                    } else {
                        when {
                            soloHeld -> {
                                soloUsed = true
                                actionSoloViaNoteMute(t, nowMs)
                            }

                            muteHeld -> {
                                actionToggleNoteMute(t, nowMs)
                            }

                            else -> {
                                pendingDirectTrackSelect0 = t - 1
                                when (middleView) {
                                    MiddleView.DRUM_SEQ -> {
                                        middleView = MiddleView.METERS
                                        padsDirty = true
                                        uiDirty = true
                                        actionSelectTrack(t)
                                    }

                                    MiddleView.TRACK_SEQ -> {
                                        releaseHeldStepPads()
                                        trackSeqPage = 0
                                        trackFollowPlayhead = true
                                        actionSelectTrack(t)
                                        sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, t - 1, 0)
                                        padsDirty = true
                                        uiDirty = true
                                    }

                                    else -> actionSelectTrack(t)
                                }
                            }
                        }
                    }
                }

                i in 24..31 && middleView == MiddleView.PATTERNS -> {
                    handlePatternPadDown(n, i - 24, nowMs)
                }

                i in 16..31 -> {
                    disarmConfirm(silent = false)
                    when (middleView) {
                        MiddleView.DRUM_SEQ -> {
                            if (activeHeldDrum() != null) {
                                actionDrumStepToggle(i - 16)
                            }
                        }

                        MiddleView.TRACK_SEQ -> {
                            handleTrackStepPadDown(n, i - 16)
                        }

                        else -> Unit
                    }
                }

                else -> {
                    when (padMode) {
                        PadMode.FREE -> {
                            if (isBarRowVisible()) handleBarPadDown(n, i, nowMs) else disarmConfirm(silent = false)
                        }

                        PadMode.SCENES -> handleScenePadDown(n, scenePage * 16 + i, nowMs)
                        PadMode.DRUMS -> {
                            disarmConfirm(silent = false)
                            val d = drumIndex(i)
                            if (d != null) {
                                if (isKitReady()) {
                                    if (middleView == MiddleView.TRACK_SEQ) {
                                        exitTrackSeq(MiddleView.DRUM_SEQ)
                                    } else {
                                        middleView = MiddleView.DRUM_SEQ
                                    }
                                    val kch = tracks[cfg.kitTrack - 1].ch
                                    val pitch = (tracks[cfg.kitTrack - 1].kitNote0 + d - 1) and 0x7F
                                    heldPads[n]?.let { prev -> noteOff(prev.ch, prev.pitch) }
                                    heldPads[n] = HeldNote(kch, pitch, d)
                                    heldDrumStack.add(HeldDrum(n, d))
                                    noteOn(kch, pitch, 100)
                                    requestAllDrumSteps()
                                    padsDirty = true
                                    uiDirty = true
                                } else {
                                    footer = "Drums disabled: T${cfg.kitTrack} is not a kit"
                                    uiDirty = true
                                }
                            }
                        }
                    }
                }
            }
            return
        }

        // Left (66) / Right (67): move held sequencer step (like OCT-/OCT+), else paginate
        // where available (Track Seq / Drum Seq / Scenes); Shift + Left/Right steps FM-1 views.
        when (n) {
            66 -> {
                val am = arrowMode()
                if (shift || am == ArrowMode.STEP_MOVE) disarmConfirm(silent = false) else slots.leave(nowMs)
                when {
                    shift -> {
                        shiftUsed = true
                        sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_VIEW_PREV)
                    }

                    am == ArrowMode.STEP_MOVE -> {
                        trackFollowPlayhead = false
                        sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_STEP_MOVE_LEFT)
                    }

                    am == ArrowMode.TRACK_PAGE -> actionTrackSeqPage(-1)
                    am == ArrowMode.DRUM_PAGE -> actionDrumSeqPage(-1)
                    am == ArrowMode.SCENE_PAGE -> actionScenePage(-1)
                    else -> Unit
                }
            }

            67 -> {
                val am = arrowMode()
                if (shift || am == ArrowMode.STEP_MOVE) disarmConfirm(silent = false) else slots.leave(nowMs)
                when {
                    shift -> {
                        shiftUsed = true
                        sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_VIEW_NEXT)
                    }

                    am == ArrowMode.STEP_MOVE -> {
                        trackFollowPlayhead = false
                        sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_STEP_MOVE_RIGHT)
                    }

                    am == ArrowMode.TRACK_PAGE -> actionTrackSeqPage(1)
                    am == ArrowMode.DRUM_PAGE -> actionDrumSeqPage(1)
                    am == ArrowMode.SCENE_PAGE -> actionScenePage(1)
                    else -> Unit
                }
            }

            // Bottom row VOLUME (68, under T5): [GLO] Mix; SHIFT + VOLUME: every key at the FM-1's own velocity (127), or not
            68 -> {
                disarmConfirm(silent = false)
                if (shift) {
                    shiftUsed = true
                    fixedVelocity = !fixedVelocity
                    footer = if (fixedVelocity) {
                        "Fixed Key Velocity ON (${LcpConstants.FM1_DEFAULT_KEY_VEL})"
                    } else {
                        "Fixed Key Velocity OFF"
                    }
                } else {
                    sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_GLO_MIX)
                    footer = "GLO > Mix"
                }
                uiDirty = true
            }

            // Bottom row PAN (69, under T6): 1st -> ARP / Players (solid), 2nd -> LFO (blink)
            69 -> {
                disarmConfirm(silent = false)
                if (isOnArpPage()) {
                    navOnTrack(LcpConstants.UI_NAV_LFO, "LFO", "LFO")
                } else {
                    navOnTrack(LcpConstants.UI_NAV_ARP, "Arp", "arp")
                }
                uiDirty = true
            }

            // Bottom row SEND (70, under T7): [FX] Sends
            70 -> {
                disarmConfirm(silent = false)
                navOnTrack(LcpConstants.UI_NAV_FX_SENDS, "FX > Sends", "sends")
                uiDirty = true
            }

            // Bottom row DEVICE (71, under T8): 1st -> EDIT (solid), 2nd -> ENV (blink)
            71 -> {
                disarmConfirm(silent = false)
                if (middleView == MiddleView.TRACK_SEQ) {
                    exitTrackSeq(MiddleView.METERS)
                }
                if (isOnEditPage()) {
                    navOnTrack(LcpConstants.UI_NAV_ENV, "Env", "envelope")
                } else {
                    sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_EDIT)
                    footer = "Edit"
                }
                padsDirty = true
                uiDirty = true
            }

            // Up (64) / Down (65): preset / kit step;
            // Shift + Up/Down steps engine (like EDIT + ALGORITHM);
            // Held drum pad + Up/Down steps just that drum sound across kit presets.
            64 -> if (shift) {
                shiftUsed = true
                actionEngineStep(cfg.presetUpDir)
            } else {
                actionPresetStep(cfg.presetUpDir)
            }
            65 -> if (shift) {
                shiftUsed = true
                actionEngineStep(-cfg.presetUpDir)
            } else {
                actionPresetStep(-cfg.presetUpDir)
            }

            // Side 1 / CLIP STOP (82): toggle Scenes mode <-> Home (FREE 4-row meters)
            82 -> {
                slots.leave(nowMs)
                actionToggleMode(PadMode.SCENES)
            }

            // Side 5 / SELECT (86): exclusive MiddleView toggle (PATTERNS <-> METERS); Shift+Select = FM-1 SEL
            86 -> {
                if (shift) {
                    disarmConfirm(silent = true)
                    shiftUsed = true
                    sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_SEL)
                    footer = "SEL"
                } else {
                    slots.leave(nowMs)
                    val next = if (middleView == MiddleView.PATTERNS) MiddleView.METERS else MiddleView.PATTERNS
                    if (middleView == MiddleView.TRACK_SEQ) {
                        exitTrackSeq(next)
                    } else {
                        middleView = next
                    }
                    footer = ""
                }
                padsDirty = true
                uiDirty = true
            }

            // Transport: Play (91); Stop All Clips (81 = Sequencer view toggle; Shift+81 = FM-1 HOME)
            91 -> {
                disarmConfirm(silent = false)
                if (shift) shiftUsed = true
                val mode = if (shift) {
                    if (play == 0) 2 else 1
                } else {
                    4
                }
                sendLcp(LcpConstants.CMD_TRANSPORT_SET, mode)
            }

            81 -> {
                if (shift) disarmConfirm(silent = false) else slots.leave(nowMs)
                if (shift) {
                    shiftUsed = true
                    sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_HOME)
                    footer = "Home"
                } else if (middleView != MiddleView.TRACK_SEQ) {
                    enterTrackSeq()
                } else {
                    exitTrackSeq(MiddleView.METERS)
                    footer = ""
                }
                padsDirty = true
                uiDirty = true
            }
        }
    }

    private fun handleApcControlUp(n: Int, nowMs: Long) {
        onSlotEvent(slots.release(n), nowMs)

        val heldStep = heldStepPads.remove(n)
        if (heldStep != null) {
            if (heldStepPads.isEmpty()) {
                trackHeldMask = 0
            } else {
                trackHeldMask = trackHeldMask and (1 shl heldStep.stepOfs).inv()
            }
            sendLcp(LcpConstants.CMD_STEP_PAD, heldStep.trk0, heldStep.page, heldStep.stepOfs, 0)
            padsDirty = true
            uiDirty = true
        }

        val held = heldPads.remove(n)
        if (held != null) {
            noteOff(held.ch, held.pitch)
            for (idx in heldDrumStack.indices.reversed()) {
                if (heldDrumStack[idx].pad == n) {
                    heldDrumStack.removeAt(idx)
                }
            }
            padsDirty = true
            uiDirty = true
        }
    }

    // -------------------------------------------------------------------------
    // LCP v1 Inbound Decoder
    // -------------------------------------------------------------------------

    private fun handleLcp(msg: ByteArray, nowMs: Long) {
        val len = msg.size
        if (len < 8) return
        if (b(msg, 0) != LcpConstants.SYSEX_START ||
            b(msg, 1) != LcpConstants.H0 ||
            b(msg, 2) != LcpConstants.H1 ||
            b(msg, 3) != LcpConstants.H2 ||
            b(msg, 4) != LcpConstants.VER
        ) {
            return
        }
        val mtype = b(msg, 5)
        // Before HELLO_REPLY(req) arrives, discard any stale pre-force-close frames draining from FM-1's USB sx_out_q
        if (link == LinkStatus.LINKING || link == LinkStatus.OFFLINE) {
            if (mtype != LcpConstants.MSG_HELLO_REPLY || len < 19) return
            val replyReq = b(msg, 6)
            if (pendingHelloReqId != 0 && replyReq != pendingHelloReqId && replyReq != prevHelloReqId) {
                return
            }
            pendingHelloReqId = 0
            prevHelloReqId = 0
        }
        // (not these three: the FM-1 gives them to an app it has dropped too, and nothing else would follow)
        if (mtype != LcpConstants.MSG_MIRROR_INFO && mtype != LcpConstants.MSG_VERSION && mtype != LcpConstants.MSG_THEME) {
            lastRxMs = nowMs
            pingSentMs = 0L
            pingCount = 0
        }
        rxCount++

        when (mtype) {
            LcpConstants.MSG_HELLO_REPLY -> {
                if (len < 19) return
                fwMaj = b(msg, 8)
                fwMin = b(msg, 9)
                caps = u14(b(msg, 10), b(msg, 11))
                kitNote0 = b(msg, 14)
                val gen = b(msg, 15)
                val slot = b(msg, 16)
                val newRev = b(msg, 17)
                lastSyncRxMs = nowMs
                if (link == LinkStatus.LINKED) {
                    mirror.onHelloAgain()
                    themeWriter.onHelloAgain()
                }
                if (link != LinkStatus.LINKED) {
                    if (link != LinkStatus.SYNCING) {
                        mirror.onLinked(caps)
                        linkedFirmware.onLinked(caps, fwMaj, fwMin)
                        themeSlots.onLinked(caps)
                        themeWriter.onLinked(canWrite = caps and LcpConstants.CAP_THEME != 0)
                    }
                    projGen = gen
                    projSlot = slot
                    rev = newRev
                    link = LinkStatus.SYNCING
                    footer = "Syncing with FM-1 v$fwMaj.$fwMin..."
                    uiDirty = true
                } else if (gen != projGen || slot != projSlot || newRev != rev) {
                    projGen = gen
                    projSlot = slot
                    link = LinkStatus.SYNCING
                    sendLcp(LcpConstants.CMD_GET_STATE, 0x7F)
                    uiDirty = true
                }
                return
            }

            LcpConstants.MSG_ACK -> {
                if (len < 11) return
                val ackReq = b(msg, 6)
                val cmd = b(msg, 7)
                val st = b(msg, 8)
                rev = b(msg, 9)
                lastSyncRxMs = nowMs
                if (pendingMuteReqId != 0 && ackReq == pendingMuteReqId) {
                    pendingMuteReqId = 0
                }
                if (cmd == LcpConstants.CMD_THEME) {
                    themeWriter.onAck(ackReq, st, nowMs)
                } else if (st != 0 && cmd == LcpConstants.CMD_PRESET_STEP && st == 2) {
                    footer = "Preset step unavailable on MIDI track"
                    uiDirty = true
                } else if (cmd == LcpConstants.CMD_CLIP_PASTE || cmd == LcpConstants.CMD_PATTERN_LEN ||
                    cmd == LcpConstants.CMD_PATTERN_CLONE
                ) {
                    when (st) {
                        LcpConstants.ERR_OK -> Unit
                        LcpConstants.ERR_PART -> say("Pasted, but some locks were left out", nowMs)
                        // (an FM-1 of before this took nothing between a synth and COND)
                        LcpConstants.ERR_KIND -> say(if (condCrossed) NEEDS_FIRMWARE else KIND_MISMATCH, nowMs)
                        LcpConstants.ERR_EMPTY -> say("Nothing there to copy", nowMs)
                        LcpConstants.ERR_UNSUP -> say(NEEDS_FIRMWARE, nowMs)
                        else -> say("FM-1 refused that (err $st)", nowMs)
                    }
                } else if (st != 0 && cmd == LcpConstants.CMD_MENU_ROW) {
                    if (!pageNames.onRefused(ackReq, nowMs) && ackReq == askReqId) onAskRefused(nowMs)
                } else if (ackReq == undoReqId && cmd == LcpConstants.CMD_UI_NAV) {
                    undoReqId = 0
                    say(
                        when (st) {
                            LcpConstants.ERR_OK -> "Undone"
                            LcpConstants.ERR_EMPTY -> "Nothing left to undo"
                            else -> NEEDS_FIRMWARE
                        },
                        nowMs,
                    )
                } else if (st != 0 && cmd == LcpConstants.CMD_UI_NAV && ackReq == fxReqId) {
                    fxReqId = 0
                    sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_FX_SENDS) // (earlier firmware: only to that page of FX's)
                } else if (st != 0 && cmd == LcpConstants.CMD_UI_NAV) {
                    footer = "Global / Arp shortcut needs FM-1 firmware update"
                    uiDirty = true
                }
                return
            }

            LcpConstants.MSG_STATE_BOUNDARY -> {
                if (len < 12) return
                mirror.onMessage(mtype, msg.copyOfRange(6, len - 1), nowMs)
                val kind = b(msg, 6)
                projGen = b(msg, 8)
                projSlot = b(msg, 9)
                rev = b(msg, 10)
                lastSyncRxMs = nowMs
                if (kind == 0) {
                    inSnap = true
                    snapStartMs = nowMs
                    link = LinkStatus.SYNCING
                } else {
                    inSnap = false
                    link = LinkStatus.LINKED
                    footer = ""
                    invalidateLEDs()
                    drawAllHardware(nowMs)
                    padsDirty = false
                    uiDirty = true
                }
                return
            }

            LcpConstants.MSG_VERSION -> {
                linkedFirmware.onVersion(msg.copyOfRange(6, len - 1))
                return
            }

            LcpConstants.MSG_THEME -> {
                if (themeSlots.onTheme(msg.copyOfRange(6, len - 1))) {
                    recomputeTrackApcColors()
                    padsDirty = true
                    uiDirty = true
                }
                b(msg, 6).let { slot -> if (slot in Themes.originals.indices) themeWriter.onRead(slot, themeSlots.at(slot)) }
                return
            }

            LcpConstants.MSG_MIRROR_INFO, LcpConstants.MSG_CHUNK -> {
                mirror.onMessage(mtype, msg.copyOfRange(6, len - 1), nowMs)
                return
            }

            LcpConstants.MSG_TRACK_METERS -> {
                if (len < 16) return
                mirror.onMessage(mtype, msg.copyOfRange(6, len - 1), nowMs)
                var ledUpdated = false
                for (t in 1..8) {
                    val pk = b(msg, 6 + t).toDouble()
                    if (meters[t - 1] != pk) {
                        meters[t - 1] = pk
                        if (middleView == MiddleView.METERS) {
                            drawTrackColumn(t)
                            ledUpdated = true
                        }
                        metersDirty = true
                    }
                }
                if (ledUpdated) {
                    flushApcBatch()
                }
                return
            }

            LcpConstants.MSG_DRUM_HITS -> {
                if (len < 10) return
                mirror.onMessage(mtype, msg.copyOfRange(6, len - 1), nowMs)
                val trk1 = b(msg, 6) + 1
                if (trk1 == cfg.kitTrack) {
                    val mask = u14(b(msg, 7), b(msg, 8))
                    for (d in 1..11) {
                        if (bitTest(mask, d - 1)) {
                            drumFlash[d] = nowMs + 95L
                        }
                    }
                    if (padMode == PadMode.DRUMS) {
                        drawUpperPads(nowMs)
                        flushApcBatch()
                    }
                }
                return
            }

            LcpConstants.MSG_PLAYHEAD -> {
                if (len < 10) return
                val trk1 = b(msg, 6) + 1
                val lo = b(msg, 7)
                val hi = b(msg, 8)
                val ph = if (lo == 0x7F && hi == 0x7F) -1 else u14(lo, hi)
                if (trk1 == cfg.kitTrack) {
                    drumPlayStep = ph
                    if (isDrumSeqVisible()) {
                        if (play == 1 && drumFollowPlayhead && drumPlayStep >= 0 && drumPatLen > 16) {
                            val phPg = drumPlayStep / 16
                            if (phPg != drumPage && phPg <= drumMaxPage()) {
                                drumPage = phPg
                                requestAllDrumSteps()
                                drawHardwareButtons()
                                uiDirty = true
                            }
                        }
                        drawDrumSeqRows(activeHeldDrum())
                        flushApcBatch()
                    }
                }
                if (trk1 == activeSeqTrack0() + 1) {
                    trackPlayStep = ph
                    if (middleView == MiddleView.TRACK_SEQ) {
                        if (play == 1 && trackFollowPlayhead && heldStepPads.isEmpty() && trackPlayStep >= 0 && trackPatLen > 16) {
                            val phPg = trackPlayStep / 16
                            if (phPg != trackSeqPage && phPg <= trackMaxPage()) {
                                trackSeqPage = phPg
                                sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, activeSeqTrack0(), trackSeqPage)
                                drawHardwareButtons()
                                uiDirty = true
                            }
                        }
                        drawTrackSeqRows()
                        if (isBarRowVisible()) drawUpperPads(nowMs)
                        flushApcBatch()
                    }
                }
                return
            }
        }

        // The mirrored list's messages carry no `rev`; the remaining notifications have it at msg[6]
        if (mtype in LcpConstants.MSG_MENU..LcpConstants.MSG_MENU_OPTS) {
            lastSyncRxMs = nowMs
            when (mtype) {
                LcpConstants.MSG_MENU -> onMenu(msg, nowMs)
                LcpConstants.MSG_MENU_ROW -> onMenuRow(msg)
                else -> onMenuOptions(msg)
            }
            return
        }
        rev = b(msg, 6)
        lastSyncRxMs = nowMs

        when (mtype) {
            LcpConstants.MSG_TRACK_SELECTED -> {
                if (len < 11) return
                val prevUi = uiTrack
                val prevInst = instTrack
                val prevR2 = r2Page
                val prevUi0 = prevUi - 1
                val prevPatTrk0 = if (prevUi0 in 0..7 || isAuxPad8Track(prevUi0)) prevUi0 else prevInst - 1
                uiTrack = b(msg, 7) + 1
                val ni = b(msg, 8) + 1
                if (ni in 1..8) instTrack = ni
                dsound = b(msg, 9) + 1
                if (len >= 12) r2Page = b(msg, 10)
                val newUi0 = uiTrack - 1
                if (newUi0 != prevUi0) {
                    val viaDirect = pendingDirectTrackSelect0 == newUi0
                    pendingDirectTrackSelect0 = -1
                    when {
                        isAuxPad8Track(newUi0) -> pad8AuxTrack0 = newUi0
                        newUi0 == 7 -> pad8AuxTrack0 = null
                        !viaDirect && newUi0 == 0 && (
                            prevUi0 == LcpConstants.AUX_MOD ||
                                (prevUi0 == LcpConstants.AUX_WEAVE && (prevR2 == 19 || prevR2 == 20 || prevR2 in 28..36))
                            ) -> pad8AuxTrack0 = null
                    }
                } else {
                    if (pendingDirectTrackSelect0 == newUi0) pendingDirectTrackSelect0 = -1
                    if (inSnap) {
                        if (isAuxPad8Track(newUi0)) pad8AuxTrack0 = newUi0
                        else if (newUi0 == 7) pad8AuxTrack0 = null
                    }
                }
                if (uiTrack != prevUi || instTrack != prevInst || r2Page != prevR2) {
                    knobTouchedUntilMs.fill(0L)
                    if ((options?.row ?: 0) >= LcpConstants.ROW_KNOB) options = null
                }
                if (uiTrack != prevUi || instTrack != prevInst) {
                    pendingParamDelta.fill(0)
                    heldStepPads.clear()
                    trackHeldMask = 0
                    trackSeqPage = 0
                    trackPlayStep = -1
                    trackFollowPlayhead = true
                    if (middleView == MiddleView.TRACK_SEQ) {
                        if (newUi0 in 0..7 || isAuxPad8Track(newUi0)) {
                            sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, newUi0, 0)
                        } else {
                            exitTrackSeq(MiddleView.METERS)
                        }
                    }
                    if (activePatternTrack0() != prevPatTrk0) {
                        slots.leave(nowMs)
                    }
                }
                padsDirty = true
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_TRACK_INFO -> {
                if (len < 20) return
                val t = b(msg, 7) + 1
                if (t !in 1..8) return
                val r7 = b(msg, 12)
                val g7 = b(msg, 13)
                val b7 = b(msg, 14)
                val eng = b(msg, 10)
                val (nm, nextPos) = readStr(msg, 18)
                val trkKit0 = if (nextPos < len - 1 && b(msg, nextPos) != LcpConstants.NONE7) {
                    b(msg, nextPos)
                } else {
                    kitNote0
                }
                if (t == cfg.kitTrack && nextPos < len - 1 && b(msg, nextPos) != LcpConstants.NONE7) {
                    kitNote0 = trkKit0
                }
                tracks[t - 1] = TrackModel(
                    ch = b(msg, 8) + 1,
                    midiOut = b(msg, 9),
                    eng = eng,
                    kslot = b(msg, 11),
                    rgb = LcpConstants.rgb7ToRgb8(r7, g7, b7),
                    apc = shownTheme().padFor(r7, g7, b7, t - 1),
                    pkind = b(msg, 15),
                    pid = u14(b(msg, 16), b(msg, 17)),
                    name = nm.ifEmpty { LcpConstants.ENG_NAMES[eng] ?: "T$t" },
                    kitNote0 = trkKit0,
                )
                padsDirty = true
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_PARAM_DESC -> {
                if (len < 18) return
                val trk1 = b(msg, 7) + 1
                val pid = b(msg, 8)
                if (pid !in 0..15) return
                if (trk1 != instTrack && !inSnap) return
                val fl = b(msg, 9)
                val lo = u14(b(msg, 10), b(msg, 11))
                val hi = u14(b(msg, 12), b(msg, 13))
                val value = u14(b(msg, 14), b(msg, 15))
                val (name, nextPos) = readStr(msg, 16)
                val (txt, _) = readStr(msg, nextPos)
                val was = params[pid]
                if (options?.row == LcpConstants.ROW_KNOB + pid && (was.trk != trk1 || was.name != name || was.hi != hi)) {
                    options = null // (another knob by now)
                }
                params[pid] = ParamModel(
                    trk = trk1,
                    avail = flagHas(fl, LcpConstants.PF_AVAIL),
                    relOnly = flagHas(fl, LcpConstants.PF_REL_ONLY),
                    bipolar = flagHas(fl, LcpConstants.PF_BIPOLAR),
                    live = flagHas(fl, LcpConstants.PF_LIVE),
                    isPages = flagHas(fl, LcpConstants.PF_PAGES),
                    isList = flagHas(fl, LcpConstants.PF_LIST),
                    isGlobal = flagHas(fl, LcpConstants.PF_GLOBAL),
                    lo = lo,
                    hi = hi,
                    valRaw = value,
                    liveVal = LcpConstants.NONE14,
                    name = name,
                    txt = txt,
                )
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_PARAM_STATE -> {
                if (len < 16) return
                val trk1 = b(msg, 7) + 1
                val pid = b(msg, 8)
                if (pid !in 0..15 || trk1 != instTrack) return
                val fl = b(msg, 9)
                val value = u14(b(msg, 10), b(msg, 11))
                val liveVal = u14(b(msg, 12), b(msg, 13))
                val (txt, _) = readStr(msg, 14)
                val pr = params[pid]
                pr.trk = trk1
                pr.avail = flagHas(fl, LcpConstants.PF_AVAIL)
                pr.relOnly = flagHas(fl, LcpConstants.PF_REL_ONLY)
                pr.bipolar = flagHas(fl, LcpConstants.PF_BIPOLAR)
                pr.live = flagHas(fl, LcpConstants.PF_LIVE)
                pr.isPages = flagHas(fl, LcpConstants.PF_PAGES)
                pr.isList = flagHas(fl, LcpConstants.PF_LIST)
                pr.isGlobal = flagHas(fl, LcpConstants.PF_GLOBAL)
                pr.valRaw = value
                pr.liveVal = liveVal
                pr.txt = txt
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_SCENE_MASK -> {
                if (len < 13) return
                val m = b(msg, 7).toLong() or
                    (b(msg, 8).toLong() shl 7) or
                    (b(msg, 9).toLong() shl 14) or
                    (b(msg, 10).toLong() shl 21) or
                    ((b(msg, 11) and 0x0F).toLong() shl 28)
                sceneMask = m
                var cnt = 0
                for (s in 0 until 32) {
                    if (bitTestLong(m, s)) cnt++
                }
                sceneCount = cnt
                padsDirty = true
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_SCENE_STATE -> {
                if (len < 12) return
                val prevScene = sceneActive
                sceneActive = b(msg, 7)
                if (sceneActive != prevScene) {
                    pendingMuteReqId = 0
                    muteHoldoffUntilMs = 0L
                }
                val cuedRaw = b(msg, 8)
                sceneCued = if (cuedRaw < 32) cuedRaw else null
                scenePolicy = b(msg, 9)
                scenePage = b(msg, 10) and 1
                if (len >= 13) {
                    val newTheme = b(msg, 11) % 3
                    if (newTheme != themeIx) {
                        themeIx = newTheme
                        themeWriter.onOtherShown()
                        recomputeTrackApcColors()
                    }
                }
                // (0: not read yet, or an earlier firmware, which doesn't say)
                batteryBars = if (len >= 14) (b(msg, 12) - 1).takeIf { it in 0..BATTERY_USB } else null
                padsDirty = true
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_TRANSPORT_STATE -> {
                if (len < 16) return
                val wasPlay = play
                play = b(msg, 7)
                rec = b(msg, 8)
                rmode = b(msg, 9)
                cin = b(msg, 10)
                clk = b(msg, 11)
                songOn = b(msg, 12) != 0
                bpmX10 = u14(b(msg, 13), b(msg, 14))
                if (wasPlay == 0 && play == 1) {
                    playStartMs = nowMs
                    playBeatOn = true
                    drumFollowPlayhead = true
                    trackFollowPlayhead = true
                } else if (wasPlay != 0 && play == 0) {
                    playBeatOn = false
                    drumPlayStep = -1
                    trackPlayStep = -1
                    if (!cfg.showStoppedMeters) {
                        for (t in 0 until 8) {
                            meters[t] = 0.0
                        }
                        metersDirty = true
                    }
                }
                padsDirty = true
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_MUTE_STATE -> {
                if (len < 19) return
                val incomingNoteMute = u14(b(msg, 7), b(msg, 8))
                val incomingSoloMask = u14(b(msg, 9), b(msg, 10))
                val mx0 = b(msg, 11)
                val mx1 = b(msg, 12)
                val mx2 = b(msg, 13)
                kitNoteMute = u14(b(msg, 14), b(msg, 15))
                kitAudioMute = u14(b(msg, 16), b(msg, 17))
                // Hold off intermediate echoes while a multi-track Solo/Mute burst is in flight
                val matchesExpected =
                    (incomingNoteMute and 0xFF) == (noteMute and 0xFF) && incomingSoloMask == 0
                val holdoffActive =
                    pendingMuteReqId != 0 && nowMs < muteHoldoffUntilMs && !matchesExpected
                if (!holdoffActive) {
                    pendingMuteReqId = 0
                    muteHoldoffUntilMs = 0L
                    noteMute = incomingNoteMute
                    soloMask = incomingSoloMask
                    mixMute[0] = mx0 and 3
                    mixMute[1] = (mx0 ushr 2) and 3
                    mixMute[2] = (mx0 ushr 4) and 3
                    mixMute[3] = mx1 and 3
                    mixMute[4] = (mx1 ushr 2) and 3
                    mixMute[5] = (mx1 ushr 4) and 3
                    mixMute[6] = mx2 and 3
                    mixMute[7] = (mx2 ushr 2) and 3
                    for (t in 1..8) {
                        if (isEffectivelyMuted(t)) {
                            meters[t - 1] = 0.0
                        }
                    }
                    padsDirty = true
                    if (!inSnap) uiDirty = true
                }
            }

            LcpConstants.MSG_PATTERN_STATE -> {
                if (len < 24) return
                val prevKitPat = pats[cfg.kitTrack - 1]
                val prevBarPat = patOf(activeSeqTrack0())
                val prevInstPat = pats[instTrack - 1]
                for (t in 0 until 8) {
                    pats[t] = b(msg, 7 + t)
                    val c = b(msg, 15 + t)
                    patCued[t] = if (c < 8) c else null
                }
                if (len >= 34) {
                    for (t in 0 until 8) {
                        var m = 0
                        for (p in 0 until 8) {
                            val bit = t * 8 + p
                            val bVal = b(msg, 23 + bit / 7)
                            if (bitTest(bVal, bit % 7)) m = m or (1 shl p)
                        }
                        patUsed[t] = m
                    }
                }
                if (isBarRowVisible() && patOf(activeSeqTrack0()) != prevBarPat) slots.leave(nowMs)
                if (pats[cfg.kitTrack - 1] != prevKitPat) {
                    drumPage = 0
                    drumFollowPlayhead = true
                    if (isDrumSeqVisible()) requestAllDrumSteps()
                }
                if (pats[instTrack - 1] != prevInstPat && uiTrack in 1..8) {
                    trackSeqPage = 0
                    trackFollowPlayhead = true
                    if (middleView == MiddleView.TRACK_SEQ) {
                        sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, instTrack - 1, 0)
                    }
                }
                padsDirty = true
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_AUX_PATTERN_STATE -> {
                if (len < 21) return
                val seqT0 = activeSeqTrack0()
                val prevSeqPat = patOf(seqT0)
                for (i in 0 until 4) {
                    auxPats[i] = b(msg, 7 + i)
                    val c = b(msg, 11 + i)
                    auxPatCued[i] = if (c < 8) c else null
                }
                for (i in 0 until 4) {
                    var m = 0
                    for (p in 0 until 8) {
                        val bit = i * 8 + p
                        val bVal = b(msg, 15 + bit / 7)
                        if (bitTest(bVal, bit % 7)) m = m or (1 shl p)
                    }
                    auxPatUsed[i] = m
                }
                if (isAuxPad8Track(seqT0) && patOf(seqT0) != prevSeqPat) {
                    trackSeqPage = 0
                    trackFollowPlayhead = true
                    if (middleView == MiddleView.TRACK_SEQ) {
                        sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, seqT0, 0)
                    }
                }
                padsDirty = true
                if (!inSnap) uiDirty = true
            }

            LcpConstants.MSG_DRUM_STEPS -> {
                if (len < 16) return
                val trk1 = b(msg, 7) + 1
                val sndRaw = b(msg, 8)
                val pg = b(msg, 9)
                if (trk1 == cfg.kitTrack) {
                    val pl = u14(b(msg, 10), b(msg, 11))
                    drumPatLen = if (pl < 1) 16 else pl
                    drumPage = pg
                    if (sndRaw == LcpConstants.NONE7) {
                        if (len >= 46) {
                            for (s in 0 until 11) {
                                val base = 12 + s * 3
                                drumMasks[s] = b(msg, base) or
                                    (b(msg, base + 1) shl 7) or
                                    ((b(msg, base + 2) and 3) shl 14)
                            }
                        }
                    } else if (sndRaw < 11) {
                        drumMasks[sndRaw] = b(msg, 12) or
                            (b(msg, 13) shl 7) or
                            ((b(msg, 14) and 3) shl 14)
                    }
                    padsDirty = true
                    uiDirty = true
                }
            }

            LcpConstants.MSG_TRACK_STEPS -> {
                if (len < 21) return
                val trk1 = b(msg, 7) + 1
                val pg = b(msg, 8)
                if (trk1 == activeSeqTrack0() + 1) {
                    trackPatLen = u14(b(msg, 9), b(msg, 10))
                    trackSeqPage = pg
                    trackStepMask = b(msg, 11) or (b(msg, 12) shl 7) or ((b(msg, 13) and 3) shl 14)
                    trackTailMask = b(msg, 14) or (b(msg, 15) shl 7) or ((b(msg, 16) and 3) shl 14)
                    trackHeldMask = b(msg, 17) or (b(msg, 18) shl 7) or ((b(msg, 19) and 3) shl 14)
                    padsDirty = true
                    uiDirty = true
                }
            }
        }

        if (padsDirty && !inSnap) {
            padsDirty = false
            drawAllHardware(nowMs)
        }
    }

    // -------------------------------------------------------------------------
    // UI State Builder (mirrors TouchOSC v0.9 refreshUI() verbatim)
    // -------------------------------------------------------------------------

    /** The FM-1's meter beside the track's number shows -45 to -9 dB, a [level] is of -48 to +6 (LCP_MSG_TRACK_METERS). */
    private fun headerMeterOf(level: Float): Float = ((level * 54f - 3f) / 36f).coerceIn(0f, 1f)

    fun buildUiState(): SpoolDashboardState {
        val th = shownTheme()
        val tr = tracks[instTrack - 1]
        val tRgb = inkOf(instTrack - 1)
        val engName = LcpConstants.ENG_NAMES[tr.eng] ?: ""
        val edited = if (flagHas(tr.pkind, LcpConstants.PK_EDITED)) " *" else ""
        val hd = activeHeldDrum()

        val isAuxUi = uiTrack > 8
        val hdrTrkBg = if (isAuxUi) th.aux else tRgb
        val hdrTrkTxt = if (isAuxUi) {
            LcpConstants.AUX_NAMES[uiTrack - 1] ?: "AUX"
        } else {
            "T$instTrack"
        }
        val hdrSoundTxt = if (isAuxUi) {
            LcpConstants.AUX_FULL_NAMES[uiTrack - 1] ?: hdrTrkTxt
        } else {
            "${tr.name}$edited"
        }
        val hdrEngTxt = if (isAuxUi) "" else engName

        // The view the pads are in has the header, unless the FM-1's own screen is under it: then that page has
        val padView = if (isFm1ScreenShown) null else middleView
        val padDrum = if (isFm1ScreenShown) null else hd

        val pgSection = when {
            r2Page == 39 -> "REC"
            r2Page == 40 -> "SEQ"
            padDrum != null || padView == MiddleView.DRUM_SEQ || padView == MiddleView.PATTERNS -> "SEQ"
            else -> LcpConstants.sectionFor(r2Page, uiTrack)
        }

        val pgTitle = when {
            r2Page == 39 -> "Record Settings"
            r2Page == 40 -> "Step Edit"
            padDrum != null -> "Drum: ${LcpConstants.DRUM_NAMES.getOrElse(padDrum - 1) { "#$padDrum" }}"
            padView == MiddleView.DRUM_SEQ -> "Drum Seq"
            padView == MiddleView.PATTERNS -> "Patterns"
            else -> LcpConstants.pageNameFor(r2Page, uiTrack, tr.eng)
        }

        // (by its slot, not its model: two sounds can have the same one)
        val hdrDrum = if (!isAuxUi && tr.eng == LcpConstants.EG_KIT && padDrum == null &&
            padView != MiddleView.DRUM_SEQ && padView != MiddleView.PATTERNS && LcpConstants.isDrumSoundPage(r2Page)
        ) {
            val d = (dsound - 1).coerceIn(0, LcpConstants.DRUM_TAGS.lastIndex)
            val rgb = LcpConstants.DRUM_RGB[d]
            HeaderPillUi(LcpConstants.DRUM_TAGS[d], rgb, if (rgb.isLight()) LcpConstants.Rgb8(0, 0, 0) else LcpConstants.Rgb8(255, 255, 255))
        } else {
            null
        }

        val modePill = when {
            slots.source != null -> HeaderPillUi("COPY", th.text, th.bg)
            middleView == MiddleView.TRACK_SEQ -> HeaderPillUi("SEQ", th.panel2, th.text)
            middleView == MiddleView.PATTERNS -> HeaderPillUi("PAT", th.panel2, th.text)
            padMode == PadMode.DRUMS -> HeaderPillUi("DRMS", th.panel2, if (isKitReady()) th.text else th.rec)
            padMode == PadMode.SCENES -> HeaderPillUi(if (scenePage == 0) "SCNS 1" else "SCNS 2", th.panel, th.dim)
            else -> HeaderPillUi("HOME", th.panel, th.dim)
        }

        val susPill = when (susState) {
            SustainState.ON -> HeaderPillUi("SUS", th.text, th.bg)
            SustainState.ARMED -> HeaderPillUi(
                "SUS",
                if (susBlinkOn) th.panel2 else th.panel,
                if (susBlinkOn) th.text else th.faint,
            )

            SustainState.OFF -> HeaderPillUi("SUS", th.panel, th.faint)
        }

        val recPill = when {
            rec == 3 || rec == 4 -> HeaderPillUi("REC", th.rec, th.text)
            rec == 1 || rec == 2 -> HeaderPillUi(if (rec == 1) "ARM" else "CNT", th.panel2, th.rec)
            else -> HeaderPillUi("REC", th.panel, th.faint)
        }

        val playPill = HeaderPillUi(
            text = if (play == 2) "CLK" else PLAY,
            bgRgb = if (play == 1) th.panel2 else th.panel,
            fgRgb = when (play) {
                1 -> th.text
                2 -> LcpConstants.STATUS_WARN
                else -> th.faint
            },
        )

        val (sceneTxt, sceneBright) = when {
            link != LinkStatus.LINKED && link != LinkStatus.SYNCING -> "S—" to false
            sceneCued != null && sceneCued != sceneActive -> "S${sceneActive + 1}→${sceneCued!! + 1}" to true
            else -> "S${sceneActive + 1}" to false
        }

        val bpmTxt = "${bpmX10 / 10}.${bpmX10 % 10}"
        val linkDot = when (link) {
            LinkStatus.LINKED -> LcpConstants.STATUS_OK
            LinkStatus.LINKING, LinkStatus.SYNCING -> LcpConstants.STATUS_WARN
            LinkStatus.OFFLINE -> LcpConstants.STATUS_ERR
        }

        val showLiveMeters =
            (link == LinkStatus.LINKED || link == LinkStatus.SYNCING) && (cfg.showStoppedMeters || play != 0)

        val trackRows = (1..8).map { t ->
            val tt = tracks[t - 1]
            val isSel = uiTrack == t
            val solo = isSoloed(t)
            val wet = mixMute[t - 1] == 2
            val effMuted = isEffectivelyMuted(t)
            val ink = if (effMuted) th.faint else inkOf(t - 1)
            val pCur = pats[t - 1]
            val pCue = patCued[t - 1]
            val pCurTag = if (pCur in 0..7) "P${pCur + 1}" else "—"
            val patStr = if (pCue != null && pCue != pCur) "$pCurTag→${pCue + 1}" else pCurTag
            val (stTxt, stKind) = when {
                solo -> "SOLO" to TrackStatusKind.SOLO
                effMuted -> "mute" to TrackStatusKind.MUTE
                wet -> "wet" to TrackStatusKind.WET
                else -> "" to TrackStatusKind.NONE
            }
            val m = if (showLiveMeters && !effMuted) (meters[t - 1] / 127.0).toFloat().coerceIn(0f, 1f) else 0f
            TrackRowUi(
                trackNumber = t,
                isSelected = isSel,
                patternText = patStr,
                // (small letters, as most presets have; "T2" until the FM-1 has said its name)
                name = tt.name.take(12).let { if (it == "T$t") it else it.lowercase() },
                inkRgb = ink,
                isEffectivelyMuted = effMuted,
                meterNormalized = m,
                statusText = stTxt,
                statusKind = stKind,
            )
        }

        val auxRows = listOf(
            AuxTrackButtonUi(LcpConstants.AUX_BRAIN, "COND", uiTrack == LcpConstants.AUX_BRAIN + 1),
            AuxTrackButtonUi(LcpConstants.AUX_PUNCH, "THROW", uiTrack == LcpConstants.AUX_PUNCH + 1),
            AuxTrackButtonUi(LcpConstants.AUX_WEAVE, "WEAVE", uiTrack == LcpConstants.AUX_WEAVE + 1),
            AuxTrackButtonUi(LcpConstants.AUX_MOD, "MOD", uiTrack == LcpConstants.AUX_MOD + 1),
        )

        val linked = link == LinkStatus.LINKED
        fun buildKnob(k: Int): KnobCellUi {
            val pid = k - 1
            val pr = params[pid]
            val accent = when {
                k == 1 || pr.isPages -> th.text // (the master's level and the pages belong to no track)
                // (PRESETS' scenes, song slots and effects there are no track's own; ALGORITHM is the track)
                isAuxUi || (k >= 5 && pr.isGlobal) || (k == 3 && r2Page == 0) || (k != 4 && LcpConstants.isProjectWidePage(r2Page)) -> th.aux
                else -> tRgb
            }
            if (!linked) {
                val fallbackName = if (pr.avail) pr.name else if (k <= 4) LcpConstants.DEFAULT_R1_NAMES[k - 1] else LcpConstants.DEFAULT_R2_NAMES[k - 5]
                return KnobCellUi(
                    index = k,
                    name = fallbackName,
                    valueText = if (link == LinkStatus.SYNCING) "…" else "—",
                    available = false,
                    isLinked = false,
                    isLiveLocked = false,
                    isBipolar = false,
                    showBar = false,
                    normalizedValue = 0f,
                    liveNormalizedValue = null,
                    accentRgb = accent,
                )
            }
            if (!pr.avail) {
                return KnobCellUi(
                    index = k,
                    name = "—",
                    valueText = "",
                    available = false,
                    isLinked = true,
                    isLiveLocked = false,
                    isBipolar = false,
                    showBar = false,
                    normalizedValue = 0f,
                    liveNormalizedValue = null,
                    accentRgb = accent,
                )
            }
            val span = pr.hi - pr.lo
            val showBar = span > 0
            val norm = if (showBar) ((pr.valRaw - pr.lo).toFloat() / span.toFloat()).coerceIn(0f, 1f) else 0f
            val liveNorm = if (pr.live && pr.liveVal < LcpConstants.NONE14 && showBar) {
                ((pr.liveVal - pr.lo).toFloat() / span.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
            return KnobCellUi(
                index = k,
                name = pr.name,
                valueText = pr.txt,
                available = true,
                isLinked = true,
                isLiveLocked = pr.live,
                isBipolar = pr.bipolar,
                showBar = showBar,
                normalizedValue = norm,
                liveNormalizedValue = liveNorm,
                accentRgb = accent,
                isTouched = knobTouchedUntilMs[pid] > lastTickNowMs,
                isList = pr.isList,
                optionCount = if (showBar || pr.isPages) span + 1 else 0,
                isPages = pr.isPages,
                valueIndex = placeOf(pr),
            )
        }

        val row1Knobs = (1..4).map(::buildKnob)
        val row2Knobs = (5..8).map(::buildKnob)

        val prompt = slotPrompt()
        val resolvedFooter = when {
            slots.ask != null -> prompt
            notice.isNotEmpty() -> notice
            prompt.isNotEmpty() -> prompt
            middleView == MiddleView.TRACK_SEQ -> {
                val seqT0 = activeSeqTrack0()
                val curP = patOf(seqT0)
                if (!hasActiveSeqPattern() || trackPatLen <= 0) {
                    "SEQ  ·  ${trackLabel(seqT0)}  ·  No pattern in scene"
                } else {
                    val s0 = trackSeqPage * 16 + 1
                    val s1 = min(trackPatLen, s0 + 15)
                    val mp = trackMaxPage() + 1
                    val pgHint = if (isBarRowVisible()) "  ·  Hold a bar to copy" else if (mp > 1) "  ·  $BACK $PLAY page" else ""
                    val pTag = if (curP in 0..7) " P${curP + 1}" else ""
                    "SEQ  ·  ${trackLabel(seqT0)}$pTag  ·  Steps $s0–$s1 (Bar ${trackSeqPage + 1}/$mp)$pgHint"
                }
            }

            isDrumSeqVisible() -> {
                val s0 = drumPage * 16 + 1
                val s1 = min(drumPatLen, s0 + 15)
                val mp = drumMaxPage() + 1
                val label = if (hd != null) LcpConstants.DRUM_NAMES.getOrElse(hd - 1) { "#$hd" } else "ALL DRUMS"
                val pgHint = if (mp > 1) "  ·  $BACK $PLAY page" else ""
                val kitHint = if (hd != null) "  ·  ▲▼ kit" else ""
                "DRUM SEQ  ·  $label  ·  Steps $s0–$s1 (Pg ${drumPage + 1}/$mp)$pgHint$kitHint"
            }

            footer.isNotEmpty() -> footer
            middleView == MiddleView.PATTERNS -> {
                val patT0 = activePatternTrack0()
                val pTag = patOf(patT0).let { if (it in 0..7) "P${it + 1}" else "—" }
                "PATTERNS  ·  ${trackLabel(patT0)} $pTag  ·  Hold + tap copies  ·  Hold ${holdText()} deletes"
            }

            link == LinkStatus.LINKED -> {
                val velHint = if (fixedVelocity) "  ·  VEL ${LcpConstants.FM1_DEFAULT_KEY_VEL}" else ""
                if (isAuxUi) {
                    val keyHint = if (uiTrack == LcpConstants.AUX_BRAIN + 1) "  ·  Keys set chord" else ""
                    "$hdrTrkTxt  >  S${sceneActive + 1}$keyHint  ·  Tap Shift views$velHint"
                } else {
                    val pTag = pats[instTrack - 1].let { if (it in 0..7) "P${it + 1}" else "—" }
                    "T$instTrack $engName  >  $pTag  >  S${sceneActive + 1}  ·  Tap Shift views$velHint"
                }
            }

            else -> if (link == LinkStatus.OFFLINE) "FM-1 offline — tap status dot to connect" else "Linking with FM-1..."
        }

        val fwStr = if (fwMaj > 0 || fwMin > 0) "v$fwMaj.$fwMin" else ""

        return SpoolDashboardState(
            theme = th,
            linkStatus = link,
            fwVersion = fwStr,
            rxCount = rxCount,
            headerTrackText = hdrTrkTxt,
            headerTrackBgRgb = hdrTrkBg,
            headerMeter = if (isAuxUi) 0f else headerMeterOf(trackRows[instTrack - 1].meterNormalized),
            headerSectionText = pgSection,
            headerPageText = pgTitle,
            // (a view of the pads in the header is none of the FM-1's pages)
            sections = if (linked && padDrum == null && padView != MiddleView.DRUM_SEQ && padView != MiddleView.PATTERNS) sections() else emptyList(),
            pages = pagesUi(),
            hasPresets = linked && hasPresets(),
            headerDrum = hdrDrum,
            headerSoundText = hdrSoundTxt,
            headerEngineText = hdrEngTxt,
            modePill = modePill,
            susPill = susPill,
            recPill = recPill,
            playPill = playPill,
            sceneText = sceneTxt,
            sceneActiveHighlight = sceneBright,
            bpmText = bpmTxt,
            isRecording = rec != 0,
            batteryBars = batteryBars.takeIf { linked },
            linkDotRgb = linkDot,
            tracks = trackRows,
            auxTracks = auxRows,
            shiftActive = false,
            fixedVelocity = fixedVelocity,
            row1Knobs = row1Knobs,
            row2Knobs = row2Knobs,
            footerText = resolvedFooter,
            footerProminent = slots.ask != null || notice.isNotEmpty() || prompt.isNotEmpty(),
            menu = menu,
            options = optionsUi(),
        )
    }

    /** The APC as it is lit now, with what each pad stands for. */
    fun buildApcUi(): ApcUi {
        val linked = link == LinkStatus.LINKED || link == LinkStatus.SYNCING
        return ApcUi(
            pads = List(ApcKeys.PADS) { i ->
                val led = ledCache[indexToPad(i)] ?: 0
                val color = led and 0x7F
                val mode = led shr 8
                ApcPadUi(
                    label = if (linked) padLabel(i) else "",
                    rgb = if (linked && color != 0) padRgb(i, color) else null,
                    level = if (linked && color != 0) PAD_LEVELS.getOrElse(mode) { 1f } else 0f,
                    motion = when {
                        !linked || mode <= 6 -> PadMotion.STEADY
                        mode <= 10 -> PadMotion.PULSE
                        else -> PadMotion.BLINK
                    },
                )
            },
            lit = btnCache.filterValues { it == LcpConstants.BTN_WHITE || it == LcpConstants.BTN_RED }.keys.toSet(),
            blinking = btnCache.filterValues { it == LcpConstants.BTN_BLINK }.keys.toSet(),
            isLinked = linked,
            isShiftHeld = shift,
            sustain = susState,
            isFixedVelocity = fixedVelocity,
            isPlaying = linked && play == 1,
            isOnBeat = play == 1 && playBeatOn,
            record = when {
                !linked || rec == 0 -> RecordState.OFF
                rec >= 3 -> RecordState.RECORDING
                else -> RecordState.ARMED
            },
        )
    }

    /** What pad [i] (from the top left) stands for in the views that are open, or "". */
    private fun padLabel(i: Int): String {
        val col = i % 8
        return when {
            i >= 32 -> if (col == 7) pad8AuxTrack0?.let(::trackLabel) ?: "T8" else "T${col + 1}"
            i >= 16 -> when (middleView) {
                MiddleView.PATTERNS -> if (i >= 24) "P${col + 1}" else ""
                MiddleView.TRACK_SEQ -> stepLabel(trackSeqPage * 16 + i - 16, if (hasActiveSeqPattern()) trackPatLen else 0)
                MiddleView.DRUM_SEQ -> stepLabel(drumPage * 16 + i - 16, drumPatLen)
                MiddleView.METERS -> ""
            }

            padMode == PadMode.SCENES -> "S${scenePage * 16 + i + 1}"
            padMode == PadMode.DRUMS -> drumIndex(i)?.takeIf { isKitReady() }?.let { LcpConstants.DRUM_TAGS[it - 1] } ?: ""
            isBarRowVisible() -> if (i < (barRow()?.shown ?: 0)) "BAR ${i + 1}" else ""
            else -> ""
        }
    }

    private fun stepLabel(step: Int, length: Int): String = if (step < length) "${step + 1}" else ""

    /** The color as the screen has it everywhere else: the track's own, not the nearest the APC's lights come to it. */
    private fun padRgb(i: Int, color: Int): LcpConstants.Rgb8 {
        val th = shownTheme()
        val seq0 = activeSeqTrack0()
        val drum = LcpConstants.DRUM_COLORS.indexOf(color)
        return when {
            color == LcpConstants.PAD_WHITE -> th.text
            i < 16 && padMode == PadMode.DRUMS && drum >= 0 -> LcpConstants.DRUM_RGB[drum]
            i in 16..31 && drum >= 0 && (middleView == MiddleView.DRUM_SEQ || (middleView == MiddleView.TRACK_SEQ && seq0 in 0..7 &&
                tracks[seq0].eng == LcpConstants.EG_KIT)) -> LcpConstants.DRUM_RGB[drum]

            (i >= 32 || middleView == MiddleView.METERS) && tracks[i % 8].apc == color -> inkOf(i % 8)
            seq0 in 0..7 && tracks[seq0].apc == color -> inkOf(seq0)
            color == LcpConstants.PAD_RED -> th.rec
            color == auxApcColor() -> th.aux
            else -> LcpConstants.APC_PAL.firstOrNull { it.velocity == color }?.let { LcpConstants.Rgb8(it.r, it.g, it.b) } ?: th.text
        }
    }

    // -------------------------------------------------------------------------
    // APC Hardware LED Rendering (incremental diff-cached + USB MIDI batched)
    // -------------------------------------------------------------------------

    private fun enqueueApc3(status: Int, data1: Int, data2: Int) {
        if (apcTxLen + 3 > 48) {
            flushApcBatch()
        }
        apcTxBuf[apcTxLen++] = status.toByte()
        apcTxBuf[apcTxLen++] = data1.toByte()
        apcTxBuf[apcTxLen++] = data2.toByte()
    }

    private fun flushApcBatch() {
        if (apcTxLen <= 0) return
        val payload = apcTxBuf.copyOf(apcTxLen)
        apcTxLen = 0
        sink.sendToApcControlBatch(payload)
    }

    private fun setPadLed(p: Int, color: Int, mode: Int) {
        val c = color and 0x7F
        val m = if (c == 0) 0 else (mode and 0x0F)
        val packed = (m shl 8) or c
        if (ledCache[p] != packed) {
            ledCache[p] = packed
            apcDirty = true
            enqueueApc3(0x90 + m, p and 0x7F, c)
        }
    }

    private fun setBtnLed(note: Int, value: Int) {
        val v = value and 0x7F
        if (btnCache[note] != v) {
            btnCache[note] = v
            apcDirty = true
            enqueueApc3(0x90, note and 0x7F, v)
        }
    }

    private fun invalidateLEDs() {
        ledCache.clear()
        btnCache.clear()
        padsDirty = true
    }

    private fun drawTrackSelectorPad(t: Int) {
        val pLow = indexToPad(32 + t - 1)
        val aux8 = if (t == 8) pad8AuxTrack0 else null
        if (aux8 != null) {
            val col = auxApcColor()
            val isSel = uiTrack == aux8 + 1
            val muted = isAuxMuted(aux8)
            if (muted && (muteHeld || soloHeld)) {
                setPadLed(pLow, LcpConstants.PAD_RED, if (isSel) 5 else 2)
                return
            }
            val mode = if (isSel) (if (muted) 2 else 6) else (if (muted) 0 else 2)
            setPadLed(pLow, col, mode)
            return
        }

        val col = tracks[t - 1].apc
        val isSel = uiTrack == t
        val muted = isEffectivelyMuted(t)
        var m = meters[t - 1]
        if (link != LinkStatus.LINKED && link != LinkStatus.SYNCING) m = 0.0
        else if (!cfg.showStoppedMeters && play == 0) m = 0.0

        // When holding Mute/Solo outside the Meter view, highlight muted track pads red directly on Row 5
        if (muted && (muteHeld || soloHeld) && middleView != MiddleView.METERS) {
            setPadLed(pLow, LcpConstants.PAD_RED, if (isSel) 5 else 2)
            return
        }

        if (muted || m <= 0.0 || middleView != MiddleView.METERS) {
            val idleMode = if (isSel) (if (muted) 2 else 6) else (if (muted) 0 else 2)
            setPadLed(pLow, col, idleMode)
        } else {
            val lowMode = when {
                m < 14.0 -> if (isSel) 5 else 2
                m < 28.0 -> if (isSel) 6 else 4
                else -> 6
            }
            setPadLed(pLow, col, lowMode)
        }
    }

    /** Pattern select's free rows: no meters (they would be cut short by the patterns), but a muted track's column is red. */
    private fun drawMutesOnly(firstPad: Int, rows: Int) {
        for (i in 0 until rows * 8) {
            if (isEffectivelyMuted(i % 8 + 1)) setPadLed(indexToPad(firstPad + i), LcpConstants.PAD_RED, 2)
            else setPadLed(indexToPad(firstPad + i), 0, 0)
        }
    }

    private fun drawPatternSelectView() {
        // Row 3 shows the mutes (Rows 1–2 too when no pad mode has them: drawUpperPads), Row 4 P1–P8
        drawMutesOnly(firstPad = 16, rows = 1)
        val t0 = activePatternTrack0()
        val col = if (t0 in 0..7) tracks[t0].apc else auxApcColor()
        val curP = patOf(t0)
        val cuedP = patCuedOf(t0)
        for (p in 0 until 8) {
            drawSlotPad(
                pad = indexToPad(24 + p),
                slot = patternSlot(t0, p),
                color = col,
                fill = patternFill(t0, p),
                isCurrent = p == curP,
                isNext = cuedP != null && cuedP == p && p != curP,
                filledMode = 1,
            )
        }
    }

    /** One pattern, bar or scene pad: the same colors mean the same thing on all three. */
    private fun drawSlotPad(
        pad: Int,
        slot: Slot,
        color: Int,
        fill: SlotFill,
        isCurrent: Boolean,
        isNext: Boolean,
        filledMode: Int,
    ) {
        val ask = slots.ask
        val src = slots.source
        val carried = slots.carried
        when {
            link != LinkStatus.LINKED && link != LinkStatus.SYNCING -> setPadLed(pad, 0, 0)
            ask != null && ask.slot == slot -> setPadLed(
                pad,
                when (ask.kind) {
                    SlotAskKind.CREATE -> LcpConstants.PAD_GREEN
                    SlotAskKind.DELETE -> LcpConstants.PAD_RED
                    SlotAskKind.OVERWRITE -> LcpConstants.PAD_ORANGE
                },
                6,
            )

            src == slot -> setPadLed(pad, color, LcpConstants.PAD_BLINK)
            isNext -> setPadLed(pad, color, 9)
            isCurrent -> setPadLed(pad, color, 6)
            fill == SlotFill.FILLED -> setPadLed(pad, color, filledMode)
            carried != null && carried.kind == slot.kind && canPaste(carried, slot) ->
                setPadLed(pad, LcpConstants.PAD_GREEN, 1)

            else -> setPadLed(pad, LcpConstants.PAD_WHITE, 0)
        }
    }

    private fun drawTrackColumn(t: Int) {
        drawTrackSelectorPad(t)
        if (middleView != MiddleView.METERS) return

        val c = t - 1
        val col = tracks[t - 1].apc
        val muted = isEffectivelyMuted(t)
        var m = meters[t - 1]
        if (link != LinkStatus.LINKED && link != LinkStatus.SYNCING) m = 0.0
        else if (!cfg.showStoppedMeters && play == 0) m = 0.0

        if (padMode == PadMode.FREE) {
            // Home (FREE) view: full 4-row meters & mutes across Rows 1–4 above Track Row 5
            val p1 = indexToPad(c)
            val p2 = indexToPad(8 + c)
            val p3 = indexToPad(16 + c)
            val p4 = indexToPad(24 + c)

            if (muted) {
                setPadLed(p1, LcpConstants.PAD_RED, 2)
                setPadLed(p2, LcpConstants.PAD_RED, 2)
                setPadLed(p3, LcpConstants.PAD_RED, 2)
                setPadLed(p4, LcpConstants.PAD_RED, 2)
                return
            }
            if (m <= 0.0) {
                setPadLed(p1, 0, 0)
                setPadLed(p2, 0, 0)
                setPadLed(p3, 0, 0)
                setPadLed(p4, 0, 0)
                return
            }

            when {
                m < 16.0 -> setPadLed(p4, 0, 0)
                m < 28.0 -> setPadLed(p4, col, 1)
                m < 40.0 -> setPadLed(p4, col, 3)
                m < 52.0 -> setPadLed(p4, col, 5)
                else -> setPadLed(p4, col, 6)
            }
            when {
                m < 52.0 -> setPadLed(p3, 0, 0)
                m < 62.0 -> setPadLed(p3, col, 1)
                m < 72.0 -> setPadLed(p3, col, 3)
                m < 81.0 -> setPadLed(p3, col, 5)
                else -> setPadLed(p3, col, 6)
            }
            when {
                m < 81.0 -> setPadLed(p2, 0, 0)
                m < 89.0 -> setPadLed(p2, col, 2)
                m < 97.0 -> setPadLed(p2, col, 4)
                else -> setPadLed(p2, col, 6)
            }
            when {
                m < 98.0 -> setPadLed(p1, 0, 0)
                m < 107.0 -> setPadLed(p1, col, 2)
                m < 116.0 -> setPadLed(p1, col, 4)
                else -> setPadLed(p1, col, 6)
            }
            return
        }

        val pHi = indexToPad(16 + c)
        val pMid = indexToPad(24 + c)

        if (muted) {
            setPadLed(pHi, LcpConstants.PAD_RED, 2)
            setPadLed(pMid, LcpConstants.PAD_RED, 2)
            return
        }
        if (m <= 0.0) {
            setPadLed(pHi, 0, 0)
            setPadLed(pMid, 0, 0)
            return
        }

        when {
            m < 46.0 -> setPadLed(pMid, 0, 0)
            m < 58.0 -> setPadLed(pMid, col, 1)
            m < 70.0 -> setPadLed(pMid, col, 3)
            m < 82.0 -> setPadLed(pMid, col, 5)
            else -> setPadLed(pMid, col, 6)
        }

        when {
            m < 89.0 -> setPadLed(pHi, 0, 0)
            m < 100.0 -> setPadLed(pHi, col, 2)
            m < 112.0 -> setPadLed(pHi, col, 4)
            else -> setPadLed(pHi, col, 6)
        }
    }

    private fun auxIndexFor(trk0: Int): Int = when (trk0) {
        LcpConstants.AUX_BRAIN -> 0
        LcpConstants.AUX_PUNCH -> 1
        LcpConstants.AUX_WEAVE -> 2
        LcpConstants.AUX_MOD -> 3
        else -> -1
    }

    private fun isAuxPad8Track(trk0: Int): Boolean = auxIndexFor(trk0) >= 0

    private fun auxApcColor(): Int {
        val aux = shownTheme().aux
        return LcpConstants.nearestApcColor(aux.r.toDouble(), aux.g.toDouble(), aux.b.toDouble())
    }

    private fun trackLabel(trk0: Int): String =
        if (trk0 in 0..7) "T${trk0 + 1}" else (LcpConstants.AUX_NAMES[trk0] ?: "AUX")

    private fun activeSeqTrack0(): Int {
        val ui0 = uiTrack - 1
        return if (ui0 in 0..7 || isAuxPad8Track(ui0)) ui0 else instTrack - 1
    }

    private fun activePatternTrack0(): Int = activeSeqTrack0()

    private fun patOf(trk0: Int): Int {
        val ai = auxIndexFor(trk0)
        return when {
            ai >= 0 -> auxPats[ai]
            trk0 in 0..7 -> pats[trk0]
            else -> LcpConstants.NONE7
        }
    }

    private fun patCuedOf(trk0: Int): Int? {
        val ai = auxIndexFor(trk0)
        return when {
            ai >= 0 -> auxPatCued[ai]
            trk0 in 0..7 -> patCued[trk0]
            else -> null
        }
    }

    private fun isPatUsed0(trk0: Int, p: Int): Boolean {
        val ai = auxIndexFor(trk0)
        return when {
            ai >= 0 -> bitTest(auxPatUsed[ai], p)
            trk0 in 0..7 -> bitTest(patUsed[trk0], p)
            else -> false
        }
    }

    private fun hasActiveSeqPattern(): Boolean = patOf(activeSeqTrack0()) in 0..7

    private fun drawTrackSeqRows() {
        val base = trackSeqPage * 16
        val patLen = trackPatLen
        val seqT0 = activeSeqTrack0()
        val noPat = !hasActiveSeqPattern() || patLen <= 0
        val col = when {
            seqT0 >= 8 -> auxApcColor()
            // (a kit's steps here are those of the one drum shown on the FM-1)
            tracks[seqT0].eng == LcpConstants.EG_KIT -> LcpConstants.DRUM_COLORS[(dsound - 1).coerceIn(0, 10)]
            else -> tracks[seqT0].apc
        }
        val playing = play == 1 && trackPlayStep >= 0
        for (stepOfs in 0 until 16) {
            val p = indexToPad(16 + stepOfs)
            val absStep = base + stepOfs
            if (noPat || absStep >= patLen) {
                setPadLed(p, 0, 0)
            } else if (bitTest(trackHeldMask, stepOfs)) {
                setPadLed(p, LcpConstants.PAD_WHITE, 6)
            } else {
                val isOnset = bitTest(trackStepMask, stepOfs)
                val isTail = bitTest(trackTailMask, stepOfs)
                val isPH = playing && trackPlayStep == absStep
                when {
                    isPH -> setPadLed(p, LcpConstants.PAD_WHITE, if (isTail && !isOnset) 4 else 6)
                    isOnset -> setPadLed(p, col, 6)
                    isTail -> setPadLed(p, col, 1)
                    else -> setPadLed(p, LcpConstants.PAD_WHITE, 0)
                }
            }
        }
    }

    private fun drawDrumSeqRows(hd: Int?) {
        val base = drumPage * 16
        val patLen = drumPatLen
        val playing = play == 1 && drumPlayStep >= 0
        val activeMode = if (playing) 2 else 6
        for (stepOfs in 0 until 16) {
            val p = indexToPad(16 + stepOfs)
            val absStep = base + stepOfs
            if (absStep >= patLen) {
                setPadLed(p, 0, 0)
            } else {
                val isPH = playing && drumPlayStep == absStep
                val cellCol = if (hd != null) {
                    if (bitTest(drumMasks[hd - 1], stepOfs)) LcpConstants.DRUM_COLORS[hd - 1] else null
                } else {
                    avgStepDrumColor(stepOfs)
                }
                if (cellCol != null) {
                    setPadLed(p, cellCol, if (isPH) 6 else activeMode)
                } else {
                    setPadLed(p, LcpConstants.PAD_WHITE, if (isPH) 6 else 0)
                }
            }
        }
    }

    private fun drawUpperPads(nowMs: Long) {
        when (padMode) {
            PadMode.FREE -> {
                // In Home + METERS, Rows 1–2 are driven by drawTrackColumn(); clear cleanly in DRUM_SEQ.
                if (isBarRowVisible()) {
                    drawBarPads()
                } else if (middleView == MiddleView.PATTERNS) {
                    drawMutesOnly(firstPad = 0, rows = 2)
                } else if (middleView != MiddleView.METERS) {
                    for (i in 0 until 16) setPadLed(indexToPad(i), 0, 0)
                }
            }

            PadMode.SCENES -> {
                val base = scenePage * 16
                for (i in 0 until 16) {
                    val sc = base + i
                    drawSlotPad(
                        pad = indexToPad(i),
                        slot = Slot(SlotKind.SCENE, sc),
                        color = LcpConstants.PAD_WHITE,
                        fill = if (bitTestLong(sceneMask, sc)) SlotFill.FILLED else SlotFill.EMPTY,
                        isCurrent = sc == sceneActive && bitTestLong(sceneMask, sc),
                        isNext = sceneCued != null && sc == sceneCued && sc != sceneActive && bitTestLong(sceneMask, sc),
                        filledMode = 2,
                    )
                }
            }

            PadMode.DRUMS -> {
                val kitOk = isKitReady()
                for (i in 0 until 16) {
                    val p = indexToPad(i)
                    val d = drumIndex(i)
                    if (d != null && kitOk) {
                        val flash = heldPads.containsKey(p) || (drumFlash[d] ?: 0L) > nowMs
                        val dMuted = bitTest(kitNoteMute, d - 1) || bitTest(kitAudioMute, d - 1)
                        if (flash) {
                            setPadLed(p, LcpConstants.PAD_WHITE, 6)
                        } else {
                            setPadLed(p, LcpConstants.DRUM_COLORS[d - 1], if (dMuted) 1 else 5)
                        }
                    } else {
                        setPadLed(p, 0, 0)
                    }
                }
            }
        }
    }

    /** The track a view button is for: the one just tapped, though the FM-1 has not said so yet, or the one it shows. */
    private fun viewButtonTrack0(): Int =
        if (pendingDirectTrackSelect0 >= 0) pendingDirectTrackSelect0 else uiTrack - 1

    /** The FM-1 leaves a track without the page asked for, for the instrument played last. */
    private fun hasPage(trk0: Int, op: Int): Boolean = when (op) {
        LcpConstants.UI_NAV_ENV, LcpConstants.UI_NAV_LFO -> !isAuxPad8Track(trk0)
        LcpConstants.UI_NAV_ARP -> trk0 != LcpConstants.AUX_WEAVE && trk0 != LcpConstants.AUX_MOD
        LcpConstants.UI_NAV_FX, LcpConstants.UI_NAV_FX_SENDS -> trk0 != LcpConstants.AUX_MOD
        else -> true
    }

    /** A view button: to that page of the track, or nowhere (and the footer says why) when the track has none. */
    private fun navOnTrack(op: Int, name: String, missing: String) {
        val trk0 = viewButtonTrack0()
        if (hasPage(trk0, op)) {
            sendLcp(LcpConstants.CMD_UI_NAV, op)
            footer = name
        } else {
            footer = "${trackLabel(trk0)} has no $missing"
        }
    }

    private fun isOnArpPage(): Boolean = link == LinkStatus.LINKED && (r2Page in 24..27 || r2Page == 42)
    private fun isOnLfoPage(): Boolean = link == LinkStatus.LINKED && (r2Page == 22 || r2Page == 23)
    private fun isOnGloPage(): Boolean = link == LinkStatus.LINKED && (r2Page == 19 || r2Page == 20 || r2Page in 28..36)
    private fun isOnFxPage(): Boolean = link == LinkStatus.LINKED && (
        r2Page == 16 || r2Page == 17 || r2Page == 18 || r2Page == 41 ||
            (r2Page == 21 && uiTrack != LcpConstants.AUX_PUNCH + 1)
        )
    private fun isOnEditPage(): Boolean = link == LinkStatus.LINKED && (
        r2Page in 4..9 || (r2Page == 21 && uiTrack == LcpConstants.AUX_PUNCH + 1)
        )
    private fun isOnEnvPage(): Boolean = link == LinkStatus.LINKED && r2Page in 10..15

    private fun drawHardwareButtons() {
        setBtnLed(82, if (padMode == PadMode.SCENES) LcpConstants.BTN_WHITE else LcpConstants.BTN_OFF)
        setBtnLed(83, if (padMode == PadMode.DRUMS || soloHeld) LcpConstants.BTN_WHITE else LcpConstants.BTN_OFF)
        setBtnLed(84, if (muteHeld) LcpConstants.BTN_WHITE else LcpConstants.BTN_OFF)
        setBtnLed(86, if (middleView == MiddleView.PATTERNS) LcpConstants.BTN_WHITE else LcpConstants.BTN_OFF)
        setBtnLed(64, LcpConstants.BTN_OFF)
        setBtnLed(65, LcpConstants.BTN_OFF)
        setBtnLed(68, if (isOnGloPage()) LcpConstants.BTN_WHITE else LcpConstants.BTN_OFF)
        setBtnLed(
            69,
            when {
                isOnArpPage() -> LcpConstants.BTN_WHITE
                isOnLfoPage() -> LcpConstants.BTN_BLINK
                else -> LcpConstants.BTN_OFF
            },
        )
        setBtnLed(70, if (isOnFxPage()) LcpConstants.BTN_WHITE else LcpConstants.BTN_OFF)
        setBtnLed(
            71,
            when {
                isOnEditPage() -> LcpConstants.BTN_WHITE
                isOnEnvPage() -> LcpConstants.BTN_BLINK
                else -> LcpConstants.BTN_OFF
            },
        )

        when (arrowMode()) {
            ArrowMode.STEP_MOVE -> {
                setBtnLed(66, LcpConstants.BTN_BLINK)
                setBtnLed(67, LcpConstants.BTN_BLINK)
            }

            ArrowMode.TRACK_PAGE -> {
                val mp = trackMaxPage()
                setBtnLed(66, if (trackSeqPage > 0) LcpConstants.BTN_BLINK else LcpConstants.BTN_OFF)
                setBtnLed(67, if (trackSeqPage < mp) LcpConstants.BTN_BLINK else LcpConstants.BTN_OFF)
            }

            ArrowMode.DRUM_PAGE -> {
                val mp = drumMaxPage()
                setBtnLed(66, if (drumPage > 0) LcpConstants.BTN_BLINK else LcpConstants.BTN_OFF)
                setBtnLed(67, if (drumPage < mp) LcpConstants.BTN_BLINK else LcpConstants.BTN_OFF)
            }

            ArrowMode.SCENE_PAGE -> {
                setBtnLed(66, if (scenePage > 0) LcpConstants.BTN_BLINK else LcpConstants.BTN_OFF)
                setBtnLed(67, if (scenePage < 1) LcpConstants.BTN_BLINK else LcpConstants.BTN_OFF)
            }

            ArrowMode.NONE -> {
                setBtnLed(66, LcpConstants.BTN_OFF)
                setBtnLed(67, LcpConstants.BTN_OFF)
            }
        }

        val playLed = when (play) {
            2 -> LcpConstants.BTN_BLINK
            1 -> if (playBeatOn) LcpConstants.BTN_WHITE else LcpConstants.BTN_OFF
            else -> LcpConstants.BTN_OFF
        }
        val stopAllLed = if (middleView == MiddleView.TRACK_SEQ) LcpConstants.BTN_WHITE else LcpConstants.BTN_OFF
        setBtnLed(81, stopAllLed)
        setBtnLed(91, playLed)

        val recLed = when {
            play == 1 && rec >= 2 -> if (playBeatOn) LcpConstants.BTN_RED else LcpConstants.BTN_OFF
            rec == 1 || rec == 2 -> LcpConstants.BTN_RED
            rec >= 3 -> LcpConstants.BTN_BLINK
            else -> LcpConstants.BTN_OFF
        }
        setBtnLed(85, recLed)
        setBtnLed(93, recLed)
    }

    private fun drawAllHardware(nowMs: Long) {
        drawUpperPads(nowMs)
        when (middleView) {
            MiddleView.METERS -> {
                for (t in 1..8) drawTrackColumn(t)
            }

            MiddleView.PATTERNS -> {
                for (t in 1..8) drawTrackSelectorPad(t)
                drawPatternSelectView()
            }

            MiddleView.DRUM_SEQ -> {
                for (t in 1..8) drawTrackSelectorPad(t)
                drawDrumSeqRows(activeHeldDrum())
            }

            MiddleView.TRACK_SEQ -> {
                for (t in 1..8) drawTrackSelectorPad(t)
                drawTrackSeqRows()
            }
        }
        drawHardwareButtons()
        flushApcBatch()
    }

    // -------------------------------------------------------------------------
    // Action helpers (knobs, scenes, patterns, sustain, drum seq)
    // -------------------------------------------------------------------------

    private fun sendLcp(cmd: Int, vararg payload: Int): Int {
        reqId = (reqId % 127) + 1
        val out = ByteArray(8 + payload.size)
        out[0] = LcpConstants.SYSEX_START.toByte()
        out[1] = LcpConstants.H0.toByte()
        out[2] = LcpConstants.H1.toByte()
        out[3] = LcpConstants.H2.toByte()
        out[4] = LcpConstants.VER.toByte()
        out[5] = (cmd and 0x7F).toByte()
        out[6] = (reqId and 0x7F).toByte()
        for (i in payload.indices) {
            out[7 + i] = (payload[i] and 0x7F).toByte()
        }
        out[out.lastIndex] = LcpConstants.SYSEX_END.toByte()
        sink.sendToFm1(out)
        return reqId
    }

    private fun sendHello(autoSnap: Boolean, nowMs: Long) {
        var reqCaps = LcpConstants.CAP_STATE or
            LcpConstants.CAP_METERS or
            LcpConstants.CAP_DRUM_HITS or
            LcpConstants.CAP_PATSONG or
            LcpConstants.CAP_MENU or
            LcpConstants.CAP_VERSION or
            LcpConstants.CAP_THEME
        if (autoSnap) reqCaps = reqCaps or LcpConstants.CAP_AUTO_SNAP
        lastHelloMs = nowMs
        val sentReq = sendLcp(
            LcpConstants.CMD_HELLO,
            reqCaps and 0x7F,
            (reqCaps ushr 7) and 0x7F,
            cfg.meterMs and 0x7F,
        )
        if (link == LinkStatus.LINKING || link == LinkStatus.OFFLINE) {
            prevHelloReqId = pendingHelloReqId
            pendingHelloReqId = sentReq
        }
    }

    private fun noteOn(ch: Int, pitch: Int, vel: Int) {
        if (ch == 0) {
            sendLcp(LcpConstants.CMD_BRAIN_KEY, pitch and 0x7F, 1)
            return
        }
        sink.sendToFm1(
            byteArrayOf(
                (0x90 or ((ch - 1) and 0x0F)).toByte(),
                (pitch and 0x7F).toByte(),
                (vel and 0x7F).toByte(),
            ),
        )
    }

    private fun noteOff(ch: Int, pitch: Int) {
        if (ch == 0) {
            sendLcp(LcpConstants.CMD_BRAIN_KEY, pitch and 0x7F, 0)
            return
        }
        sink.sendToFm1(
            byteArrayOf(
                (0x80 or ((ch - 1) and 0x0F)).toByte(),
                (pitch and 0x7F).toByte(),
                0,
            ),
        )
    }

    private fun disarmConfirm(silent: Boolean) {
        val changed = slots.disarm()
        if (changed && !silent) {
            footer = ""
            padsDirty = true
            uiDirty = true
        }
    }

    private fun clearSustainedNotes() {
        for (sk in sustainedKeys) {
            noteOff(sk.ch, sk.pitch)
        }
        sustainedKeys.clear()
    }

    private fun removeSustainedMatch(ch: Int, pitch: Int) {
        for (i in sustainedKeys.indices.reversed()) {
            val sk = sustainedKeys[i]
            if (sk.ch == ch && sk.pitch == pitch) {
                noteOff(sk.ch, sk.pitch)
                sustainedKeys.removeAt(i)
            }
        }
    }

    private fun handleSustainClick(nowMs: Long) {
        disarmConfirm(silent = true)
        if (susState == SustainState.OFF) {
            if (heldKeys.isNotEmpty()) {
                susState = SustainState.ON
                footer = "Sustain ON"
            } else {
                susState = SustainState.ARMED
                susBlinkOn = true
                susBlinkMs = nowMs
                footer = "Sustain ARMED"
            }
        } else {
            clearSustainedNotes()
            susState = SustainState.OFF
            footer = "Sustain OFF"
        }
        padsDirty = true
        uiDirty = true
    }

    private fun releaseHeldStepPads() {
        if (heldStepPads.isNotEmpty() && sink.isFm1TransportReady()) {
            for (hs in heldStepPads.values) {
                sendLcp(LcpConstants.CMD_STEP_PAD, hs.trk0, hs.page, hs.stepOfs, 0)
            }
        }
        heldStepPads.clear()
        trackHeldMask = 0
    }

    private fun releaseAllHeld(alsoSustain: Boolean) {
        for (k in heldKeys.values) noteOff(k.ch, k.pitch)
        heldKeys.clear()
        for (h in heldPads.values) noteOff(h.ch, h.pitch)
        heldPads.clear()
        heldDrumStack.clear()
        releaseHeldStepPads()
        if (recHoldActive && sink.isFm1TransportReady()) {
            sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_REC_HOLD_OFF)
        }
        recHoldBtn = 0
        recHoldActive = false
        recHoldUsed = false
        slots.disarm()
        soloHeld = false
        soloUsed = false
        muteHeld = false
        if (alsoSustain) {
            clearSustainedNotes()
            susState = SustainState.OFF
        }
    }

    private fun releaseDrumPads() {
        for (h in heldPads.values) noteOff(h.ch, h.pitch)
        heldPads.clear()
        heldDrumStack.clear()
    }

    private fun markDisconnected(reason: String) {
        val wasLinked = link == LinkStatus.LINKED || link == LinkStatus.SYNCING
        link = LinkStatus.OFFLINE
        mirror.onUnlinked()
        linkedFirmware.onUnlinked()
        themeSlots.onUnlinked()
        themeWriter.onUnlinked()
        tellThemes()
        inSnap = false
        pendingHelloReqId = 0
        prevHelloReqId = 0
        pendingMuteReqId = 0
        muteHoldoffUntilMs = 0L
        pendingDirectTrackSelect0 = -1
        pendingParamDelta.fill(0)
        knobTouchedUntilMs.fill(0L)
        apcTxLen = 0
        sceneCued = null
        play = 0
        rec = 0
        drumPlayStep = -1
        trackPlayStep = -1
        trackHeldMask = 0
        heldStepPads.clear()
        recHoldBtn = 0
        recHoldActive = false
        recHoldUsed = false
        slots.drop()
        notice = ""
        undoReqId = 0
        menu = null
        options = null
        pageNames.forget()
        pages = PagesUi()
        pickedPage = null
        menuClosing = 0
        menuTitles.clear()
        for (t in 0 until 8) {
            meters[t] = 0.0
        }
        drumFlash.clear()
        if (wasLinked) releaseAllHeld(alsoSustain = false)
        for (p in params) p.txt = "—"
        footer = reason
        padsDirty = true
        uiDirty = true
    }

    private fun decodeDelta(v: Int): Int {
        val raw = when (cfg.encoderFormat) {
            EncoderFormat.OFFSET -> v - 64
            EncoderFormat.SIGNED -> {
                if (v == 64) return 0
                if (v < 64) v else v - 128
            }
        }
        val clamped = raw.coerceIn(-8, 8) * cfg.sensitivity
        return clamped.coerceIn(-16, 16)
    }

    /** How far a knob is turned for its next value: the fewer it has, names or numbers, the further. */
    private fun knobTicksPerStep(pr: ParamModel): Int {
        if (!pr.avail) return 1
        val n = pr.hi - pr.lo + 1
        return when {
            pr.relOnly || n <= 1 -> 4 // (SELECT, PRESETS and ALGORITHM: the next one at a time)
            n <= 2 -> 9
            n <= 3 -> 8
            n <= 5 -> 7
            n <= FEW_VALUES -> 6
            n <= 16 -> 4
            n <= 40 -> 3 // (a step's length among them)
            n <= 80 -> 2
            else -> 1
        }
    }

    private fun actionSelectTrack(t: Int) {
        val clamped = ((t - 1) % 8) + 1
        pendingParamDelta.fill(0)
        knobTouchedUntilMs.fill(0L)
        sendLcp(LcpConstants.CMD_SELECT_TRACK, clamped - 1)
    }

    private fun actionPresetStep(dir: Int) {
        disarmConfirm(silent = false)
        val hd = activeHeldDrum()
        if (hd != null && isKitReady()) {
            val snd0 = hd - 1
            sendLcp(LcpConstants.CMD_PRESET_STEP, cfg.kitTrack - 1, s7(dir), snd0)
            if (play == 0) {
                val kch = tracks[cfg.kitTrack - 1].ch
                val pitch = (tracks[cfg.kitTrack - 1].kitNote0 + snd0) and 0x7F
                noteOn(kch, pitch, 100)
            }
            val nm = LcpConstants.DRUM_NAMES.getOrElse(snd0) { "D$hd" }
            footer = "$nm kit preset"
            uiDirty = true
            return
        }
        sendLcp(LcpConstants.CMD_PRESET_STEP, LcpConstants.NONE7, s7(dir))
    }

    private fun actionEngineStep(dir: Int) {
        disarmConfirm(silent = false)
        if (uiTrack > 8) return
        val op = if (dir > 0) LcpConstants.UI_NAV_ENGINE_NEXT else LcpConstants.UI_NAV_ENGINE_PREV
        sendLcp(LcpConstants.CMD_UI_NAV, op)
    }

    private fun actionToggleAuxMute(aux0: Int, nowMs: Long) {
        val bitIdx = when (aux0) {
            LcpConstants.AUX_BRAIN -> 8
            LcpConstants.AUX_PUNCH -> 9
            LcpConstants.AUX_MOD -> 10
            else -> {
                footer = "${trackLabel(aux0)} has no mute"
                uiDirty = true
                return
            }
        }
        val bit = 1 shl bitIdx
        val newMuted = !bitTest(noteMute, bitIdx)
        noteMute = if (newMuted) (noteMute or bit) else (noteMute and bit.inv())
        val req = sendLcp(LcpConstants.CMD_MUTE_SET, 0, aux0, 0, if (newMuted) 1 else 0)
        pendingMuteReqId = req
        muteHoldoffUntilMs = nowMs + 400L
        footer = if (newMuted) "Mute ${trackLabel(aux0)}" else "Unmute ${trackLabel(aux0)}"
        padsDirty = true
        uiDirty = true
    }

    private fun actionToggleNoteMute(t: Int, nowMs: Long) {
        val idx = (t - 1).coerceIn(0, 7)
        val bit = 1 shl idx
        val newMuted = !isEffectivelyMuted(t)

        if (soloMask != 0) {
            sendLcp(LcpConstants.CMD_MUTE_SET, 2, 0, 0, 0)
            soloMask = 0
        }
        if (!newMuted && mixMute[idx] == 1) {
            sendLcp(LcpConstants.CMD_MUTE_SET, 1, idx, 0, 0)
            mixMute[idx] = 0
        }

        noteMute = if (newMuted) (noteMute or bit) else (noteMute and bit.inv())
        if (newMuted) {
            meters[idx] = 0.0
        }
        val req = sendLcp(LcpConstants.CMD_MUTE_SET, 0, idx, 0, if (newMuted) 1 else 0)
        pendingMuteReqId = req
        muteHoldoffUntilMs = nowMs + 400L
        footer = if (newMuted) "Mute T$t" else "Unmute T$t"
        padsDirty = true
        uiDirty = true
    }

    private fun actionSoloViaNoteMute(t: Int, nowMs: Long) {
        val idx = (t - 1).coerceIn(0, 7)
        val soloOtherMask = 0xFF xor (1 shl idx)
        val alreadySoleUnmuted = (noteMute and 0xFF) == soloOtherMask && soloMask == 0 && !isAudioMuted(t)
        val targetMask = if (alreadySoleUnmuted) 0x00 else soloOtherMask

        var lastReq = 0
        if (soloMask != 0) {
            lastReq = sendLcp(LcpConstants.CMD_MUTE_SET, 2, 0, 0, 0)
            soloMask = 0
        }

        for (trk in 0 until 8) {
            val wantMuted = ((targetMask ushr trk) and 1) != 0
            val hadNoteMute = ((noteMute ushr trk) and 1) != 0
            if (!wantMuted && mixMute[trk] == 1) {
                lastReq = sendLcp(LcpConstants.CMD_MUTE_SET, 1, trk, 0, 0)
                mixMute[trk] = 0
            }
            if (wantMuted != hadNoteMute) {
                lastReq = sendLcp(LcpConstants.CMD_MUTE_SET, 0, trk, 0, if (wantMuted) 1 else 0)
            }
            if (wantMuted) {
                meters[trk] = 0.0
            }
        }

        noteMute = (noteMute and 0xFF.inv()) or targetMask
        if (lastReq != 0) {
            pendingMuteReqId = lastReq
            muteHoldoffUntilMs = nowMs + 450L
        }
        footer = if (targetMask == 0) "Unmute All" else "Solo T$t"
        padsDirty = true
        uiDirty = true
    }

    private fun actionToggleMode(m: PadMode) {
        disarmConfirm(silent = true)
        releaseDrumPads()
        padModeBeforeSeq = null
        val nextMode = if (padMode == m) PadMode.FREE else m
        padMode = nextMode
        if (nextMode != PadMode.DRUMS && middleView == MiddleView.DRUM_SEQ) {
            middleView = MiddleView.METERS
        }
        if (nextMode == PadMode.SCENES && r2Page != 0) {
            sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_HOME)
        }
        footer = if (nextMode == PadMode.DRUMS && !isKitReady()) {
            "Drums disabled: T${cfg.kitTrack} is not a kit"
        } else {
            ""
        }
        padsDirty = true
        uiDirty = true
    }

    private fun actionEncoder(k: Int, d: Int, nowMs: Long) {
        if (d == 0) return
        disarmConfirm(silent = false)
        if (shift) shiftUsed = true
        if (recHoldBtn != 0) {
            recHoldUsed = true
            if (!recHoldActive) {
                recHoldActive = true
                sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_REC_HOLD_ON)
                footer = "Record Settings (K5–K8)"
            }
        }
        val pid = k - 1
        val pr = params[pid]
        if (link == LinkStatus.LINKED && !pr.avail && recHoldBtn == 0) return

        lastTickNowMs = nowMs
        knobTouchedUntilMs[pid] = nowMs + LcpConstants.KNOB_TOUCH_HOLD_MS
        uiDirty = true

        val key = "$uiTrack:$instTrack:$r2Page:$pid:${pr.name}"
        val kIdx = k - 1
        if (knobKey[kIdx] != key) {
            knobKey[kIdx] = key
            knobAccum[kIdx] = 0
        }

        val tps = knobTicksPerStep(pr)
        if (tps <= 1) {
            emitOrCoalesceParamDelta(pid, d, nowMs)
            return
        }

        var acc = knobAccum[kIdx]
        if (acc * d < 0) acc = 0
        // (a fast turn reports many ticks at once: among a few values it would jump over them)
        acc += if (!pr.relOnly && pr.hi - pr.lo < FEW_VALUES) d.coerceIn(-3, 3) else d
        var steps = 0
        while (acc >= tps) {
            steps++
            acc -= tps
        }
        while (acc <= -tps) {
            steps--
            acc += tps
        }
        knobAccum[kIdx] = acc
        if (steps != 0) {
            emitOrCoalesceParamDelta(pid, steps, nowMs)
        }
    }

    private fun emitOrCoalesceParamDelta(pid: Int, steps: Int, nowMs: Long) {
        if (steps == 0 || pid !in 0..15) return
        if (pendingParamDelta[pid] == 0 &&
            (lastParamDeltaMs[pid] == 0L || nowMs - lastParamDeltaMs[pid] >= PARAM_DELTA_MIN_INTERVAL_MS)
        ) {
            lastParamDeltaMs[pid] = nowMs
            sendLcp(LcpConstants.CMD_PARAM_DELTA, LcpConstants.NONE7, pid, s7(steps))
        } else {
            pendingParamDelta[pid] = (pendingParamDelta[pid] + steps).coerceIn(-63, 63)
            pendingParamTrack[pid] = uiTrack
        }
    }

    private fun flushPendingParamDeltas(nowMs: Long) {
        for (pid in 0 until 16) {
            val d = pendingParamDelta[pid]
            if (d != 0 && nowMs - lastParamDeltaMs[pid] >= PARAM_DELTA_MIN_INTERVAL_MS) {
                pendingParamDelta[pid] = 0
                if (pendingParamTrack[pid] == uiTrack) {
                    lastParamDeltaMs[pid] = nowMs
                    sendLcp(LcpConstants.CMD_PARAM_DELTA, LcpConstants.NONE7, pid, s7(d))
                }
            }
        }
    }

    private fun enterTrackSeq() {
        disarmConfirm(silent = true)
        releaseDrumPads()
        sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_SEQ)
        val seqT0 = activeSeqTrack0()
        if (seqT0 in 0..7 || isAuxPad8Track(seqT0)) {
            if (middleView != MiddleView.TRACK_SEQ) padModeBeforeSeq = padMode
            middleView = MiddleView.TRACK_SEQ
            padMode = PadMode.FREE
            trackFollowPlayhead = true
            sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, seqT0, trackSeqPage)
        }
        footer = ""
    }

    private fun exitTrackSeq(nextView: MiddleView) {
        releaseHeldStepPads()
        if (middleView == MiddleView.TRACK_SEQ && sink.isFm1TransportReady()) {
            sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, LcpConstants.NONE7, 0x7E)
        }
        middleView = nextView
        padModeBeforeSeq?.let { padMode = it }
        padModeBeforeSeq = null
        trackHeldMask = 0
    }

    private fun handleTrackStepPadDown(padNote: Int, stepOfs: Int) {
        if (!hasActiveSeqPattern()) return
        val absStep = trackSeqPage * 16 + stepOfs
        if (absStep >= trackPatLen) return
        val seqT0 = activeSeqTrack0()
        heldStepPads[padNote] = HeldStep(seqT0, trackSeqPage, stepOfs)
        trackHeldMask = trackHeldMask or (1 shl stepOfs)
        sendLcp(LcpConstants.CMD_STEP_PAD, seqT0, trackSeqPage, stepOfs, 1)
        padsDirty = true
        uiDirty = true
    }

    private fun actionTrackSeqPage(dir: Int) {
        disarmConfirm(silent = true)
        if (middleView != MiddleView.TRACK_SEQ) return
        val mp = trackMaxPage()
        val np = (trackSeqPage + dir).coerceIn(0, mp)
        if (np != trackSeqPage) showTrackSeqPage(np)
    }

    private fun showTrackSeqPage(page: Int) {
        releaseHeldStepPads()
        trackSeqPage = page
        if (play == 1 && trackPlayStep >= 0) {
            trackFollowPlayhead = page == trackPlayStep / 16
        }
        sendLcp(LcpConstants.CMD_TRACK_STEPS_GET, activeSeqTrack0(), page)
        padsDirty = true
        uiDirty = true
    }

    private fun actionDrumSeqPage(dir: Int) {
        disarmConfirm(silent = true)
        if (!isDrumSeqVisible()) return
        val mp = drumMaxPage()
        val np = (drumPage + dir).coerceIn(0, mp)
        if (np != drumPage) {
            drumPage = np
            if (play == 1 && drumPlayStep >= 0) {
                drumFollowPlayhead = np == drumPlayStep / 16
            }
            requestAllDrumSteps()
            padsDirty = true
            uiDirty = true
        }
    }

    private fun actionScenePage(dir: Int) {
        disarmConfirm(silent = true)
        val np = (scenePage + dir).coerceIn(0, 1)
        if (np != scenePage) {
            scenePage = np
            sendLcp(LcpConstants.CMD_SCENE_PAGE, np)
            padsDirty = true
            uiDirty = true
        }
    }

    private fun actionDrumStepToggle(stepOfs: Int) {
        val hd = activeHeldDrum() ?: return
        val step = drumPage * 16 + stepOfs
        if (step >= drumPatLen) return
        val mask = drumMasks[hd - 1]
        drumMasks[hd - 1] = mask xor (1 shl stepOfs)
        sendLcp(
            LcpConstants.CMD_DRUM_STEP_TOGGLE,
            cfg.kitTrack - 1,
            hd - 1,
            step and 0x7F,
            (step ushr 7) and 0x7F,
        )
        padsDirty = true
    }

    // --- Patterns, bars and scenes: one set of rules (SlotClipboard), done over LCP here ---

    private fun hasClip(): Boolean = flagHas(caps, LcpConstants.CAP_MENU)

    private fun say(text: String, nowMs: Long) {
        notice = text
        noticeUntilMs = nowMs + NOTICE_MS
        uiDirty = true
    }

    private fun patternSlot(trk0: Int, p: Int) = Slot(SlotKind.PATTERN, p, trk0, p)

    private fun patternFill(trk0: Int, p: Int): SlotFill = when {
        isPatUsed0(trk0, p) -> SlotFill.FILLED
        p == patOf(trk0) -> SlotFill.BLANK
        else -> SlotFill.EMPTY
    }

    /** As the firmware's: the synths and the conductor share a kind, the kits another, each other aux track its own. */
    private fun patKind(trk0: Int): Int = when {
        trk0 > LcpConstants.AUX_BRAIN -> trk0
        trk0 < LcpConstants.AUX_BRAIN && tracks[trk0].eng == LcpConstants.EG_KIT -> -1
        else -> 0
    }

    private fun canPaste(from: Slot, to: Slot): Boolean =
        from.kind == to.kind && (from.kind == SlotKind.SCENE || patKind(from.trk0) == patKind(to.trk0))

    private fun slotLabel(s: Slot): String = when (s.kind) {
        SlotKind.PATTERN -> "${trackLabel(s.trk0)} P${s.idx + 1}"
        SlotKind.BAR -> "${trackLabel(s.trk0)} P${s.pat + 1} bar ${s.idx + 1}"
        SlotKind.SCENE -> "S${s.idx + 1}"
    }

    /** What the pads are waiting for, or "". */
    private fun slotPrompt(): String {
        val ask = slots.ask
        val carried = slots.carried
        return when {
            ask?.kind == SlotAskKind.CREATE && ask.slot.kind == SlotKind.BAR ->
                "Tap bar ${ask.slot.idx + 1} again to EXTEND to ${(ask.slot.idx + 1) * 16} steps"

            ask?.kind == SlotAskKind.CREATE -> "Tap ${slotLabel(ask.slot)} again to CREATE"
            ask?.kind == SlotAskKind.DELETE -> "Tap ${slotLabel(ask.slot)} again to DELETE"
            ask != null -> "Tap ${slotLabel(ask.slot)} again to REPLACE it with ${slotLabel(ask.from!!)}"
            carried != null -> {
                val what = when (carried.kind) {
                    SlotKind.PATTERN -> "a pattern"
                    SlotKind.BAR -> "a bar"
                    SlotKind.SCENE -> "a scene"
                }
                "Copying ${slotLabel(carried)}  ·  Tap $what to paste  ·  Tap Shift to cancel"
            }

            else -> ""
        }
    }

    private fun holdText(): String =
        if (cfg.deleteHoldMs % 1000L == 0L) "${cfg.deleteHoldMs / 1000L}s" else "${cfg.deleteHoldMs / 1000.0}s"

    private fun handleScenePadDown(padNote: Int, sc: Int, nowMs: Long) {
        val fill = if (bitTestLong(sceneMask, sc)) SlotFill.FILLED else SlotFill.EMPTY
        pressSlot(padNote, Slot(SlotKind.SCENE, sc), fill, nowMs)
    }

    private fun handlePatternPadDown(padNote: Int, p: Int, nowMs: Long) {
        val t0 = activePatternTrack0()
        pressSlot(padNote, patternSlot(t0, p), patternFill(t0, p), nowMs)
    }

    /**
     * The bars over the steps. While playing, a pattern picked is only cued: a bar in hand then goes to that one ([sure]
     * false: its length isn't known yet, so every bar counts as filled and asks first), not to the one still playing.
     */
    private class BarRow(val trk0: Int, val pat: Int, val count: Int, val shown: Int, val sure: Boolean)

    private fun barRow(): BarRow? {
        val t0 = activeSeqTrack0()
        val cued = patCuedOf(t0)
        val max = if (t0 == LcpConstants.AUX_WEAVE) LcpConstants.MAX_BARS_WEAVE else LcpConstants.MAX_BARS
        if (slots.carried?.kind == SlotKind.BAR && cued != null && cued != patOf(t0)) {
            return BarRow(t0, cued, min(max, 8), min(max, 8), sure = false)
        }
        if (!hasActiveSeqPattern() || trackPatLen <= 0) return null
        val count = trackMaxPage() + 1
        return BarRow(t0, patOf(t0), count, min(max, if (count >= 8) 16 else 8), sure = true)
    }

    private fun drawBarPads() {
        val row = barRow()
        val ask = slots.ask
        val growTo = if (ask?.kind == SlotAskKind.CREATE && ask.slot.kind == SlotKind.BAR) ask.slot.idx else -1
        val playing = if (play == 1 && trackPlayStep >= 0) trackPlayStep / 16 else -1
        for (i in 0 until 16) {
            val pad = indexToPad(i)
            when {
                row == null || i >= row.shown -> setPadLed(pad, 0, 0)
                i in row.count..growTo -> setPadLed(pad, LcpConstants.PAD_GREEN, 6)
                else -> drawSlotPad(
                    pad = pad,
                    slot = Slot(SlotKind.BAR, i, row.trk0, row.pat),
                    color = LcpConstants.PAD_WHITE,
                    fill = if (i < row.count) SlotFill.FILLED else SlotFill.EMPTY,
                    isCurrent = row.sure && i == trackSeqPage,
                    isNext = row.sure && i == playing && i != trackSeqPage,
                    filledMode = 2,
                )
            }
        }
    }

    private fun handleBarPadDown(padNote: Int, i: Int, nowMs: Long) {
        val row = barRow()
        if (row == null || i >= row.shown) {
            disarmConfirm(silent = false)
            if (row == null) say("No pattern in this scene", nowMs)
            return
        }
        val fill = if (i < row.count) SlotFill.FILLED else SlotFill.EMPTY
        if (fill == SlotFill.EMPTY && !hasClip()) {
            say(NEEDS_FIRMWARE, nowMs)
            return
        }
        pressSlot(padNote, Slot(SlotKind.BAR, i, row.trk0, row.pat), fill, nowMs)
    }

    private fun pressSlot(padNote: Int, slot: Slot, fill: SlotFill, nowMs: Long) {
        footer = ""
        notice = ""
        onSlotEvent(slots.press(padNote, slot, fill, nowMs, ::canPaste), nowMs)
        padsDirty = true
        uiDirty = true
    }

    private fun onSlotEvent(ev: SlotEvent, nowMs: Long) {
        when (ev) {
            SlotEvent.None -> return
            SlotEvent.Dropped -> say("Copy cancelled", nowMs)
            is SlotEvent.Blocked -> say(KIND_MISMATCH, nowMs)
            is SlotEvent.Copy -> copySlot(ev.from, ev.to, ev.overwrite, nowMs)
            is SlotEvent.Select -> when (ev.slot.kind) {
                SlotKind.PATTERN -> pickPattern(ev.slot)
                SlotKind.BAR -> showTrackSeqPage(ev.slot.idx)
                SlotKind.SCENE -> sendLcp(LcpConstants.CMD_SCENE_SELECT, ev.slot.idx, 0)
            }

            is SlotEvent.Create -> when (ev.slot.kind) {
                SlotKind.PATTERN -> {
                    pickPattern(ev.slot)
                    say("Created ${slotLabel(ev.slot)}", nowMs)
                }

                SlotKind.BAR -> {
                    val steps = (ev.slot.idx + 1) * 16
                    sendLcp(LcpConstants.CMD_PATTERN_LEN, ev.slot.trk0, steps and 0x7F, steps ushr 7)
                    trackPatLen = steps
                    showTrackSeqPage(ev.slot.idx)
                    say("Extended to $steps steps", nowMs)
                }

                SlotKind.SCENE -> {
                    sendLcp(LcpConstants.CMD_SCENE_CREATE, ev.slot.idx, 1)
                    say("Created scene ${slotLabel(ev.slot)}", nowMs)
                }
            }

            is SlotEvent.Delete -> {
                when (ev.slot.kind) {
                    SlotKind.PATTERN -> sendLcp(LcpConstants.CMD_PATTERN_CLEAR, ev.slot.trk0, ev.slot.idx)
                    SlotKind.SCENE -> sendLcp(LcpConstants.CMD_SCENE_CLEAR, ev.slot.idx)
                    SlotKind.BAR -> return
                }
                say("Deleted ${slotLabel(ev.slot)}", nowMs)
            }
        }
        padsDirty = true
        uiDirty = true
    }

    private fun pickPattern(slot: Slot) {
        drumPage = 0
        drumFollowPlayhead = true
        sendLcp(LcpConstants.CMD_PATTERN_SELECT, slot.trk0, slot.idx)
        footer = "${trackLabel(slot.trk0)} · Pattern P${slot.idx + 1}"
        if (slots.carried?.kind == SlotKind.BAR) {
            // A bar in hand: straight to this pattern's bars. While playing the pick is only cued, and the FM-1 says so
            // a moment from now: until then a press must not reach the pattern still playing
            if (play == 1 && slot.idx != patOf(slot.trk0)) {
                val ai = auxIndexFor(slot.trk0)
                if (ai >= 0) auxPatCued[ai] = slot.idx else patCued[slot.trk0] = slot.idx
            }
            trackSeqPage = 0
            enterTrackSeq()
        }
    }

    private fun copySlot(from: Slot, to: Slot, overwrite: Boolean, nowMs: Long) {
        if (!hasClip()) {
            if (from.kind != SlotKind.PATTERN || from.trk0 != to.trk0 || overwrite) {
                say(NEEDS_FIRMWARE, nowMs)
                return
            }
            sendLcp(LcpConstants.CMD_PATTERN_CLONE, from.trk0, from.idx, to.idx, 1)
        } else {
            val kind = when (from.kind) {
                SlotKind.PATTERN -> LcpConstants.CLIP_PATTERN
                SlotKind.BAR -> LcpConstants.CLIP_BAR
                SlotKind.SCENE -> LcpConstants.CLIP_SCENE
            }
            condCrossed = from.kind != SlotKind.SCENE &&
                (from.trk0 == LcpConstants.AUX_BRAIN) != (to.trk0 == LcpConstants.AUX_BRAIN)
            val flags = LcpConstants.CLIP_GO_TO or if (overwrite) LcpConstants.CLIP_OVERWRITE else 0
            sendLcp(
                LcpConstants.CMD_CLIP_PASTE,
                kind, from.trk0, from.pat, from.idx, to.trk0, to.pat, to.idx, flags,
            )
        }
        when (to.kind) {
            SlotKind.PATTERN -> {
                drumPage = 0
                drumFollowPlayhead = true
            }

            SlotKind.BAR -> if (to.pat == patOf(to.trk0)) {
                trackPatLen = max(trackPatLen, (to.idx + 1) * 16)
                showTrackSeqPage(to.idx)
            }

            SlotKind.SCENE -> Unit
        }
        say("Copied ${slotLabel(from)} → ${slotLabel(to)}", nowMs)
    }

    private fun actionUndo(nowMs: Long) {
        if (hasClip()) {
            undoReqId = sendLcp(LcpConstants.CMD_UI_NAV, LcpConstants.UI_NAV_UNDO)
        } else {
            say(NEEDS_FIRMWARE, nowMs)
        }
    }

    private fun requestAllDrumSteps() {
        if (isKitReady()) {
            sendLcp(LcpConstants.CMD_DRUM_STEPS_GET, cfg.kitTrack - 1, LcpConstants.NONE7, drumPage)
        }
    }

    // -------------------------------------------------------------------------
    // Geometry & State Predicates
    // -------------------------------------------------------------------------

    private enum class ArrowMode { STEP_MOVE, TRACK_PAGE, DRUM_PAGE, SCENE_PAGE, NONE }

    private fun arrowMode(): ArrowMode = when {
        middleView == MiddleView.TRACK_SEQ && heldStepPads.isNotEmpty() -> ArrowMode.STEP_MOVE
        middleView == MiddleView.TRACK_SEQ && trackMaxPage() > 0 -> ArrowMode.TRACK_PAGE
        padMode == PadMode.DRUMS && (activeHeldDrum() != null || (middleView == MiddleView.DRUM_SEQ && drumMaxPage() > 0)) ->
            ArrowMode.DRUM_PAGE

        padMode == PadMode.SCENES -> ArrowMode.SCENE_PAGE
        else -> ArrowMode.NONE
    }

    private fun isBarRowVisible(): Boolean = middleView == MiddleView.TRACK_SEQ && padMode == PadMode.FREE

    private fun trackMaxPage(): Int = (max(1, trackPatLen) - 1) / 16

    private fun isKitReady(): Boolean = tracks[cfg.kitTrack - 1].eng == LcpConstants.EG_KIT

    private fun activeHeldDrum(): Int? =
        if (padMode != PadMode.DRUMS || heldDrumStack.isEmpty()) null else heldDrumStack.last().d

    private fun isDrumSeqVisible(): Boolean =
        padMode == PadMode.DRUMS && middleView == MiddleView.DRUM_SEQ

    private fun drumMaxPage(): Int = (max(1, drumPatLen) - 1) / 16

    private fun isAuxMuted(trk0: Int): Boolean = when (trk0) {
        LcpConstants.AUX_BRAIN -> bitTest(noteMute, 8)
        LcpConstants.AUX_PUNCH -> bitTest(noteMute, 9)
        LcpConstants.AUX_MOD -> bitTest(noteMute, 10)
        else -> false
    }

    private fun isNoteMuted(t: Int): Boolean = bitTest(noteMute, t - 1)
    private fun isSoloed(t: Int): Boolean = bitTest(soloMask, t - 1)
    private fun isAudioMuted(t: Int): Boolean = mixMute[t - 1] == 1

    private fun isEffectivelyMuted(t: Int): Boolean {
        if (soloMask != 0) return !isSoloed(t)
        return isNoteMuted(t) || isAudioMuted(t)
    }

    private fun avgStepDrumColor(stepOfs: Int): Int? {
        var count = 0
        var single = 0
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        for (d in 1..11) {
            if (bitTest(drumMasks[d - 1], stepOfs)) {
                count++
                single = d
                val rgb = LcpConstants.DRUM_RGB[d - 1]
                sr += rgb.r
                sg += rgb.g
                sb += rgb.b
            }
        }
        return when (count) {
            0 -> null
            1 -> LcpConstants.DRUM_COLORS[single - 1]
            else -> LcpConstants.nearestApcColor(sr / count, sg / count, sb / count)
        }
    }

    /** The FM-1's, unless the settings have another. */
    private fun shownTheme(): FmTheme = cfg.displayTheme?.theme ?: themeSlots.at(themeIx)

    /** Track [t]'s color, 0 to 7: the one that the FM-1 says, or that of the theme in the settings. */
    private fun inkOf(t: Int): Rgb8 = cfg.displayTheme?.theme?.ink?.get(t) ?: tracks[t].rgb

    private fun recomputeTrackApcColors() {
        val th = shownTheme()
        for (t in 0 until 8) {
            val c = inkOf(t)
            val r7 = ((c.r * 127) / 255.0).roundToInt().coerceIn(0, 127)
            val g7 = ((c.g * 127) / 255.0).roundToInt().coerceIn(0, 127)
            val b7 = ((c.b * 127) / 255.0).roundToInt().coerceIn(0, 127)
            tracks[t].apc = th.padFor(r7, g7, b7, t)
        }
    }

    private fun resetStateTables() {
        val th = shownTheme()
        for (idx in 0 until 8) {
            tracks[idx] = defaultTrack(idx, th)
            mixMute[idx] = 0
            meters[idx] = 0.0
            pats[idx] = 0
            patCued[idx] = null
            patUsed[idx] = 0
            knobAccum[idx] = 0
            knobKey[idx] = ""
        }
        for (i in 0 until 4) {
            auxPats[i] = if (i == 3) LcpConstants.NONE7 else 0
            auxPatCued[i] = null
            auxPatUsed[i] = 0
        }
        pad8AuxTrack0 = null
        pendingDirectTrackSelect0 = -1
        knobTouchedUntilMs.fill(0L)
        for (p in 0 until 16) params[p] = ParamModel()
        for (d in 0 until 11) drumMasks[d] = 0
    }

    private fun defaultTrack(idx0: Int, th: FmTheme): TrackModel {
        val t = idx0 + 1
        return TrackModel(
            ch = t,
            midiOut = 1,
            eng = if (t == 1) LcpConstants.EG_KIT else 0,
            kslot = if (t == 1) 0 else 127,
            rgb = th.ink[idx0],
            apc = th.pads[idx0],
            pkind = 0,
            pid = LcpConstants.NONE14,
            name = if (t == 1) "kit" else "T$t",
            kitNote0 = kitNote0,
        )
    }

    companion object {
        private const val PARAM_DELTA_MIN_INTERVAL_MS = 18L
        private const val FEW_VALUES = 10
        private const val NOTICE_MS = 2500L
        private const val PAGES_PID = LcpConstants.ROW_PAGES - LcpConstants.ROW_KNOB
        private const val ASK_MS = 500L // (the names of 126 presets take about as long over Bluetooth)
        private const val PICKED_MS = 800L
        private const val NEEDS_FIRMWARE = "That needs a newer SPOOL-8 firmware on the FM-1"
        private const val KIND_MISMATCH = "Can't paste there: kits only go to kits, synths to synths or COND"

        /** How bright a pad looks at each of the APC's seven steady levels. */
        private val PAD_LEVELS = floatArrayOf(0.13f, 0.32f, 0.46f, 0.6f, 0.74f, 0.88f, 1f)

        fun padIndex(p: Int): Int = (4 - p / 8) * 8 + (p % 8)
        fun indexToPad(i: Int): Int = (4 - i / 8) * 8 + (i % 8)

        fun drumIndex(i: Int): Int? {
            val r = i / 8
            val c = i % 8
            val d = r * 6 + c + 1
            return if (r < 2 && c < 6 && d <= 11) d else null
        }

        private fun b(msg: ByteArray, index: Int): Int =
            if (index in msg.indices) msg[index].toInt() and 0xFF else 0

        private fun u14(lo: Int, hi: Int): Int = (lo and 0x7F) or ((hi and 0x7F) shl 7)

        private fun s7(d: Int): Int = if (d < 0) (128 + d) and 0x7F else d and 0x7F

        private fun bitTest(mask: Int, bit: Int): Boolean = ((mask ushr bit) and 1) == 1

        private fun bitTestLong(mask: Long, bit: Int): Boolean = ((mask ushr bit) and 1L) == 1L

        private fun flagHas(flags: Int, bitVal: Int): Boolean = (flags and bitVal) != 0

        private fun readStr(msg: ByteArray, pos: Int): Pair<String, Int> {
            val len = b(msg, pos)
            val sb = StringBuilder(len)
            for (i in 1..len) {
                val c = b(msg, pos + i)
                sb.append(if (c in 32..126) c.toChar() else ' ')
            }
            return sb.toString() to (pos + 1 + len)
        }
    }
}
