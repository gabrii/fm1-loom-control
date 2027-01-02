package com.gabrii.spool8.engine

import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.ThemeCode
import com.gabrii.spool8.theme.Themes

enum class EncoderFormat(val wireName: String, val label: String) {
    SIGNED("signed", "Signed (1..63 / 127..65)"),
    OFFSET("offset", "Offset 64 (64 +/- d)");

    companion object {
        fun fromWireName(value: String?): EncoderFormat =
            entries.firstOrNull { it.wireName == value } ?: SIGNED
    }
}

enum class Fm1TransportPreference(val wireName: String, val label: String) {
    AUTO("auto", "Auto"),
    USB("usb", "USB Cable"),
    BLUETOOTH("bluetooth", "Bluetooth");

    companion object {
        fun fromWireName(value: String?): Fm1TransportPreference =
            entries.firstOrNull { it.wireName == value } ?: AUTO
    }
}

const val DEFAULT_DELETE_HOLD_MS = 2000L

data class SpoolConfig(
    val encoderFormat: EncoderFormat = EncoderFormat.SIGNED,
    val sensitivity: Int = 1,
    val kitTrack: Int = 1,
    val showStoppedMeters: Boolean = true,
    val presetUpDir: Int = -1,
    val meterMs: Int = 67,
    val deleteHoldMs: Long = DEFAULT_DELETE_HOLD_MS,
    val keepScreenOn: Boolean = true,
    val autoReconnectBle: Boolean = true,
    val swapApcPorts: Boolean = false,
    /** The theme that the app shows whatever the FM-1 does, as it is now, or null to follow the FM-1. */
    val displayTheme: AppTheme? = null,
    /** The APC's pads and buttons on a large screen, to play on. */
    val showPads: Boolean = true,
    /** The FM-1's screen in the upper knobs' place. */
    val showFm1Screen: Boolean = true,
    val fm1TransportPreference: Fm1TransportPreference = Fm1TransportPreference.AUTO,
    val lastBleAddress: String? = null,
    val lastBleName: String? = null,
)

/** Where a platform keeps settings (Android's SharedPreferences, iOS's NSUserDefaults). */
interface KeyValueStore {
    fun getString(key: String, default: String?): String?
    fun getInt(key: String, default: Int): Int
    fun getLong(key: String, default: Long): Long
    fun getBoolean(key: String, default: Boolean): Boolean

    /** All of [values] at once: String, Int, Long, Boolean, or null for none. */
    fun putAll(values: Map<String, Any?>)
}

class SpoolConfigStore(private val prefs: KeyValueStore) {

    fun load(): SpoolConfig = SpoolConfig(
        encoderFormat = EncoderFormat.fromWireName(prefs.getString(KEY_ENCODER_FORMAT, null)),
        sensitivity = prefs.getInt(KEY_SENSITIVITY, 1).coerceIn(1, 2),
        kitTrack = prefs.getInt(KEY_KIT_TRACK, 1).coerceIn(1, 8),
        showStoppedMeters = prefs.getBoolean(KEY_SHOW_STOPPED_METERS, true),
        presetUpDir = if (prefs.getInt(KEY_PRESET_UP_DIR, -1) >= 0) 1 else -1,
        meterMs = prefs.getInt(KEY_METER_MS, 67).coerceIn(30, 127),
        deleteHoldMs = prefs.getLong(KEY_DELETE_HOLD_MS, DEFAULT_DELETE_HOLD_MS).coerceIn(500L, 10000L),
        keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true),
        autoReconnectBle = prefs.getBoolean(KEY_AUTO_RECONNECT_BLE, true),
        swapApcPorts = prefs.getBoolean(KEY_SWAP_APC_PORTS, false),
        displayTheme = loadDisplayTheme(),
        showPads = prefs.getBoolean(KEY_SHOW_PADS, true),
        showFm1Screen = prefs.getBoolean(KEY_SHOW_FM1_SCREEN, true),
        fm1TransportPreference = Fm1TransportPreference.fromWireName(
            prefs.getString(KEY_FM1_TRANSPORT_PREF, null),
        ),
        lastBleAddress = prefs.getString(KEY_LAST_BLE_ADDRESS, null),
        lastBleName = prefs.getString(KEY_LAST_BLE_NAME, null),
    )

    private fun loadDisplayTheme(): AppTheme? {
        val id = prefs.getString(KEY_DISPLAY_THEME, null) ?: return Themes.originals.getOrNull(prefs.getInt(KEY_OLD_THEME, -1))
        // (its colors too: the library is read later than this, and the app is colored from the start)
        val colors = prefs.getString(KEY_DISPLAY_COLORS, null)?.let { ThemeCode.read(it) as? ThemeCode.Read.Theme }?.theme
        return Themes.original(id) ?: colors?.let { AppTheme(id, it) }
    }

    fun save(config: SpoolConfig) {
        prefs.putAll(
            mapOf(
                KEY_ENCODER_FORMAT to config.encoderFormat.wireName,
                KEY_SENSITIVITY to config.sensitivity,
                KEY_KIT_TRACK to config.kitTrack,
                KEY_SHOW_STOPPED_METERS to config.showStoppedMeters,
                KEY_PRESET_UP_DIR to config.presetUpDir,
                KEY_METER_MS to config.meterMs,
                KEY_DELETE_HOLD_MS to config.deleteHoldMs,
                KEY_KEEP_SCREEN_ON to config.keepScreenOn,
                KEY_AUTO_RECONNECT_BLE to config.autoReconnectBle,
                KEY_SWAP_APC_PORTS to config.swapApcPorts,
                KEY_DISPLAY_THEME to (config.displayTheme?.id ?: FOLLOW_FM1),
                KEY_DISPLAY_COLORS to config.displayTheme?.let { ThemeCode.write(it.theme) },
                KEY_SHOW_PADS to config.showPads,
                KEY_SHOW_FM1_SCREEN to config.showFm1Screen,
                KEY_FM1_TRANSPORT_PREF to config.fm1TransportPreference.wireName,
                KEY_LAST_BLE_ADDRESS to config.lastBleAddress,
                KEY_LAST_BLE_NAME to config.lastBleName,
            ),
        )
    }

    companion object {
        private const val KEY_ENCODER_FORMAT = "encoder_format"
        private const val KEY_SENSITIVITY = "sensitivity"
        private const val KEY_KIT_TRACK = "kit_track"
        private const val KEY_SHOW_STOPPED_METERS = "show_stopped_meters"
        private const val KEY_PRESET_UP_DIR = "preset_up_dir"
        private const val KEY_METER_MS = "meter_ms"
        // (a new key: every install had the old 3 s default stored under "delete_hold_ms")
        private const val KEY_DELETE_HOLD_MS = "hold_to_delete_ms"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_AUTO_RECONNECT_BLE = "auto_reconnect_ble"
        private const val KEY_SWAP_APC_PORTS = "swap_apc_ports"
        private const val KEY_DISPLAY_THEME = "display_theme"
        private const val KEY_DISPLAY_COLORS = "display_theme_colors"
        // (before it: 0 to 2, one of the FM-1's three themes, or -1 to follow it)
        private const val KEY_OLD_THEME = "theme_override"
        private const val FOLLOW_FM1 = "fm1"
        private const val KEY_SHOW_PADS = "show_pads"
        private const val KEY_SHOW_FM1_SCREEN = "show_fm1_screen"
        private const val KEY_FM1_TRANSPORT_PREF = "fm1_transport_pref"
        private const val KEY_LAST_BLE_ADDRESS = "last_ble_address"
        private const val KEY_LAST_BLE_NAME = "last_ble_name"
    }
}
