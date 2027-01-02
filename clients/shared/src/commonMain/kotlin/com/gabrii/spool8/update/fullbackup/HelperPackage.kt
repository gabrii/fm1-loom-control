package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.update.install.FirmwareIdentity
import com.gabrii.spool8.update.install.FirmwarePackage
import com.gabrii.spool8.update.install.LoomIdentity
import kotlin.io.encoding.Base64

/**
 * M-Flasher's helper, a program of 8 KB that an FM-1 stores as it does an update's loader, and then runs from its RAM: it reads
 * the flash to whoever asks over USB. Two packages of the same one, since no single one is taken by every firmware.
 *
 * They are m-bootloader's 3.1-f71b87f (stage-fm1-listed.fwsc and stage-fm1.fwsc, as M-Flasher's site has them in web/assets at
 * 8c274a1), MIT, Copyright (c) 2026 Julius Vitkauskas: files/M-Flasher-MIT.txt. No other program may be sent for a backup,
 * because what the FM-1 runs then could do anything to its flash: hence [sha256].
 */
internal enum class HelperPackage(private val sha256: String, private val base64: String) {
    /** With an empty firmware in its list, which the firmwares that come from Felucca look for. */
    LISTED("7a725a5972b0110bd041d25386a510c0d4a506ab647f86a2709bdbe9881393df", LISTED_FWSC),

    /** Without: M-VAVE's own firmware refuses an empty one. */
    PLAIN("b00d99269bc2e96a8b50b7e12ceb4cd559b8e6caec46c26d1f8a3f657bbaee07", PLAIN_FWSC),
    ;

    /** What the FM-1 reads of it. */
    val image: ByteArray by lazy {
        val file = Base64.Mime.decode(base64)
        check(sha256Hex(file) == sha256) { "the helper isn't the one that was tried" }
        FirmwarePackage.imageIn(file)
    }

    companion object {
        /**
         * Those that [who] may take, the likelier one first: a firmware that refuses one goes on as it was, and can be given the
         * other (M-Flasher's web/app.js, startTools).
         */
        fun forFirmware(who: FirmwareIdentity): List<HelperPackage> {
            val number = who.text.substringAfterLast('_').toLongOrNull() ?: 0
            return when {
                who.isMvaves || who.text == BAUD_GIRL -> listOf(PLAIN)
                LoomIdentity.of(who.text) != null || number >= FELUCCAS -> listOf(LISTED, PLAIN)
                else -> listOf(PLAIN, LISTED)
            }
        }

        private const val BAUD_GIRL = "FM-1_102"

        /** Felucca and what comes from it count from here. */
        private const val FELUCCAS = 900
    }
}
