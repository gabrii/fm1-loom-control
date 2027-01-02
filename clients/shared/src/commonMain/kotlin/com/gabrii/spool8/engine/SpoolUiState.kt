package com.gabrii.spool8.engine

import com.gabrii.spool8.protocol.LcpConstants
import com.gabrii.spool8.protocol.LcpConstants.Rgb8
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.Themes

enum class LinkStatus {
    LINKING,
    SYNCING,
    LINKED,
    OFFLINE,
}

enum class PadMode {
    FREE,
    SCENES,
    DRUMS,
}

enum class MiddleView {
    METERS,
    PATTERNS,
    DRUM_SEQ,
    TRACK_SEQ,
}

enum class SustainState {
    OFF,
    ARMED,
    ON,
}

enum class TrackStatusKind {
    NONE,
    SOLO,
    MUTE,
    WET,
}

data class TrackRowUi(
    val trackNumber: Int,
    val isSelected: Boolean,
    val patternText: String,
    val name: String,
    val inkRgb: Rgb8,
    val isEffectivelyMuted: Boolean,
    val meterNormalized: Float,
    val statusText: String,
    val statusKind: TrackStatusKind,
)

data class AuxTrackButtonUi(
    val trackId0: Int,
    val label: String,
    val isSelected: Boolean,
)

data class KnobCellUi(
    val index: Int,
    val name: String,
    val valueText: String,
    val available: Boolean,
    val isLinked: Boolean,
    val isLiveLocked: Boolean,
    val isBipolar: Boolean,
    val showBar: Boolean,
    val normalizedValue: Float,
    val liveNormalizedValue: Float?,
    val accentRgb: Rgb8,
    val isTouched: Boolean = false,
    val isList: Boolean = false,
    /** How many values it has; 0 when the FM-1 doesn't say. */
    val optionCount: Int = 0,
    /** Its values are the pages of the screen: drawn as the FM-1's page dots. */
    val isPages: Boolean = false,
    /** The value it has now, counted from 0; -1 when it is none of them. */
    val valueIndex: Int = -1,
)

data class HeaderPillUi(
    val text: String,
    val bgRgb: Rgb8,
    val fgRgb: Rgb8,
)

/** Row types of a mirrored SEL list, in the order of the firmware's LCP_MR_*. */
enum class MenuRowKind { NOTE, HEAD, ACTION, MENU, VALUE, CHOICE }

data class MenuRowUi(
    val index: Int,
    val kind: MenuRowKind,
    val name: String,
    val value: String = "",
    /** There, but not usable now. */
    val isOff: Boolean = false,
    /** A value whose name opens a list of its own. */
    val opens: Boolean = false,
    /** What it can be set to can be asked for ([OptionsUi]): a few names, or an amount. */
    val hasOptions: Boolean = false,
    /** On or off: a tap changes it. */
    val isSwitch: Boolean = false,
)

/**
 * What a row of the SEL list, or a knob ([row] = `ROW_KNOB` + its pid), can be set to: one of [names] (null for those
 * still on their way), or an [amount]. [current] is the one it has, counted from 0; -1 for none of them.
 */
data class OptionsUi(val row: Int, val current: Int, val names: List<String?>, val amount: AmountUi? = null)

/** An amount from 0 to [most], with the FM-1's own words for both ends ("" when it has none). */
data class AmountUi(val most: Int, val leastText: String, val mostText: String)

/** The list, question or file window the FM-1 has open; [rows] holds null for rows still on their way. */
data class MenuUi(
    val gen: Int,
    val title: String,
    val depth: Int,
    val selected: Int,
    val rows: List<MenuRowUi?>,
    val isQuestion: Boolean = false,
    val isFiles: Boolean = false,
    val first: Int = 0,
    val total: Int = 0,
    /** The lists it was opened from, outermost first. */
    val path: List<String> = emptyList(),
)

/** [SpoolDashboardState.batteryBars]: it's powered over USB. */
const val BATTERY_USB = 4

