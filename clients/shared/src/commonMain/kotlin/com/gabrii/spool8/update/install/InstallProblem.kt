package com.gabrii.spool8.update.install

import com.gabrii.spool8.link.Fm1Access
import com.gabrii.spool8.link.LineBusyException
import com.gabrii.spool8.link.LineLostException
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.mirror.MirrorEdition

/** An update loader that was asked what it waits for takes the silence after that for a lost cable, and says so on its screen. */
internal const val LEAVE_THE_CABLE = "The FM-1's screen may say USB LOST meanwhile: leave the cable in."

private const val AGAIN = "Unplug the USB cable, plug it back in and tap Install to carry on."
private const val UNCHANGED = "Nothing was changed on it."

/**
 * Why an install can't begin, or where it ended, and what to tell the person: the site's words (tools/installer_page).
 * [unchanged] instead, where that differs, when the FM-1 isn't in its update mode: it has what it had.
 */
enum class InstallProblem(internal val text: String, internal val unchanged: String = text) {
    // Before anything is sent
    NEEDS_CABLE("An install needs the USB cable: the FM-1 doesn't take one over Bluetooth. Connect it with a cable and tap Install."),
    BUSY("The app is doing something else with the FM-1. Wait until that is finished, then try again."),
    MORE_THAN_ONE("More than one FM-1 is plugged in. Leave only the FM-1 to update plugged in, then tap Install."),
    DAMAGED_PACKAGE("The firmware arrived damaged. Try again."),
    WRONG_PACKAGE("That isn't the firmware this FM-1 was to get. Try again."),

    // Before anything is written: the FM-1 goes on with what it has
    NOT_FOUND("No FM-1 found. Check that it's on, that the USB cable carries data, and that no other app is using it. Then try again."),
    NOT_AN_FM1("That isn't an FM-1."),
    OPEN_FIRMWARE(
        "This FM-1 runs M-VAVE's Open firmware, which only takes M-VAVE's own. Put their standard firmware back first, under " +
            "\"Back to the stock firmware\" in LOOM-8's installer on a computer.",
    ),
    FOREIGN_LOADER(
        "This FM-1 is in the update mode of M-VAVE's own firmware. Finish that update with M-VAVE's updater, then come back.",
    ),
    REFUSED("This FM-1's firmware didn't accept the update. Nothing was changed."),

    // An install was cut off on this FM-1, and this isn't the one
    /** [InstallException.edition] has the one that is, when it's SPOOL-8's or LOOM-8's. */
    OTHER_CUT_OFF(
        "The install that was cut off on this FM-1 was of another firmware, or of an older version. Only that same version can " +
            "finish it, and a newer one may not fit: use the installer it came from only if that still has it. $LEAVE_THE_CABLE",
    ),

    /** Nothing tells: the person has to ([Installer.isChosen]). */
    WHICH_CUT_OFF(
        "An install on this FM-1 was cut off, and nothing here tells which. Only the same firmware can finish it: with another " +
            "one the FM-1 may not start again. $LEAVE_THE_CABLE",
    ),

    /** It had only its last question left. */
    ANOTHER_FINISHED(
        "The install that was cut off on this FM-1 is finished now. Tap Install again to get this one.",
        unchanged = "The install that was cut off on this FM-1 is finished now, and the FM-1 runs that firmware. Tap Install again " +
            "to get this one.",
    ),

    /** While the one that the install began on restarted. */
    ANOTHER_FM1(
        "Another FM-1 answers now than the one that this install began on, which waits for the rest of it. Leave only that one " +
            "plugged in, then tap Install to carry on.",
    ),

    // On the way: InstallException.isInUpdateMode says whether anything was written
    LOST("The FM-1 was disconnected. $AGAIN", unchanged = "The FM-1 was disconnected. $UNCHANGED Plug it back in and try again."),
    STOPPED(
        "The FM-1 stopped answering. $AGAIN",
        unchanged = "The FM-1 didn't take the update. $UNCHANGED Switch it off and on, and try again.",
    ),
    BAD_REQUEST(
        "The FM-1 asked for something the firmware doesn't have. $AGAIN",
        unchanged = "The FM-1 asked for something the firmware doesn't have. $UNCHANGED",
    ),
    NO_LOADER(
        "The FM-1 didn't come back in update mode. $AGAIN",
        unchanged = "The FM-1 didn't go into its update mode, and still has the firmware it had. Try again.",
    ),

    // Written
    NO_RETURN(
        "The firmware is written, but the FM-1 is still in its update mode. Tap Install to finish it.",
        unchanged = "The firmware is written, but the FM-1 didn't come back. Switch it off and on.",
    ),
    OTHER_IDENTITY("The firmware is written, but the FM-1 says it runs another one. Tap Install to try again."),
}

/**
 * [message] is what to tell the person, [detail] what there is for a log.
 *
 * @property isInUpdateMode the FM-1 has the update loader, as far as can be told, and nothing else runs on it until that install
 * is finished: the same firmware, or another version of the same edition, carries on from where this one was. Without it the
 * FM-1 runs a firmware: the one it had, or after [InstallProblem.OTHER_IDENTITY] what it says.
 * @property edition the one to install instead, after [InstallProblem.OTHER_CUT_OFF].
 */
class InstallException(
    val problem: InstallProblem,
    val detail: String = "",
    val isInUpdateMode: Boolean = false,
    message: String = if (isInUpdateMode) problem.text else problem.unchanged,
    val edition: MirrorEdition? = null,
) : Exception(message)

/** The FM-1 waits for another firmware than the one it was given: one that ends at [appEnd]. */
internal fun otherCutOff(appEnd: Int): InstallException {
    val edition = editionEndingAt(appEnd)
    val its = when (edition) {
        MirrorEdition.STANDARD -> "the standard SPOOL-8"
        MirrorEdition.SD_CARD -> "SPOOL-8 SD"
        null -> null
    }
    return InstallException(
        InstallProblem.OTHER_CUT_OFF,
        "the loader ends at ${appEnd.toString(16)}",
        isInUpdateMode = true,
        message = its?.let {
            "The install that was cut off on this FM-1 was of the other edition. Only $it can finish it: install that one. " +
                LEAVE_THE_CABLE
        } ?: InstallProblem.OTHER_CUT_OFF.text,
        edition = edition,
    )
}

/** [installer] on this FM-1, with an [InstallException] for all that can go wrong, also before there is a line to it. */
suspend fun Fm1Access.install(installer: Installer): Installed = try {
    use(LineUse.ALONE) { installer.run(this) }
} catch (_: LineBusyException) {
    throw InstallException(InstallProblem.BUSY)
} catch (e: LineLostException) {
    throw InstallException(InstallProblem.NOT_FOUND, e.message.orEmpty())
}
