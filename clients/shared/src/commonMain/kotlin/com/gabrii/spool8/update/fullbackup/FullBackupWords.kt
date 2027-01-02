package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.install.LoomIdentity

/** What to tell the person before a full backup begins. */
enum class FullBackupNotice(val text: String) {
    WHAT(
        "A full backup is a copy of everything in the FM-1's memory: its firmware, settings, projects and samples. This app " +
            "can't put it back. M-Flasher can, in a browser on a computer.",
    ),
    PAUSES(
        "The FM-1 goes silent and restarts twice. It takes about half a minute, and its screen says M-FLASHER meanwhile. Leave " +
            "the USB cable in.",
    ),
    PRIVATE("The file also has this FM-1's own number and the Bluetooth devices it's paired with. Don't give it to others."),

    /** SPOOL-8 SD, LOOM-8 SD. */
    CARD("Your projects and samples on the card aren't in it, only the project that is open. Copy the card's files too."),
    CRASHES("Crash reports saved on the FM-1 are erased."),
    UNTRIED("It hasn't been tried with the firmware this FM-1 has. If that doesn't take it, nothing is changed."),
    ;

    companion object {
        fun of(firmware: Fm1Firmware): List<FullBackupNotice> = entries.filter {
            when (it) {
                WHAT, PAUSES, PRIVATE -> true
                CARD -> firmware.edition == MirrorEdition.SD_CARD
                CRASHES -> firmware.maker == FirmwareMaker.SPOOL8 || firmware.maker == FirmwareMaker.FM1_BASE
                UNTRIED -> firmware.identity != HELPER_IDENTITY && !isTried(firmware.identity.orEmpty())
            }
        }

        /** By M-Flasher's authors (its web/app.js, ROUTE_TESTED), and the standard SPOOL-8 by this app's. */
        private fun isTried(identity: String): Boolean =
            identity in TRIED || LoomIdentity.of(identity)?.edition == MirrorEdition.STANDARD

        private val TRIED = setOf("FM-1_015", "FM-1_016", "FM-1_102", "FM-1_918", "FM-1_900", "FM-1_920", "FM-1_91061")
    }
}

/** Why there is no full backup, and what to tell the person. */
enum class FullBackupProblem(val text: String) {
    // Before anything is sent
    NEEDS_CABLE("A full backup needs the USB cable: it doesn't go over Bluetooth. Connect the FM-1 with it and try again."),
    NOT_FOUND(
        "No FM-1 found. Check that it's on, that the USB cable carries data, and that no other app is using it. Then try again.",
    ),
    MORE_THAN_ONE("More than one FM-1 is plugged in. Leave only the FM-1 to copy plugged in, then try again."),
    BUSY("The app is doing something else with the FM-1. Wait until that is finished, then try again."),
    NOT_AN_FM1("That isn't an FM-1."),
    OPEN_FIRMWARE("This FM-1 runs M-VAVE's Open firmware, which doesn't let an app copy its memory."),
    UPDATE_MODE("An install on this FM-1 was cut off. Finish it first: there is no full backup in update mode."),

    /** The helper is there, and no whole firmware. With M-VAVE's bootloader it's the last thing that can still write one. */
    HALF_WRITTEN(
        "This FM-1's memory is only half written: something that was replacing it was cut off. Leave the FM-1 on, and finish " +
            "that with what began it, or install SPOOL-8.",
    ),

    // The firmware goes on with what it has
    REFUSED("This FM-1's firmware doesn't let an app copy its memory. Nothing was changed."),

    // On the way: FullBackupException.isAway says whether the FM-1 is back
    NO_HELPER("The FM-1 didn't restart the way a full backup needs, so there is none."),
    OTHER_MEMORY("This FM-1's memory isn't of the size this app knows, so it wasn't copied."),
    STOPPED("The FM-1 stopped answering, so there is no full backup. Try again."),
    LOST("The FM-1 was disconnected, so there is no full backup. Connect it and try again."),
    DIFFERENT("The copy isn't the same as the FM-1's memory, so it wasn't kept. Try again."),
}

/**
 * [message] is what to tell the person, [detail] what there is for a log: never what was read.
 *
 * @property isAway the FM-1 isn't back in its firmware, as far as can be told, and [message] says what to do.
 */
class FullBackupException(
    val problem: FullBackupProblem,
    val detail: String = "",
    val isAway: Boolean = false,
) : Exception(if (isAway && problem != FullBackupProblem.HALF_WRITTEN) "${problem.text} ${FullBackup.AWAY}" else problem.text)
