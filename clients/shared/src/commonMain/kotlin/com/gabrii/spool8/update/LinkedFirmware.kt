package com.gabrii.spool8.update

import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.protocol.LcpConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the linked FM-1 runs, in its own words over LCP. Who answers there is SPOOL-8 for certain: to an installer LOOM-8 says
 * the same as it does. Everything here happens on the engine's thread.
 */
internal class LinkedFirmware(
    /** Sends a command without arguments to the FM-1. */
    private val send: (cmd: Int) -> Unit,
) {
    private val _firmware = MutableStateFlow<Fm1Firmware?>(null)

    /** Null with no FM-1 linked, and for the moment until it has told. */
    val firmware: StateFlow<Fm1Firmware?> = _firmware.asStateFlow()

    /** What its HELLO_REPLY says of it, while it's asked for the rest. */
    private var asked: Fm1Firmware? = null
    private var tries = 0
    private var askedMs = 0L

    /** The FM-1 said hello: what its firmware can do, and its version's first two numbers, which are all that an earlier one tells. */
    fun onLinked(caps: Int, major: Int, minor: Int) {
        val byHello = Fm1Firmware(FirmwareMaker.SPOOL8, SPOOL_8, "$major.$minor")
        if (caps and LcpConstants.CAP_VERSION == 0) {
            asked = null
            _firmware.value = byHello
            return
        }
        asked = byHello
        tries = 0
    }

    fun onUnlinked() {
        asked = null
        _firmware.value = null
    }

    fun onVersion(body: ByteArray) {
        _firmware.value = firmwareIn(body) ?: return
        asked = null
    }

    fun tick(nowMs: Long) {
        val byHello = asked ?: return
        if (tries > 0 && nowMs - askedMs < ASK_AGAIN_MS) return
        if (tries == MOST_TRIES) {
            asked = null
            if (_firmware.value == null) _firmware.value = byHello
            return
        }
        tries++
        askedMs = nowMs
        send(LcpConstants.CMD_VERSION)
    }

    companion object {
        private const val SPOOL_8 = "SPOOL-8"
        private const val ASK_AGAIN_MS = 500L // (its answer is lost when much else is on its way: just after the hello)
        private const val MOST_TRIES = 10

        /** What MSG_VERSION says: null when some of it is missing. What a later firmware adds at its end is skipped. */
        fun firmwareIn(body: ByteArray): Fm1Firmware? {
            val name = textAt(body, NAME) ?: return null
            val version = textAt(body, NAME + 1 + name.length) ?: return null
            return Fm1Firmware(
                maker = if (name == SPOOL_8) FirmwareMaker.SPOOL8 else FirmwareMaker.FM1_BASE,
                name = name,
                version = version,
                build = body[1] + (body[2].toInt() shl 7),
                interfaceNumber = body[3].toInt(),
                edition = when (body[4].toInt()) {
                    0 -> MirrorEdition.STANDARD
                    1 -> MirrorEdition.SD_CARD
                    else -> null
                },
            )
        }

        /** The same of a whole message, or of the refusal that a SPOOL-8 from before it gives. Null for any other. */
        fun firmwareOfMessage(m: ByteArray): Fm1Firmware? {
            if (m.size < 8 || m[1].toInt() != LcpConstants.H0 || m[2].toInt() != LcpConstants.H1 || m[3].toInt() != LcpConstants.H2) return null
            return when (m[5].toInt()) {
                LcpConstants.MSG_VERSION -> firmwareIn(m.copyOfRange(6, m.size - 1))
                LcpConstants.MSG_ACK -> Fm1Firmware(FirmwareMaker.SPOOL8, SPOOL_8).takeIf { m[7].toInt() == LcpConstants.CMD_VERSION }
                else -> null
            }
        }

        private const val NAME = 5

        /** A text after its length, or null when it isn't all there. */
        private fun textAt(body: ByteArray, at: Int): String? {
            val from = at + 1
            val to = from + (body.getOrNull(at) ?: return null)
            return if (to > from && to <= body.size) body.decodeToString(from, to) else null
        }
    }
}
