package com.gabrii.spool8.update.install

/**
 * Not on Linux and ChromeOS: ALSA's sequencer drops a message that doesn't fit its 4096 bytes (snd_seq_midi's
 * output_buffer_size), and Web MIDI can't send one in parts. Android has its own MIDI.
 */
internal actual val sendsLongSysEx: Boolean = takesLongSysEx(userAgent())

internal fun takesLongSysEx(userAgent: String): Boolean =
    "Android" in userAgent || ("Linux" !in userAgent && "CrOS" !in userAgent)

private fun userAgent(): String = js("navigator.userAgent")
