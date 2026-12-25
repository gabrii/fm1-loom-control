package com.example.loom8control.engine

import android.content.Context
import android.content.SharedPreferences

enum class EncoderFormat(val wireName: String, val label: String) {
    SIGNED("signed", "Signed (1..63 / 127..65)"),
    OFFSET("offset", "Offset 64 (64 +/- d)");

    companion object {
        fun fromWireName(value: String?): EncoderFormat =
            entries.firstOrNull { it.wireName == value } ?: SIGNED
    }
}

enum class ThemeOverride(val id: Int, val label: String) {
    FOLLOW_FM1(-1, "Follow FM-1"),
    BW(2, "B/W"),
    TAPE_DECK(0, "Tape Deck"),
    BLUEPRINT(1, "Blueprint");

    companion object {
        fun fromId(id: Int): ThemeOverride = entries.firstOrNull { it.id == id } ?: FOLLOW_FM1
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

data class LoomConfig(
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
    val themeOverride: ThemeOverride = ThemeOverride.FOLLOW_FM1,
    val fm1TransportPreference: Fm1TransportPreference = Fm1TransportPreference.AUTO,
    val lastBleAddress: String? = null,
    val lastBleName: String? = null,
)

class LoomConfigStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): LoomConfig = LoomConfig(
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
        themeOverride = ThemeOverride.fromId(prefs.getInt(KEY_THEME_OVERRIDE, ThemeOverride.FOLLOW_FM1.id)),
        fm1TransportPreference = Fm1TransportPreference.fromWireName(
            prefs.getString(KEY_FM1_TRANSPORT_PREF, null),
        ),
        lastBleAddress = prefs.getString(KEY_LAST_BLE_ADDRESS, null),
        lastBleName = prefs.getString(KEY_LAST_BLE_NAME, null),
    )

    fun save(config: LoomConfig) {
        prefs.edit()
            .putString(KEY_ENCODER_FORMAT, config.encoderFormat.wireName)
            .putInt(KEY_SENSITIVITY, config.sensitivity)
            .putInt(KEY_KIT_TRACK, config.kitTrack)
            .putBoolean(KEY_SHOW_STOPPED_METERS, config.showStoppedMeters)
            .putInt(KEY_PRESET_UP_DIR, config.presetUpDir)
            .putInt(KEY_METER_MS, config.meterMs)
            .putLong(KEY_DELETE_HOLD_MS, config.deleteHoldMs)
            .putBoolean(KEY_KEEP_SCREEN_ON, config.keepScreenOn)
            .putBoolean(KEY_AUTO_RECONNECT_BLE, config.autoReconnectBle)
            .putBoolean(KEY_SWAP_APC_PORTS, config.swapApcPorts)
            .putInt(KEY_THEME_OVERRIDE, config.themeOverride.id)
            .putString(KEY_FM1_TRANSPORT_PREF, config.fm1TransportPreference.wireName)
            .putString(KEY_LAST_BLE_ADDRESS, config.lastBleAddress)
            .putString(KEY_LAST_BLE_NAME, config.lastBleName)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "loom8_control_prefs"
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
        private const val KEY_THEME_OVERRIDE = "theme_override"
        private const val KEY_FM1_TRANSPORT_PREF = "fm1_transport_pref"
        private const val KEY_LAST_BLE_ADDRESS = "last_ble_address"
        private const val KEY_LAST_BLE_NAME = "last_ble_name"
    }
}
