package com.gabrii.spool8.update.install

import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware

/**
 * What an install does with what is saved on the FM-1, for the app to say before it begins: the FM-1 doesn't ask. The site's
 * words, and LOOM-8's installers' for the two editions (app/web/install_app.js and install_card.js).
 */
enum class InstallNotice(val text: String) {
    KEEPS_ALL("The install keeps your projects, presets and samples. If something goes wrong, a backup brings them back."),

    /** It keeps them too, but may not read what a newer one wrote. */
    OLDER("It's older than what this FM-1 has, and projects saved with that may not open afterwards."),

    /** The two editions keep their own in other places of the flash. */
    ERASES_STANDARD(
        "Installing SPOOL-8 SD erases what the standard SPOOL-8 keeps on the FM-1: its three projects and your presets. A backup " +
            "brings them to SPOOL-8 SD.",
    ),
    ERASES_CARD(
        "Installing the standard SPOOL-8 erases what SPOOL-8 SD keeps on the FM-1 itself, including the project that is open. The " +
            "projects and samples on the card stay.",
    ),
    OTHER_FIRMWARE("What you saved with the firmware it has now may be lost."),

    /** There is nothing to save: an FM-1 in its update mode gives nothing. */
    FINISHES("An install on this FM-1 was cut off. This one carries on with it. $LEAVE_THE_CABLE"),

    /** This one isn't what it waits for, and is refused. */
    CANT_FINISH(
        "The install that was cut off on this FM-1 was of another edition or firmware, and only that one can finish it. " +
            LEAVE_THE_CABLE,
    ),

    /** For the person to say which it was ([InstallProblem.WHICH_CUT_OFF]). */
    MAY_NOT_FINISH(
        "An install on this FM-1 was cut off, and nothing here tells which. Only the same firmware can finish it: with another " +
            "one the FM-1 may not start again. $LEAVE_THE_CABLE",
    ),
    ;

    companion object {
        /**
         * For SPOOL-8 [version], "0.48", and its [build] as [edition] on an FM-1 that runs [now], or in its update mode is [waiting] for
         * something ([findWaitingInstall]). Null while it isn't known which edition runs, as over Bluetooth: what is lost depends
         * on it, and the cable tells.
         */
        fun of(
            now: Fm1Firmware,
            edition: MirrorEdition,
            version: String,
            waiting: WaitingInstall? = null,
            build: Int? = null,
        ): InstallNotice? {
            val isLooms = now.maker == FirmwareMaker.SPOOL8 || (now.maker == FirmwareMaker.FM1_BASE && now.edition != null)
            return when {
                now.isUpdating -> when {
                    waiting?.appEnd == null -> MAY_NOT_FINISH
                    waiting.edition == edition -> FINISHES
                    else -> CANT_FINISH
                }
                !isLooms -> OTHER_FIRMWARE
                now.edition == null -> null
                now.edition == MirrorEdition.STANDARD && edition == MirrorEdition.SD_CARD -> ERASES_STANDARD
                now.edition == MirrorEdition.SD_CARD && edition == MirrorEdition.STANDARD -> ERASES_CARD
                isNewer(now, version, build) -> OLDER
                else -> KEEPS_ALL
            }
        }

        /** By the builds where both have one: SPOOL-8's versions can be alike but for what comes after a dash. */
        private fun isNewer(now: Fm1Firmware, version: String, build: Int?): Boolean = when {
            now.maker == FirmwareMaker.SPOOL8 && now.build != null && build != null -> now.build > build
            else -> now.version != null && (LoomIdentity.compare(now.version, version) ?: 0) > 0
        }
    }
}