data class SpoolDashboardState(
    /** What the app is colored by: the FM-1's theme, or the one that the settings name. */
    val theme: FmTheme = Themes.BW.theme,
    val linkStatus: LinkStatus = LinkStatus.OFFLINE,
    val fwVersion: String = "",
    val rxCount: Long = 0L,
    val headerTrackText: String = "T1",
    val headerTrackBgRgb: Rgb8 = Themes.BW.theme.ink[0],
    /** What the track plays now, 0 to 1, as the meter beside its number shows it. */
    val headerMeter: Float = 0f,
    /** The FM-1's button that the page is under, or "" for a page this app doesn't know. */
    val headerSectionText: String = "ENV",
    val headerPageText: String = "Amp Env",
    /** The sections to go to from here; none while the header is not the FM-1's page's. */
    val sections: List<FmSection> = emptyList(),
    val pages: PagesUi = PagesUi(),
    /** [headerSoundText] is a preset or a kit: there are others to pick. */
    val hasPresets: Boolean = false,
    /** The kit sound the page edits ("CGA"), in its pad's color; null off a kit and on a whole kit's pages. */
    val headerDrum: HeaderPillUi? = null,
    val headerSoundText: String = "kit",
    val headerEngineText: String = "kit",
    val modePill: HeaderPillUi = HeaderPillUi("SCNS 1", Themes.BW.theme.panel, Themes.BW.theme.dim),
    val susPill: HeaderPillUi = HeaderPillUi("SUS", Themes.BW.theme.panel, Themes.BW.theme.faint),
    val recPill: HeaderPillUi = HeaderPillUi("REC", Themes.BW.theme.panel, Themes.BW.theme.faint),
    val playPill: HeaderPillUi = HeaderPillUi(PLAY, Themes.BW.theme.panel, Themes.BW.theme.faint),
    val sceneText: String = "S—",
    val sceneActiveHighlight: Boolean = false,
    val bpmText: String = "120.0",
    val isRecording: Boolean = false,
    /** The FM-1's battery: 0 to 3 bars, [BATTERY_USB], or null while that isn't known. */
    val batteryBars: Int? = null,
    val linkDotRgb: Rgb8 = LcpConstants.STATUS_WARN,
    val tracks: List<TrackRowUi> = defaultTracks(),
    val auxTracks: List<AuxTrackButtonUi> = defaultAuxTracks(),
    val shiftActive: Boolean = false,
    val fixedVelocity: Boolean = false,
    val row1Knobs: List<KnobCellUi> = defaultKnobs(0, LcpConstants.DEFAULT_R1_NAMES),
    val row2Knobs: List<KnobCellUi> = defaultKnobs(4, LcpConstants.DEFAULT_R2_NAMES),
    val footerText: String = "Linking with FM-1...",
    /** The footer is asking for a press or telling what just happened: drawn brighter. */
    val footerProminent: Boolean = false,
    val menu: MenuUi? = null,
    /** What the last knob or row asked about can be set to. */
    val options: OptionsUi? = null,
) {
    companion object {
        private fun defaultTracks(): List<TrackRowUi> {
            val th = Themes.BW.theme
            return (1..8).map { t ->
                TrackRowUi(
                    trackNumber = t,
                    isSelected = t == 1,
                    patternText = "P1",
                    name = if (t == 1) "kit" else "T$t",
                    inkRgb = th.ink[t - 1],
                    isEffectivelyMuted = false,
                    meterNormalized = 0f,
                    statusText = "",
                    statusKind = TrackStatusKind.NONE,
                )
            }
        }

        private fun defaultAuxTracks(): List<AuxTrackButtonUi> = listOf(
            AuxTrackButtonUi(LcpConstants.AUX_BRAIN, "COND", false),
            AuxTrackButtonUi(LcpConstants.AUX_PUNCH, "THROW", false),
            AuxTrackButtonUi(LcpConstants.AUX_WEAVE, "WEAVE", false),
            AuxTrackButtonUi(LcpConstants.AUX_MOD, "MOD", false),
        )

        private fun defaultKnobs(offset: Int, names: List<String>): List<KnobCellUi> {
            val ink = Themes.BW.theme.ink[0]
            return names.mapIndexed { i, nm ->
                KnobCellUi(
                    index = offset + i + 1,
                    name = nm,
                    valueText = "—",
                    available = false,
                    isLinked = false,
                    isLiveLocked = false,
                    isBipolar = false,
                    showBar = false,
                    normalizedValue = 0f,
                    liveNormalizedValue = null,
                    accentRgb = ink,
                )
            }
        }
    }
}

enum class BleConnectionState {
    DISCONNECTED,
    SCANNING,
    CONNECTING,
    CONNECTED,
}

enum class ActiveFm1Transport {
    NONE,
    USB,
    BLUETOOTH,
}

data class DiscoveredBleDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val advertisesMidiService: Boolean,
)

data class UsbMidiDeviceSummary(
    val id: Int,
    val name: String,
    val manufacturer: String,
    val inputPortCount: Int,
    val outputPortCount: Int,
    val portNames: List<String>,
    val isApcCandidate: Boolean,
    val isFm1Candidate: Boolean = false,
)

data class ConnectionState(
    val activeFm1Transport: ActiveFm1Transport = ActiveFm1Transport.NONE,
    val bleState: BleConnectionState = BleConnectionState.DISCONNECTED,
    val bleDeviceName: String? = null,
    val bleDeviceAddress: String? = null,
    val bleMtuPayload: Int = 20,
    val bleScanning: Boolean = false,
    val discoveredBleDevices: List<DiscoveredBleDevice> = emptyList(),
    val usbFm1Connected: Boolean = false,
    val usbFm1DeviceId: Int? = null,
    val usbFm1DeviceName: String? = null,
    val apcConnected: Boolean = false,
    val apcDeviceId: Int? = null,
    val apcDeviceName: String? = null,
    val apcControlPortLabel: String? = null,
    val apcKeysPortLabel: String? = null,
    val usbMidiDevices: List<UsbMidiDeviceSummary> = emptyList(),
    val serviceRunningInBackground: Boolean = false,
    val bridgeStopped: Boolean = false,
    val lastTransportError: String? = null,
)
